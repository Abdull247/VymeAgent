package vyme.ai.agent.feature.agent.domain.provider

/**
 * The upper limit of cumulative incremental characters allowed in a single streaming response.
 *
 * Log buffer `rawSse` has been capped at 512K, but the accumulator on the **business side** (text/thoughts/tool input parameters) had no upper limit before: The baseUrl of the
 * provider can be customized by the user. Abnormal or hijacked upstreams can issue unlimited delta. If the client accepts all orders, it will burst the pile.
 */
const val MAX_STREAM_CHARS = 4 * 1024 * 1024

/**
 * Counts the cumulative number of incremental characters in a streaming response. If it exceeds [maxChars], [StreamApiException] will be thrown to interrupt this request.
 *
 * Choose interruption instead of silent truncation: if the tool input parameter is truncated, it will become half JSON and be executed as a parameter. If the text is truncated, the user will get incomplete answers.
 * It is better to report an error directly. 4M characters is two orders of magnitude higher than the normal output of any model and will not trigger with normal use.
 */
class StreamBudget(private val maxChars: Int = MAX_STREAM_CHARS) {
    private var total = 0L

    fun add(delta: String) {
        if (delta.isEmpty()) return
        total += delta.length
        if (total > maxChars) {
            throw StreamApiException(
                code = "response_too_large",
                message = "Upstream returned abnormal content (single response over ${maxChars / 1024}KB); aborted"
            )
        }
    }
}
