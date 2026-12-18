package vyme.ai.agent.feature.agent.presentation.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownPreprocessorTest {

    private fun process(s: String) = MarkdownPreprocessor.process(s)

    @Test
    fun `plain text unchanged`() {
        val t = "Normal text, no special markup."
        assertEquals(t, process(t))
    }

    @Test
    fun `inline math becomes math image link`() {
        val out = process("Mass-energy equation /$E = mc^2\$ Very famous")
        assertTrue(out.contains(MarkdownPreprocessor.MATH_INLINE_SCHEME))
        val link = Regex("""!\[]\((vyme-math-inline://[^)]+)\)""").find(out)!!.groupValues[1]
        val (latex, block) = MarkdownPreprocessor.decodeMathLink(link)!!
        assertEquals("E = mc^2", latex)
        assertFalse(block)
    }

    @Test
    fun `block math becomes block math image link`() {
        val out = process("Formula: \n\$\$\\int_a^b f(x)dx\$\$\nEnd")
        val link = Regex("""!\[]\((vyme-math-block://[^)]+)\)""").find(out)!!.groupValues[1]
        val (latex, block) = MarkdownPreprocessor.decodeMathLink(link)!!
        assertEquals("\\int_a^b f(x)dx", latex)
        assertTrue(block)
    }

    @Test
    fun `math inside code fence is not extracted`() {
        val src = "```\ncost = \$5 and \$10\n```"
        assertEquals(src, process(src))
    }

    @Test
    fun `math inside inline code is not extracted`() {
        val out = process("Inside the industry `\$x\$` Not processed")
        assertTrue(out.contains("`\$x\$`"))
        assertFalse(out.contains(MarkdownPreprocessor.MATH_INLINE_SCHEME))
    }

    @Test
    fun `latex paren inline math becomes math image link`() {
        val out = process("""Let /(S=a+b+c/). The algorithm only needs to enumerate smaller factors /(b/):""")
        assertTrue(out.contains(MarkdownPreprocessor.MATH_INLINE_SCHEME))
        val matches = Regex("""!\[]\((vyme-math-inline://[^)]+)\)""").findAll(out).toList()
        assertEquals(2, matches.size)
        val first = MarkdownPreprocessor.decodeMathLink(matches[0].groupValues[1])!!
        assertEquals("S=a+b+c", first.first)
        assertFalse(first.second)
        val second = MarkdownPreprocessor.decodeMathLink(matches[1].groupValues[1])!!
        assertEquals("b", second.first)
        assertFalse(second.second)
    }

    @Test
    fun `latex bracket block math becomes block math image link`() {
        val out = process("""Formula: /[/sum_{i=1}^n i = /frac{n(n+1)}{2}/]End""")
        assertTrue(out.contains(MarkdownPreprocessor.MATH_BLOCK_SCHEME))
        val link = Regex("""!\[]\((vyme-math-block://[^)]+)\)""").find(out)!!.groupValues[1]
        val (latex, block) = MarkdownPreprocessor.decodeMathLink(link)!!
        assertEquals("""\sum_{i=1}^n i = \frac{n(n+1)}{2}""", latex)
        assertTrue(block)
    }

    @Test
    fun `html tags are kept as literal text`() {
        assertEquals("</u200Bb>Coarse</u200B/b>", process("<b>Coarse</b>"))
        assertEquals("</u200Bi>Oblique</u200B/i>", process("<i>oblique</i>"))
        assertEquals("</u200Bstrong>strong</u200B/strong>", process("<strong>strong</strong>"))
    }

    @Test
    fun `br tag is kept as literal text`() {
        assertEquals("First line</u200Bbr> Second line", process("First line <br> Second line"))
    }

    @Test
    fun `sub and sup tags are kept as literal text`() {
        assertEquals("H<\u200Bsub>2<\u200B/sub>O", process("H<sub>2</sub>O"))
        assertEquals("mv<\u200Bsup>2<\u200B/sup>/2", process("mv<sup>2</sup>/2"))
    }

    @Test
    fun `inline tags are kept as literal text`() {
        assertEquals(
            "</u200Bspan style=\"color:red\">Red text</u200B/span>",
            process("""<span style="color:red">Red text</span>"""),
        )
    }

    @Test
    fun `block tags are kept as literal text`() {
        assertEquals("<\u200Bhr>", process("<hr>"))
        assertEquals("</u200Bul></u200Bli>One</u200B/li></u200Bli>Two</u200B/li></u200B/ul>", process("<ul><li>One</li><li>Two</li></ul>"))
        assertEquals("</u200Bblockquote>Quote content</u200B/blockquote>", process("<blockquote>Quoted content</blockquote>"))
        assertEquals("</u200Bimg src=\"test.png\" alt=\"Test chart\">", process("""<img src="test.png" alt="Test chart">"""))
        assertEquals("<\u200Ba href=\"https://x.com\">Click here<\u200B/a>", process("""<a href="https://x.com">Click here</a>"""))
    }

    @Test
    fun `html entities are decoded`() {
        // `&lt;` is first decoded to `<`, and then zero-width spaces are inserted by neutralizeHtmlOpenBracket
        assertEquals("a <\u200B b & c > d", process("a &lt; b &amp; c &gt; d"))
    }

    @Test
    fun `html tags inside code fence are untouched`() {
        val src = "```html\n<b>not bold</b>\n```"
        assertEquals(src, process(src))
    }
}
