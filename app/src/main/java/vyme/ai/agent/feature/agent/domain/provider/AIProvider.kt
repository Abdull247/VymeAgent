package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.model.AgentMessage
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ToolCall
import kotlinx.coroutines.flow.Flow

data class AIResponse(
    val content: String,
    val toolCalls: List<ToolCall> = emptyList(),
    /**
     * The reason why the model stopped. Anthropic: "end_turn" / "tool_use" / "max_tokens" / "refusal" /
     * "model_context_window_exceeded" / "pause_turn"；OpenAI: "stop" / "tool_calls" / "length"；
     * Gemini (finishReason of generateContent, all uppercase): "STOP" / "MAX_TOKENS" / "SAFETY" etc.;
     * Gemini (status of Interactions, lowercase): "completed" / "requires_action" / "failed" /
     * "budget_exceeded" (`incomplete` normalized to "length" by [interactionStopReason]).
     * When the value hits [TRUNCATION_STOP_REASONS], it means that the output is truncated due to the token upper limit, and the Agent loop should automatically continue writing.
     */
    val stopReason: String? = null,
    /**
     * The explanation of the stop reason given by the server (Anthropic `stop_details.explanation`).
     * When refusing to answer, the text may be empty, and only here are the reasons that can be displayed. It is null if it cannot be obtained.
     */
    val stopDetail: String? = null,
    /** The complete thinking process of this round of models (corresponding to the reasoning_content of OpenAI/DeepSeek). If it is not empty, it needs to be returned to the API, otherwise DeepSeek thinking mode will report 400. */
    val reasoning: String? = null,
    /** Anthropic extended thinking’s cryptographic signature (thinking block’s signature). Multiple rounds/tool ​​loops must be returned as is with thinking, otherwise 400. Other providers are null. */
    val signature: String? = null,
    /**
     * The original snapshot (JSON text) of the provider's native "thinking/signing" block in this round. The next round needs to be returned as is and in the original order:
     * - Anthropic: thinking / redacted_thinking content block array (redacted's `data` cannot be reconstructed, merging multiple blocks will be 400).
     * - Gemini (generateContent): model wheel's `parts` array, because `thoughtSignature` is hung on any part The metadata on
     *   (often in the functionCall part or the last part) can only maintain the continuity of reasoning by returning the entire piece as it is.
     * - Gemini (Interactions): `steps` array of model outputs (thought/model_output/function_call).
     *   The official requirement is to return these steps as they are in stateless mode. Neither `signature` nor function_call on thought can be reconstructed.
     * Other providers are null.
     */
    val thinkingBlocksJson: String? = null,
    /** Enter the number of tokens in this round (from the usage returned by the API). It is 0 when it cannot be obtained. */
    val inputTokens: Int = 0,
    /** This round outputs the number of tokens (from the usage returned by the API). It is 0 when it cannot be obtained. */
    val outputTokens: Int = 0,
    /** The part of this round of input that hits the server cache (OpenAI cached_tokens / Anthropic cache_read_input_tokens / Gemini cachedContentTokenCount). It is 0 when it cannot be obtained. */
    val cachedInputTokens: Int = 0,
    /** The number of tokens written to the server cache in this round (Anthropic cache_creation_input_tokens). The unit price is higher than the normal input price, and it is 0 when it is not available. */
    val cacheCreationTokens: Int = 0,
    /**
     * Pictures directly output by this round of models (produced when the Gemini Nano Banana image model runs Interactions).
     * elements carry base64 data; the workflow is responsible for placing the disk and constructing UI attachments. Other providers/models are always empty.
     */
    val images: List<AgentImage> = emptyList()
) {
    val isTruncated: Boolean
        get() = stopReason in TRUNCATION_STOP_REASONS

    /** This round was aborted due to server-side policy/context overrun: the body may be incomplete or empty, and the Agent loop should not continue as if it was completed normally. */
    val isAborted: Boolean
        get() = stopReason in ABORT_STOP_REASONS

    companion object {
        /**
         * The output is truncated by the token upper limit (written by Anthropic / OpenAI / Gemini).
         * Gemini Interactions’ `incomplete` is normalized to `length` by [interactionStopReason] before hitting,
         * Not included directly `incomplete` - The same-named status of the Responses API also covers non-truncation reasons such as content_filter.
         */
        val TRUNCATION_STOP_REASONS = setOf("max_tokens", "length", "MAX_TOKENS")

        /**
         * The stop_reason needs to be explained to the user rather than done silently.
         * The first two are Anthropic; the uppercase group is the finishReason of Gemini generateContent (security interception/
         * Prohibited Content / Blacklist / Sensitive Information); the last two are the status of Gemini Interactions.
         */
        val ABORT_STOP_REASONS = setOf(
            "refusal",
            "model_context_window_exceeded",
            "SAFETY",
            "PROHIBITED_CONTENT",
            "BLOCKLIST",
            "SPII",
            "failed",
            "budget_exceeded"
        )
    }
}

