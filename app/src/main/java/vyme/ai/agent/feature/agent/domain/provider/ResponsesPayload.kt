package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.feature.agent.data.remote.openai.ResponsesItem
import vyme.ai.agent.feature.agent.data.remote.openai.ResponsesPart
import vyme.ai.agent.feature.agent.data.remote.openai.ResponsesToolDefinition
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.model.AgentMessage
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.modelToolResultText
import com.google.gson.JsonParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Parse the tool input parameter JSON string given by the model into JsonObject; fall back to an empty object if it is empty or illegal. */
internal fun parseToolArguments(raw: String): JsonObject {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return JsonObject(emptyMap())
    return runCatching { Json.parseToJsonElement(trimmed).jsonObject }.getOrElse { JsonObject(emptyMap()) }
}

/** Tool definition → Responses flat function definition; when there is no tool, null is returned (the `tools` field is not sent). */
internal fun buildResponsesTools(tools: List<AgentTool>): List<ResponsesToolDefinition>? =
    tools.takeIf { it.isNotEmpty() }?.map { tool ->
        ResponsesToolDefinition(
            name = tool.name,
            description = tool.description,
            parameters = tool.toJsonSchema()
        )
    }

/**
 * Session History → `input` item sequence of Responses.
 *
 * Different from the three role messages of Chat Completions, Responses splits tool round-trips into independent items: The call of
 * model is `function_call` (identified by `call_id`), and the execution result is `function_call_output`,
 * The two are no longer attached to the assistant message and `role:"tool"` message.
 *
 * Pairing constraints are consistent with Chat Completions and must also be guaranteed on the client side: `function_call_output` must be able
 * Find the same `function_call` as `call_id`, and the declared `function_call` must also have results. Here we call one by one
 * absorbs the results and processes two types of historical dirty data:
 * - Results are placed out of order (such as other tools jumping in the queue during askUserQuestion blocking) → after the adsorption callback is called;
 * - Orphaned result (predecessor call has been trimmed by context compression) → discard;
 * - The call has no result (such as the user refuses to execute) → Cut off the call together.
 *
 * **Multiple `function_call` in the same round must be written continuously, and then focus on writing `function_call_output`**, cannot
 * Call/result alternation: The server merges `function_call` into adjacent assistant messages, once separated
 * `function_call_output` (equivalent to tool message), subsequent calls will be treated as new assistant rounds. to DeepSeek
 * In terms of thinking mode, those extra wheels that appear out of thin air do not have reasoning items, so the report
 * 400 The `reasoning_text` in the thinking mode must be passed back to the API。
 * Centralized writing is also equivalent to Chat Completions’ “one assistant with N tool_calls + N tool messages”.
 *
 * The thinking content is only returned as an independent `reasoning` item when [includeReasoningItems] is true, and is immediately attached to the corresponding assistant
 * Before the content (the order is consistent with the item output by the model, the server will merge it into the adjacent assistant message), when thinking is empty
 * Send an empty text placeholder. The switch exists because the two companies have opposite requirements:
 * - In DeepSeek thinking mode, as long as the request brings `tools`, the assistant must return the complete thinking content in every round of history.
 *   (even if the tool is not actually called in this round), otherwise 400; it only receives plaintext `content` and does not support summary / encrypted_content.
 * - OpenAI official reasoning item must bring `id`/`summary` and `encrypted_content`,
 *   Only when there is legal and valid ciphertext, it will be returned; if it is missing, it will be skipped directly to prevent only plaintext from triggering a 400 rejection on the server side.
 */
