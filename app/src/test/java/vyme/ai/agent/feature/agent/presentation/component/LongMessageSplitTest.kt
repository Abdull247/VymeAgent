package vyme.ai.agent.feature.agent.presentation.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LongMessageSplitTest {

    @Test
    fun `code fence longer than budget remains intact and is not sliced`() {
        val longCode = buildString {
            appendLine("```html")
            repeat(100) { i ->
                appendLine("  <div class=\"item-$i\">content line $i</div>")
            }
            appendLine("```")
        }
        assertTrue(longCode.length > 2000)

        val fullText = "The following is the code: \n\n$longCode\n\nPlease check."
        val slices = splitLongContent(fullText)

        // Verify that blocks of code are treated as a complete unit and never chopped into unfenced pieces
        val codeSlice = slices.firstOrNull { it.trim().startsWith("```html") }
        assertTrue("must contain chunks starting with ```html", codeSlice != null)
        assertTrue("The chunk must be closed with ```", codeSlice!!.trimEnd().endsWith("```"))
        assertTrue("The chunk must contain all 100 rows", codeSlice.contains("item-0") && codeSlice.contains("item-99"))
    }

    @Test
    fun `tilde code fence is also preserved intact`() {
        val longCode = buildString {
            appendLine("~~~python")
            repeat(80) { i ->
                appendLine("def func_$i(): pass")
            }
            appendLine("~~~")
        }
        val slices = splitLongContent(longCode)
        assertEquals(1, slices.size)
        assertTrue(slices[0].trim().startsWith("~~~python"))
        assertTrue(slices[0].trimEnd().endsWith("~~~"))
    }

    @Test
    fun `huge normal text block is sliced by lines to stay bounded`() {
        val hugeParagraph = buildString {
            repeat(50) { i ->
                appendLine("This is line $i of an ordinary paragraph. The content is longer and is used to test budget segmentation.")
            }
        }
        val slices = splitLongContent(hugeParagraph)
        assertTrue("Extra long paragraphs should be divided into multiple chunks", slices.size > 1)
    }
}
