package vyme.ai.agent.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Log media desensitization ([MediaRedactor]): Oversized base64 (pictures, etc.) must be replaced with an omitted mark before being placed on the disk.
 * Otherwise, a few MB of image data in a single line will overwhelm the session/daily log file.
 */
class MediaRedactorTest {

    private fun b64(char: Char, count: Int): String = char.toString().repeat(count)

    @Test
    fun data_url_image_is_redacted() {
        val input = "View image data:image/png;base64,${b64('A', 1000)} End"
        val out = MediaRedactor.redact(input)
        assertTrue(out.contains("[base64 omitted: 1000 chars]"))
        assertTrue(out.startsWith("View picture data:"))
        assertTrue(out.endsWith("Ending"))
    }

    @Test
    fun data_field_with_long_base64_is_redacted_pretty_and_compact() {
        val value = b64('B', 600)
        // Gson pretty printing (with spaces)
        val pretty = MediaRedactor.redact("""{"type":"image","mime_type":"image/png","data": "$value"}""")
        assertTrue(pretty.contains("\"data\": \"[base64 omitted: 600 chars]\""))
        assertTrue(!pretty.contains(value))
        // SSE compact format (no spaces)
        val compact = MediaRedactor.redact("""{"type":"image","data":"$value"}""")
        assertTrue(compact.contains("[base64 omitted: 600 chars]"))
    }

    @Test
    fun base64_data_key_is_redacted() {
        val value = b64('C', 500)
        val out = MediaRedactor.redact("""{"base64Data": "$value"}""")
        assertTrue(out.contains("\"base64Data\": \"[base64 omitted: 500 chars]\""))
    }

    @Test
    fun long_base64_under_unknown_key_is_caught_by_fallback() {
        // Covert regex: super long base64 under any field name is also intercepted
        val value = b64('D', 2000)
        val out = MediaRedactor.redact("""{"weird_key": "$value"}""")
        assertTrue(out.contains("[base64 omitted: 2000 chars]"))
        assertTrue(!out.contains(value))
    }

    @Test
    fun short_base64_below_threshold_is_kept() {
        val value = b64('E', 100)
        val out = MediaRedactor.redact("""{"data": "$value"}""")
        assertTrue(out.contains(value))
        assertTrue(!out.contains("omitted"))
    }

    @Test
    fun normal_text_is_untouched() {
        val input = "Normal log: File reading failed, please check the path ~/workspace/app/src/Main.kt"
        assertEquals(input, MediaRedactor.redact(input))
    }

    @Test
    fun already_redacted_text_does_not_blow_up() {
        val out = MediaRedactor.redact("Data: [base64 omitted: 1629780 chars]")
        assertEquals("Data: [base64 omitted: 1629780 chars]", out)
    }
}
