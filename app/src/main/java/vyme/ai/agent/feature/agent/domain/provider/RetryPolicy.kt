package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.core.util.FileLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import retrofit2.HttpException
import retrofit2.await
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLException
import kotlin.coroutines.coroutineContext
import kotlin.math.min
import kotlin.math.pow
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner

/**
 * Refer to opencode’s network request retry strategy: exponential backoff, only for transient failures.
 */
private const val TAG = "RetryPolicy"

// corresponds to opencode attempts = 3 (up to 2 retries) → increased to 6 retries to cope with unstable networks
const val MAX_NETWORK_RETRIES = 6

/**
 * The upper limit of waiting time from initiating the request to the first valid content for each streaming attempt, including the waiting response header.
 *
 * OkHttp’s readTimeout has been set to unlimited, and the application layer will cancel the request before the first content.
 * Therefore, it is relaxed to 5 minutes to accommodate slow start and long thinking models.
 */
const val FIRST_BYTE_TIMEOUT_MS = 300_000L

class FirstContentGuard {
    @Volatile private var close: (() -> Unit)? = null
    @Volatile private var cancelCall: (() -> Unit)? = null
    private var received = false
    private var expired = false
    @Volatile private var closed = false
    internal var timer: Job? = null

    fun attach(close: () -> Unit) {
        this.close = close
        if (closed) closeBody()
    }

    suspend fun awaitBody(call: retrofit2.Call<okhttp3.ResponseBody>): okhttp3.ResponseBody {
        cancelCall = { call.cancel() }
        if (closed) call.cancel()
        return call.await()
    }

    fun receivedContent() {
        synchronized(this) {
            received = true
            timer?.cancel()
        }
    }

    internal fun expire(): Boolean = synchronized(this) {
        if (received || expired) false else {
            expired = true
            true
        }
    }

    fun closeBody() {
        closed = true
        runCatching { cancelCall?.invoke() }
        runCatching { close?.invoke() }
    }
}

@OptIn(InternalCoroutinesApi::class)
suspend fun withFirstContentTimeout(
    timeoutMs: Long,
    block: suspend (FirstContentGuard) -> Unit
) {
    val guard = FirstContentGuard()
    val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
    try {
        coroutineScope {
            val attemptJob = coroutineContext[Job]!!
            // Blocking readLine cannot be canceled by the coroutine, and the underlying call must be canceled when entering cancelling.
            val handle = attemptJob.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
                if (it != null) guard.closeBody()
            }
            val timer = launch(start = CoroutineStart.LAZY) {
                if (timeoutMs <= 0) return@launch
                delay(timeoutMs)
                if (guard.expire()) {
                    timedOut.set(true)
                    attemptJob.cancel(CancellationException("First content timeout"))
                }
            }
            guard.timer = timer
            timer.start()
            try {
                block(guard)
            } finally {
                timer.cancel()
                handle.dispose()
            }
        }
    } catch (e: Throwable) {
        coroutineContext.ensureActive()
        if (timedOut.get()) throw SocketTimeoutException("First content timeout after ${timeoutMs}ms")
        throw e
    }
}

/**
 * Streaming response "data block interval" watchdog: If the interval between two adjacent data blocks exceeds [timeoutMs] and is not reached, [close] is called.
 * Causes blocked reads to throw IOException and hand it over to the retry mechanism.
 *
 * Call [touch] to retime every time a data block is received; call [cancel] when the stream ends (normally or abnormally).
 * [timeoutMs] <= 0 means no limit. At this time, both methods are no-ops.
 */
class StreamIdleWatchdog(
    private val scope: CoroutineScope,
    private val timeoutMs: Long,
    private val close: () -> Unit
) {
    private var timer: Job? = null

    fun touch() {
        if (timeoutMs <= 0) return
        timer?.cancel()
        timer = scope.launch {
            delay(timeoutMs)
            runCatching { close() }
        }
    }

    fun cancel() {
        timer?.cancel()
        timer = null
    }
}

/** Create [StreamIdleWatchdog] under the current coroutine; the instance created when [timeoutMs] <= 0 does nothing. */
suspend fun launchStreamIdleWatchdog(timeoutMs: Long, close: () -> Unit): StreamIdleWatchdog =
    StreamIdleWatchdog(CoroutineScope(coroutineContext[Job]!!), timeoutMs, close)

