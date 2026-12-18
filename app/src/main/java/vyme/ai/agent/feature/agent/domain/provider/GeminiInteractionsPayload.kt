package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.feature.agent.data.remote.gemini.InteractionContent
import vyme.ai.agent.feature.agent.data.remote.gemini.InteractionStep
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.model.AgentMessage
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ToolCall
import vyme.ai.agent.feature.agent.domain.tool.modelToolResultText
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Tool definition → Flat function declaration of Interactions; returns null when there is no tool (the `tools` field is not sent).
 *
 * is different from generateContent: no longer covering the `[{functionDeclarations: [...]}]` layer, each tool is
 * `tools` An object with `type: "function"` in the array.
 */
internal fun buildInteractionsTools(tools: List<AgentTool>): List<Map<String, Any>>? =
    tools.takeIf { it.isNotEmpty() }?.map { tool ->
        mapOf(
            "type" to "function",
            "name" to tool.name,
            "description" to tool.description,
            "parameters" to tool.toJsonSchema()
        )
    }

/**
 * Session History → `input` step sequence of Interactions (stateless mode, request with `store=false`).
 *
 * is different from `contents` (user/model two roles + parts) of generateContent: here is a flat
 * Timeline, model output, thinking, tool calling, and tool results are each independent steps.
 *
 * The pairing constraint is consistent with Responses and must also be guaranteed on the client side: `function_result` must be able to find the same `call_id` The `function_result` of
 * and the declared `function_call` must also have results. Here, press the call to absorb the results one by one, and by the way
 * handles two types of historical dirty data:
 * - Results are placed out of order (such as other tools jumping in the queue during askUserQuestion blocking) → after the adsorption callback is called;
 * - Orphaned result (predecessor call has been trimmed by context compression) → discard;
 * - The call has no result (such as the user refuses to execute) → Cut off the call together.
 *
 * **Multiple `function_call` in the same round should be written continuously first, and then concentrated on writing `function_result`**, no status with the official
 * The examples (first append the entire batch of model steps, and then append the results) are consistent.
 */
internal fun buildInteractionsInput(messages: List<AgentMessage>): List<Any> {
    val steps = mutableListOf<Any>()
    val consumed = BooleanArray(messages.size)
    for (i in messages.indices) {
        if (consumed[i]) continue
        when (val message = messages[i]) {
            is AgentMessage.UserMessage -> steps.add(
                mapOf(
                    "type" to InteractionStep.USER_INPUT,
                    "content" to message.toInteractionContent()
                )
            )

            is AgentMessage.AssistantMessage -> {
                val paired = message.toolCalls.mapNotNull { call ->
                    val resultIndex = (i + 1 until messages.size).firstOrNull { j ->
                        !consumed[j] && (messages[j] as? AgentMessage.ToolResultMessage)?.id == call.id
                    } ?: return@mapNotNull null
                    consumed[resultIndex] = true
                    call to (messages[resultIndex] as AgentMessage.ToolResultMessage)
                }
                steps.addAll(message.toModelSteps(paired.map { it.first }))
                for ((call, result) in paired) {
                    steps.add(
                        mapOf(
                            "type" to InteractionStep.FUNCTION_RESULT,
                            "call_id" to call.id,
                            "name" to call.name,
                            "result" to result.toInteractionResult()
                        )
                    )
                }
            }

            is AgentMessage.ToolResultMessage -> consumed[i] = true
        }
    }
    return steps
}

/**
 * One round of assistant output → model step sequence.
 *
 * Officially requires that the step **produced by the model be returned as it is** in stateless mode (signature and function_call of `thought`
 * cannot be reconstructed), so the snapshot of the database is given priority. However, the premise of playback as it is is that all calls in this round are assigned results: once a call is
 * is cut off (if the user refuses to execute), the signature in the snapshot does not match the actual call sequence, and then it returns to the text and is reconstructed.
 */
private fun AgentMessage.AssistantMessage.toModelSteps(keptCalls: List<ToolCall>): List<Any> {
    // If there are pictures, the snapshot will not be taken: the snapshot will bring a large base64 (4K picture about 10MB) to burst the database row, and the snapshot does not contain picture playback
    // Just stopped multiple rounds of editing. Rather rebuild (this round involves almost no tools, the impact of loss of thought signature is controllable),
    // Incorporate the image block into model_output and return it completely.
    decodeInteractionSteps(thinkingBlocksJson)
        ?.takeIf { keptCalls.size == toolCalls.size && images.isEmpty() }
        ?.let { return it }

    val steps = mutableListOf<Any>()
    val contentBlocks = buildList {
        if (content.isNotBlank()) add(textContent(content))
        images.forEach { add(it.toImageContent()) }
    }
    if (contentBlocks.isNotEmpty()) {
        steps.add(
            mapOf(
                "type" to InteractionStep.MODEL_OUTPUT,
                "content" to contentBlocks
            )
        )
    }
    keptCalls.forEach { call ->
        steps.add(
            mapOf(
                "type" to InteractionStep.FUNCTION_CALL,
                "id" to call.id,
                "name" to call.name,
                "arguments" to call.argumentsAsJson()
            )
        )
    }
    return steps
}

