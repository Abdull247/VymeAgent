package vyme.ai.agent.feature.agent.domain.tool

import vyme.ai.agent.feature.agent.domain.model.AgentContext
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.presentation.AgentAttachment
import vyme.ai.agent.feature.agent.domain.workflow.AgentEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject

/** The result of one execution of a single tool: transport text (feed model) + error mark + display attachments/pictures. */
data class ToolRunResult(
    val raw: String,
    val isError: Boolean,
    /** Only display tools such as sendFile: the file card metadata attached with the result is used for UI rendering and is not played back into the model context. */
    val attachments: List<AgentAttachment> = emptyList(),
    val images: List<AgentImage> = emptyList()
)

/**
 * Tool execution component: workflow’s [vyme.ai.agent.feature.agent.domain.workflow.StatefulAgentWorkflow]
 * Delegate the execution of each tool in the batch here, and this component is responsible for thread scheduling and result post-processing.
 *
 * ## Why must all IO be unified (Blood and Tears Repair) The collector of
 * workflow (AIAgentViewModel.executeAgentRequestStream) is `viewModelScope.launch`
 * has no scheduler parameters, i.e. `Dispatchers.Main.immediate`. Batch Execution Office `coroutineScope { async { … } }`
 * inherits this single-thread scheduler: if all IO is not unified here,
 * 1. `async` is just a hanging point on a single thread, **parallel batches are actually serial**;
 * 2. The blocking IO of the tool directly occupies the main thread - Bash's `runCommandSync` (under DEVICE_ROOT is
 *    `su -c` fork + `Process.waitFor()`), item-by-item `fileAccess.exists/isDirectory` of list
 *    (ROOT mode forks once for each item), search’s `runCommandSyncIfReady`;
 * 3. The performance is as follows: "The AI calls several tools in parallel and the whole thing gets stuck, and a few more clicks on the screen kill it directly with ANR (crash)".
 *
 * After unifying all IO: the IO thread pool (default 64 threads) is truly parallel, and the main thread is only responsible for event distribution.
 * Tools that require main thread collaboration (browser WebView, background terminal sessionManager) can be
 * `withContext(Dispatchers.Main)` Switch back and will not be affected by this component; the tool has automatically switched IO internally
 * (readFile, etc.) is just a no-op switch.
 *
 * In addition, this component centrally carries the result post-processing (output clipping, attachment extraction/stripping, exception packaging),
 * makes it independent from the workflow and can be tested independently.
 */
class ToolInvoker @Inject constructor(
    private val toolOutputStore: ToolOutputStore
) {
    /** Execute non-streaming tools. Returns the transport text that can be entered directly into the model context. */
    suspend fun runSync(
        tool: AgentTool?,
        toolCall: ToolCall,
        context: AgentContext
    ): ToolRunResult {
        val name = toolCall.name
        if (tool == null) {
            return ToolRunResult(ToolResult.Error("Tool $name does not exist", "TOOL_NOT_FOUND").toTransportString(), true)
        }
        return try {
            withContext(Dispatchers.IO) {
                val result = tool.executeWithContext(toolCall.arguments, context)
                val attachments = if (name == "sendFile" || name == "generateImage") extractAttachments(result) else emptyList()
                val images = if (result is ToolResult.Success) result.images else emptyList()
                val transportResult = if (attachments.isNotEmpty()) stripAttachments(result) else result
                val processed = toolOutputStore.process(name, toolCall.id, transportResult)
                ToolRunResult(processed.toTransportString(), processed is ToolResult.Error, attachments, images)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolRunResult(ToolResult.Error("Tool execution failed: ${e.message}", "TOOL_EXECUTION_FAILED").toTransportString(), true)
        }
    }

    /**
     * Execute streaming tools: progress events are returned via [onEvent] (accumulated tail limit [LIVE_TAIL_CHARS] characters,
     * [PROGRESS_INTERVAL_MS] Millisecond throttling), end and return the final result.
     * [onEvent] is workflow's `send` - channelFlow's send can be called from any thread, and the IO thread is safe to pass back.
     */
    suspend fun runStream(
        tool: StreamingAgentTool,
        toolCall: ToolCall,
        context: AgentContext,
        onEvent: suspend (AgentEvent) -> Unit
    ): ToolRunResult {
        val live = StringBuilder()
        var lastEmitMs = 0L
        var finalResult: ToolResult? = null
        return try {
            withContext(Dispatchers.IO) {
                tool.executeStream(toolCall.arguments, context).collect { ev ->
                    when (ev) {
                        is ToolStreamEvent.Progress -> {
                            live.append(ev.chunk).append('\n')
                            if (live.length > LIVE_TAIL_CHARS) {
                                live.delete(0, live.length - LIVE_TAIL_CHARS)
                            }
                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs >= PROGRESS_INTERVAL_MS) {
                                lastEmitMs = now
                                onEvent(AgentEvent.ToolCallProgress(toolCall.id, toolCall.name, live.toString()))
                            }
                        }
                        is ToolStreamEvent.Completed -> finalResult = ev.result
                    }
                }
                val result = finalResult ?: ToolResult.Error("Streaming tool returned no result", "MISSING_STREAM_RESULT")
                val processed = toolOutputStore.process(toolCall.name, toolCall.id, result)
                val images = if (result is ToolResult.Success) result.images else emptyList()
                ToolRunResult(processed.toTransportString(), processed is ToolResult.Error, images = images)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolRunResult(ToolResult.Error("Tool execution failed: ${e.message}", "TOOL_EXECUTION_FAILED").toTransportString(), true)
        }
    }

    /**
     * Extract file card metadata (including the host’s local path for the UI to open the file) from the `files` array of the sendFile tool result.
     * If any file lacks a key field, the entire file will return empty (consistent with the atomic semantics of sendFile).
     */
    private fun extractAttachments(result: ToolResult): List<AgentAttachment> {
        val data = (result as? ToolResult.Success)?.data as? JsonObject ?: return emptyList()
        val files = data["files"] as? JsonArray ?: return emptyList()
        val attachments = files.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val localPath = obj["local_path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: path.substringAfterLast('/')
            val mimeType = obj["mime_type"]?.jsonPrimitive?.contentOrNull ?: "application/octet-stream"
            AgentAttachment(
                fileName = name,
                containerPath = path,
                localPath = localPath,
                mimeType = mimeType,
                sizeBytes = obj["size_bytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                isImage = obj["is_image"]?.jsonPrimitive?.booleanOrNull ?: mimeType.startsWith("image/")
            )
        }
        return if (attachments.size == files.size) attachments else emptyList()
    }

    /** Strip host-local paths from sendFile results passed back to models (models should only see container paths). */
    private fun stripAttachments(result: ToolResult): ToolResult {
        val success = result as? ToolResult.Success ?: return result
        val data = success.data as? JsonObject ?: return result
        val strippedFiles = (data["files"] as? JsonArray)?.map { elem ->
            val obj = elem as? JsonObject ?: return@map elem
            JsonObject(obj.toMutableMap().apply { remove("local_path") })
        } ?: return result
        val strippedData = data.toMutableMap().apply {
            this["files"] = JsonArray(strippedFiles)
            this["files_attached"] = JsonPrimitive(true)
        }
        return ToolResult.Success(JsonObject(strippedData))
    }

    private companion object {
        /** The streaming tool returns the number of characters reserved for the cumulative output of the UI (to prevent overly long output from slowing down reorganization). */
        const val LIVE_TAIL_CHARS = 4_000
        /** Minimum interval (milliseconds) for streaming tool progress events. */
        const val PROGRESS_INTERVAL_MS = 250L
    }
}