private val TRANSIENT_MESSAGES = listOf(
    "load failed",
    "network connection was lost",
    "network request failed",
    "failed to fetch",
    "econnreset",
    "econnrefused",
    "etimedout",
    "socket hang up"
)

/**
 * corresponds to opencode’s delay=500, factor=2, maxDelay=10000.
 *
 * is no longer used as the default value for retry wait (changed to fixed [NETWORK_RETRY_DELAY_MILLIS]) and is reserved for needs
 * Used in scenarios with long backoff (such as when multiple keys are all limited).
 */
fun exponentialDelayMillis(retryIndex: Int): Long {
    val delay = 500L
    val factor = 2.0
    val maxDelay = 10000L
    val wait = (delay * factor.pow(retryIndex)).toLong()
    return min(wait, maxDelay)
}

/**
 * Retry interval (milliseconds) for network class failures: **Fixed 3 seconds**.
 *
 * Mobile network jitter, transit station instantaneous 5xx/reset usually recovers within 1~2 seconds, exponential backoff (0.5→1→2→4→8→10 seconds)
 * and the common `Retry-After: 23` on the server side just make users wait. Press and hold for 3 seconds to retry, in line with the default limit of 6 retries.
 * A lag takes about 18 seconds at most, instead of more than half a minute.
 */
const val NETWORK_RETRY_DELAY_MILLIS = 3_000L

/**
 * The error event received in the SSE stream carries an error code for retry determination.
 *
 * Align Codex CLI error classification: cyber_policy/invalid_request/context_window_exceeded/
 * quota_exceeded / usage_not_included, etc. are not retryable; server_error / server_is_overloaded, etc. are retryable by default.
 */
class StreamApiException(
    val code: String?,
    message: String,
    val retryAfterMillis: Long? = null
) : Exception(message.ifBlank { code ?: "stream error" })

// Alignment Codex CLI is_retryable(): These error codes are explicitly not retryable.
// The current limiting class (rate_limit_*) is in this column, which allows them to give priority to multiple Keys and automatically switch; when there are no candidates for a single Key, the caller will retry according to the current limit backoff.
// Quota categories (quota_exceeded/insufficient_quota/usage_*, etc.) are not instantaneous current limits, and retrying is useless and cannot be retried.
private val NON_RETRYABLE_STREAM_CODES = setOf(
    "cyber_policy",
    "invalid_request_error",
    "invalid_request",
    "context_window_exceeded",
    "quota_exceeded",
    "usage_not_included",
    "usage_limit_reached",
    "insufficient_quota",
    "rate_limit_exceeded",
    "rate_limit_error",
    "invalid_image_request",
    "response_too_large"
)

/**
 * Corresponds to opencode’s isTransientError and is compatible with Android’s network exception types.
 *
 * In addition to traditional IOException determination, it also supports HTTP status code awareness:
 * - 408 (request timeout), 5xx (500/502/503/504, etc.) → retryable (transient server failure)
 * - 429 (current limit) → Don’t go here, hand over to multiple keys for automatic switching; when there is no key to switch, the caller presses the current limit backoff to try again (see [isRateLimitError])
 * - Other 4xx → No retry (client error, retry is meaningless)
 */
fun isRetriableNetworkError(t: Throwable): Boolean {
    if (t is CancellationException) return false

    if (t is StreamApiException) {
        return !NON_RETRYABLE_STREAM_CODES.contains(t.code)
    }

    // Compatible with native network anomalies
    if (t is SocketTimeoutException || t is InterruptedIOException ||
        t is java.net.UnknownHostException || t is java.net.ConnectException ||
        t is javax.net.ssl.SSLException || t is IOException) {
        return true
    }

    // HTTP status code awareness: 408/5xx is regarded as a transient failure and can be retried; 429 returns multiple Key switching
    if (t is HttpException) {
        val code = t.code()
        return code == 408 || code >= 500
    }

    val message = t.message?.lowercase() ?: t.toString().lowercase()
    return TRANSIENT_MESSAGES.any { message.contains(it) }
}