/** User message content: text + picture each form a content block. */
private fun AgentMessage.UserMessage.toInteractionContent(): List<Map<String, Any>> {
    val blocks = mutableListOf<Map<String, Any>>()
    if (content.isNotBlank()) blocks.add(textContent(content))
    images.forEach { blocks.add(it.toImageContent()) }
    // Empty arrays will be rejected by the server and degrade into a (possibly empty) text block.
    return blocks.ifEmpty { listOf(textContent(content)) }
}

/**
 * Tool result: returned as `{"result": text}` object.
 *
 * Does not return the image produced by the tool: the generated image has been displayed to the user and placed on the market, and entering the context will only expand the token.
 * And some transit gateways cannot handle array type results when converting interactions to generateContent.
 * (The content array will be directly stuffed into function_response.response and reported `cannot start list`).
 * The result of official Interactions accepts object/string/Content array, and the object is the most stable.
 */
private fun AgentMessage.ToolResultMessage.toInteractionResult(): Any {
    // The file tool feeds the model with simplified projected text, and the UI/persistence still provides complete results.
    val modelText = modelResult
        ?: modelToolResultText(toolName, result)
        ?: result
    return if (modelText.isBlank()) {
        listOf(textContent(modelText))
    } else {
        mapOf("result" to modelText)
    }
}

/**
 * The original snapshot of the model output step (JSON array text), stored in [AgentMessage.AssistantMessage.thinkingBlocksJson],
 * The next round will be returned as it is.
 *
 * is only generated when there is unreconstructable content (signature of `thought` / `function_call`), plain text wheel returns null
 * Let history be reconstructed in a conventional way and avoid double-writing the text. `user_input` / `function_result` is the input echo sent by ourselves.
 * will be filtered out here - kept and repeated in the next round.
 */
internal fun snapshotInteractionSteps(steps: List<JsonObject>): String? {
    val generated = steps.filter { it.stepType() !in ECHOED_STEP_TYPES }
    val needsSnapshot = generated.any {
        it.stepType() == InteractionStep.THOUGHT || it.stepType() == InteractionStep.FUNCTION_CALL
    }
    if (!needsSnapshot) return null
    return JsonArray().apply { generated.forEach { add(it) } }.toString()
}

internal fun snapshotInteractionSteps(steps: JsonArray?): String? {
    if (steps == null) return null
    return snapshotInteractionSteps(steps.mapNotNull { it.takeIf { el -> el.isJsonObject }?.asJsonObject })
}

/** Snapshot → step list; returns null when it is empty or damaged, and the caller will roll back and rebuild the logic. */
internal fun decodeInteractionSteps(json: String): List<JsonObject>? {
    if (json.isBlank()) return null
    return runCatching {
        JsonParser.parseString(json).asJsonArray
            .mapNotNull { it.takeIf { el -> el.isJsonObject }?.asJsonObject }
            .filter { it.stepType() !in ECHOED_STEP_TYPES }
            .takeIf { it.isNotEmpty() }
    }.getOrNull()
}

/**
 * Tool input parameter → Gson tree. Directly handing kotlinx's JsonObject to Gson will serialize its internal fields according to reflection.
 * (getting garbage like `{"body":...,"isString":true}`) must be converted into text first and then let Gson parse it back.
 */
private fun ToolCall.argumentsAsJson(): JsonElement =
    runCatching {
        JsonParser.parseString(kotlinx.serialization.json.JsonObject(arguments).toString())
    }.getOrElse { JsonObject() }

/** The step type in the session history is spelled out by ourselves and should not appear in the model output snapshot. */
private val ECHOED_STEP_TYPES = setOf(InteractionStep.USER_INPUT, InteractionStep.FUNCTION_RESULT)

private fun textContent(text: String): Map<String, Any> =
    mapOf("type" to InteractionContent.TEXT, "text" to text)

private fun AgentImage.toImageContent(): Map<String, Any> = mapOf(
    "type" to InteractionContent.IMAGE,
    "mime_type" to mimeType,
    "data" to base64Data
)

private fun JsonObject.stepType(): String? =
    get("type")?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString
