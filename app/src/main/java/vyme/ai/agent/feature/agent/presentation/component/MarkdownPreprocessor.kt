package vyme.ai.agent.feature.agent.presentation.component

import org.jsoup.parser.Parser
import java.util.Base64

/**
 * Lightweight preprocessing before handing text to the Markdown renderer:
 *
 * 1. Extract LaTeX mathematics (`$$...$$` block level, `$...$` inline) and encode it as a Markdown image link with a special scheme.
 *    is handed over to [MathImageTransformer] for rendering with jlatexmath.
 * 2. Decode HTML entities and allow embedded HTML tags to be displayed as literal text - the chat stream does not render HTML,
 *    does not do HTML→Markdown syntax mapping, the tags can be visible as they are (see ZWSP processing of [processNormal]).
 *
 * All processing skips fence code blocks and inline code to avoid damaging characters such as `$` / `<` in code samples.
 */
internal object MarkdownPreprocessor {

    // Process-level result caching: process will be called every time the item rolls into the viewport (the upper layer only has remember(text), roll out
    // is reset to zero after being disposed). Text containing mathematical delimiters needs to be regularized, and repeated re-running during fast fling will slow down the main thread.
    // Here we do process-level LRU according to the original text, and the same segment is only processed once.
    private const val CACHE_MAX = 256
    private val cache = object : LinkedHashMap<String, String>(CACHE_MAX, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > CACHE_MAX
    }

    fun process(raw: String): String {
        if (raw.isEmpty()) return raw
        // Fast path without processing: no HTML tags, no $ or \( / \[ math delimiters, and no & entities
        if (!raw.contains('<') && !raw.contains('$') && !raw.contains('\\') && !raw.contains('&')) return raw

        synchronized(cache) { cache[raw] }?.let { return it }

        val sb = StringBuilder(raw.length + 32)
        for (seg in splitPreservingCode(raw)) {
            when (seg.kind) {
                SegmentKind.NORMAL -> sb.append(processNormal(seg.text))
                // Inline code will also be traversed by the renderer according to AST (child nodes of CODE_SPAN), and HTML_TAG will also be discarded.
                // Therefore, the same `<` neutralization is used as the normal text; the fence code block is rendered in the original text and remains as it is.
                SegmentKind.INLINE_CODE -> sb.append(neutralizeHtmlOpenBracket(seg.text))
                SegmentKind.FENCE -> sb.append(seg.text)
            }
        }
        val result = sb.toString()
        synchronized(cache) { cache[raw] = result }
        return result
    }

    private enum class SegmentKind { NORMAL, INLINE_CODE, FENCE }

    private data class Segment(val kind: SegmentKind, val text: String)

    /** Scan the text, cut the fence code block and inline code into segments with isCode=true and keep them as they are, while the rest are ordinary text segments. */
    private fun splitPreservingCode(text: String): List<Segment> {
        val result = ArrayList<Segment>()
        val normal = StringBuilder()
        val n = text.length
        var i = 0
        var atLineStart = true

        fun flushNormal() {
            if (normal.isNotEmpty()) {
                result.add(Segment(SegmentKind.NORMAL, normal.toString()))
                normal.clear()
            }
        }

        while (i < n) {
            val c = text[i]

            // Fence code block: >=3 consecutive ` or ~ at the beginning of the line
            if (atLineStart && (c == '`' || c == '~')) {
                var j = i
                while (j < n && text[j] == c) j++
                if (j - i >= 3) {
                    val fenceLen = j - i
                    var lineEnd = j
                    while (lineEnd < n && text[lineEnd] != '\n') lineEnd++
                    var end = n
                    var lineStart = if (lineEnd < n) lineEnd + 1 else n
                    var k = lineStart
                    while (k <= n) {
                        if (k == n || text[k] == '\n') {
                            var p = lineStart
                            while (p < k && text[p] == ' ') p++
                            var q = p
                            while (q < k && text[q] == c) q++
                            if (q - p >= fenceLen) {
                                var rest = q
                                while (rest < k && text[rest] == ' ') rest++
                                if (rest == k) { end = k; break }
                            }
                            lineStart = k + 1
                        }
                        k++
                    }
                    flushNormal()
                    result.add(Segment(SegmentKind.FENCE, text.substring(i, end)))
                    i = end
                    atLineStart = i < n && text[i] == '\n'
                    continue
                }
            }

            // Inline code: same length ` sequence wrapping, and not crossing lines
            if (c == '`') {
                var j = i
                while (j < n && text[j] == '`') j++
                val tickLen = j - i
                var k = j
                var found = -1
                while (k < n && text[k] != '\n') {
                    if (text[k] == '`') {
                        var m = k
                        while (m < n && text[m] == '`') m++
                        if (m - k == tickLen) { found = m; break }
                        k = m
                    } else k++
                }
                if (found >= 0) {
                    flushNormal()
                    result.add(Segment(SegmentKind.INLINE_CODE, text.substring(i, found)))
                    i = found
                    atLineStart = false
                    continue
                }
            }

            normal.append(c)
            atLineStart = c == '\n'
            i++
        }
        flushNormal()
        return result
    }