/** In-stream current limiting error code (align the SSE error.code of each provider). */
private val RATE_LIMIT_STREAM_CODES = setOf(
    "rate_limit_exceeded",
    "rate_limit_error",
    "too_many_requests"
)

/** The current limiting error copy explains: HttpException is enriched into IllegalStateException and can only be identified by the message text. */
private val RATE_LIMIT_MESSAGES = listOf(
    "rate limit",
    "too many requests",
    "http 429"
)

/** The maximum depth to search along the cause chain, consistent with [isKeySwitchFailure]. */
private const val MAX_CAUSE_DEPTH = 5

/**
 * Determine whether the failure is a current limiting error (HTTP 429 / in-stream rate_limit_* / server-side current limiting copy).
 *
 * 429 returns multiple Keys to automatically switch processing, so [isRetriableNetworkError] returns false to it; when there is no switchable
 * Key (single Key) and the word has not yet been spoken, the correct processing is to back off and retry - 429 is an instantaneous current limit, often with Retry-After.
 */
fun isRateLimitError(t: Throwable): Boolean {
    var current: Throwable? = t
    var depth = 0
    while (current != null && depth < MAX_CAUSE_DEPTH) {
        when (current) {
            is HttpException -> if (current.code() == 429) return true
            is StreamApiException -> if (current.code?.lowercase() in RATE_LIMIT_STREAM_CODES) return true
        }
        current = current.cause
        depth++
    }
    val message = t.message?.lowercase() ?: return false
    return RATE_LIMIT_MESSAGES.any { message.contains(it) }
}

/** User-visible category of retry errors, used for UI to display specific reasons (rather than general "network fluctuations"). */
enum class RetryErrorKind {
    /** HTTP 429 / Server-side rate limit error. */
    RATE_LIMIT,
    /** HTTP 503 service overload (or streaming error code server_is_overloaded / overloaded). */
    SERVER_OVERLOADED,
    /** HTTP 5xx (except 503) and other server-side errors. */
    SERVER_ERROR,
    /** Connection/read timeout (including the interruption triggered by the first byte watchdog). */
    TIMEOUT,
    /** There is no service on the target port and the connection is refused. */
    CONNECTION_REFUSED,
    /** DNS resolution failed (the domain name does not exist or the network is unreachable). */
    DNS_FAILED,
    /** After the connection is established, it is reset by the peer/intermediate device (stream interruption, unexpected end of stream, etc.). */
    CONNECTION_RESET,
    /** TLS/SSL handshake failed. */
    SSL_ERROR,
    /** Other network layer failures. */
    NETWORK,
    /** Other errors that cannot be classified. */
    UNKNOWN
}

/**
 * The error summary corresponding to a retry is transparently transmitted to the UI along with the Retrying event.
 * [statusCode] is the HTTP status code (such as 429/500), and is null for non-HTTP errors.
 */
data class RetryErrorInfo(
    val kind: RetryErrorKind,
    val statusCode: Int? = null
)

/** Classify exceptions that trigger retries into error summaries that can be displayed by the UI. */
fun Throwable.toRetryErrorInfo(): RetryErrorInfo = when {
    this is HttpException -> when {
        code() == 429 -> RetryErrorInfo(RetryErrorKind.RATE_LIMIT, code())
        code() == 503 -> RetryErrorInfo(RetryErrorKind.SERVER_OVERLOADED, code())
        code() >= 500 -> RetryErrorInfo(RetryErrorKind.SERVER_ERROR, code())
        else -> RetryErrorInfo(RetryErrorKind.UNKNOWN, code())
    }
    this is StreamApiException -> when (code) {
        "rate_limit_exceeded", "rate_limit_error", "insufficient_quota" -> RetryErrorInfo(RetryErrorKind.RATE_LIMIT)
        "server_is_overloaded", "overloaded" -> RetryErrorInfo(RetryErrorKind.SERVER_OVERLOADED)
        "server_error", "internal_error" -> RetryErrorInfo(RetryErrorKind.SERVER_ERROR)
        else -> RetryErrorInfo(RetryErrorKind.UNKNOWN)
    }
    this is SocketTimeoutException || this is InterruptedIOException -> RetryErrorInfo(RetryErrorKind.TIMEOUT)
    this is UnknownHostException -> RetryErrorInfo(RetryErrorKind.DNS_FAILED)
    this is ConnectException -> RetryErrorInfo(RetryErrorKind.CONNECTION_REFUSED)
    // SSLException / ConnectException / UnknownHostException are all subclasses of IOException and must be matched before IOException
    this is SSLException -> RetryErrorInfo(RetryErrorKind.SSL_ERROR)
    this is IOException -> if (isConnectionReset(this)) {
        RetryErrorInfo(RetryErrorKind.CONNECTION_RESET)
    } else {
        RetryErrorInfo(RetryErrorKind.NETWORK)
    }
    else -> RetryErrorInfo(RetryErrorKind.UNKNOWN)
}

