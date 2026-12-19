package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.semanticColors
import com.mikepenz.markdown.compose.LazyMarkdownSuccess
import com.mikepenz.markdown.compose.LocalMarkdownColors
import com.mikepenz.markdown.compose.LocalMarkdownDimens
import com.mikepenz.markdown.compose.LocalMarkdownPadding
import com.mikepenz.markdown.compose.Markdown
import com.mikepenz.markdown.compose.MarkdownSuccess
import com.mikepenz.markdown.compose.components.MarkdownComponents
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBackground
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.compose.elements.MarkdownTableHeader
import com.mikepenz.markdown.compose.elements.MarkdownTableRow
import com.mikepenz.markdown.compose.elements.material.MarkdownBasicText
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.markdownAnimations
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.markdownPadding
import com.mikepenz.markdown.model.rememberMarkdownState
import com.mikepenz.markdown.model.State as MarkdownParseState
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxThemes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Code blocks and inline code share the same font. The system monospace (FontFamily.Monospace) lacks the subscript font and does not fall back.
// Built-in JetBrains Mono NL can be loaded with resources and run the system fallback, which can display subscript/superscript characters such as ₀-₉.
private val CodeFontFamily = AppFonts.MonoCode

/** Inline code chip: accent text on a flat dark plate, the same pair in light and dark themes. */
private val InlineCodeText = Color(0xFF6AABF1)
private val InlineCodeBackground = Color(0xFF2A2A2A)

/** Base increment (characters) for streaming parsing throttling: scales up proportionally to text length (+1 per 256 words).
 *  The typewriter snapshot takes about 24ms per frame. When enunciating words at low speed, only a few words are missing in one batch (visually still word by word); when catching up at high speed, the maximum number of words in one batch is
 *  8+len/256 words (visually insensitive at the end of the long article), reducing the execution frequency of preprocess+parse to 1/3~1/10 of the original.*/
private const val STREAMING_PARSE_MIN_BASE = 8

internal class MarkdownRenderCache(
    // 200 items: When hundreds of messages scroll back and forth in a long session, the 80-item capacity will cause LRU jitter (the messages that just slid through will enter again
    // The viewport is missed and the whole article is re-parsed). A single AST+status ranges from several KB to dozens of KB, and the memory usage of 200 items is acceptable.
    private val maxEntries: Int = 200
) {
    private val parsedStates = object : LinkedHashMap<String, MarkdownParseState.Success>(
        maxEntries,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MarkdownParseState.Success>?): Boolean {
            return size > maxEntries
        }
    }

    fun get(text: String): MarkdownParseState.Success? =
        parsedStates[text] ?: parsedStates[text.trim()]

    /**
     * Look for the longest parsed state in the cache that is prefixed with [text].
     * At the moment of streaming transfer to the library, the full text may have more tail characters than the typewriter content of the previous frame. Just use the longest prefix AST to find out.
     * Ensure that the first frame is presented in formatted Markdown, completely eliminating naked plain text (- **xxx**) flashing.
     */
    fun getBestPrefix(text: String): MarkdownParseState.Success? {
        val exact = get(text)
        if (exact != null) return exact
        var bestMatch: MarkdownParseState.Success? = null
        var bestLength = 0
        for ((key, value) in parsedStates) {
            if (key.length in (bestLength + 1)..text.length && text.startsWith(key)) {
                bestMatch = value
                bestLength = key.length
            }
        }
        return bestMatch
    }

    fun put(state: MarkdownParseState.Success) {
        parsedStates[state.content] = state
        val trimmed = state.content.trim()
        if (trimmed != state.content) {
            parsedStates[trimmed] = state
        }
    }
}

internal fun formatTokenCount(tokens: Long): String = when {
    tokens >= 1_000_000_000L -> "%.1fB".format(tokens / 1_000_000_000.0)
    tokens >= 1_000_000L -> "%.1fM".format(tokens / 1_000_000.0)
    tokens >= 1_000L -> "%.1fk".format(tokens / 1_000.0)
    else -> tokens.toString()
}