/**
 * The result of a Key switch: the new Key and its serial number (starting from 1) in the candidate list for the adapter to rewrite the credentials and notify the UI.
 */
data class KeySwitchOutcome(val newKey: String, val newIndex: Int, val total: Int)

/**
 * Thrown when all candidate Keys fail. The original failure reason has been included in the copy and will be presented to the upper management as it is.
 */
class AllKeysFailedException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Chunks pushed upstream during streaming completion.
 * [TextDelta] A short piece of text newly spit out by the model (incremental, not cumulative);
 * [Final] The complete result (aggregated text + tool call) is given at the end of this round for the Agent to drive subsequent tool execution in a loop.
 * [Retrying] Pushed when the network is retrying, so that the UI displays the "Retrying" prompt.
 * [KeySwitched] Pushed when multiple Keys are automatically switched, so that the UI can prompt the Key that has been used for this request.
 */
sealed class AIStreamChunk {
    data class TextDelta(val text: String) : AIStreamChunk()
    /** A short piece of thinking process newly spit out by the model (incremental, non-cumulative). Only used for UI real-time display and does not enter context playback. */
    data class ReasoningDelta(val text: String) : AIStreamChunk()
    /**
     * The model has just started to generate a tool call, and the tool name has been determined (the parameters are still being streamed).
     *
     * The parameters of tools such as writing the entire file and long commands are very long. This flow may last for several seconds; during this period, there is neither text nor
     * When thinking about increments, the UI can only display a general "thinking". The upstream pushes this event as soon as the tool name appears, and the UI can
     * The status changes to the specific scene ("Editing file"). It does not participate in any execution judgment, it is purely a UI prompt.
     */
    data class ToolCallDeclared(val name: String) : AIStreamChunk()
    data class Final(val response: AIResponse) : AIStreamChunk()
    /** Network request is being retried. Only used for UI real-time display and does not enter context playback. [error] is a summary of the error that triggered the retry, allowing the UI to display the specific cause. */
    data class Retrying(val attempt: Int, val maxRetries: Int, val error: RetryErrorInfo) : AIStreamChunk()
    /** The current Key is unavailable. It has automatically switched to the [newIndex]/[total] Key and resent this request. For UI prompts only. */
    data class KeySwitched(val newIndex: Int, val total: Int) : AIStreamChunk()
}

interface AIProvider {
    var apiKey: String
    var baseUrl: String
    var useFullUrl: Boolean

    /**
     * Switch to the provider’s new endpoint: OpenAI uses Responses API (`v1/responses`),
     * Gemini adopts Interactions API (`v1beta/interactions`). Anthropic Ignored.
     */
    var useResponseApi: Boolean
    var model: String

    /**
     * Current provider configuration id (database primary key), used to associate custom model metadata.
     * Set by the workflow before calling; when it is empty, the metadata parsing fallback is purely automatic (pull/built-in/default).
     */
    var providerId: String

    /**
     * Current session id, only used for log archiving: set by the workflow before calling, [vyme.ai.agent.core.util.AILogger]
     * Accordingly, each request/response is written to the file corresponding to the session. Falls to `session-unknown.log` when null.
     */
    var logSessionId: String?

    /**
     * Custom request header (Header name -> value, the value can contain `{{SESSION_ID}}` / `{{API_KEY}}` placeholders).
     * Replace the placeholders with [vyme.ai.agent.feature.agent.domain.provider.resolveCustomHeaders] and write it out,
     * Completely overrides the default header requested by this provider with the same name.
     */
    var customHeaders: Map<String, String>

