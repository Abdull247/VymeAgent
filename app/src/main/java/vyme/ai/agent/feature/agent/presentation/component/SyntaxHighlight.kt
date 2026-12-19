package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import vyme.ai.agent.core.theme.Brand
import vyme.ai.agent.core.theme.semanticColors

/**
 * Lightweight syntax highlight for short snippets (step thinking, tool output).
 *
 * There is no parser here on purpose: this runs for rows that re-render on every streamed chunk, so it only
 * adds colour spans on top of a few cheap patterns — inline code, quoted strings, file paths, URLs, diff lines
 * and a small set of status words. Anything it does not recognise keeps the base colour, so unknown output
 * still reads exactly like plain monospace text.
 */
internal class SnippetHighlightColors(
    val base: Color,
    val code: Color,
    val codeBackground: Color,
    val path: Color,
    val string: Color,
    val add: Color,
    val remove: Color,
    val status: Color,
)

/** Colours of the current theme, resolved once per call site. */
@Composable
internal fun snippetHighlightColors(): SnippetHighlightColors {
    val semantic = MaterialTheme.semanticColors
    return SnippetHighlightColors(
        base = MaterialTheme.colorScheme.onSurface,
        // Same pair as the markdown inline code chip, so a snippet and a chat reply look the same.
        code = Color(0xFF6AABF1),
        codeBackground = Color(0xFF2A2A2A),
        path = Brand.Tool,
        string = MaterialTheme.colorScheme.tertiary,
        add = semantic.diffAdd,
        remove = semantic.diffRemove,
        status = semantic.warning,
    )
}

private val INLINE_CODE = Regex("`([^`\\n]+)`")
private val QUOTED = Regex("\"[^\"\\n]*\"")
private val PATH = Regex("""(?:~|\.{1,2})?/[\w.@%+\-]+(?:/[\w.@%+\-]+)+|[\w.\-]+\.(?:kt|kts|java|xml|json|gradle|toml|md|py|js|ts|tsx|sh|yml|yaml|txt)\b""")
private val URL = Regex("""https?://[^\s)"']+""")
private val STATUS_WORD = Regex("""(?i)\b(error|failed|failure|fatal|warning|warn|success|succeeded|done|passed)\b""")

private val diffPrefix = Regex("^([+-])(?![-+])")

/**
 * Highlight [text] for one text block.
 *
 * @param monoCode draw inline `code` spans in a monospace style (turning it on for already-monospace blocks
 * keeps them untouched).
 */
internal fun highlightSnippet(
    text: String,
    colors: SnippetHighlightColors,
    monoCode: Boolean = true,
): AnnotatedString = buildAnnotatedString {
    var index = 0
    lines@ for (line in text.lineSequence()) {
        if (index > 0) append('\n')
        index++
        val diff = diffPrefix.find(line)
        if (diff != null) {
            val color = if (diff.groupValues[1] == "+") colors.add else colors.remove
            withStyle(SpanStyle(color = color)) { append(line) }
            continue@lines
        }
        append(highlightLine(line, colors, monoCode))
    }
}

/** A coloured range inside a line. */
private class Token(val start: Int, val end: Int, val style: SpanStyle)

/** Highlights a single line, in the order: paths and URLs, quoted strings, inline code, status words. */
private fun highlightLine(
    line: String,
    colors: SnippetHighlightColors,
    monoCode: Boolean,
): AnnotatedString = buildAnnotatedString {
    // One pass over the line with a priority-ordered token list keeps the spans from nesting and overlapping.
    val tokens = ArrayList<Token>()
    PATH.findAll(line).forEach { tokens += Token(it.range.first, it.range.last + 1, SpanStyle(color = colors.path)) }
    URL.findAll(line).forEach { tokens += Token(it.range.first, it.range.last + 1, SpanStyle(color = colors.code)) }
    QUOTED.findAll(line).forEach { tokens += Token(it.range.first, it.range.last + 1, SpanStyle(color = colors.string)) }
    INLINE_CODE.findAll(line).forEach { match ->
        val style = if (monoCode) {
            SpanStyle(color = colors.code, background = colors.codeBackground, fontFamily = FontFamily.Monospace)
        } else {
            SpanStyle(color = colors.code, background = colors.codeBackground)
        }
        tokens += Token(match.range.first, match.range.last + 1, style)
    }
    STATUS_WORD.findAll(line).forEach {
        val word = it.value.lowercase()
        val color = when (word) {
            "error", "failed", "failure", "fatal" -> colors.remove
            "success", "succeeded", "done", "passed" -> colors.add
            else -> colors.status
        }
        tokens += Token(it.range.first, it.range.last + 1, SpanStyle(color = color, fontWeight = FontWeight.SemiBold))
    }
    // Longer tokens (inline code, URLs) win over shorter overlapping ones such as a path inside a URL.
    val accepted = ArrayList<Token>()
    for (token in tokens.sortedByDescending { it.end - it.start }) {
        if (accepted.none { token.start < it.end && it.start < token.end }) accepted += token
    }
    val ordered = accepted.sortedBy { it.start }
    var cursor = 0
    for (token in ordered) {
        if (token.start > cursor) append(line.substring(cursor, token.start))
        withStyle(token.style) { append(line.substring(token.start, token.end)) }
        cursor = token.end
    }
    if (cursor < line.length) append(line.substring(cursor))
}
