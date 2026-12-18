package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.feature.agent.data.remote.gemini.InteractionContent
import vyme.ai.agent.feature.agent.data.remote.gemini.InteractionDelta
import vyme.ai.agent.feature.agent.data.remote.gemini.InteractionEvent
import vyme.ai.agent.feature.agent.data.remote.gemini.InteractionStep
import vyme.ai.agent.feature.agent.data.remote.gemini.TERMINAL_STATUSES
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.tool.ToolCall
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Interactions `steps` The parsing result of the array. */
internal data class InteractionsOutput(
    val text: String = "",
    val reasoning: String = "",
    val toolCalls: List<ToolCall> = emptyList(),
    /** The image produced by the model (Nano Banana image model), each element has base64 data; non-image models are always empty. */
    val images: List<AgentImage> = emptyList(),
    /** The model produces an original snapshot of the step, which will be returned as it is during the next round of stateless playback; if no snapshot is needed, it will be null. */
    val stepsSnapshotJson: String? = null
)

/** Interactions token usage. */
internal data class InteractionsUsage(
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedInputTokens: Int = 0
)

/**
 * The usage field has been renamed compared to generateContent, and `total_output_tokens` **does not contain** thinking token
 * (`total_tokens = input + output + thought` in the official example). Think about charging based on the output price, so add the two
 * is the real output.
 */
internal fun parseInteractionsUsage(usage: JsonObject?): InteractionsUsage {
    if (usage == null) return InteractionsUsage()
    return InteractionsUsage(
        inputTokens = usage.int("total_input_tokens"),
        outputTokens = usage.int("total_output_tokens") + usage.int("total_thought_tokens"),
        cachedInputTokens = usage.int("total_cached_tokens")
    )
}

/**
 * Parsing the `steps` array of Interactions: sharing of non-streaming responses and streaming termination events. The key difference between
 *
 * and generateContent: text, reflections, and tool calls are no longer sibling elements in the same `parts` array.
 * is an independent step on the timeline - the tool call is `function_call` step (comes with `id` / `name` /
 * `arguments` object), if you look for it in content according to the old writing method, it will never be parsed.
 */
internal fun parseInteractionSteps(steps: JsonArray?): InteractionsOutput {
    if (steps == null) return InteractionsOutput()
    val text = StringBuilder()
    val reasoning = StringBuilder()
    val toolCalls = mutableListOf<ToolCall>()
    val images = mutableListOf<AgentImage>()
    steps.forEach { element ->
        // Failure to parse a single step should not discard the entire response.
        runCatching {
            val step = element.asJsonObject
            when (step.str("type")) {
                InteractionStep.MODEL_OUTPUT -> step.arr("content")?.forEach { block ->
                    val content = block.asJsonObject
                    when (content.str("type")) {
                        InteractionContent.TEXT -> text.append(content.str("text").orEmpty())
                        InteractionContent.IMAGE -> content.toAgentImage()?.let { images.add(it) }
                    }
                }

                InteractionStep.THOUGHT -> step.arr("summary")?.forEach { block ->
                    val content = block.asJsonObject
                    if (content.str("type") == InteractionContent.TEXT) {
                        reasoning.append(content.str("text").orEmpty())
                    }
                }

                InteractionStep.FUNCTION_CALL -> {
                    val name = step.str("name").orEmpty()
                    toolCalls.add(
                        ToolCall(
                            // Parallel calls are matched by id; the function name will be returned only if it is missing (if the tool with the same name is called twice, the id will be hit).
                            id = step.str("id")?.takeIf { it.isNotBlank() } ?: name,
                            name = name,
                            arguments = parseToolArguments(step.obj("arguments")?.toString().orEmpty())
                        )
                    )
                }
            }
        }
    }
    return InteractionsOutput(
        text = text.toString(),
        reasoning = reasoning.toString(),
        toolCalls = toolCalls,
        images = images,
        stepsSnapshotJson = snapshotInteractionSteps(steps)
    )
}