@Composable
internal fun MarkdownContent(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    cache: MarkdownRenderCache? = null,
    compact: Boolean = false,
    /** The content displayed when the parsing is not completed (Loading); when it is null, it falls back to displaying the original plain text (chat streaming scenario). */
    loading: (@Composable () -> Unit)? = null,
    /** Long text virtual rendering: The text is rendered block by block using LazyColumn (the caller needs to cooperate with limited height constraints such as heightIn
     *  can trigger lazy loading) to avoid lagging caused by the one-time full combination/measurement of extremely large md.*/
    lazyScroll: Boolean = false,
    /** Caller streaming typing (typewriter text advances every ~24ms): parsed input is throttled by incremental threshold - enough
     *  [STREAMING_PARSE_MIN_BASE] + length/256 characters before re-preprocess+parse, and the rest of the frame rendering will be used
     *  The last successful result (the content only increases but does not jump, lagging behind at most by one batch of characters). Also streaming intermediate snapshots are not written to [cache]:
     *  One message every 24ms will fill up the LRU and squeeze out all the parsing results of historical messages. When rolling back to history, the entire message will be parsed again.
     *  That’s where the combined spikes (15ms+ in a single frame) and frame drops come from when scrolling through chat history.*/
    streaming: Boolean = false
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val semantic = MaterialTheme.semanticColors

    // markdownColor / markdownTypography / markdownPadding / markdownDimens / markdownComponents
    // are all @Composable factory functions provided by the library (with built-in remember memoization), and there is no need to add another layer.
    // remember (it will be reported as “@Composable invocations can only happen from ...”). Just call it directly.
    val mdColors = markdownColor(
        text = color,
        codeBackground = semantic.mutedSurface,
        // Inline code chip: fixed navy-grey plate with the accent text, in both themes.
        inlineCodeBackground = InlineCodeBackground,
        dividerColor = semantic.subtleBorder,
        tableBackground = semantic.mutedSurface,
    )

    val typography = MaterialTheme.typography
    // compact: bodySmall is used for main text and lists, and the title is downgraded by one level. It is used for secondary text areas such as thought bubbles.
    // Use serif fonts for the main text of the assistant, and sans serif fonts for thinking and compact blocks to form an editing and typesetting hierarchy.
    val proseFont = if (compact) AppFonts.Sans else AppFonts.Serif
    val headingFont = if (compact) AppFonts.Interface else AppFonts.Serif
    val body = (if (compact) typography.bodySmall else typography.bodyMedium.copy(fontSize = 16.sp)).copy(fontFamily = proseFont)
    val bodyLineHeight = if (compact) 18.sp else 25.sp
    val codeSize = if (compact) 12.sp else 14.sp
    val mdTypography = markdownTypography(
        h1 = (if (compact) typography.titleMedium else typography.headlineSmall).copy(fontFamily = headingFont, fontWeight = FontWeight.Bold, color = color),
        h2 = (if (compact) typography.titleSmall else typography.titleLarge).copy(fontFamily = headingFont, fontWeight = FontWeight.Bold, color = color),
        h3 = (if (compact) typography.bodyLarge else typography.titleMedium.copy(fontSize = 17.sp)).copy(fontFamily = headingFont, fontWeight = FontWeight.SemiBold, color = color),
        h4 = (if (compact) typography.bodyMedium else typography.titleSmall.copy(fontSize = 16.sp)).copy(fontFamily = headingFont, fontWeight = FontWeight.SemiBold, color = color),
        h5 = (if (compact) typography.bodySmall else typography.bodyLarge).copy(fontFamily = AppFonts.Interface, fontWeight = FontWeight.Medium, color = color),
        h6 = (if (compact) typography.bodySmall else typography.bodyMedium).copy(fontFamily = AppFonts.Interface, fontWeight = FontWeight.Medium, color = color),
        paragraph = body.copy(color = color, lineHeight = bodyLineHeight),
        code = TextStyle(fontFamily = CodeFontFamily, fontSize = codeSize, color = MaterialTheme.colorScheme.onSurface),
        inlineCode = TextStyle(fontFamily = CodeFontFamily, color = InlineCodeText),
        ordered = body.copy(color = color, lineHeight = bodyLineHeight),
        bullet = body.copy(color = color, lineHeight = bodyLineHeight),
        table = typography.bodySmall.copy(color = color, fontFamily = AppFonts.Interface),
    )

    val mdPadding = markdownPadding(
        block = 4.dp,
        list = 2.dp,
        listItemBottom = 1.dp,
        listIndent = 12.dp,
        codeBlock = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    )

    val mdDimens = markdownDimens(
        codeBackgroundCornerSize = 6.dp,
        tableCellPadding = 6.dp,
        tableCornerSize = 6.dp,
    )

    val highlightsBuilder = remember(isDark) {
        Highlights.Builder().theme(SyntaxThemes.atom(darkMode = isDark))
    }

    // Streaming throttling: The new text pushed by the typewriter every ~24ms is first batched - when the increment is less than the threshold, the last text submitted for parsing will be used.
    // Preprocess and Markdown parsing are not re-run; text shortening/replacement (non-growth) is immediately transparently transmitted to prevent flickering. After
    // settle (streaming becomes false), this branch will no longer be hit, and eventually the full text must be fully parsed.
    var lastParsedText by remember { mutableStateOf<String?>(null) }
    val parseText: String = if (!streaming) {
        text
    } else {
        val last = lastParsedText
        val delta = STREAMING_PARSE_MIN_BASE + text.length / 256
        when {
            last == null || !text.startsWith(last) || text.length - last.length >= delta ->
                text.also { lastParsedText = it }
            else -> last
        }
    }
    val processed = remember(parseText) { MarkdownPreprocessor.process(parseText) }
    val baseTransformer = LocalMarkdownImageTransformer.current
    val mathTransformer = remember(baseTransformer, body.fontSize.value) {
        MathImageTransformer(baseTransformer, body.fontSize.value)
    }

    // Warm up all LaTeX formulas in this message in the background: put measure+render in the background when the item is combined for the first time.
    // Write cache, when the fast fling passes by, the main thread getOrMeasure directly hits the build drawable and is no longer synchronized (actual test order
    // times are as high as 113ms, which is the direct cause of fling twitching).
    val density = LocalDensity.current
    val textSizePx = with(density) { body.fontSize.toPx() }
    val colorArgb = color.toArgb()
    LaunchedEffect(processed, textSizePx, colorArgb) {
        if (!processed.contains("vyme-math-")) return@LaunchedEffect
        withContext(Dispatchers.Default) {
            MathImageTransformer.prewarm(processed, textSizePx, colorArgb)
        }
    }

    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.material3.LocalContentColor provides color
    ) {
        // rememberMarkdownState must unconditionally participate in the combination: if the cache hits, go if the branch skips it, and its internal
        // remember status will be disposed; next frame text changes (streaming growth/recovery after pause) cache miss when rebuilding
        // The initial state is Loading, and the original md text will be displayed (the root cause of repeated jumps of parsed/unparsed).
        // The cache is only used for rendering acceleration: when the parsing result is consistent with the current text, it is used directly; when it is inconsistent but the cache hits the current text
        // Use cache; otherwise enter Loading. Note: This library rememberMarkdownState will change the
        // The state is unconditionally set to Loading (the retainState parameter does not take effect in this version). If the Loading branch is rolled back
        // Displays the original plain text, and every time the text changes in the streaming scenario, "naked text of the latest text" will flash (the bottom words are flashing).
        // Therefore, during Loading, the result of the latest successful parsing (the complete md layout of the old text) is given priority.
        // After completion, smoothly switch to the new text. The content will only increase without jumping.
        val mdState = rememberMarkdownState(content = processed, retainState = true)
        val parseState by mdState.state.collectAsState()
        val cachedState = cache?.get(processed)
        val prefixFallback = cache?.getBestPrefix(processed)
        // Delegated attributes cannot be converted intelligently. Take a partial snapshot first and then make a judgment.
        val currentState = parseState
        val parsedState: MarkdownParseState = when {
            currentState is MarkdownParseState.Success && currentState.content == processed -> currentState
            cachedState != null -> cachedState
            else -> currentState
        }

        // The result of the latest successful analysis: the rendering during Loading (the initial first frame uses prefix caching to prevent streaking of plain text)
        var lastSuccessState by remember { mutableStateOf<MarkdownParseState.Success?>(prefixFallback) }
        if (parsedState is MarkdownParseState.Success) {
            lastSuccessState = parsedState
            // Synchronous write cache: Let the dropped messages in the same round of relay be hit in the first frame to avoid naked plain text flickering caused by the asynchronous delay of LaunchedEffect.
            // Streaming intermediate snapshots are not written: one message every ~24ms will fill the LRU and squeeze out the parsing results of historical messages (roll back the history bar and reparse);
            // The final full text (streaming=false) will be cached only after settlement, so that it can be used for dropping messages and subsequent scrolling hits.
            if (!streaming) cache?.put(parsedState)
        }

        // Success renders the current result; Loading gives priority to rendering the successful result of this component or prefix cache (to prevent naked plain text from flashing); Error returns to the original text
        val renderState: MarkdownParseState.Success? = when (parsedState) {
            is MarkdownParseState.Success -> parsedState
            is MarkdownParseState.Loading -> lastSuccessState ?: prefixFallback
            is MarkdownParseState.Error -> null
        }

        if (renderState != null) {
            // When long text is rendered block by block using LazyColumn, animations (text size animation, etc.) are not applicable, which is expected.
            // The following three objects (successRenderer / mdComponents / mdAnimations) all remember: if not cached
            // A new lambda instance is created every time it is reorganized, making it impossible for downstream Markdown to skip.
            val successRenderer: @Composable (
                state: MarkdownParseState.Success,
                components: MarkdownComponents,
                modifier: Modifier
            ) -> Unit = remember(lazyScroll) {
                if (lazyScroll) {
                    { state, components, m ->
                        LazyMarkdownSuccess(state = state, components = components, modifier = m)
                    }
                } else {
                    { state, components, m ->
                        MarkdownSuccess(state = state, components = components, modifier = m)
                    }
                }
            }

            // markdownComponents is @Composable (with built-in memorization) and cannot be used with remember and called directly.
            val mdComponents = markdownComponents(
                // The outer SelectionContainer (MessageBubbles) is responsible for the selection; the super long assistant message has been
                // AIChatPanel is split into multiple bounded items, and there is no problem of selection tree/interaction failure of a long single item.
                codeFence = {
                    MarkdownCodeFence(
                        content = it.content,
                        node = it.node,
                    ) { code, language, style ->
                        SafeMarkdownHighlightedCode(code, language, style, highlightsBuilder, showHeader = true)
                    }
                },
                codeBlock = {
                    MarkdownCodeBlock(
                        content = it.content,
                        node = it.node,
                    ) { code, language, style ->
                        SafeMarkdownHighlightedCode(code, language, style, highlightsBuilder, showHeader = true)
                    }
                },
                // The library defaults to maxLines=1 + Ellipsis, and long text in cells will be truncated; here it is released for complete multi-line display.
                table = {
                    MarkdownTable(
                        content = it.content,
                        node = it.node,
                        style = it.typography.table,
                        headerBlock = { content, header, tableWidth, style ->
                            MarkdownTableHeader(
                                content = content,
                                header = header,
                                tableWidth = tableWidth,
                                style = style,
                                maxLines = Int.MAX_VALUE,
                                overflow = TextOverflow.Clip,
                            )
                        },
                        rowBlock = { content, header, tableWidth, style ->
                            MarkdownTableRow(
                                content = content,
                                header = header,
                                tableWidth = tableWidth,
                                style = style,
                                maxLines = Int.MAX_VALUE,
                                overflow = TextOverflow.Clip,
                            )
                        },
                    )
                },
            )

            Markdown(
                state = renderState,
                modifier = modifier,
                colors = mdColors,
                typography = mdTypography,
                padding = mdPadding,
                dimens = mdDimens,
                // Turn off animateContentSize of paragraph text: it will continue to catch up with the target height under fast streaming updates, but will jitter elastically.
                animations = markdownAnimations(animateTextSize = { this }),
                imageTransformer = mathTransformer,
                components = mdComponents,
                success = successRenderer,
            )
        } else if (loading != null) {
            loading()
        } else {
            PlainMarkdownText(
                text = text,
                color = color,
                modifier = modifier
            )
        }
    }
}

