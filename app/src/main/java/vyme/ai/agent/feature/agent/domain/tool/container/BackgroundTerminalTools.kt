package vyme.ai.agent.feature.agent.domain.tool.container

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ParameterType
import vyme.ai.agent.feature.agent.domain.tool.PendingToolPermission
import vyme.ai.agent.feature.agent.domain.tool.StreamingAgentTool
import vyme.ai.agent.feature.agent.domain.tool.ToolParameter
import vyme.ai.agent.feature.agent.domain.tool.ToolCapability
import vyme.ai.agent.feature.agent.domain.tool.ToolPermissionPolicy
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import vyme.ai.agent.feature.agent.domain.tool.ToolStreamEvent
import vyme.ai.agent.feature.terminal.domain.TerminalSessionProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject

/**
 * Get the "real content" of the JSON string parameter.
 *
 * Note: You cannot use `toString().removeSurrounding("\"")`: [toString] to return the JSON serialized form (with quotes in the outer layer,
 * The inner quotation marks are escaped into `\"`). After peeling off the outer quotation marks, the inner part is still literal `\"`, which will turn `echo "*.vue"` into
 * `echo \"*.vue\"` causes the shell to output quotes as literal. You must use [jsonPrimitive]/[contentOrNull] to get the decoded content.
 */
private fun JsonElement.asPlainString(): String? =
    (this as? JsonPrimitive)?.contentOrNull

/**
 * Unified background terminal session tool: use a `action` parameter to distinguish three operations, and replace the original
 * `run_background_command` / `send_terminal_input` / `read_terminal_output` Three tools in one.
 *
 * - `start`: Open the resident command (such as `npm run dev`, service process) in a resident background terminal tab, and return the tab_id immediately.
 *   Does not block waiting. The command process continues to run, and the AI ​​then uses send/read to continue using the returned id.
 * - `send`: Send a line of command/input to a background or interactive terminal according to tab_id (automatic carriage return execution by default), and then capture the output briefly.
 * - `key`: Send common shortcut keys/control characters (e.g. Ctrl-C, Ctrl-D, arrow keys) by tab_id.
 * - `read`: Read all current output of the terminal (including background command real-time logs) by tab_id; omit tab_id to list all tags.
 * - `close`: Actively close and destroy a terminal tab by tab_id.
 *
 * Authorization: start action is matched by shell command prefix (see [vyme.ai.agent.feature.agent.domain.permission.ToolPermissionPolicyEngine]),
 * The send action is matched according to the input content, and the key/read/close is matched according to the whole tool.
 */
