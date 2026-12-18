package vyme.ai.agent.feature.agent.domain.mcp

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.ContainerProfile
import vyme.ai.agent.feature.agent.domain.container.LinuxContainerEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.BufferedWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * MCP "stdio" transmission implementation: run the MCP server as a resident sub-process in the container.
 * Write a line of JSON-RPC to its **stdin** and read a line of JSON-RPC (NDJSON) from its **stdout**,
 * **stderr** is only consumed separately as server log and does not pollute the protocol flow. The
 *
 * process is started by [LinuxContainerEngine.startStdioProcess] in the proot container (such as `npx -y some-server`),
 * Lazy start ([startMutex] serialization) on first [request]/[notify]. The stdout read loop routes each response with id to
 * The corresponding pending [CompletableDeferred]; the request/notification (with method) actively sent by the server is currently not supported and will be ignored after recording.
 *
 * Peer to [StreamableHttpTransport]: Protocol error thrown as [McpException] by [McpClient]/[McpManager]
 * Based on server granularity, the failure of a single server will not affect other servers and the entire Agent.
 */
class StdioTransport(
    private val serverName: String,
    private val engine: LinuxContainerEngine,
    private val program: String,
    private val programArgs: List<String>,
    private val projectPath: String?,
    private val extraEnv: Map<String, String> = emptyMap(),
    private val runtimeProfile: ContainerProfile = ContainerProfile.BUILTIN_ALPINE,
    private val json: Json = DEFAULT_JSON
) : McpTransport {

    private companion object {
        const val TAG = "McpStdioTransport"

        /** The upper limit of waiting for a response for a single request: `npx -y` for the first run. You may need to download online, so give enough time. */
        const val REQUEST_TIMEOUT_MS = 120_000L

        /** The upper limit of stdout waiting for the process to exit after closing: used to retrieve the exit code. */
        const val EXIT_WAIT_MS = 2_000L

        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val startMutex = Mutex()
    private val writeMutex = Mutex()
    private val idCounter = AtomicLong(0)

    /** Request sent and waiting for response: id → response to be completed. */
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonRpcResponse>>()

    @Volatile private var process: Process? = null
    @Volatile private var writer: BufferedWriter? = null
    @Volatile private var closed = false

    override suspend fun request(method: String, params: JsonObject?): JsonRpcResponse {
        ensureStarted()
        val id = idCounter.incrementAndGet()
        val payload = JsonRpcRequest(id = id, method = method, params = params)
        val deferred = CompletableDeferred<JsonRpcResponse>()
        pending[id] = deferred
        FileLogger.d(TAG, "→ [$serverName] $method id=$id")

        try {
            writeLine(json.encodeToString(JsonRpcRequest.serializer(), payload))
        } catch (e: Exception) {
            pending.remove(id)
            throw McpException(message = "[$serverName] Failed to write to stdin: ${e.message}", cause = e)
        }

        val response = withTimeoutOrNull(REQUEST_TIMEOUT_MS) { deferred.await() }
        if (response == null) {
            pending.remove(id)
            throw McpException(message = "[$serverName] Request $method timed out (${REQUEST_TIMEOUT_MS}ms)")
        }
        response.error?.let {
            throw McpException(rpcCode = it.code, message = "$method returned an error [${it.code}] ${it.message}")
        }
        return response
    }

    override suspend fun notify(method: String, params: JsonObject?) {
        ensureStarted()
        val payload = JsonRpcNotification(method = method, params = params)
        FileLogger.d(TAG, "→ notify [$serverName] $method")
        runCatching { writeLine(json.encodeToString(JsonRpcNotification.serializer(), payload)) }
            .onFailure { FileLogger.w(TAG, "[$serverName] Sending notification $method failed: ${it.message}") }
    }

    override fun close() {
        if (closed) return
        closed = true
        FileLogger.i(TAG, "[$serverName] Turn off stdio transmission")
        scope.cancel()
        runCatching { writer?.close() }
        runCatching { process?.destroy() }
        writer = null
        process = null
        failAllPending("transport closed")
    }

    /** Lazy start child process and hang stdout read loop / stderr drain. Serialization avoids concurrent repeated starts. */
    private suspend fun ensureStarted() = startMutex.withLock {
        if (process != null) return@withLock
        if (closed) throw McpException(message = "[$serverName] transport closed")

        FileLogger.i(TAG, "[$serverName] Start stdio server: $program \${programArgs.joinToString(" ")}")
        val p = try {
            engine.startStdioProcess(program, programArgs, projectPath, extraEnv, runtimeProfile)
        } catch (e: Exception) {
            throw McpException(message = "[$serverName] Failed to start subprocess: ${e.message}", cause = e)
        }
        process = p
        writer = p.outputStream.bufferedWriter()
        scope.launch { readLoop(p) }
        scope.launch { drainStderr(p) }
    }

    /** Write one line synchronously (multiple concurrent requests share one stdin). */
    private suspend fun writeLine(line: String) = writeMutex.withLock {
        val w = writer ?: throw McpException(message = "[$serverName] transport not started")
        withContext(Dispatchers.IO) {
            w.write(line)
            w.write("\n")
            w.flush()
        }
    }

    /** Read stdout line by line, and route each response to the corresponding pending by id; non-responses (with method or cannot be parsed) are ignored. */
    private fun readLoop(p: Process) {
        val reader = p.inputStream.bufferedReader()
        try {
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue

                val obj = runCatching { json.parseToJsonElement(line) as? JsonObject }.getOrNull()
                if (obj == null) {
                    // Mention INFO without truncation: The specification requires that stdout only uses protocols, and non-JSON output is mostly server startup banner or npx interactive prompt.
                    // is a key clue for troubleshooting startup failure; if it is only recorded in DEBUG, the release package (minLevel=INFO) will not be visible.
                    FileLogger.i(TAG, "[$serverName] Skip non-JSON lines: $line")
                    continue
                }
                // The request/notification with method is server→client (such as sampling/roots), which is currently not supported and ignored.
                if (obj.containsKey("method")) {
                    FileLogger.d(TAG, "[$serverName] Ignore server unsolicited messages: \${obj["method"]}")
                    continue
                }

                val resp = runCatching { json.decodeFromJsonElement(JsonRpcResponse.serializer(), obj) }.getOrNull()
                if (resp?.id == null) {
                    FileLogger.d(TAG, "[$serverName] Skip response without id")
                    continue
                }
                val deferred = pending.remove(resp.id)
                if (deferred == null) {
                    FileLogger.w(TAG, "[$serverName] Received response to no matching request id=${resp.id}")
                } else {
                    deferred.complete(resp)
                }
            }
        } catch (e: Exception) {
            FileLogger.w(TAG, "[$serverName] stdout read loop ended abnormally: ${e.message}")
        } finally {
            FileLogger.i(TAG, "[$serverName] stdout ended (process may have exited)")
            logExitCode(p)
            failAllPending("server stdout closed")
        }
    }

    /**
     * The process usually exits immediately after stdout is closed. Take the exit code and record it - you can directly see `exitCode` non-0 when the installation fails/abnormal termination.
     * No need to backend based on stderr content alone. If the process has not exited yet, wait in [EXIT_WAIT_MS]; if it cannot wait, skip it.
     */
    private fun logExitCode(p: Process) {
        val exited = runCatching { p.waitFor(EXIT_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        val code = if (exited) runCatching { p.exitValue() }.getOrNull() else null
        if (code == null) return
        if (code == 0) {
            FileLogger.i(TAG, "[$serverName] The process has exited exitCode=0")
        } else {
            FileLogger.w(TAG, "[$serverName] The process has exited exitCode=$code The diagnostic log of")
        }
    }

    /** server is written in stderr, drained and recorded separately (npx package output is also here, mentioning INFO is convenient for locating installation failures). */
    private fun drainStderr(p: Process) {
        val reader = p.errorStream.bufferedReader()
        runCatching {
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isNotBlank()) FileLogger.i(TAG, "[$serverName] stderr: $line")
            }
        }
    }

    /** Let all in-transit requests end with an exception (called when the process exits/shuts down) to prevent the caller from hanging permanently. */
    private fun failAllPending(reason: String) {
        pending.keys.toList().forEach { id ->
            pending.remove(id)?.completeExceptionally(McpException(message = "[$serverName] $reason"))
        }
    }
}