    private fun processNormal(input: String): String {
        var s = extractMath(input)
        s = Parser.unescapeEntities(s, false)
        return neutralizeHtmlOpenBracket(s)
    }

    /**
     * chat stream does not render HTML: insert a zero-width space (U+200B) after `<` and the tag will not be parsed into an HTML_TAG node.
     * The renderer does not process the HTML_TAG branch (discards it directly). After inserting characters, `<` degenerates into ordinary LT tags and will be displayed as it is.
     * So `<b>` can be represented as the literal text `<b>`. Use ZWSP instead of U+2060, which will render tofu blocks in some machine fonts.
     */
    private fun neutralizeHtmlOpenBracket(s: String): String = s.replace("<", "<\u200B")

    // ---------------------------------------------------------------------------------------------
    // Mathematical formula
    // ---------------------------------------------------------------------------------------------

    private val BLOCK_MATH_DOLLAR = Regex("""\$\$(.+?)\$\$""", RegexOption.DOT_MATCHES_ALL)
    private val BLOCK_MATH_BRACKET = Regex("""\\\[(.+?)\\\]""", RegexOption.DOT_MATCHES_ALL)

    // Inline: The inside of the delimiter is non-blank at the beginning and end, and the content does not contain line breaks and $, to avoid currency mishits such as "$5 ... $10" (non-blank anchor points)
    private val INLINE_MATH_DOLLAR = Regex("""\$(?=\S)([^\n$]*?\S)\$""")
    // LaTeX standard inline delimiter \( ... \)
    private val INLINE_MATH_PAREN = Regex("""\\\((.+?)\\\)""", RegexOption.DOT_MATCHES_ALL)

    private fun extractMath(input: String): String {
        var s = input
        if (s.contains("$$")) {
            s = BLOCK_MATH_DOLLAR.replace(s) { m ->
                "\n\n" + encodeMathLink(m.groupValues[1].trim(), block = true) + "\n\n"
            }
        }
        if (s.contains("\\[")) {
            s = BLOCK_MATH_BRACKET.replace(s) { m ->
                "\n\n" + encodeMathLink(m.groupValues[1].trim(), block = true) + "\n\n"
            }
        }
        if (s.contains("\\(")) {
            s = INLINE_MATH_PAREN.replace(s) { m ->
                encodeMathLink(m.groupValues[1].trim(), block = false)
            }
        }
        if (s.contains('$')) {
            s = INLINE_MATH_DOLLAR.replace(s) { m ->
                encodeMathLink(m.groupValues[1].trim(), block = false)
            }
        }
        return s
    }

    // ---------------------------------------------------------------------------------------------
    // Math link codec (for use by MathImageTransformer)
    // ---------------------------------------------------------------------------------------------

    const val MATH_BLOCK_SCHEME = "vyme-math-block://"
    const val MATH_INLINE_SCHEME = "vyme-math-inline://"

    fun encodeMathLink(latex: String, block: Boolean): String {
        val enc = Base64.getUrlEncoder().withoutPadding().encodeToString(latex.toByteArray(Charsets.UTF_8))
        return "![](${if (block) MATH_BLOCK_SCHEME else MATH_INLINE_SCHEME}$enc)"
    }

    /** Resolve math links; return null for non-math links. Return (latex, isBlock). */
    fun decodeMathLink(link: String): Pair<String, Boolean>? {
        val block = link.startsWith(MATH_BLOCK_SCHEME)
        val inline = link.startsWith(MATH_INLINE_SCHEME)
        if (!block && !inline) return null
        val enc = link.removePrefix(if (block) MATH_BLOCK_SCHEME else MATH_INLINE_SCHEME)
        return try {
            val latex = String(Base64.getUrlDecoder().decode(enc), Charsets.UTF_8)
            latex to block
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