/** Common error text when the stream is interrupted by the peer/intermediate device. Hits are classified as [RetryErrorKind.CONNECTION_RESET]. */
private val RESET_MESSAGES = listOf(
    "connection reset",
    "reset by peer",
    "broken pipe",
    "unexpected end of stream",
    "connection closed",
    "socket hang up",
    "econnreset",
    "stream closed",
    "eof"
)

private fun isConnectionReset(e: IOException): Boolean {
    val message = e.message?.lowercase() ?: return false
    return RESET_MESSAGES.any { message.contains(it) }
}

/**
 * Parses `Retry-After` from the response header of [HttpException], returning the number of milliseconds to wait.
 *
 * `Retry-After` has two formats:
 * 1. Number of seconds (such as `"30"`) → directly converted to milliseconds
 * 2. HTTP date (such as `"Fri, 29 Jun 2026 10:00:00 GMT"`) → Calculate the difference from the current time
 *
 * Another: SSE in-stream error event ([StreamApiException]) can come with [StreamApiException.retryAfterMillis],
 * Prioritizes HTTP header determination.
 *
 * Not of the above type or without `Retry-After` Header → Return null.
 * Also returns null on parse failure (downgraded to fixed [NETWORK_RETRY_DELAY_MILLIS]).
 */
fun extractRetryAfterMillis(t: Throwable): Long? {
    // The server-side required waiting time for the in-stream error event (no HTTP header is readable in the SSE scenario)
    if (t is StreamApiException) {
        t.retryAfterMillis?.takeIf { it > 0 }?.let { return it }
    }
    if (t !is HttpException) return null
    val header = t.response()?.headers()?.get("Retry-After") ?: return null

    // Format 1: Pure seconds
    header.toLongOrNull()?.let { seconds ->
        return seconds * 1000L
    }

    // Format 2: HTTP Date (RFC 1123)
    return runCatching {
        val sdf = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        val retryTime = sdf.parse(header)?.time ?: return null
        val delay = retryTime - System.currentTimeMillis()
        if (delay > 0) delay else null
    }.getOrNull()
}

/**
 * Calculated retry wait time: **Fixed [NETWORK_RETRY_DELAY_MILLIS] (3 seconds)**.
 *
 * Server `Retry-After` is only adopted when it is shorter than 3 seconds; long values ​​such as `retry in 23s` are common in transfer stations
 * Always press 3 seconds to retry - waiting 23 seconds on the mobile side is a very poor experience, and in most cases the server limit has long been lifted.
 *
 * @param retryIndex The parameter is reserved for future expansion when it is necessary to distinguish the first/subsequent retry interval.
 */
fun retryDelayMillis(retryIndex: Int, error: Throwable): Long {
    val serverDelay = extractRetryAfterMillis(error)
    if (serverDelay != null && serverDelay > 0) {
        return min(serverDelay, NETWORK_RETRY_DELAY_MILLIS)
    }
    return NETWORK_RETRY_DELAY_MILLIS
}

/**
 * Retry [block] with exponential backoff (keep original method name) for non-streaming requests.
 *
 * @param onKeyFailure Multi-Key switching callback: first called when a failure is determined to be "non-retryable", the input parameters are
 *        (Trigger failure, whether to allow retransmission). Returning true indicates that the caller has cut the Key and can reset the retry count and resend;
 *        When false is returned, the rate limiting class failure (429 / rate_limit_*) will back off and retry, and the rest will throw the original exception.
 *        Network class failures (408/5xx/timeout, etc.) will not trigger this callback.
 * @param onRetry callback before retry, the parameters are (current number of retries, maximum number of retries); used to notify the upper layer of "retrying".
 *                is placed before [block] to ensure that `retryStaircase { ... }`’s trailing lambda is still bound to [block].
 * @param maxRetries The maximum number of retries (excluding the first request), passed in by the caller according to "Preferences → Network"; 0 means no retries.
 */
