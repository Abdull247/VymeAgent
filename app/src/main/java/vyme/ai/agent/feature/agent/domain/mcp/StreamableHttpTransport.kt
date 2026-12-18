package vyme.ai.agent.feature.agent.domain.mcp

import vyme.ai.agent.core.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.atomic.AtomicLong

/**
 * MCP "Streamable HTTP" transmission implementation.
 *
 * Single endpoint POST JSON-RPC; server can return `application/json` (single response) or
 * `text/event-stream` (SSE, we just need to read the first message event with id, because this transmission is
 * One question and one answer, no server push channel is maintained). The `Mcp-Session-Id` header in the `initialize` response will be recorded.
 * Each subsequent request will be carried (spec requirement). The parsing method of
 *
 * SSE is consistent with AnthropicAdapter - manually read `data:` lines to avoid introducing okhttp-sse.
 */
class StreamableHttpTransport(
    private val endpoint: String,
    private val client: OkHttpClient,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val json: Json = DEFAULT_JSON
) : McpTransport {

    private companion object {
        const val TAG = "McpHttpTransport"
        val JSON_MEDIA = "application/json".toMediaType()
        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }
    }

    private val idCounter = AtomicLong(0)

    @Volatile
    private var sessionId: String? = null

    override suspend fun request(method: String, params: JsonObject?): JsonRpcResponse =
        withContext(Dispatchers.IO) {
            val id = idCounter.incrementAndGet()
            val payload = JsonRpcRequest(id = id, method = method, params = params)
            val bodyJson = json.encodeToString(JsonRpcRequest.serializer(), payload)
            FileLogger.d(TAG, "→ [$method] id=$id")

            val httpReq = buildRequest(bodyJson)
            client.newCall(httpReq).execute().use { resp ->
                // The session id is issued in the first response (initialize) and is recorded for reuse in subsequent requests.
                resp.header("Mcp-Session-Id")?.let { if (it.isNotBlank()) sessionId = it }

                if (!resp.isSuccessful) {
                    throw McpException(message = "HTTP ${resp.code} failed to call $method: ${resp.message}")
                }

                val contentType = resp.header("Content-Type").orEmpty()
                val rawJson = if (contentType.contains("text/event-stream", ignoreCase = true)) {
                    extractSseJson(resp.body?.charStream()?.buffered())
                        ?: throw McpException(message = "No data for $method found in the SSE response")
                } else {
                    resp.body?.string()
                        ?: throw McpException(message = "$method returned an empty body")
                }

                parseAndValidate(rawJson, id, method)
            }
        }

    override suspend fun notify(method: String, params: JsonObject?) = withContext(Dispatchers.IO) {
        val payload = JsonRpcNotification(method = method, params = params)
        val bodyJson = json.encodeToString(JsonRpcNotification.serializer(), payload)
        FileLogger.d(TAG, "→ notify [$method]")
        client.newCall(buildRequest(bodyJson)).execute().use { resp ->
            // Notification by spec The server usually returns 202 without body; non-2xx only records logs and does not block the process.
            if (!resp.isSuccessful) {
                FileLogger.w(TAG, "Notification $method Return HTTP ${resp.code}")
            }
        }
    }

    override fun close() {
        sessionId = null
    }

    private fun buildRequest(bodyJson: String): Request {
        val headers = Headers.Builder().apply {
            add("Content-Type", "application/json")
            // accepts two responses at the same time, letting the server decide whether to use a single JSON or SSE.
            add("Accept", "application/json, text/event-stream")
            sessionId?.let { add("Mcp-Session-Id", it) }
            extraHeaders.forEach { (k, v) -> add(k, v) }
        }.build()

        return Request.Builder()
            .url(endpoint)
            .headers(headers)
            .post(bodyJson.toRequestBody(JSON_MEDIA))
            .build()
    }

    /** Take the first `data:` payload (may span multiple lines) from the SSE stream and spell it into a complete JSON text.
     * Multiple lines of data belong to the same event and are connected with line breaks according to SSE specifications (JSON allows blanks and can still be parsed after splicing). * /
    private fun extractSseJson(reader: java.io.BufferedReader?): String? {
        reader ?: return null
        val data = StringBuilder()
        var line = reader.readLine()
        while (line != null) {
            when {
                line.startsWith("data:") -> data.append(line.removePrefix("data:").trim()).append('\n')
                line.isBlank() && data.isNotEmpty() -> return data.toString().trimEnd('\n')
            }
            line = reader.readLine()
        }
        return data.takeIf { it.isNotEmpty() }?.toString()?.trimEnd('\n')
    }

    private fun parseAndValidate(rawJson: String, expectedId: Long, method: String): JsonRpcResponse {
        val response = runCatching {
            json.decodeFromString(JsonRpcResponse.serializer(), rawJson)
        }.getOrElse {
            throw McpException(message = "Failed to parse $method response JSON: ${it.message}", cause = it)
        }

        response.error?.let {
            throw McpException(rpcCode = it.code, message = "$method returned an error [${it.code}] ${it.message}")
        }
        if (response.id != null && response.id != expectedId) {
            FileLogger.w(TAG, "Response id mismatch: expected $expectedId, actual ${response.id}")
        }
        return response
    }
}
