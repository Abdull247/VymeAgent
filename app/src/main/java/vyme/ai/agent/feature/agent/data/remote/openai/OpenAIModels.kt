package vyme.ai.agent.feature.agent.data.remote.openai

data class ChatCompletionRequest(
    val model: String,
    val messages: List<OpenAIChatMessage>,
    /** is null: models with fixed temperature on the server side (kimi-k3, gpt-5 series, etc.) will be 400 with any value. */
    val temperature: Float? = null,
    val reasoning_effort: String? = null,
    val tools: List<OpenAIToolDefinition>? = null,
    val tool_choice: String? = null,
    val stream: Boolean = false,
    val stream_options: StreamOptions? = null,
    /** Cache shard routing key (same session requests are routed to the same cache shard). Only supported by third-party compatible services, OpenAI officially does not accept this field. */
    val prompt_cache_key: String? = null
)

data class OpenAIChatMessage(
    val role: String,
    val content: Any?,
    val name: String? = null,
    val tool_calls: List<OpenAIToolCall>? = null,
    val tool_call_id: String? = null,
    /** DeepSeek thinking mode requires that the reasoning_content of the last round of assistant messages be returned as is, otherwise 400 will be returned. */
    val reasoning_content: String? = null,
    /** Some third-party compatible services (such as mimo) use top-level reasoning instead of reasoning_content to transmit thinking content. */
    val reasoning: String? = null,
    /** Response expansion of the graph model: Some compatible services return a `images` array in the assistant message (this format is used by the user transfer station in this project). */
    val images: List<OpenAIImagePart>? = null
)

/** Chat Completions A single image item in the image extension (streaming `delta.images` and non-streaming `message.images` have the same shape). */
data class OpenAIImagePart(
    val type: String? = null,
    val image_url: OpenAIImageUrl? = null,
    val index: Int? = null
)

data class OpenAIImageUrl(val url: String? = null)

data class OpenAIToolDefinition(
    val type: String = "function",
    val function: OpenAIFunctionDefinition
)

data class OpenAIFunctionDefinition(
    val name: String,
    val description: String,
    val parameters: Map<String, Any>
)

data class OpenAIToolCall(
    val id: String,
    val type: String = "function",
    val function: OpenAIFunctionCall
)

data class OpenAIFunctionCall(
    val name: String,
    val arguments: String
)

data class StreamOptions(
    val include_usage: Boolean = true
)

data class ChatCompletionResponse(
    val id: String,
    val `object`: String,
    val created: Long,
    val model: String,
    val choices: List<Choice>,
    val usage: Usage?
)

data class Choice(
    val index: Int,
    val message: OpenAIChatMessage?,
    val delta: OpenAIChatMessage?, // Used for streaming
    val finish_reason: String?
)

data class Usage(
    val prompt_tokens: Int,
    val completion_tokens: Int,
    val total_tokens: Int,
    val prompt_tokens_details: PromptTokensDetails? = null
)

/**
 * Chat Completions input token details: cached_tokens is the part that hits the cache.
 * cache_write_tokens is the part of the write cache (only available since GPT-5.6, billed at a higher price than the input price).
 */
data class PromptTokensDetails(
    val cached_tokens: Int? = null,
    val cache_write_tokens: Int? = null
)

/**
 * Images API (POST /images/generations) request body. Gson serializes directly by field name,
 * The field name must remain snake_case consistent with the OpenAI interface.
 *
 * Each parameter is decided by the caller according to model compatibility (GPT image system does not support [responseFormat]
 * And always returns b64_json; [background]/[moderation]/[outputFormat] is only valid for GPT image system;
 * [style] Only valid for dall-e-3); Gson skips this field when null.
 */
data class ImageGenerationRequest(
    val model: String,
    val prompt: String,
    val n: Int? = null,
    val size: String? = null,
    val quality: String? = null,
    val response_format: String? = null,
    val output_format: String? = null,
    val background: String? = null,
    val moderation: String? = null,
    val style: String? = null
)

/** Images API single image generation results. */
data class ImageGenerationResult(
    val b64_json: String? = null,
    val url: String? = null,
    val revised_prompt: String? = null
)

/** Images API token usage (gpt-image system returns, dall-e system does not have this field). */
data class ImageGenerationUsage(
    val input_tokens: Int = 0,
    val output_tokens: Int = 0,
    val total_tokens: Int = 0,
    val input_tokens_details: ImageTokenDetails? = null,
    val output_tokens_details: ImageTokenDetails? = null
)

/** Images API token details: Image token and text token are split. */
data class ImageTokenDetails(
    val image_tokens: Int = 0,
    val text_tokens: Int = 0
)

/** Images API response body (Gson deserialization, only get the required fields). */
data class ImageGenerationResponse(
    val created: Long = 0,
    val data: List<ImageGenerationResult> = emptyList(),
    val usage: ImageGenerationUsage? = null
)