suspend fun <T> retryStaircase(
    maxRetries: Int = MAX_NETWORK_RETRIES,
    onKeyFailure: (suspend (Throwable, Boolean) -> Boolean)? = null,
    onRetry: (suspend (attempt: Int, maxRetries: Int, error: RetryErrorInfo) -> Unit)? = null,
    block: suspend () -> T
): T {
    var attempt = 0
    while (true) {
        try {
            return block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            coroutineContext.ensureActive()
            if (!isRetriableNetworkError(e)) {
                if (onKeyFailure?.invoke(e, true) == true) {
                    attempt = 0
                    continue
                }
                // Current limit backoff retry when there is no Key to switch (single Key): 429 is an instantaneous current limit. Retrying after waiting is better than direct failure.
                if (!isRateLimitError(e)) throw e
            }
            if (attempt >= maxRetries) throw e
            val wait = retryDelayMillis(attempt, e)
            FileLogger.w(TAG, "Network request failed, ${attempt + 1}/$maxRetries retry (waiting ${wait}ms): ${e.javaClass.simpleName} ${e.message}")
            onRetry?.invoke(attempt + 1, maxRetries, e.toRetryErrorInfo())
            attempt++
            if (wait > 0) delay(wait)
        }
    }
}

/**
 * Retry encapsulation of streaming requests (keep the original method name).
 *
 * @param onKeyFailure Multi-Key switching callback: first called when a failure is determined to be "non-retryable", the input parameters are
 *        (Trigger failure, whether to allow retransmission). Allow resending is only passed in if nothing has been received for this attempt;
 *        It is still possible to switch when the word has been spoken (to use a new key for subsequent requests), but it will not be resent to prevent users from seeing duplicate content.
 *        When false is returned, if the current limiting class that has not yet spoken words fails, it will retreat and retry, and the rest will throw the original exception.
 * @param onRetry callback before retry, the parameters are (current number of retries, maximum number of retries); used to notify the upper layer of "retrying".
 *                The callback is called before delay to ensure that the UI can display the retry status immediately. Declare as suspend so that
 *                Where the caller pushes the retry event via Flow's emit().
 * @param attemptOnce Single streaming request; onContent is called after receiving the content to determine whether retransmission is allowed when the Key is switched.
 * @param maxRetries The maximum number of retries (excluding the first request), passed in by the caller according to "Preferences → Network"; 0 means no retries.
 */
suspend fun streamWithStaircaseRetry(
    maxRetries: Int = MAX_NETWORK_RETRIES,
    onKeyFailure: (suspend (Throwable, Boolean) -> Boolean)? = null,
    attemptOnce: suspend (onContent: () -> Unit) -> Unit,
    onRetry: (suspend (attempt: Int, maxRetries: Int, error: RetryErrorInfo) -> Unit)? = null
) {
    var attempt = 0
    while (true) {
        var receivedContent = false
        try {
            attemptOnce { receivedContent = true }
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            coroutineContext.ensureActive()
            if (!isRetriableNetworkError(e)) {
                if (onKeyFailure?.invoke(e, !receivedContent) == true) {
                    attempt = 0
                    continue
                }
                // Current limit and the words have not yet been spoken, and there is no Key to cut (single Key) → back off and try again; words that have been spoken will not be retransmitted, and the original behavior will be maintained
                if (!(isRateLimitError(e) && !receivedContent)) throw e
            }
            if (attempt >= maxRetries) throw e
            val wait = retryDelayMillis(attempt, e)
            FileLogger.w(TAG, "Streaming request failed, ${attempt + 1}/$maxRetries retry (waiting ${wait}ms): ${e.javaClass.simpleName} ${e.message}")
            onRetry?.invoke(attempt + 1, maxRetries, e.toRetryErrorInfo())
            attempt++
            if (wait > 0) delay(wait)
        }
    }
}
