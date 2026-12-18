package vyme.ai.agent.core.util

/**
 * Log media desensitization: Replace oversized base64 (pictures, etc.) with omission marks before downloading to prevent a single line of several MB from overwhelming the log file.
 *
 * Three-layer coverage:
 * 1. `data:<mime>;base64,...` Inline data URL (common in raw image/snipping tool results);
 * 2. Base64 value under known field name (`data` / `base64Data` / `image_data`) (Gson pretty or SSE compact both hit);
 * 3. Bottom line: ≥1024 consecutive base64 characters at any position - can be intercepted no matter what the field is called, at the cost of extremely long pure alphanumeric text being omitted (rare, acceptable).
 *
 * The threshold value is 256/1024: the real image base64 is at least a few hundred characters, and the normal text will hardly have 256 consecutive base64 characters.
 */
object MediaRedactor {

    private val DATA_URL_REGEX =
        Regex("data:[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+;base64,([A-Za-z0-9+/=_-]{256,})")
    private val BASE64_FIELD_REGEX =
        Regex("\"(base64Data|data|image_data)\"\\s*:\\s*\"([A-Za-z0-9+/=_-]{256,})\"")
    private val LONG_BASE64_REGEX = Regex("[A-Za-z0-9+/=_-]{1024,}")

    fun redact(text: String): String {
        if (text.isBlank()) return text
        val afterDataUrl = DATA_URL_REGEX.replace(text) { m ->
            "data:[base64 omitted: ${m.groupValues[1].length} chars]"
        }
        val afterField = BASE64_FIELD_REGEX.replace(afterDataUrl) { m ->
            "\"${m.groupValues[1]}\": \"[base64 omitted: ${m.groupValues[2].length} chars]\""
        }
        return LONG_BASE64_REGEX.replace(afterField) { m ->
            "[base64 omitted: ${m.value.length} chars]"
        }
    }
}
