package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.feature.agent.data.remote.openai.ResponsesEvent
import vyme.ai.agent.feature.agent.data.remote.openai.ResponsesItem
import vyme.ai.agent.feature.agent.data.remote.openai.ResponsesPart
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.tool.ToolCall
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Responses Response body `output` The parsing result of the array. */
internal data class ResponsesOutput(
    val text: String = "",
    val reasoning: String = "",
    val toolCalls: List<ToolCall> = emptyList(),
    /** The image produced by the model through the server-side image_generation tool (`result` base64). */
    val images: List<AgentImage> = emptyList(),
    /** Official Responses reflection item snapshot (including encrypted_content and summary) for multiple rounds of stateless secure postback. */
    val thinkingBlocksJson: String? = null
)

/** Responses token usage. */
internal data class ResponsesUsage(
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedInputTokens: Int = 0,
    val cacheCreationTokens: Int = 0
)

/**
 * Parse the `output` array of Responses: shared by non-streaming responses and streaming termination events. The key difference between
 *
 * and Chat Completions: the tool call is the **top-level item** (`type: "function_call"`,
 * comes with `call_id` / `name` / `arguments`), which is not a part of the assistant message content.
 * According to the old way of writing, searching in message.content will never resolve the tool call.
 */
internal fun parseResponsesOutput(output: JsonArray?): ResponsesOutput {
    if (output == null) return ResponsesOutput()
    val text = StringBuilder()
    val reasoning = StringBuilder()
    val toolCalls = mutableListOf<ToolCall>()
    val images = mutableListOf<AgentImage>()
    var thinkingBlocksSnapshot: String? = null
    output.forEach { element ->
        // There are occasional discrepancies in upstream field types. Failure to parse a single item should not discard the entire response.
        runCatching {
            val item = element.asJsonObject
            when (item.str("type")) {
                ResponsesItem.MESSAGE -> item.arr("content")?.forEach { partEl ->
                    val part = partEl.asJsonObject
                    when (part.str("type")) {
                        ResponsesPart.OUTPUT_TEXT -> text.append(part.str("text").orEmpty())
                        // The refusal description is in the refusal field. If it is not included, the entire reply will be blank.
                        ResponsesPart.REFUSAL -> text.append(part.str("refusal").orEmpty())
                    }
                }

                ResponsesItem.FUNCTION_CALL -> toolCalls.add(
                    ToolCall(
                        id = item.str("call_id") ?: item.str("id").orEmpty(),
                        name = item.str("name").orEmpty(),
                        arguments = parseToolArguments(item.str("arguments").orEmpty())
                    )
                )

                // Server-side image generation: The entire image arrives in the item's result (base64), without streaming increment.
                ResponsesItem.IMAGE_GENERATION_CALL -> {
                    item.str("result")?.takeIf { it.isNotEmpty() }?.let { result ->
                        images.add(AgentImage(mimeType = mimeForImageFormat(item.str("output_format")), base64Data = result))
                    }
                }

                // Thinking content may be in content (reasoning_text) or summary (summary_text), depending on the service;
                // Both sides may be null (if not returning the plaintext).
                // At the same time, the encrypted thinking snapshot (encrypted_content) is extracted for safe return of stateless multi-round interactions.
                ResponsesItem.REASONING -> {
                    item.arr("content")?.forEach { partEl ->
                        val part = partEl.asJsonObject
                        if (part.str("type") == ResponsesPart.REASONING_TEXT) {
                            reasoning.append(part.str("text").orEmpty())
                        }
                    }
                    item.arr("summary")?.forEach { partEl ->
                        val part = partEl.asJsonObject
                        if (part.str("type") == ResponsesPart.SUMMARY_TEXT) {
                            reasoning.append(part.str("text").orEmpty())
                        }
                    }
                    val encContent = item.str("encrypted_content")?.takeIf { it.isNotEmpty() }
                    if (encContent != null && thinkingBlocksSnapshot == null) {
                        val snapshot = JsonObject().apply {
                            addProperty("type", ResponsesItem.REASONING)
                            addProperty("encrypted_content", encContent)
                            item.arr("summary")?.let { add("summary", it) } ?: add("summary", JsonArray())
                        }
                        thinkingBlocksSnapshot = snapshot.toString()
                    }
                }
            }
        }
    }
    return ResponsesOutput(text.toString(), reasoning.toString(), toolCalls, images, thinkingBlocksSnapshot)
}