/**
 * Interactions of `status` → Unified stopReason.
 *
 * `incomplete` (hit `max_output_tokens`) must be mapped to `length`: after aligning with the value of Chat Completions
 * Only when [AIResponse.isTruncated] is established, the Agent loop will automatically continue writing. Otherwise, the answer will be silently truncated.
 * Conversely, `incomplete` cannot be included directly into [AIResponse.TRUNCATION_STOP_REASONS]——Responses API
 * The state with the same name also covers non-truncation reasons such as content_filter. Sharing the same word will misjudge those as truncation.
 *
 * The rest of the status is revealed as it is: `requires_action` means there is a tool to be executed, `failed` / `budget_exceeded` hit
 * [AIResponse.ABORT_STOP_REASONS], explained to the user by the upper layer instead of silently.
 */
internal fun interactionStopReason(status: String?): String? =
    if (status == "incomplete") "length" else status

/** The incremental text generated by streaming events is pushed to the UI by the upper layer. */
internal sealed class InteractionsDelta {
    data class Text(val text: String) : InteractionsDelta()
    data class Reasoning(val text: String) : InteractionsDelta()

    /** has just started to generate a certain function_call, and the tool name is known (the parameters are still being streamed), so that the UI can tell "what is being adjusted" in advance. */
    data class ToolCallDeclared(val name: String) : InteractionsDelta()
}

/**
 * Interactions Streaming event accumulator. The event identification field of
 *
 * is **`event_type`** (the example in the migration guide is written as `type`, which is inconsistent with the reference document, so both are accepted here).
 * step events are grouped by `index`: `step.start` gives the step type and the id/name of function_call,
 * `step.delta` Send the text/summary of thoughts/signature of thoughts/instruments of tools one by one, and `step.stop` concludes.
 *
 * The stream ** does not send `[DONE]`**, and when there are tools to be executed, the server stops at `requires_action` and will not send `completed`** again.
 * So the end judgment depends on whether the status of the interaction has reached the final state ([TERMINAL_STATUSES]); just wait for completed
 * will read all the way to the end of the stream and be mistakenly judged as a broken stream.
 */
internal class GeminiInteractionsStreamAccumulator {
    var receivedContent: Boolean = false
        private set

    private class StepAcc {
        var type: String? = null
        var id = ""
        var name = ""
        var signature: String? = null
        val text = StringBuilder()
        val summary = StringBuilder()

        /** `arguments_delta` The input parameter fragments accumulated verbatim. */
        val argsDelta = StringBuilder()

        /** `step.start` Complete input parameters given directly (partial implementation does not use delta). */
        var argsComplete: String? = null

        /** `step.start`: The server-side tool waits for the step that we do not parse to play back as it is. */
        var raw: JsonObject? = null

        /** When step.start is missing, the type is inferred according to the received increment. */
        fun effectiveType(): String? = type ?: when {
            text.isNotEmpty() -> InteractionStep.MODEL_OUTPUT
            summary.isNotEmpty() || signature != null -> InteractionStep.THOUGHT
            name.isNotEmpty() -> InteractionStep.FUNCTION_CALL
            else -> null
        }

        /** Prioritizes the delta cumulative value; it returns the complete input parameter given by step.start when it is missing or damaged. */
        fun arguments(): kotlinx.serialization.json.JsonObject =
            parseArgsOrNull(argsDelta.toString())
                ?: parseArgsOrNull(argsComplete.orEmpty())
                ?: kotlinx.serialization.json.JsonObject(emptyMap())
    }

    private val steps = LinkedHashMap<Int, StepAcc>()
    private val budget = StreamBudget()
    private var status: String? = null
    private var statusDetail: String? = null
    private var usage = InteractionsUsage()

    /** The output parsed out in the termination event (the source of completion when delta in the stream is missing). */
    private var finalOutput: InteractionsOutput? = null

    /** Whether the final state has been read. Cutting off the stream before reaching the final state indicates that the stream has been cut off, and the caller should handle it as an exception. */
    var terminated = false
        private set

    /**
     * The stream is cut off before the final state (remote EOF/proxy closes connection early/network switch), and the existing text can be downgraded for delivery.
     * and [terminated] are mutually exclusive: it will not be set after reaching the final state.
     */
    var truncatedByNetwork = false
        private set