    /**
     * Multi-Key automatic switching hook, injected by the workflow when assembling the provider; null means not enabled (such as bypassing such as drawing).
     * The input parameters are this failure exception, the currently used Key, and the set of Keys that have been tried in this request. Return non-null to indicate that the
     * [KeySwitchOutcome.newKey], the adapter should rewrite [apiKey] and resend; returning null means "Key is not available"
     * The class fails or the candidates are exhausted (the implementation throws [AllKeysFailedException] when exhausted).
     */
    var keySwitcher: (suspend (Throwable, String, Set<String>) -> KeySwitchOutcome?)?

    /**
     * The maximum number of output tokens allowed in this request comes from the output upper limit of model metadata (models.dev `limit.output`).
     * is set by the workflow before calling; when it is null, each adapter uses its own default value or does not send this parameter.
     */
    var maxOutputTokens: Int?

    /**
     * The sampling temperature requested this time is set by the workflow according to the model metadata before calling (see [fixedTemperature]).
     * null means that the field is not included in the request and the server default is used - the model where the server fixes the temperature (kimi-k3, gpt-5 series, etc.)
     * will be 400 with any value.
     */
    var temperature: Float?

    /**
     * The upper limit (milliseconds) that streaming requests wait for the first content block, which is written by the workflow according to "Preferences → Network" before calling.
     * Default is 5 minutes; 0 means no limit. At this time, only connection timeout and manual cancellation are needed to protect the situation.
     */
    var firstByteTimeoutMs: Long

    /**
     * Maximum wait (milliseconds) between two adjacent data blocks in a streaming response, 0 (default) means no limit.
     * is non-0 and no data is received beyond this interval, the stream will be closed and a retryable IOException will be triggered.
     */
    var streamIdleTimeoutMs: Long

    /**
     * The maximum number of retries for network requests (including streaming), excluding the first request; it is written by the workflow according to "Preferences → Network" before calling.
     * Default is 6; 0 means throwing on failure and not retrying.
     */
    var maxNetworkRetries: Int

    /**
     * Single round completion. [tools] will actually be sent to the model in the provider's function-calling format,
     * If the model decides to call the tool, the results will appear in the returned [AIResponse.toolCalls].
     * [reasoningEffort] is the thinking intensity ("low"/"medium"/"high"), which is only valid for the OpenAI system;
     * Anthropic/Gemini and models that do not support this parameter are ignored.
     */
    suspend fun complete(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool> = emptyList(),
        reasoningEffort: String? = null
    ): AIResponse

    /**
     * Streaming single-round completion: Receive model responses verbatim in SSE. Text is pushed in increments of [AIStreamChunk.TextDelta],
     * At the end of this round, [AIStreamChunk.Final] gives the complete aggregated [AIResponse] (including tool calls).
     * The function-calling semantics of tool calls are consistent with [complete].
     * [reasoningEffort] Same as [complete].
     */
    fun completeStream(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool> = emptyList(),
        reasoningEffort: String? = null
    ): Flow<AIStreamChunk>
}

private val VERSION_SEGMENT_REGEX = Regex("""^v\d+.*$""", RegexOption.IGNORE_CASE)

/**
 * Replace the placeholders in the provider's custom request headers with runtime values ​​and return the final Header table to be written.
 * currently supports `{{SESSION_ID}}` (current session id, replaced with an empty string when there is no session) and `{{API_KEY}}` (the actual Key used this time).
 * The empty header name has been cleaned on the save side, so it will be skipped defensively here.
 */
fun resolveCustomHeaders(
    customHeaders: Map<String, String>,
    sessionId: String?,
    apiKey: String
): Map<String, String> = customHeaders
    .filterKeys { it.isNotBlank() }
    .mapValues { (_, raw) ->
        raw.replace("{{SESSION_ID}}", sessionId ?: "")
            .replace("{{API_KEY}}", apiKey)
    }

/** The official Gemini generation gives recommended sampling temperatures. Filling in other values ​​will obviously reduce the effect; other Geminis do not send temperatures. */
private val GEMINI_MODELS_WITH_SAMPLING_DEFAULTS = listOf(
    Regex("""gemini-2[.-]5([.-]|$)"""),
    Regex("""gemini-3-(flash|pro)([.-]|$)"""),
    Regex("""gemini-3[.-]1([.-]|$)"""),
    Regex("""gemini-3[.-]5-flash(?!-lite)([.-]|$)""")
)

