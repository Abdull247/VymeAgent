package vyme.ai.agent.core.util

import java.io.IOException

/**
 * Convert exceptions into meaningful prompt text for users.
 *
 * [Throwable.message] for many exceptions (such as NPE, canceled requests) is null,
 * If used directly, it will be displayed as "null". Here we fall back to the exception class name and trace up the cause chain,
 * Try to provide information that can locate the problem.
 */
fun Throwable.toUserMessage(): String {
    val parts = mutableListOf<String>()
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth < 4) {
        val msg = current.message?.trim().orEmpty()
        val label = if (msg.isNotEmpty()) msg else friendlyName(current)
        if (parts.none { it == label }) parts.add(label)
        current = current.cause
        depth++
    }
    return parts.joinToString(" · ").ifBlank { "Unknown error" }
}

/** Friendlier English copy for common exception types. */
private fun friendlyName(t: Throwable): String = when (t) {
    is java.net.UnknownHostException -> "Cannot reach server (DNS lookup failed; check the network or Base URL)"
    is java.net.SocketTimeoutException -> "Request timed out (slow network or the service did not respond)"
    is java.net.ConnectException -> "Connection refused (check the Base URL and port)"
    is javax.net.ssl.SSLException -> "SSL connection failed"
    is IOException -> "Network I/O failed: ${t.javaClass.simpleName}"
    else -> t.javaClass.simpleName
}