class TerminalSessionTool @Inject constructor(
    private val sessionManager: TerminalSessionProvider
) : AgentTool(), StreamingAgentTool {
    private companion object {
        const val TAG = "TerminalSessionTool"

        /** start The maximum time (milliseconds) to capture the initial output after startup: if the command exits early, it will return immediately, otherwise it will wait until it is full. */
        const val START_CAPTURE_MS = 5_000L

        /** Interval (milliseconds) for polling command to exit. */
        const val START_POLL_INTERVAL_MS = 200L

        val SUPPORTED_KEYS = listOf(
            "ctrl+c",
            "ctrl+d",
            "ctrl+z",
            "ctrl+l",
            "ctrl+u",
            "ctrl+w",
            "esc",
            "tab",
            "enter",
            "up",
            "down",
            "left",
            "right"
        )
    }

    override val name = "terminal"
    override val description =
        "Manage persistent background terminal sessions (start a command, send input/keys, read output, close tabs). For tasks that exit on their own and need a result, use start with notify=true (the system notifies when done; do not poll). For long-running services use notify=false and read when needed. Interrupt a foreground process with key=ctrl+c."
    override val permissionPolicy = ToolPermissionPolicy.ASK
    override val capabilities = setOf(ToolCapability.EXECUTE_COMMANDS)

    override fun effectiveCapabilities(args: Map<String, JsonElement>): Set<ToolCapability> {
        return when (actionOf(args)) {
            "read" -> setOf(ToolCapability.READ_WORKSPACE)
            else -> capabilities
        }
    }

    override val parameters: Map<String, ToolParameter> = mapOf(
        "action" to ToolParameter(
            name = "action",
            type = ParameterType.STRING,
            description = "Action: start=run a background command; send=send input to a terminal; key=send a shortcut; read=read terminal output; close=close a terminal tab",
            required = true,
            enum = listOf("start", "send", "key", "read", "close")
        ),
        "command" to ToolParameter(
            name = "command",
            type = ParameterType.STRING,
            description = "Required for start: the shell command to run in the background, e.g. 'npm run dev'",
            required = false
        ),
        "title" to ToolParameter(
            name = "title",
            type = ParameterType.STRING,
            description = "Optional for start: tab display name; defaults to the tab id",
            required = false
        ),
        "notify" to ToolParameter(
            name = "notify",
            type = ParameterType.BOOLEAN,
            description = "Optional for start: whether the system notifies the AI when the command exits. true for tasks that finish on their own (compile/test); start captures ~5s of initial output, then notifies — do not poll. false (default) for long-running services like a dev server; the tab stays alive for reuse.",
            required = false
        ),
        "tab_id" to ToolParameter(
            name = "tab_id",
            type = ParameterType.STRING,
            description = "For send/key/read/close: target terminal tab id, e.g. 'term-2'. Omit on read to list all tabs",
            required = false
        ),
        "input" to ToolParameter(
            name = "input",
            type = ParameterType.STRING,
            description = "Required for send: command or text to send",
            required = false
        ),
        "key" to ToolParameter(
            name = "key",
            type = ParameterType.STRING,
            description = "Required for key: shortcut or control character. Common: ctrl+c interrupt, ctrl+d EOF, ctrl+z suspend, esc/tab/enter/arrows for interactive programs",
            required = false,
            enum = SUPPORTED_KEYS
        ),
        "submit" to ToolParameter(
            name = "submit",
            type = ParameterType.BOOLEAN,
            description = "Optional for send: append Enter to run the command; default true",
            required = false
        ),
        "elevate" to ToolParameter(
            name = "elevate",
            type = ParameterType.BOOLEAN,
            description = "Elevate retry: if start/send was blocked by built-in safety (e.g. catastrophic deletes) and you still need it, set true to retry. The user is prompted for a one-time grant (not remembered). No effect in PLAN mode.",
            required = false
        )
    )

    private fun actionOf(args: Map<String, JsonElement>): String =
        args["action"]?.asPlainString()?.trim()?.lowercase() ?: ""

    override fun buildPermissionRequest(
        callId: String,
        args: Map<String, JsonElement>,
        argsPreview: String
    ): PendingToolPermission = when (actionOf(args)) {
        "start" -> {
            val command = args["command"]?.asPlainString() ?: "unknown command"
            val title = args["title"]?.asPlainString()
            PendingToolPermission(
                id = callId,
                toolName = name,
                title = "Confirm background command",
                summary = command,
                details = "Tab: ${title?.takeIf { it.isNotBlank() } ?: "auto-named"}\nRuns until the process exits or is stopped.",
                argsPreview = argsPreview
            )
        }
        "send" -> {
            val tabId = args["tab_id"]?.asPlainString() ?: "unknown tab"
            val input = args["input"]?.asPlainString() ?: "unknown input"
            val submit = args["submit"]?.asPlainString()?.toBooleanStrictOrNull() ?: true
            PendingToolPermission(
                id = callId,
                toolName = name,
                title = "Confirm terminal input",
                summary = input,
                details = "Target tab: $tabId\nSubmit with Enter: ${if (submit) "yes" else "no"}",
                argsPreview = argsPreview
            )
        }
        "key" -> {
            val tabId = args["tab_id"]?.asPlainString() ?: "unknown tab"
            val key = args["key"]?.asPlainString() ?: "unknown key"
            PendingToolPermission(
                id = callId,
                toolName = name,
                title = "Confirm terminal key",
                summary = key,
                details = "Target tab: $tabId",
                argsPreview = argsPreview
            )
        }
        "close" -> {
            val tabId = args["tab_id"]?.asPlainString() ?: "unknown tab"
            PendingToolPermission(
                id = callId,
                toolName = name,
                title = "Confirm close terminal tab",
                summary = tabId,
                details = "Will close tab $tabId and stop any process still running in it.",
                argsPreview = argsPreview
            )
        }
        else -> {
            val tabId = args["tab_id"]?.asPlainString()
            PendingToolPermission(
                id = callId,
                toolName = name,
                title = "Confirm read terminal output",
                summary = tabId?.takeIf { it.isNotBlank() } ?: "List all tabs",
                details = if (tabId.isNullOrBlank()) "List all current terminal tabs and their status" else "Read current output of tab $tabId",
                argsPreview = argsPreview
            )
        }
    }

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult = execute(args, null)

    /** The non-streaming backend path also carries the initiating session id, which is consistent with [executeStream] (background command notifications can be thrown back to the source session). */
    override suspend fun executeWithContext(
        args: Map<String, JsonElement>,
        context: vyme.ai.agent.feature.agent.domain.model.AgentContext
    ): ToolResult = execute(args, context.sessionId)

    private suspend fun execute(args: Map<String, JsonElement>, sourceSessionId: String?): ToolResult =
        when (actionOf(args)) {
            "start" -> start(args, sourceSessionId)
            "send" -> send(args)
            "key" -> sendKey(args)
            "read" -> read(args)
            "close" -> close(args)
            else -> ToolResult.Error("Missing or invalid action (must be start/send/key/read/close)")
        }

    /**
     * Under the event flow path, let start/send push the new output in the waiting window to the UI in real time like Bash.
     * Other actions maintain non-streaming semantics and directly return the final result.
     */
    override fun executeStream(
        args: Map<String, JsonElement>,
        context: vyme.ai.agent.feature.agent.domain.model.AgentContext
    ): Flow<ToolStreamEvent> = flow {
        when (actionOf(args)) {
            "start" -> streamStart(args, context)
            "send" -> streamSend(args)
            else -> emit(ToolStreamEvent.Completed(execute(args)))
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<ToolStreamEvent>.streamStart(
        args: Map<String, JsonElement>,
        context: vyme.ai.agent.feature.agent.domain.model.AgentContext
    ) {
        val command = args["command"]?.asPlainString()
        if (command == null) {
            emit(ToolStreamEvent.Completed(ToolResult.Error("start is missing required parameter: command")))
            return
        }
        val title = args["title"]?.asPlainString()
        val notify = args["notify"]?.asPlainString()?.toBooleanStrictOrNull() ?: false
        val tabId = try {
            withContext(Dispatchers.Main) { sessionManager.startBackgroundCommand(command, title, notify, context.sessionId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to start background command: $command", e)
            emit(ToolStreamEvent.Completed(ToolResult.Error("Failed to start background command: ${e.message}")))
            return
        }

        FileLogger.i(TAG, "Background command has been started tab=$tabId(Streaming capture): $command")
        captureOutputFor(tabId, initialOutput = "")
        val result = withContext(Dispatchers.Main) { capturedResult(tabId, actionLabel = "start") }
        emit(ToolStreamEvent.Completed(result))
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<ToolStreamEvent>.streamSend(args: Map<String, JsonElement>) {
        val tabId = args["tab_id"]?.asPlainString()
        if (tabId.isNullOrBlank()) {
            emit(ToolStreamEvent.Completed(ToolResult.Error("send is missing required parameter: tab_id")))
            return
        }
        val input = args["input"]?.asPlainString()
        if (input == null) {
            emit(ToolStreamEvent.Completed(ToolResult.Error("send is missing required parameter: input")))
            return
        }
        val submit = args["submit"]?.asPlainString()?.toBooleanStrictOrNull() ?: true

        val before = withContext(Dispatchers.Main) { sessionManager.getTabOutput(tabId) }
        if (before == null) {
            emit(ToolStreamEvent.Completed(ToolResult.Error("Terminal tab not found: $tabId")))
            return
        }

        val ok = withContext(Dispatchers.Main) { sessionManager.sendInput(tabId, input, appendNewline = submit) }
        if (!ok) {
            emit(ToolStreamEvent.Completed(ToolResult.Error("Terminal tab not found: $tabId")))
            return
        }
        FileLogger.i(TAG, "sends input to $tabId (streaming capture): $input")

        captureOutputFor(tabId, initialOutput = before)
        val result = withContext(Dispatchers.Main) { capturedResult(tabId, actionLabel = "send") }
        emit(ToolStreamEvent.Completed(result))
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<ToolStreamEvent>.captureOutputFor(
        tabId: String,
        initialOutput: String
    ) {
        var elapsed = 0L
        var lastOutput = initialOutput
        while (elapsed < START_CAPTURE_MS) {
            delay(START_POLL_INTERVAL_MS)
            elapsed += START_POLL_INTERVAL_MS

            val output = withContext(Dispatchers.Main) { sessionManager.getTabOutput(tabId) }
                ?: break
            val delta = outputDelta(lastOutput, output)
            if (delta.isNotEmpty()) {
                emit(ToolStreamEvent.Progress(delta))
                lastOutput = output
            }
        }
    }

    /**
     * Starts a background command tag and captures initial output for up to [START_CAPTURE_MS] milliseconds before returning.
     *
     * Unlike ordinary start, which only returns tab_id and ends - then the AI has to call read again to know whether the command reports an error immediately.
     * (If the command does not exist and the port is occupied). Polling after startup here: If the command exits early, it will return immediately (early failure will be seen early), otherwise it will wait until it is full.
     * [START_CAPTURE_MS] Capture a period of initial output (the startup banner of the dev server, the first error report, etc. are usually within these seconds).
     * Returns the object containing tab_id / whether it is still running / the captured output, based on which the AI ​​determines whether to continue send/read.
     *
     * TerminalSessionManager requires the main thread internally, so the entire section is cut to Main.
     */
    private suspend fun start(args: Map<String, JsonElement>, sourceSessionId: String?): ToolResult = withContext(Dispatchers.Main) {
        val command = args["command"]?.asPlainString()
            ?: return@withContext ToolResult.Error("start is missing required parameter: command")
        val title = args["title"]?.asPlainString()
        val notify = args["notify"]?.asPlainString()?.toBooleanStrictOrNull() ?: false
        try {
            val tabId = sessionManager.startBackgroundCommand(command, title, notify, sourceSessionId)
            FileLogger.i(TAG, "Background command has been started tab=$tabId: $command")

            // Polling capture initial output: if the command exits, it will end early, otherwise it will wait up to START_CAPTURE_MS.
            var elapsed = 0L
            while (elapsed < START_CAPTURE_MS) {
                delay(START_POLL_INTERVAL_MS)
                elapsed += START_POLL_INTERVAL_MS
                val running = sessionManager.listTabs().firstOrNull { it.id == tabId }?.running ?: false
                if (!running) break
            }

            val running = sessionManager.listTabs().firstOrNull { it.id == tabId }?.running ?: false
            val output = sessionManager.getTabOutput(tabId) ?: ""
            FileLogger.v(TAG, "start capture tab=$tabId running=$running output ${output.length} characters")
            ToolResult.Success(
                JsonObject(
                    mapOf(
                        "tab_id" to JsonPrimitive(tabId),
                        "running" to JsonPrimitive(running),
                        "output" to JsonPrimitive(output)
                    )
                )
            )
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to start background command: $command", e)
            ToolResult.Error("Failed to start background command: ${e.message}")
        }
    }

    /**
     * Send a line of input to the specified terminal, press Enter by default to execute, and wait for a short period of time to capture the output.
     *
     * Consistent with start: return tab_id / running / output to avoid having to manually read again after the AI sends the command
     * to see instant results. Interactive shells do not have a reliable "command end" signal, so this is a fixed wait for [START_CAPTURE_MS].
     */
    private suspend fun send(args: Map<String, JsonElement>): ToolResult = withContext(Dispatchers.Main) {
        val tabId = args["tab_id"]?.asPlainString()
            ?: return@withContext ToolResult.Error("send is missing required parameter: tab_id")
        val input = args["input"]?.asPlainString()
            ?: return@withContext ToolResult.Error("send is missing required parameter: input")
        val submit = args["submit"]?.asPlainString()?.toBooleanStrictOrNull() ?: true
        val ok = sessionManager.sendInput(tabId, input, appendNewline = submit)
        if (ok) {
            FileLogger.i(TAG, "sends input to $tabId: $input")
            var elapsed = 0L
            while (elapsed < START_CAPTURE_MS) {
                delay(START_POLL_INTERVAL_MS)
                elapsed += START_POLL_INTERVAL_MS
            }
            capturedResult(tabId, actionLabel = "send")
        } else {
            val exists = sessionManager.listTabs().any { it.id == tabId }
            if (exists) {
                ToolResult.Error("Terminal $tabId has ended; cannot send commands. Use start to open a new terminal", "TERMINAL_NOT_ACTIVE")
            } else {
                ToolResult.Error("Terminal tab not found: $tabId", "TERMINAL_NOT_FOUND")
            }
        }
    }

    /** Send predefined shortcut keys/control characters to the specified terminal. TerminalSessionManager requires the main thread. */
    private suspend fun sendKey(args: Map<String, JsonElement>): ToolResult = withContext(Dispatchers.Main) {
        val tabId = args["tab_id"]?.asPlainString()
            ?: return@withContext ToolResult.Error("key is missing required parameter: tab_id")
        val key = args["key"]?.asPlainString()
            ?: return@withContext ToolResult.Error("key is missing required parameter: key")
        val normalized = normalizeKey(key)
        val ok = when (normalized) {
            "ctrl+c" -> sessionManager.writeBytesToTab(tabId, 0x03)
            "ctrl+d" -> sessionManager.writeBytesToTab(tabId, 0x04)
            "ctrl+z" -> sessionManager.writeBytesToTab(tabId, 0x1A)
            "ctrl+l" -> sessionManager.writeBytesToTab(tabId, 0x0C)
            "ctrl+u" -> sessionManager.writeBytesToTab(tabId, 0x15)
            "ctrl+w" -> sessionManager.writeBytesToTab(tabId, 0x17)
            "esc", "escape" -> sessionManager.writeBytesToTab(tabId, 0x1B)
            "tab" -> sessionManager.writeBytesToTab(tabId, 0x09)
            "enter", "return" -> sessionManager.writeBytesToTab(tabId, 0x0D)
            "up" -> sessionManager.writeToTab(tabId, "\u001B[A")
            "down" -> sessionManager.writeToTab(tabId, "\u001B[B")
            "right" -> sessionManager.writeToTab(tabId, "\u001B[C")
            "left" -> sessionManager.writeToTab(tabId, "\u001B[D")
            else -> return@withContext ToolResult.Error("Unsupported key: $key; supported: ${SUPPORTED_KEYS.joinToString(", ")}")
        }
        if (ok) {
            FileLogger.i(TAG, "Send shortcut key to $tabId: $normalized")
            ToolResult.Success(JsonPrimitive("Sent key $normalized to terminal tab $tabId. Use terminal(action=\"read\", tab_id=\"$tabId\") to see the result."))
        } else {
            val exists = sessionManager.listTabs().any { it.id == tabId }
            if (exists) {
                ToolResult.Error("Terminal $tabId has ended; cannot send keys", "TERMINAL_NOT_ACTIVE")
            } else {
                ToolResult.Error("Terminal tab not found: $tabId", "TERMINAL_NOT_FOUND")
            }
        }
    }

    /** Read terminal output; omit tab_id to list all tags. TerminalSessionManager requires the main thread. */
    private suspend fun read(args: Map<String, JsonElement>): ToolResult = withContext(Dispatchers.Main) {
        val tabId = args["tab_id"]?.asPlainString()
        if (tabId.isNullOrBlank()) {
            val list = sessionManager.listTabs()
            if (list.isEmpty()) return@withContext ToolResult.Success(JsonPrimitive("No terminal tabs."))
            val text = list.joinToString("\n") {
                val state = if (it.running) "running" else "ended"
                val kind = if (it.isBackground) "background" else "interactive"
                "${it.id}  [$kind/$state]  ${it.title}" + (it.command?.let { c -> "  ($c)" } ?: "")
            }
            return@withContext ToolResult.Success(JsonPrimitive(text))
        }
        val output = sessionManager.getTabOutput(tabId)
            ?: return@withContext ToolResult.Error("Terminal tab not found: $tabId")
        FileLogger.v(TAG, "Read $tabId and output ${output.length} characters")
        ToolResult.Success(JsonPrimitive(output))
    }

    /** Close the specified terminal label. TerminalSessionManager requires the main thread. */
    private suspend fun close(args: Map<String, JsonElement>): ToolResult = withContext(Dispatchers.Main) {
        val tabId = args["tab_id"]?.asPlainString()
            ?: return@withContext ToolResult.Error("close is missing required parameter: tab_id")
        val ok = sessionManager.closeTab(tabId)
        if (ok) {
            FileLogger.i(TAG, "Close terminal label: $tabId")
            ToolResult.Success(JsonPrimitive("Closed terminal tab $tabId."))
        } else {
            ToolResult.Error("Terminal tab not found: $tabId")
        }
    }

    private fun normalizeKey(key: String): String =
        key.trim().lowercase().replace(" ", "").replace("_", "+").replace("-", "+")

    private fun capturedResult(tabId: String, actionLabel: String): ToolResult {
        val tab = sessionManager.listTabs().firstOrNull { it.id == tabId }
            ?: return ToolResult.Error("Terminal tab not found: $tabId")
        val rawOutput = sessionManager.getTabOutput(tabId) ?: ""
        FileLogger.v(
            TAG,
            "$actionLabel Capture tab=$tabId running=${tab.running} Output ${rawOutput.length} characters"
        )
        return ToolResult.Success(
            JsonObject(
                mapOf(
                    "tab_id" to JsonPrimitive(tabId),
                    "running" to JsonPrimitive(tab.running),
                    "output" to JsonPrimitive(rawOutput)
                )
            )
        )
    }

    private fun outputDelta(previous: String, current: String): String {
        if (current == previous) return ""
        if (current.startsWith(previous)) return current.substring(previous.length)

        val maxOverlap = minOf(previous.length, current.length)
        for (length in maxOverlap downTo 1) {
            if (previous.endsWith(current.take(length))) {
                return current.substring(length)
            }
        }
        return current
    }
}