/** image_generation_call’s `output_format` → MIME; the default is the official default png. `output_format` of */
private fun mimeForImageFormat(format: String?): String = when (format?.lowercase()) {
    "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    else -> "image/png"
}

internal fun parseResponsesUsage(usage: JsonObject?): ResponsesUsage {
    if (usage == null) return ResponsesUsage()
    return ResponsesUsage(
        inputTokens = usage.int("input_tokens"),
        outputTokens = usage.int("output_tokens"),
        cachedInputTokens = usage.obj("input_tokens_details")?.int("cached_tokens") ?: 0,
        cacheCreationTokens = usage.obj("input_tokens_details")?.int("cache_write_tokens") ?: 0
    )
}

/**
 * Responses → Unify stopReason (inherit the value of Chat Completions for the upper layer to reuse the same set of judgments).
 * The output is truncated by the token upper limit and must be mapped to `length`, otherwise [AIResponse.isTruncated] is false,
 * The Agent loop will not be continued automatically, and the response will be silently truncated. The value of the truncation reason varies from company to company:
 * OpenAI official document examples are given to `max_tokens`, and DeepSeek/some compatible services are given to `max_output_tokens`.
 */
internal fun responsesStopReason(status: String?, incompleteReason: String?, hasToolCalls: Boolean): String? = when {
    status == "incomplete" && incompleteReason in TRUNCATION_REASONS -> "length"
    hasToolCalls -> "tool_calls"
    status == "completed" -> "stop"
    else -> status
}

private val TRUNCATION_REASONS = setOf("max_output_tokens", "max_tokens")

/** The incremental text generated by streaming events is pushed to the UI by the upper layer. */
internal sealed class ResponsesDelta {
    data class Text(val text: String) : ResponsesDelta()
    data class Reasoning(val text: String) : ResponsesDelta()

    /** has just started to generate a certain function_call, and the tool name is known (the parameters are still being streamed), so that the UI can tell "what is being adjusted" in advance. */
    data class ToolCallDeclared(val name: String) : ResponsesDelta()
}

/**
 * Responses Streaming semantic event accumulator.
 *
 * events are grouped by `output_index`: `response.output_item.added` gives the call_id/name of function_call,
 * `response.function_call_arguments.delta` Additional participation film by film, `response.output_item.done` /
 * `response.function_call_arguments.done` Provides complete input parameters (used for coverage to prevent delta frame loss).
 * The termination event (completed/incomplete) carries the complete response object, which is used to complete the details and obtain usage and status;
 * failed directly throws [StreamApiException] and leaves it to retry.
 */
internal class ResponsesStreamAccumulator {
    var receivedContent: Boolean = false
        private set

    private class CallAcc {
        var callId = ""
        var name = ""
        var args = StringBuilder()
    }

    private val text = StringBuilder()
    private val reasoning = StringBuilder()
    private val budget = StreamBudget()
    private var thinkingBlocksSnapshotJson: String? = null
    private val calls = LinkedHashMap<String, CallAcc>()
    /** The pictures arriving in output_item.done in the stream are deduplicated according to item id. */
    private val images = LinkedHashMap<String, AgentImage>()
    /** The picture parsed out of the termination event (the source of completion when the delta event in the stream is missing). */
    private val finalImages = mutableListOf<AgentImage>()
    /** The tool call parsed out in the termination event (the source of completion when the delta event in the stream is missing). */
    private val finalCalls = mutableListOf<ToolCall>()
    private var status: String? = null
    private var incompleteReason: String? = null
    private var usage = ResponsesUsage()

    /** Whether the termination event has been received. Interrupting the stream without receiving it means that the stream has been cut off, and the caller should handle it as an exception. */
    var terminated = false
        private set

    /** Termination and downgrade mark: The text received part of the message but did not wait for the termination event, see [markNetworkTruncated]. */
    private var networkTruncated = false