/**
 * Code block highlighting: equivalent to the library's `MarkdownHighlightedCode`, but writing the highlighted range into AnnotatedString
 * Verify the range before. The highlights engine will give a start > end range for some content, and the original implementation of the library calls it directly.
 * addStyle, the AnnotatedString.Range constructor immediately throws "Reversed range is not supported"; the calculation is run in
 * In the library's own background coroutine (produceState + Dispatchers.Default), exceptions go directly to the thread's default processor.
 * The caller's try/catch cannot stop it, and the chat page crashes. Out of bounds (end > code.length) will also cause a crash,
 * Discard all together.
 */
/**
 * Process-level caching of code highlighting results. The highlight itself runs in Dispatchers.Default (not stuck in the main thread), but does not cross the viewport
 * When caching, the item will be highlighted again every time it re-enters the viewport. After completion, a main thread reorganization is triggered (switching from plain text to
 * Highlight text). This can crowd the Default thread and create intensive reorganization when fling scrolls through large chunks of code quickly. hit cache When
 * , the result is directly synchronized and used as the initial value of produceState, without recalculation or plain text flashing. key contains isDark (theme affects color).
 */
private object CodeHighlightCache {
    private data class Key(val code: String, val language: String?, val dark: Boolean)

    private const val MAX = 256
    private val cache = object : LinkedHashMap<Key, AnnotatedString>(MAX, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, AnnotatedString>?): Boolean = size > MAX
    }

    fun get(code: String, language: String?, dark: Boolean): AnnotatedString? =
        synchronized(cache) { cache[Key(code, language, dark)] }

    fun put(code: String, language: String?, dark: Boolean, value: AnnotatedString) {
        synchronized(cache) { cache[Key(code, language, dark)] = value }
    }
}

