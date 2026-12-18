package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.feature.settings.domain.model.DEFAULT_KEY_SWITCH_STATUS_CODES
import retrofit2.HttpException

/**
 * Determine whether an LLM call failure can be attributed to the currently used API Key—that is, whether multi-Key automatic switching should be triggered.
 *
 * Only authentication/authority, billing/limit and current limiting failures are recognized: HTTP status code defaults to 401/402/403/429 (can be overridden by provider,
 * See [AIProviderConfig.keySwitchStatusCodes]), and the quota/authentication error code in the stream. 5xx, 408, timeout,
 * DNS/connection failure is a server or link problem. Changing the Key is useless and should not trigger a switch.
 *
 * [enrichWithHttpErrorBody] will wrap [HttpException] into IllegalStateException and hang the original exception in
 * cause, so here we need to look for the status code along the cause chain. If we can't find it, we will return the message text matching.
 */
fun Throwable.isKeySwitchFailure(statusCodes: Set<Int> = DEFAULT_KEY_SWITCH_STATUS_CODES): Boolean {
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth < MAX_CAUSE_DEPTH) {
        when (current) {
            is HttpException -> if (current.code() in statusCodes) return true
            is StreamApiException -> {
                if (current.code?.lowercase() in KEY_FAILURE_STREAM_CODES) return true
            }
        }
        current = current.cause
        depth++
    }
    val text = message?.lowercase() ?: return false
    // The text of the HTTP status code is also subject to [statusCodes], otherwise the custom code table cannot really narrow the trigger range.
    if (statusCodes.any { text.contains("http $it") }) return true
    return KEY_FAILURE_MESSAGES.any { text.contains(it) }
}

private const val MAX_CAUSE_DEPTH = 5

private val KEY_FAILURE_STREAM_CODES = setOf(
    "insufficient_quota",
    "quota_exceeded",
    "usage_limit_reached",
    "usage_not_included",
    "rate_limit_exceeded",
    "rate_limit_error",
    "invalid_api_key",
    "authentication_error",
    "permission_error",
    "permission_denied"
)

private val KEY_FAILURE_MESSAGES = listOf(
    "invalid api key",
    "invalid_api_key",
    "incorrect api key",
    "insufficient_quota",
    "insufficient balance",
    "quota exceeded",
    "authentication_error",
    "permission_denied"
)