    /** The accumulated text length is used by the log and the caller to determine whether it is worth downgrading the delivery when the flow is cut off. */
    val textLength: Int get() = text.length

    /** Is it worth downgrading delivery when the flow is cut off: Only if the text is not empty (downgrading does not make sense when only thinking/tool ​​names are received). */
    fun hasSalvageableText(): Boolean = text.isNotBlank()

    /**
     * Disconnection and degradation: Part of the text has been received, but the connection was disconnected first (peer EOF/agent disconnected early/network switching).
     *
     * After setting [toResponse], mark this batch of content as truncated output (stopReason=length, [AIResponse.isTruncated]
     * is true → Agent cycle automatically continues), it is better than having the entire round judged as a failure and all the content that has been passed invalid.
     */
    fun markNetworkTruncated() {
        if (terminated) return
        networkTruncated = true
        terminated = true
    }

    /** Process an event object parsed from the SSE data row and return the incremental text brought by this event (null if none). */
    fun accept(event: JsonObject): ResponsesDelta? {
        when (event.str("type")) {
            ResponsesEvent.OUTPUT_TEXT_DELTA, ResponsesEvent.REFUSAL_DELTA -> {
                val delta = event.str("delta").orEmpty()
                if (delta.isEmpty()) return null
                budget.add(delta)
                text.append(delta)
                return ResponsesDelta.Text(delta)
            }

            ResponsesEvent.REASONING_TEXT_DELTA, ResponsesEvent.REASONING_SUMMARY_TEXT_DELTA -> {
                val delta = event.str("delta").orEmpty()
                if (delta.isEmpty()) return null
                budget.add(delta)
                reasoning.append(delta)
                return ResponsesDelta.Reasoning(delta)
            }

            ResponsesEvent.OUTPUT_ITEM_ADDED, ResponsesEvent.OUTPUT_ITEM_DONE -> {
                val item = event.obj("item") ?: return null
                when (item.str("type")) {
                    ResponsesItem.FUNCTION_CALL -> {
                        val acc = calls.getOrPut(event.callKey()) { CallAcc() }
                        item.str("call_id")?.takeIf { it.isNotEmpty() }?.let { acc.callId = it }
                        item.str("arguments")?.takeIf { it.isNotEmpty() }?.let { budget.add(it); acc.args = StringBuilder(it) }
                        item.str("name")?.takeIf { it.isNotEmpty() }?.let { name ->
                            val first = acc.name.isEmpty()
                            acc.name = name
                            // The tool name arrives before the parameters: let the UI specify the status in advance (only push once for each call)
                            if (first) return ResponsesDelta.ToolCallDeclared(name)
                        }
                    }
                    ResponsesItem.REASONING -> {
                        val encContent = item.str("encrypted_content")?.takeIf { it.isNotEmpty() }
                        if (encContent != null) {
                            val snapshot = JsonObject().apply {
                                addProperty("type", ResponsesItem.REASONING)
                                addProperty("encrypted_content", encContent)
                                item.arr("summary")?.let { add("summary", it) } ?: add("summary", JsonArray())
                            }
                            thinkingBlocksSnapshotJson = snapshot.toString()
                        }
                    }
                    ResponsesItem.IMAGE_GENERATION_CALL -> {
                        item.str("result")?.takeIf { it.isNotEmpty() }?.let { result ->
                            val key = item.str("id") ?: event.callKey()
                            receivedContent = true
                            images[key] = AgentImage(mimeType = mimeForImageFormat(item.str("output_format")), base64Data = result)
                        }
                    }
                }
            }

            ResponsesEvent.FUNCTION_CALL_ARGS_DELTA -> {
                val delta = event.str("delta").orEmpty()
                if (delta.isEmpty()) return null
                budget.add(delta)
                calls.getOrPut(event.callKey()) { CallAcc() }.args.append(delta)
            }

            ResponsesEvent.FUNCTION_CALL_ARGS_DONE -> {
                val full = event.str("arguments").orEmpty()
                if (full.isEmpty()) return null
                budget.add(full)
                calls.getOrPut(event.callKey()) { CallAcc() }.args = StringBuilder(full)
            }

            ResponsesEvent.COMPLETED, ResponsesEvent.INCOMPLETE -> {
                // Set first: The termination semantics cannot be affected by the response object parsing exception, otherwise the caller will continue to read the end of the stream and falsely report that the stream is interrupted.
                terminated = true
                absorbFinalResponse(event.obj("response"))
            }

            ResponsesEvent.FAILED -> {
                terminated = true
                val response = event.obj("response")
                absorbFinalResponse(response)
                val error = response?.obj("error") ?: event.obj("error")
                throw StreamApiException(
                    code = error?.str("code"),
                    message = error?.str("message") ?: "Responses stream ended with response.failed"
                )
            }

            // Transport layer error event: code/message is on the event itself (not embedded in the error object).
            ResponsesEvent.ERROR, ResponsesEvent.RESPONSE_ERROR -> throw StreamApiException(
                code = event.str("code"),
                message = event.str("message") ?: "Responses stream returned an error event"
            )
        }
        return null
    }

    fun toResponse(): AIResponse {
        val streamed = calls.values
            .filter { it.callId.isNotEmpty() || it.name.isNotEmpty() }
            // When the flow is cut off, the input parameters will almost certainly be cut in half: the risk of executing the tool (writing files/running commands) with incomplete parameters is far greater than losing the call.
            .filter { !networkTruncated || looksLikeCompleteJsonObject(it.args.toString()) }
            .map { ToolCall(id = it.callId, name = it.name, arguments = parseToolArguments(it.args.toString())) }
        val toolCalls = streamed + finalCalls.filter { call ->
            streamed.none { it.id == call.id && call.id.isNotEmpty() }
        }
        return AIResponse(
            content = text.toString(),
            toolCalls = toolCalls,
            stopReason = if (networkTruncated) STREAM_TRUNCATED_STOP_REASON else responsesStopReason(status, incompleteReason, toolCalls.isNotEmpty()),
            reasoning = reasoning.toString().takeIf { it.isNotEmpty() },
            thinkingBlocksJson = thinkingBlocksSnapshotJson,
            inputTokens = usage.inputTokens,
            outputTokens = usage.outputTokens,
            cachedInputTokens = usage.cachedInputTokens,
            cacheCreationTokens = usage.cacheCreationTokens,
            images = images.values.filter { it.base64Data.isNotEmpty() }.ifEmpty { finalImages }
        )
    }

    /** The termination event carries a complete response: take status/usage, and use the top-level output to fill in the missing content in the stream. */
    private fun absorbFinalResponse(response: JsonObject?) {
        if (response == null) return
        status = response.str("status")
        incompleteReason = response.obj("incomplete_details")?.str("reason")
        usage = parseResponsesUsage(response.obj("usage"))

        val parsed = parseResponsesOutput(response.arr("output"))
        if (text.isEmpty()) { budget.add(parsed.text); text.append(parsed.text) }
        if (reasoning.isEmpty()) { budget.add(parsed.reasoning); reasoning.append(parsed.reasoning) }
        if (thinkingBlocksSnapshotJson == null) thinkingBlocksSnapshotJson = parsed.thinkingBlocksJson
        finalCalls.clear()
        finalCalls.addAll(parsed.toolCalls)
        finalImages.clear()
        finalImages.addAll(parsed.images)
    }

    private fun JsonObject.callKey(): String =
        str("output_index") ?: str("item_id") ?: "0"
}

private fun JsonObject.str(name: String): String? =
    get(name)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString

private fun JsonObject.int(name: String): Int =
    get(name)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asInt ?: 0

// The following two replace Gson’s own getAsJsonArray / getAsJsonObject: they are directly forced and null is encountered.
// (such as `content: null` in reasoning item and `output` missing in failed event) will throw ClassCastException.
private fun JsonObject.arr(name: String): JsonArray? =
    get(name)?.takeIf { it.isJsonArray }?.asJsonArray

private fun JsonObject.obj(name: String): JsonObject? =
    get(name)?.takeIf { it.isJsonObject }?.asJsonObject