/**
 * The sampling temperature of some models is nailed to a certain value by the server (or the official explicitly requires this value), and it is given here by model id.
 * The off-table model returns null, that is, the request does not include temperature and uses the server default value.
 * Only use this table when the model metadata allows custom temperature: if the metadata says it is not allowed (kimi-k3, gpt-5 series, etc.), it will not be sent.
 */
fun fixedTemperature(modelId: String): Float? {
    val id = modelId.lowercase()
    return when {
        id.contains("glm-4.6") || id.contains("glm-4.7") -> 1.0f
        id.contains("minimax-m2") -> 1.0f
        id.contains("gemini") ->
            if (GEMINI_MODELS_WITH_SAMPLING_DEFAULTS.any { it.containsMatchIn(id) }) 1.0f else null
        // Kimi K2’s thinking type (k2-thinking / k2.5 / k2.6…) is fixed at 1.0, and non-thinking K2 is fixed at 0.6.
        id.contains("kimi-k2") ->
            if (listOf("thinking", "k2.", "k2p", "k2-5").any { id.contains(it) }) 1.0f else 0.6f
        else -> null
    }
}

/**
 * Builds an absolute request URL from a user-configured base URL and an API path
 * such as "v1/chat/completions". Tolerates trailing slashes and a base URL that
 * already ends with a version segment (e.g. "https://host/v1", "https://host/api/v3", "https://host/v1beta")
 * so it isn't duplicated or conflicted with "v1/".
 *
 * Boundary description (the "base version takes precedence" assumption of rule 2): When the end of base is a version segment, and the path to be spelled also starts with a version segment,
 * Directly discard the version segment of the path, and the version of base shall prevail. This is true for all base forms supported by the project -
 * The only built-in source with a version segment at the end of base is Zhipu (`https://open.bigmodel.cn/api/paas/v4`, whose real endpoint is
 * `.../v4/chat/completions`), at this time, replacing the `v1` of the OpenAI default path with the `v4` of the base is exactly what is needed.
 * The base of other built-in sources (OpenAI/Anthropic/Gemini/DeepSeek, etc.) does not contain version segments, and the splicing branch at the end is taken.
 * If there is a source in the future that "the base and path version segments are different, and the path version should prevail", it needs to be rewritten here as
 * If they are equal, duplicates will be removed. If they are not equal, they will be directly spliced ​​instead of unconditionally discarding the path version segment.
 */
/**
 * Report a Key failure and switch to the next available Key. Returning null means that [keySwitcher] is not injected and is determined to be a non-Key fault.
 * Or there are no switchable candidates; when the switch is successful, rewrite [AIProvider.apiKey] and merge the new Key into [triedKeys].
 */
suspend fun AIProvider.switchKeyOnFailure(error: Throwable, triedKeys: MutableSet<String>): KeySwitchOutcome? {
    val switcher = keySwitcher ?: return null
    val outcome = switcher(error, apiKey, triedKeys) ?: return null
    apiKey = outcome.newKey
    triedKeys += outcome.newKey
    return outcome
}

fun joinUrl(baseUrl: String, path: String): String {
    val base = baseUrl.trim().trimEnd('/')
    val cleanPath = path.trimStart('/')
    
    val lastSegment = base.substringAfterLast('/', "")
    
    // 1. If the end of base and the beginning of path are exactly the same segment (such as /v1 and v1/chat), remove duplicates
    if (lastSegment.isNotEmpty() && cleanPath.startsWith("$lastSegment/", ignoreCase = true)) {
        return "$base/${cleanPath.substring(lastSegment.length + 1)}"
    }
    
    // 2. If the end of base is already a version number (such as /v3, /v2, /v1beta, etc.), and the path to be spelled also starts with a version segment (such as v1/chat, v1/models)
    if (lastSegment.matches(VERSION_SEGMENT_REGEX)) {
        val pathFirstSegment = cleanPath.substringBefore('/')
        if (pathFirstSegment.matches(VERSION_SEGMENT_REGEX)) {
            val remainingPath = cleanPath.substringAfter('/', "")
            return if (remainingPath.isNotEmpty()) "$base/$remainingPath" else base
        }
    }
    
    return "$base/$cleanPath"
}