@Composable
private fun SafeMarkdownHighlightedCode(
    code: String,
    language: String?,
    style: TextStyle,
    highlightsBuilder: Highlights.Builder,
    showHeader: Boolean,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val cached = CodeHighlightCache.get(code, language, isDark)
    val highlighted: AnnotatedString by produceState(
        initialValue = cached ?: AnnotatedString(code),
        code,
        language,
        isDark,
    ) {
        if (CodeHighlightCache.get(code, language, isDark) != null) return@produceState
        value = withContext(Dispatchers.Default) {
            buildHighlightedText(code, language, highlightsBuilder)
        }.also { CodeHighlightCache.put(code, language, isDark, it) }
    }

    MarkdownCodeBackground(
        color = LocalMarkdownColors.current.codeBackground,
        shape = RoundedCornerShape(LocalMarkdownDimens.current.codeBackgroundCornerSize),
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        showHeader = showHeader,
        language = language,
        code = code,
    ) {
        MarkdownBasicText(
            text = highlighted,
            style = style,
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(LocalMarkdownPadding.current.codeBlock),
        )
    }
}

private fun buildHighlightedText(
    code: String,
    language: String?,
    highlightsBuilder: Highlights.Builder,
): AnnotatedString {
    // The highlighting engine itself may also throw errors (language parsing, etc.), and when it fails, it returns plain text to prevent it from affecting message rendering.
    val highlights = runCatching {
        val syntaxLanguage = language?.let { SyntaxLanguage.getByName(it) }
        highlightsBuilder.code(code)
            .let { if (syntaxLanguage != null) it.language(syntaxLanguage) else it }
            .build()
            .getHighlights()
    }.getOrDefault(emptyList())

    return buildAnnotatedString {
        append(code)
        for (highlight in highlights) {
            val start = highlight.location.start
            val end = highlight.location.end
            if (start < 0 || start >= end || end > code.length) continue
            val spanStyle = when (highlight) {
                is ColorHighlight -> SpanStyle(color = Color(highlight.rgb).copy(alpha = 1f))
                is BoldHighlight -> SpanStyle(fontWeight = FontWeight.Bold)
            }
            if (spanStyle != null) addStyle(spanStyle, start, end)
        }
    }
}

@Composable
private fun PlainMarkdownText(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodyMedium.copy(color = color, lineHeight = 20.sp, fontFamily = AppFonts.Sans)
    )
}
