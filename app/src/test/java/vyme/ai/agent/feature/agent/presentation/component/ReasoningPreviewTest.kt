package vyme.ai.agent.feature.agent.presentation.component

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Single-line preview of folded thinking lines: take the last line while thinking (follow the scrolling), and take the first line after finishing;
 * In both cases, the Markdown mark at the beginning of the line is cleared, and an empty string is returned when the content is empty (the caller returns the "Thinking Process" copy).
 */
class ReasoningPreviewTest {

    @Test
    fun live_takesLastLine() {
        val raw = "First look at the directory structure \n and then confirm the entry file \n Reading ChatMessageStyle.kt"
        assertEquals("Reading ChatMessageStyle.kt", reasoningPreviewLine(raw, live = true))
    }

    @Test
    fun live_ignoresTrailingNewline() {
        // The model has just changed to a new line and has not written a word yet: the previous line is still displayed instead of empty
        assertEquals("Second line", reasoningPreviewLine("First row\n Second row\n", live = true))
    }

    @Test
    fun finished_takesFirstNonBlankLine() {
        val raw = "\n## Analysis \n There is a lot more content behind"
        assertEquals("Analysis", reasoningPreviewLine(raw, live = false))
    }

    @Test
    fun stripsLeadingMarkdownMarkers() {
        assertEquals("Title", reasoningPreviewLine("# Title", live = false))
        assertEquals("Key points", reasoningPreviewLine("- **Key Points**", live = false))
        assertEquals("Quote", reasoningPreviewLine("> Quote", live = false))
        assertEquals("Code", reasoningPreviewLine("`code`", live = false))
    }

    @Test
    fun blankText_returnsEmpty() {
        assertEquals("", reasoningPreviewLine("", live = true))
        assertEquals("", reasoningPreviewLine("   \n  ", live = false))
    }
}
