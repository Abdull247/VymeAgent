package vyme.ai.agent.feature.agent.domain.provider

import retrofit2.HttpException

/**
 * Convert HTTP errors returned by the upstream into exceptions with **response body** to facilitate users to locate the real cause of 4xx/5xx.
 *
 * Retrofit’s [HttpException] default message only has status code descriptions of `"HTTP 400 Bad Request"`.
 * The specific reason written by the server in the response body (such as `model not found`, `invalid api key`, `Invalid value for tools`)
 * will not be read out, and the user will only see a useless status code. Here, read out errorBody and spell it into message.
 * The original exception is retained as cause.
 *
 * Note: errorBody can only be read once and will be consumed after being called.
 */
fun Throwable.enrichWithHttpErrorBody(): Throwable {
    if (this !is HttpException) return this
    val raw = this.response()?.errorBody()?.string()?.trim()
    val body = runCatching {
        if (raw.isNullOrBlank()) return@runCatching ""
        // Common formats: {"error":{"message":"...","type":"..."}} or {"message":"..."}; try to extract readable text.
        val obj = com.google.gson.JsonParser.parseString(raw).asJsonObject
        obj.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.get("message")?.asString
            ?: obj.get("message")?.asString
            ?: raw
    }.getOrNull().orEmpty()
    val detail = if (body.isBlank()) raw?.take(500).orEmpty() else body
    val composed = if (detail.isBlank()) {
        this.message() ?: "HTTP ${this.code()}"
    } else {
        "HTTP ${this.code()}: $detail"
    }
    return IllegalStateException(composed, this)
}
