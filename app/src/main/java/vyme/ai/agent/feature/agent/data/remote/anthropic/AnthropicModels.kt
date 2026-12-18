package vyme.ai.agent.feature.agent.data.remote.anthropic

data class AnthropicMessageRequest(
    val model: String,
    val messages: List<AnthropicMessage>,
    // Plain text or content block array (use block array when hitting cache_control breakpoint).
    val system: Any? = null,
    val max_tokens: Int = 16384,
    // When extended thinking is turned on, temperature cannot be carried (official requirement). Set null and Gson will skip this field.
    val temperature: Float? = null,
    val thinking: AnthropicThinkingConfig? = null,
    // effort level of adaptive thinking (new model, such as opus-4.7+/sonnet-5).
    val output_config: AnthropicOutputConfig? = null,
    val tools: List<AnthropicToolDefinition>? = null,
    val stream: Boolean = false
)

/**
 * Anthropic thinking configuration:
 * - Old model (4.5 and earlier): type="enabled" + budget_tokens (think token budget)
 * - New model (4.6+/5 series): type="adaptive" + display (think about the display method), effort goes [AnthropicOutputConfig]
 * - Close thinking: type="disabled"
 * Unused fields are set to null and skipped by Gson.
 */
data class AnthropicThinkingConfig(
    val type: String = "enabled",
    val budget_tokens: Int? = null,
    val display: String? = null
)

/** Adaptive thinking effort level (low/medium/high/xhigh/max). */
data class AnthropicOutputConfig(
    val effort: String? = null
)

data class AnthropicMessage(
    val role: String, // "user" or "assistant"
    val content: Any // Can be String or List<AnthropicContentBlock>
)

data class AnthropicContentBlock(
    val type: String, // "text", "tool_use", "tool_result", "thinking", "redacted_thinking"
    val text: String? = null,
    val source: Map<String, Any>? = null,
    val id: String? = null, // for tool_use
    val name: String? = null, // for tool_use
    val input: Map<String, Any>? = null, // for tool_use
    val tool_use_id: String? = null, // for tool_result
    val content: Any? = null, // for tool_result: String or List<AnthropicContentBlock>
    val is_error: Boolean? = null, // for tool_result
    val thinking: String? = null, // for thinking block: thinking summary text
    val signature: String? = null, // for thinking block: Encrypted signature, multiple rounds/tool cycles must be returned as they are
    val data: String? = null, // for redacted_thinking: opaque encrypted string, which must also be returned as it is.
    val cache_control: Map<String, String>? = null // Explicitly cache breakpoints, {type: ephemeral} only
)

data class AnthropicToolDefinition(
    val name: String,
    val description: String,
    val input_schema: Map<String, Any>,
    val cache_control: Map<String, String>? = null // Explicitly cache breakpoints, only the last tool breaks
)

data class AnthropicMessageResponse(
    val id: String,
    val type: String,
    val role: String,
    val content: List<AnthropicContentBlock>,
    val model: String,
    val stop_reason: String?,
    val stop_sequence: String?,
    /** Structured explanation when the application ends abnormally such as refusal (the text may be empty when stop_reason=refusal, the reason is only here). */
    val stop_details: AnthropicStopDetails? = null,
    val usage: AnthropicUsage
)

/** `stop_details`: Supplementary explanation for rejection/downgrade scenarios. */
data class AnthropicStopDetails(
    val type: String? = null,
    val category: String? = null,
    val explanation: String? = null,
    val recommended_model: String? = null
)

data class AnthropicUsage(
    val input_tokens: Int,
    val output_tokens: Int,
    /** The number of prefix tokens that hit the cache (returned when prompt caching is in effect). */
    val cache_read_input_tokens: Int? = null,
    /** The number of new tokens written to the cache this time. */
    val cache_creation_input_tokens: Int? = null
)