internal fun buildResponsesInput(
    systemPrompt: String,
    systemRole: String,
    messages: List<AgentMessage>,
    includeReasoningItems: Boolean = false
): List<Map<String, Any?>> {
    val items = mutableListOf<Map<String, Any?>>()
    if (systemPrompt.isNotBlank()) {
        items.add(mapOf("role" to systemRole, "content" to systemPrompt))
    }

    val consumed = BooleanArray(messages.size)
    for (i in messages.indices) {
        if (consumed[i]) continue
        when (val message = messages[i]) {
            is AgentMessage.UserMessage -> items.add(
                mapOf("role" to "user", "content" to message.toResponsesContent())
            )

            is AgentMessage.AssistantMessage -> {
                // First match the calls with results: calls without results will be cut off (such as the user refuses to execute). If the entire round
                // are all cut out and have no main text. No items are written in this round, so there is no place for reasoning.
                val paired = message.toolCalls.mapNotNull { call ->
                    val resultIndex = (i + 1 until messages.size).firstOrNull { j ->
                        !consumed[j] && (messages[j] as? AgentMessage.ToolResultMessage)?.id == call.id
                    } ?: return@mapNotNull null
                    consumed[resultIndex] = true
                    call to (messages[resultIndex] as AgentMessage.ToolResultMessage)
                }
                // The thinking mode service requires the previous round of thinking content to be returned as it is. If it is missing, 400 will be reported:
                // The `reasoning_text` in the thinking mode must be passed back to the API。
                val hasBody = message.content.isNotBlank() || paired.isNotEmpty()
                val encryptedReasoning = decodeResponsesEncryptedReasoning(message.thinkingBlocksJson)
                if (hasBody) {
                    if (encryptedReasoning != null) {
                        // Give priority to returning OpenAI official/general Responses encrypted snapshot (including summary and encrypted_content)
                        items.add(encryptedReasoning)
                    } else if (includeReasoningItems) {
                        // DeepSeek thinking mode: returning plaintext reasoning_text
                        items.add(
                            mapOf(
                                "type" to ResponsesItem.REASONING,
                                "content" to listOf(
                                    mapOf(
                                        "type" to ResponsesPart.REASONING_TEXT,
                                        "text" to message.reasoning
                                    )
                                )
                            )
                        )
                    }
                }
                if (message.content.isNotBlank()) {
                    items.add(
                        mapOf(
                            "role" to "assistant",
                            "content" to listOf(
                                mapOf("type" to ResponsesPart.OUTPUT_TEXT, "text" to message.content)
                            )
                        )
                    )
                }
                for ((call, _) in paired) {
                    items.add(
                        mapOf(
                            "type" to ResponsesItem.FUNCTION_CALL,
                            "call_id" to call.id,
                            "name" to call.name,
                            "arguments" to JsonObject(call.arguments).toString()
                        )
                    )
                }
                for ((call, result) in paired) {
                    items.add(
                        mapOf(
                            "type" to ResponsesItem.FUNCTION_CALL_OUTPUT,
                            "call_id" to call.id,
                            "output" to result.toResponsesOutput()
                        )
                    )
                }
            }

            is AgentMessage.ToolResultMessage -> consumed[i] = true
        }
    }
    return items
}

/**
 * Deserialize the encrypted reasoning item of the OpenAI official Responses specification from the snapshot JSON.
 * Strictly follows the OpenCode / OpenAI defense rules: return is only allowed when it contains a non-empty string `encrypted_content`;
 * Otherwise, null is returned, and incomplete reasoning items are never sent, causing the server to throw a 400 error.
 */
internal fun decodeResponsesEncryptedReasoning(thinkingBlocksJson: String?): Map<String, Any?>? {
    if (thinkingBlocksJson.isNullOrBlank()) return null
    return runCatching {
        val obj = JsonParser.parseString(thinkingBlocksJson).asJsonObject
        if (obj.get("type")?.asString != ResponsesItem.REASONING) return null
        val encryptedContent = obj.get("encrypted_content")?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString
        if (encryptedContent.isNullOrBlank()) return null
        val summaryArr = obj.get("summary")?.takeIf { it.isJsonArray }?.asJsonArray
        val summaryList = summaryArr?.mapNotNull { el ->
            if (el.isJsonObject) {
                val o = el.asJsonObject
                val map = mutableMapOf<String, Any>()
                o.get("type")?.takeIf { !it.isJsonNull }?.asString?.let { map["type"] = it }
                o.get("text")?.takeIf { !it.isJsonNull }?.asString?.let { map["text"] = it }
                map.takeIf { it.isNotEmpty() }
            } else null
        } ?: emptyList()
        mapOf(
            "type" to ResponsesItem.REASONING,
            "summary" to summaryList,
            "encrypted_content" to encryptedContent
        )
    }.getOrNull()
}

/** User message content: plain text is given directly to the string, and when images are included, they are split into input_text / input_image part lists. */
private fun AgentMessage.UserMessage.toResponsesContent(): Any {
    if (images.isEmpty()) return content
    val parts = mutableListOf<Map<String, Any>>()
    if (content.isNotBlank()) {
        parts.add(mapOf("type" to ResponsesPart.INPUT_TEXT, "text" to content))
    }
    images.forEach { parts.add(it.toResponsesImagePart()) }
    return parts
}

/** Tool results: plain text is given directly to the string, and part list is used when adding images (Responses allows function_call_output to contain images). */
private fun AgentMessage.ToolResultMessage.toResponsesOutput(): Any {
    // The file tool feeds the model with simplified projected text, and the UI/persistence still provides complete results.
    val modelText = modelResult
        ?: modelToolResultText(toolName, result)
        ?: result
    if (images.isEmpty()) return modelText
    val parts = mutableListOf<Map<String, Any>>()
    if (modelText.isNotBlank()) {
        parts.add(mapOf("type" to ResponsesPart.INPUT_TEXT, "text" to modelText))
    }
    images.forEach { parts.add(it.toResponsesImagePart()) }
    return parts
}

private fun AgentImage.toResponsesImagePart(): Map<String, Any> = mapOf(
    "type" to ResponsesPart.INPUT_IMAGE,
    "image_url" to "data:$mimeType;base64,$base64Data",
    "detail" to "auto"
)