    /** Set by the caller after the current is cut off; it is ignored when it reaches the final state (normal end, the flag should not be truncated). */
    fun markTruncatedByNetwork() {
        if (!terminated) truncatedByNetwork = true
    }

    /** The length of the text has been accumulated for the caller to judge whether it is worth downgrading the delivery when the flow is cut off. */
    val streamedTextLength: Int
        get() = steps.values.sumOf { acc ->
            if (acc.effectiveType() == InteractionStep.MODEL_OUTPUT) acc.text.length else 0
        }

    /** Process an event object parsed from the SSE data row and return the incremental text brought by this event (null if none). */
    fun accept(event: JsonObject): InteractionsDelta? {
        // usage may be hung on the metadata of any event, so suck it once unconditionally.
        event.obj("metadata")?.obj("total_usage")?.let { usage = parseInteractionsUsage(it) }

        val eventType = event.str("event_type") ?: event.str("type")
        when {
            eventType == InteractionEvent.STEP_START -> {
                val step = event.obj("step") ?: return null
                val acc = steps.getOrPut(event.int("index")) { StepAcc() }
                acc.type = step.str("type")
                acc.raw = step
                step.str("id")?.takeIf { it.isNotBlank() }?.let { acc.id = it }
                // The tool name of the function call step arrives before the parameters: let the UI replace "thinking" with a specific scene in advance.
                // The name is only remembered but not returned - step.start may also contain complete arguments/text.
                // If you return here in advance, they will be discarded. After this branch is finished, they will be returned together.
                var declaredName: String? = null
                step.str("name")?.takeIf { it.isNotBlank() }?.let { name ->
                    if (acc.name.isBlank()) declaredName = name
                    acc.name = name
                }
                step.str("signature")?.let { acc.signature = it }
                step.obj("arguments")?.let { budget.add(it.toString()); acc.argsComplete = it.toString() }
                // Bottom line: Partially implements the complete text directly in the content of step.start (no delta subsequently),
                // At this time, the text increment cannot get the main text. Only extract if it has not accumulated yet, avoid double writing with delta.
                if (acc.text.isEmpty()) {
                    step.arr("content")?.forEach { block ->
                        val content = block.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                        if (content.str("type") == InteractionContent.TEXT) {
                            val text = content.str("text").orEmpty()
                            budget.add(text)
                            acc.text.append(text)
                            if (text.isNotEmpty()) receivedContent = true
                        }
                    }
                }
                step.arr("content")?.forEach { block ->
                    val content = block.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                    if (content.str("type") == InteractionContent.IMAGE && content.toAgentImage() != null) {
                        receivedContent = true
                    }
                }
                declaredName?.let { return InteractionsDelta.ToolCallDeclared(it) }
            }

            eventType == InteractionEvent.STEP_DELTA -> {
                val delta = event.obj("delta") ?: return null
                val acc = steps.getOrPut(event.int("index")) { StepAcc() }
                when (delta.str("type")) {
                    InteractionDelta.TEXT -> {
                        val text = delta.str("text").orEmpty()
                        if (text.isEmpty()) return null
                        budget.add(text)
                        acc.text.append(text)
                        return InteractionsDelta.Text(text)
                    }

                    // The thinking summary text is in `content.text` (Content object); part of the implementation is directly laid out in `text`.
                    InteractionDelta.THOUGHT_SUMMARY, InteractionDelta.THOUGHT -> {
                        val text = delta.obj("content")?.str("text") ?: delta.str("text").orEmpty()
                        if (text.isEmpty()) return null
                        budget.add(text)
                        acc.summary.append(text)
                        return InteractionsDelta.Reasoning(text)
                    }

                    InteractionDelta.THOUGHT_SIGNATURE ->
                        delta.str("signature")?.let { acc.signature = it }

                    InteractionDelta.ARGUMENTS, InteractionDelta.ARGUMENTS_LEGACY -> {
                        val args = delta.str("arguments") ?: delta.str("partial_arguments").orEmpty()
                        budget.add(args)
                        acc.argsDelta.append(args)
                    }
                }
            }

            eventType == InteractionEvent.STEP_STOP ->
                event.obj("usage")?.let { usage = parseInteractionsUsage(it) }

            // Transport layer/platform error: Set the stop bit first to prevent the caller from continuing to read the end of the stream and falsely interrupting the stream.
            eventType == InteractionEvent.ERROR -> {
                terminated = true
                val error = event.obj("error")
                throw StreamApiException(
                    code = error?.str("code"),
                    message = error?.str("message") ?: "Interactions stream returned an error event"
                )
            }

            eventType != null && eventType.startsWith(InteractionEvent.LIFECYCLE_PREFIX) ->
                absorbLifecycle(eventType, event)
        }
        return null
    }

    /**
     * life cycle events: status may be at `interaction.status` (created/completed) or at the top level of the event
     * (`interaction.status_update`); `interaction.requires_action` This type of writing the status in the event name
     * You must also recognize it, otherwise the tool wheel will never wait for the final state.
     *
     * The event name is just for reference - the payload of `interaction.completed` may say `incomplete` / `failed`
     * (Completed but the result is incomplete), overwriting it with the event name will erase the truncation and failure to normal completion.
     */
    private fun absorbLifecycle(eventType: String, event: JsonObject) {
        val interaction = event.obj("interaction")
        val payloadStatus = interaction?.str("status") ?: event.str("status")
        val nameStatus = eventType.removePrefix(InteractionEvent.LIFECYCLE_PREFIX)
            .takeIf { it in TERMINAL_STATUSES }
        (payloadStatus ?: nameStatus)?.let { status = it }
        interaction?.obj("usage")?.let { usage = parseInteractionsUsage(it) }
        interaction?.arr("steps")?.takeIf { it.size() > 0 }?.let { finalOutput = parseInteractionSteps(it) }
        // Platform error details: When status=failed, the body is usually empty, and only here is the reason that can be displayed.
        interaction?.arr("errors")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?.str("message")?.let { statusDetail = it }
        if (status in TERMINAL_STATUSES) terminated = true
    }

    fun toResponse(): AIResponse {
        val streamed = buildStreamedOutput()
        val toolCalls = streamed.toolCalls.ifEmpty { finalOutput?.toolCalls.orEmpty() }
        // The image arrives in one block under streaming (including the complete load of step.start), and no streaming increment is generated; there is also a complete analysis in the termination event.
        val images = streamed.images.ifEmpty { finalOutput?.images.orEmpty() }
        // Cutoff and downgrade: mark stopReason as length and let the Agent cycle automatically continue writing instead of judging the entire round as a failure.
        val truncated = truncatedByNetwork && status !in TERMINAL_STATUSES
        return AIResponse(
            content = streamed.text.ifEmpty { finalOutput?.text.orEmpty() },
            toolCalls = toolCalls,
            stopReason = if (truncated) STREAM_TRUNCATED_STOP_REASON else interactionStopReason(status),
            stopDetail = statusDetail,
            reasoning = streamed.reasoning.ifEmpty { finalOutput?.reasoning.orEmpty() }.takeIf { it.isNotEmpty() },
            thinkingBlocksJson = streamed.stepsSnapshotJson ?: finalOutput?.stepsSnapshotJson,
            inputTokens = usage.inputTokens,
            outputTokens = usage.outputTokens,
            cachedInputTokens = usage.cachedInputTokens,
            images = images
        )
    }

    /**
     * Restore the steps accumulated by index into output + replayable step snapshots. The
     * snapshot must contain the signature of `thought` and the complete `function_call`: these are returned as they are in stateless mode.
     * can be connected to the inference context ([snapshotInteractionSteps] will eliminate plain text rounds that do not require snapshots).
     */
    private fun buildStreamedOutput(): InteractionsOutput {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val toolCalls = mutableListOf<ToolCall>()
        val images = mutableListOf<AgentImage>()
        val rebuilt = mutableListOf<JsonObject>()
        steps.toSortedMap().values.forEach { acc ->
            when (acc.effectiveType()) {
                InteractionStep.MODEL_OUTPUT -> {
                    text.append(acc.text)
                    // The complete load of step.start may directly contain image content (the image does not come out of the streaming increment and arrives in one block).
                    acc.raw?.arr("content")?.forEach { block ->
                        val content = block.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                        if (content.str("type") == InteractionContent.IMAGE) content.toAgentImage()?.let { images.add(it) }
                    }
                    rebuilt.add(modelOutputStep(acc.text.toString()))
                }

                InteractionStep.THOUGHT -> {
                    reasoning.append(acc.summary)
                    rebuilt.add(thoughtStep(acc.signature, acc.summary.toString()))
                }

                InteractionStep.FUNCTION_CALL -> {
                    if (acc.name.isEmpty()) return@forEach
                    // When the flow is cut off, the input parameters will almost certainly stop at half JSON: execute the tool (write files, run commands) with incomplete parameters.
                    // is much more dangerous than throwing away the call, only keeping the call that resolves to a complete object.
                    if (truncatedByNetwork && acc.argsDelta.isNotEmpty() &&
                        parseArgsOrNull(acc.argsDelta.toString()) == null
                    ) {
                        return@forEach
                    }
                    val callId = acc.id.ifEmpty { acc.name }
                    val args = acc.arguments()
                    toolCalls.add(ToolCall(id = callId, name = acc.name, arguments = args))
                    rebuilt.add(functionCallStep(callId, acc.name, args))
                }

                // We do not parse the server-side tools (google_search_call, etc.), but bring the signature and keep them as they are for playback.
                else -> acc.raw?.let { rebuilt.add(it) }
            }
        }
        return InteractionsOutput(
            text = text.toString(),
            reasoning = reasoning.toString(),
            toolCalls = toolCalls,
            images = images,
            stepsSnapshotJson = snapshotInteractionSteps(rebuilt)
        )
    }

    private fun textBlock(text: String) = JsonObject().apply {
        addProperty("type", InteractionContent.TEXT)
        addProperty("text", text)
    }

    private fun modelOutputStep(text: String) = JsonObject().apply {
        addProperty("type", InteractionStep.MODEL_OUTPUT)
        add("content", JsonArray().apply { add(textBlock(text)) })
    }

    private fun thoughtStep(signature: String?, summary: String) = JsonObject().apply {
        addProperty("type", InteractionStep.THOUGHT)
        signature?.let { addProperty("signature", it) }
        if (summary.isNotEmpty()) add("summary", JsonArray().apply { add(textBlock(summary)) })
    }

    private fun functionCallStep(
        id: String,
        name: String,
        arguments: kotlinx.serialization.json.JsonObject
    ) = JsonObject().apply {
        addProperty("type", InteractionStep.FUNCTION_CALL)
        addProperty("id", id)
        addProperty("name", name)
        add("arguments", JsonParser.parseString(arguments.toString()))
    }
}

private fun parseArgsOrNull(raw: String): kotlinx.serialization.json.JsonObject? =
    raw.trim().takeIf { it.isNotEmpty() }?.let {
        runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull()
    }

private fun JsonObject.str(name: String): String? =
    get(name)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString

/** Interactions' image content block → [AgentImage]. Returns null when data is missing (exception response). */
private fun JsonObject.toAgentImage(): AgentImage? {
    val data = str("data").orEmpty()
    if (data.isEmpty()) return null
    return AgentImage(
        mimeType = str("mime_type") ?: str("mimeType") ?: "image/png",
        base64Data = data
    )
}

private fun JsonObject.int(name: String): Int =
    get(name)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asInt ?: 0

// The following two replace Gson’s own getAsJsonArray / getAsJsonObject: they are directly forced and null is encountered.
// (such as `summary` missing in thought step) will throw ClassCastException.
private fun JsonObject.arr(name: String): JsonArray? =
    get(name)?.takeIf { it.isJsonArray }?.asJsonArray

private fun JsonObject.obj(name: String): JsonObject? =
    get(name)?.takeIf { it.isJsonObject }?.asJsonObject
