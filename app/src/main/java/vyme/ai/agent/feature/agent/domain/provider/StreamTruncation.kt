package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.core.util.FileLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.IOException

private const val TAG = "StreamTruncation"

/**
 * The downgraded delivery mark when the streaming response "the end mark has not been received, the connection is lost". The value of
 *
 * must fall within [AIResponse.TRUNCATION_STOP_REASONS] (use `length` here): like this
 * [AIResponse.isTruncated] is true, the Agent loop will automatically add a continuation request to connect the answer.
 * Instead of judging the entire round as a failure and asking the user to resend it again.
 *
 * Covered disconnection scenarios: direct EOF of the opposite end (proxy/CDN closes the connection in advance), mobile network switching, and unilateral disconnection of the transfer station.
 * End markers of each protocol: Anthropic `message_stop`, OpenAI Chat `[DONE]`, The final status of
 * Responses API `response.completed` and Gemini Interactions.
 */
internal const val STREAM_TRUNCATED_STOP_REASON = "length"

/**
 * Is it worth downgrading delivery when the flow is cut off: Only the text is not empty.
 *
 * When there is no text at all (the connection is disconnected just after it is established, or only the name of the thought/tool is received), it is meaningless to downgrade, and [IOException] is still thrown.
 * Follow the original retry/multi-key switching/error reporting process - resending at this time is both safe and possible to get a complete answer.
 */
internal fun CharSequence.isSalvageableAfterTruncation(): Boolean = isNotBlank()

internal fun logStreamTruncated(provider: String, chars: Int, lines: Int) {
    FileLogger.w(
        TAG,
        "$provider stream dropped before its end marker: received $lines lines / $chars chars. " +
            "Falling back to truncated output (stopReason=$STREAM_TRUNCATED_STOP_REASON); the agent loop will continue writing automatically"
    )
}

/**
 * Whether the input parameters called by the tool look complete.
 *
 * The input parameters are spliced piece by piece, and when the stream is cut off, it will almost always stop at half JSON - execute the tool (write files, run commands) with incomplete parameters.
 * is much more dangerous than throwing this call away. Therefore, when the stream is cut off, only calls that can be parsed into a complete JSON object are retained:
 * Half of the JSON will definitely fail to parse, while `step.stop` / `arguments.done` will definitely parse successfully.
 */
internal fun looksLikeCompleteJsonObject(raw: String): Boolean {
    val text = raw.trim()
    if (!text.startsWith("{") || !text.endsWith("}")) return false
    return runCatching { Json.parseToJsonElement(text).jsonObject }.isSuccess
}
