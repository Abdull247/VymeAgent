package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Brand
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.feature.agent.domain.provider.RetryErrorInfo
import vyme.ai.agent.feature.agent.domain.provider.RetryErrorKind
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.ChevronUp
import compose.icons.feathericons.Clock
import compose.icons.feathericons.Key
import kotlinx.coroutines.delay

/** The round-trip cycle of the ripple highlight (ms). */
private const val RIPPLE_PERIOD_MS = 1600

/** The ratio of the width of the highlight band to the width of the content: if it is too wide, it will look like the entire section is discolored, if it is too narrow, it will not be visible. */
private const val RIPPLE_BAND_RATIO = 0.5f

/** Opacity of the edges of the highlight band (both ends of the gradient). */
private const val RIPPLE_EDGE_ALPHA = 0.12f

/**
 * Highlights with peak opacity.
 *
 * The highlight is white (mainstream method): in dark themes, the words are "brightened", and in light themes, the words are brightened toward the background into a luster.
 * The peak value should not be too high - white 0.85 under a light theme will directly erase the words, while around 0.5 is "brighten it but still recognize the words".
 */
private const val RIPPLE_PEAK_ALPHA = 0.5f

/**
 * Ripple Highlight: A highlight strip with a bright center and transparent ends is drawn periodically from left to right.
 *
 * Use [BlendMode.SrcAtop] to overlay the drawn content - it only works on opaque pixels, so it won't be in the white space
 * Draw a ribbon square. Highlights default to white (Claude Code/mainstream shimmer approach); white will appear in light themes
 * The text pixels are brightened towards the background, creating a sweeping sheen instead of being covered with a layer of gray.
 *
 * Performance: The progress is read in the drawing phase of [drawWithContent] (`by` delegate takes the value in lambda), only redrawing, not reorganization.
 */
@Composable
internal fun Modifier.rippleHighlight(
    highlight: Color = Color.White,
    bandRatio: Float = RIPPLE_BAND_RATIO,
    periodMs: Int = RIPPLE_PERIOD_MS
): Modifier {
    val transition = rememberInfiniteTransition(label = "ripple-highlight")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = periodMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ripple-progress"
    )
    return drawWithContent {
        drawContent()
        val band = size.width * bandRatio
        // The starting point is completely moved out on the left, the end point is completely moved out on the right, and a margin of one band is left at each end to create a "pause feeling"
        val center = -band + progress * (size.width + 2 * band)
        drawRect(
            brush = Brush.linearGradient(
                // Five-level gradient: fully transparent at both ends, with a soft peak in the middle. When sweeping, it "brightens" instead of a hard-edged ribbon.
                colors = listOf(
                    Color.Transparent,
                    highlight.copy(alpha = RIPPLE_EDGE_ALPHA),
                    highlight.copy(alpha = RIPPLE_PEAK_ALPHA),
                    highlight.copy(alpha = RIPPLE_EDGE_ALPHA),
                    Color.Transparent
                ),
                start = Offset(center - band / 2f, 0f),
                end = Offset(center + band / 2f, 0f)
            ),
            blendMode = BlendMode.SrcAtop
        )
    }
}

/**
 * A text with ripple highlight (text version of [Modifier.rippleHighlight]).
 *
 * Ripples are drawn on the text's own width: the caller should not give it `weight`, otherwise the light strip will crawl over the entire allocable width.
 * It only takes a moment to scan these words (if you want to occupy the space, let the outer container occupy it).
 *
 * [highlight] Passing null means only drawing static text: when the same copy needs to switch between "idle" and "in progress",
 * Use the same component and only change this parameter (avoid writing a set of Text parameters for each branch).
 */
@Composable
internal fun RippleText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    style: TextStyle = MaterialTheme.typography.labelMedium,
    highlight: Color? = Color.White
) {
    val rippleModifier = if (highlight != null) modifier.rippleHighlight(highlight) else modifier
    Text(
        text = text,
        color = color,
        style = style,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = rippleModifier
    )
}

/**
 * Unified “What are you busy with” status line: Ripple highlight copy (+ optional three-point jump).
 *
 * The highlight only covers the copy. The three jumping points are independent animations and do not participate in the highlight (the two layers of animation will be blurred if they are stacked together).
 * The outer [modifier] (full width, fixed height) is given to the container, and the inner content is arranged to the left according to its own width.
 *
 * The semantics of screen reading are uniformly given by the bank (copywriting is the semantics), so the internal [TypingDots] turns off its own broadcast.
 */
@Composable
internal fun AgentBusyIndicator(
    label: String,
    modifier: Modifier = Modifier,
    showDots: Boolean = false,
    dotColor: Color = MaterialTheme.colorScheme.primary,
    dotSize: Dp = 6.dp
) {
    Box(modifier = modifier, contentAlignment = Alignment.CenterStart) {
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = label },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            RippleText(text = label)
            if (showDots) TypingDots(color = dotColor, dotSize = dotSize, announce = false)
        }
    }
}

/**
 * The status line when waiting for the model to respond: ripple highlight copy + three jumping points, without stroke card.
 *
 * [label] It is up to the caller to decide whether to say "thinking" or a more specific scenario (when the model is already spitting out the parameters of a certain tool call,
 * says "Editing file"), see [toolRunningLabelRes].
 */
@Composable
internal fun ThinkingBubble(label: String) {
    AgentBusyIndicator(
        label = label,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ChatStyle.toolRowMinHeight),
        showDots = true
    )
}

/** The temporary status line during context compression will not be dropped into the library. */
@Composable
internal fun CompactionProgressBubble() {
    AgentBusyIndicator(
        label = stringResource(R.string.chat_compressing_context),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ChatStyle.toolRowMinHeight),
        showDots = true
    )
}

/** Temporary status line during network retry, not dropped. The first row shows the specific error that triggered the retry (such as 429/500/Network disconnected), and the second row shows the retry progress. */
@Composable
internal fun RetryingBubble(attempt: Int, maxRetries: Int, error: RetryErrorInfo?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        if (error != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Icon(
                    FeatherIcons.AlertCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = retryErrorLabel(error),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Text(
                text = stringResource(R.string.chat_retrying, attempt, maxRetries),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
            TypingDots(color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * The temporary status line during multi-key automatic switching will not be dropped into the library. Displays that the current Key is unavailable and the N/Mth Key has been used for resend.
 *
 * Like [RetryingBubble] and [CompactionProgressBubble], it is the transient status line in the tail and follows the flat document flow:
 * There is no set of stroke cards, only icon + copy + three-point jump.
 */
@Composable
internal fun KeySwitchedBubble(newIndex: Int, total: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Icon(
            FeatherIcons.Key,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = stringResource(R.string.chat_key_switched, newIndex, total),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        TypingDots(color = MaterialTheme.colorScheme.primary)
    }
}

/** Error summary text: category copy + status code (such as "Rate Limit (429)"); only category copy when there is no status code. */
@Composable
private fun retryErrorLabel(error: RetryErrorInfo): String {
    val base = stringResource(
        when (error.kind) {
            RetryErrorKind.RATE_LIMIT -> R.string.retry_error_rate_limit
            RetryErrorKind.SERVER_OVERLOADED -> R.string.retry_error_server_overloaded
            RetryErrorKind.SERVER_ERROR -> R.string.retry_error_server
            RetryErrorKind.TIMEOUT -> R.string.retry_error_timeout
            RetryErrorKind.CONNECTION_REFUSED -> R.string.retry_error_connection_refused
            RetryErrorKind.DNS_FAILED -> R.string.retry_error_dns_failed
            RetryErrorKind.CONNECTION_RESET -> R.string.retry_error_connection_reset
            RetryErrorKind.SSL_ERROR -> R.string.retry_error_ssl
            RetryErrorKind.NETWORK -> R.string.retry_error_network
            RetryErrorKind.UNKNOWN -> R.string.retry_error_unknown
        }
    )
    val code = error.statusCode
    return if (code != null) stringResource(R.string.retry_error_with_code, base, code) else base
}

/** Streaming rendering throttling: After the text changes, delay the rendering text for this length of time before updating it to reduce the frequency of md parsing. */
private const val STREAMING_RENDER_DEBOUNCE_MS = 120L

/**
 * Throttle rendering of continuously growing streaming text: the current text is rendered immediately in the first frame, and the text changes the most each time thereafter.
 * [STREAMING_RENDER_DEBOUNCE_MS] updated once. Each delta upstream carries the complete cumulative text,
 * If there is no throttling, each token will trigger a complete md parsing (parsing is slow and rendering is lagging under long text).
 * The returned text is only used for rendering, and real-time logic such as folding determination still uses the original [text] directly.
 */
@Composable
private fun rememberThrottledStreamingText(text: String): String {
    var renderText by remember { mutableStateOf(text) }
    LaunchedEffect(text) {
        if (renderText == text) return@LaunchedEffect
        delay(STREAMING_RENDER_DEBOUNCE_MS)
        if (renderText != text) renderText = text
    }
    return renderText
}

/** Minimum typewriter display rate (characters/second): When the upstream pauses, it will still catch up at a constant speed to ensure that the end can be seen. */
private const val TYPEWRITER_MIN_RATE = 30f

/** General display rate cap (chars/sec): Ceiling when lagging within [TYPEWRITER_LAG_TARGET]. */
private const val TYPEWRITER_MAX_RATE = 220f

/** Emergency rate upper limit (characters/second) after the lag exceeds the standard: allows to break through the normal upper limit and quickly eat up the backlog. */
private const val TYPEWRITER_BURST_RATE = 1600f

/** Display rate = upstream rate × this coefficient: slightly less than 1, retaining the lag feeling of "always half a beat slower". */
private const val TYPEWRITER_FOLLOW_RATIO = 0.95f

/**
 * Allowed lag (characters): Display will fall behind at most this many characters upstream.
 *
 * Above which it is no longer subject to [TYPEWRITER_MAX_RATE]. This upper limit is the key to "don't twitch at the end"——
 * What you need to make up at the end of the upstream is always the last short paragraph, not the entire paragraph of several hundred words.
 */
private const val TYPEWRITER_LAG_TARGET = 12f

/** Chasing time constant (seconds): The lag converges according to this rhythm. The smaller the lag, the tighter the pursuit. */
private const val TYPEWRITER_SETTLE_SECONDS = 0.06f

/**
 * The target time (seconds) to complete the remaining text after the upstream ends.
 *
 * After the end, it no longer completes one frame (that is the source of "suddenly jumping to the end"), but presses "remaining ÷ the duration" to finish at a constant speed:
 * will neither teleport nor drag until the user thinks it is stuck. A common remaining amount (more than a dozen words) can be typed in about 0.2 seconds.
 */
private const val TYPEWRITER_DRAIN_SECONDS = 0.2f

/** The upper limit of the display rate in the final stage (characters/second): even if there is a lot left, it will not flash by in a flash. */
private const val TYPEWRITER_DRAIN_MAX_RATE = 400f

/** Ending hard upper limit (ms): Extreme cases (the text is replaced as a whole, the rendering cannot keep up) must also be tied within this limit. */
private const val TYPEWRITER_DRAIN_HARD_MS = 600L

/** The sliding window duration (ms) of the upstream articulation rate estimate. */
private const val TYPEWRITER_RATE_WINDOW_MS = 500L

/**
 * Typewriter rendering throttling interval (ms).
 *
 * Each snapshot = a full Markdown re-parsing + Text full text re-layout measurement (rework at the millisecond level for long replies).
 * 24ms (~42 times/second) on a 120Hz screen means heavy lifting every 3 frames, and the frame budget is systematically squeezed during streaming.
 * The typewriter is a discrete animation of "characters appearing one by one" rather than continuous motion. The human eye feels smooth at ~20fps.
 * Therefore, it is relaxed to 48ms (~21 times/second): the reactivation frequency is halved, and the look and feel is not damaged.
 */
private const val TYPEWRITER_RENDER_INTERVAL_MS = 48L

/** Truncate strings by the number of code points to avoid truncating surrogate pairs such as emoji into isolated half characters. */
private fun truncateToCodePoints(text: String, codePoints: Int): String {
    if (codePoints <= 0) return ""
    if (codePoints >= text.codePointCount(0, text.length)) return text
    var index = 0
    var count = 0
    while (index < text.length && count < codePoints) {
        index += Character.charCount(text.codePointAt(index))
        count++
    }
    return text.substring(0, index)
}

/** The upper limit of prefix sampling (characters) for the continuation criterion: only the fingerprint is saved, not the full text, to prevent large sections of streaming text from being saveable. */
private const val CONTINUITY_HEAD_CHARS = 64

/** The prefix fingerprint of the seen text, together with its length, constitutes the criterion of "same round continuation". */
internal fun streamHeadFingerprint(text: String): Int =
    text.take(CONTINUITY_HEAD_CHARS).hashCode()

/**
 * [text] Is it a continuation of the seen text of "length [seenChars], prefix fingerprint [seenHead]".
 *
 * The streaming text increases by delta prefix, and the current text in the same round must be prefixed by the seen text. After page cutting or item recycling
 * Use it to verify whether the recovered typing progress/timing starting point still belongs to the same round when remounting: if the wheel has been changed during the period, the new text will be shorter
 * If the beginning is different, it will be judged as non-continuation, and the progress and timing will start from the beginning.
 */
internal fun isStreamContinuation(text: String, seenChars: Int, seenHead: Int): Boolean {
    if (seenChars <= 0 || text.length < seenChars) return false
    return text.take(minOf(seenChars, CONTINUITY_HEAD_CHARS)).hashCode() == seenHead
}

/**
 * Typewriter single frame display rate (code points/second). [lag] = number of words reached upstream − number of words displayed, [arrivalRate] is estimated by sliding window
 * The upstream enunciation rate, [drainRate] non-empty indicates that the upstream has finished the final stage (the rest is finished at a constant speed at this constant rate).
 *
 * Take the larger of the two during the broadcast stage:
 * - Follower item = upstream rate × [TYPEWRITER_FOLLOW_RATIO] (slightly slower than upstream, retaining the "half a beat slower" look and feel);
 * - Catch-up term = lag ÷ [TYPEWRITER_SETTLE_SECONDS] (the larger the lag, the faster the chase).
 *
 * The normal upper limit [TYPEWRITER_MAX_RATE] only takes effect when the hysteresis does not exceed the standard: once the hysteresis exceeds [TYPEWRITER_LAG_TARGET]
 * is relaxed to [TYPEWRITER_BURST_RATE]. This rule is the key to "don't twitch at the end" - the old implementation locked the velocity at
 * 200 characters/second, the lag only increases when the model spits words quickly or bursts out (steady state is about 1.8×upstream rate, hundreds of words can be easily reached),
 * As soon as the upstream section ends, the whole section jumps out at once, and it looks like it suddenly twitches. Now the lag is reduced to less than a dozen words,
 * In the final stage, press [TYPEWRITER_DRAIN_SECONDS] again to finish this short section at a constant speed without teleporting.
 */
internal fun typewriterRate(lag: Float, arrivalRate: Float, drainRate: Float? = null): Float {
    if (lag <= 0f) return 0f
    if (drainRate != null) {
        return drainRate.coerceIn(TYPEWRITER_MIN_RATE, TYPEWRITER_BURST_RATE)
    }
    val followRate = arrivalRate * TYPEWRITER_FOLLOW_RATIO
    val catchUpRate = lag / TYPEWRITER_SETTLE_SECONDS
    val ceiling = if (lag > TYPEWRITER_LAG_TARGET) TYPEWRITER_BURST_RATE else TYPEWRITER_MAX_RATE
    return maxOf(followRate, catchUpRate).coerceIn(TYPEWRITER_MIN_RATE, ceiling)
}

/**
 * Ending rate (code points/second): Finish the [lag] remaining code points at a constant speed within [TYPEWRITER_DRAIN_SECONDS].
 *
 * Choose "spread the remaining amount to the target duration" instead of "fixed multiple catch-up" to ensure that the ending time is constant (about 0.2 seconds):
 * The remaining dozen or so characters can be clearly seen as typing, and the remaining several hundred characters will not be scratched one by one to the point where the user feels stuck.
 */
internal fun typewriterDrainRate(lag: Float): Float =
    (lag / TYPEWRITER_DRAIN_SECONDS).coerceIn(TYPEWRITER_MIN_RATE, TYPEWRITER_DRAIN_MAX_RATE)

/** The current rendering result of the typewriter: [text] is the text that should be rendered (the prefix of the upstream full text), and [settled] indicates whether the full text has been tied. */
internal data class TypewriterText(val text: String, val settled: Boolean)

/**
 * Rate-adaptive typewriter: The displayed text lags behind the upstream accumulated text, and the typing speed follows the model's enunciation speed.
 *
 * Each upstream delta carries the complete accumulated text, reaching the rhythm that is the model's articulation rhythm. Two progresses are maintained here:
 * Reaching progress (number of code points of [text]) and display progress (number of displayed code points). Display progress is driven by animation frames, see rate
 * [typewriterRate]: Lag is suppressed around [TYPEWRITER_LAG_TARGET] and does not accumulate.
 *
 * Render text snapshot every [TYPEWRITER_RENDER_INTERVAL_MS] (throttle instead of debounce,
 * Ensure continuous visible growth of rendering during typing), keep md parsing frequency at ~10fps; text mutation (change session/
 * Complete the current full text during a new round/retry), and then continue typing with delta.
 *
 * End of upstream ([active] becomes false) **No more one frame completion**: Press [typewriterDrainRate] for the remaining short section at a constant speed
 * Completed (about 0.2 seconds, hard upper limit [TYPEWRITER_DRAIN_HARD_MS]), during [TypewriterText.settled]
 * Keep false, and the caller will hand over the rendering of this text to the assistant message that has just been dropped (see AIChatPanel).
 * After typing, let the dropped message take over completely - users cannot see "the entire paragraph suddenly pops up", nor can they see the same paragraph of text repeated twice.
 *
 * The caller should hold this state outside the LazyColumn to avoid the tail item rolling out of the viewport and being disposed.
 * Regrouping resulted in loss of typing progress. Page cutting (chat the entire subtree out of the NavHost combination) cannot be avoided by holding the position.
 * is inherited by the internal saveable progress.
 */
@Composable
internal fun rememberTypewriterStreamingText(
    text: String,
    active: Boolean,
    /**
     * The conversation the text belongs to. When switching to another session that is outputting, the part it has produced is a fait accompli and must be directly completed and displayed——
     * The status of this function is hung at the call point. Session switching will not rebuild it. If it is not explicitly distinguished, it will be "changed" below.
     * Treat the judgment as a new round and type the content again word for word in front of the user.
     */
    sessionKey: String? = null
): TypewriterText {
    // The length of the rendered text and the prefix fingerprint are entered into saveable: After the page is cut and returned, the typing progress is continued based on this to avoid outputting
    // The main text is retyped from the beginning. When the verification fails (the wheel or session has been changed during the period), the completion will be the current full text instead of typing from the beginning:
    // The text that was seen for the first time at the moment of mounting is history to the user. Typing it again will only make people think that the model is outputting repeatedly.
    var shownChars by rememberSaveable { mutableStateOf(0) }
    var shownHead by rememberSaveable { mutableStateOf(0) }
    val restored = remember {
        if (isStreamContinuation(text, shownChars, shownHead)) text.substring(0, shownChars) else text
    }
    var shownCodePoints by remember {
        mutableStateOf(restored.codePointCount(0, restored.length).toFloat())
    }
    var renderText by remember { mutableStateOf(restored) }
    // Upstream arrival event window: (frame timestamp, accumulated code points), used to estimate the wording rate
    val arrivals = remember { ArrayDeque<Pair<Long, Int>>() }
    var lastArrivalNanos by remember { mutableStateOf(0L) }
    var lastText by remember { mutableStateOf(restored) }
    var lastSessionKey by remember { mutableStateOf(sessionKey) }
    // The rendered text and its saveable fingerprint must be updated simultaneously, otherwise the fingerprint will be used to verify another piece of text during recovery.
    val commitRender: (String) -> Unit = { snapshot ->
        renderText = snapshot
        shownChars = snapshot.length
        shownHead = streamHeadFingerprint(snapshot)
    }

    LaunchedEffect(text, active, sessionKey) {
        // The text is not a continuation of the current progress (change session/new round/retry): complete to the current full text, and then follow the subsequent delta typing.
        // cannot be reset to zero - when switching to another session that is outputting, the hundreds of words it has produced will be repeated in front of the user.
        // Session switching must be judged separately: currentSessionId and streamingText may not arrive in the same frame, and can only be judged by the prefix.
        // will miss the first frame (the text of that frame is still from the old session, no mutation can be seen).
        // This path is also taken at the beginning of the new round, but at that time text only has a few words of the first delta, and there is no visual difference between completion and retyping.
        val sessionChanged = sessionKey != lastSessionKey
        lastSessionKey = sessionKey
        if (sessionChanged || (lastText.isNotEmpty() && !text.startsWith(lastText))) {
            shownCodePoints = text.codePointCount(0, text.length).toFloat()
            commitRender(text)
            arrivals.clear()
            lastArrivalNanos = 0L
        }
        lastText = text

        // The upstream ends and enters the final stage: no more one-frame completion (that’s where “twitching at the end” comes from),
        // Type the remaining Braille characters at a constant speed. At this time, text will not change anymore, and this coroutine will not be interrupted during the closing period.
        val draining = !active
        val now = System.nanoTime()
        val codePoints = text.codePointCount(0, text.length)
        // The finishing speed is determined by the "remaining amount when entering the finishing" to ensure that the finishing duration is constant and can be completed accurately (no decimals remain)
        val drainRate = if (draining) {
            typewriterDrainRate((codePoints - shownCodePoints).coerceAtLeast(0f))
        } else {
            null
        }
        val drainDeadlineNanos = now + TYPEWRITER_DRAIN_HARD_MS * 1_000_000L
        if (!draining) {
            // Record this arrival event and clip the rate window (retain at least 2 entries in the latest WINDOW)
            if (lastArrivalNanos != 0L) {
                arrivals.addLast(now to codePoints)
                val windowNanos = TYPEWRITER_RATE_WINDOW_MS * 1_000_000L
                while (arrivals.size > 2 && now - arrivals.first().first > windowNanos) {
                    arrivals.removeFirst()
                }
            }
            lastArrivalNanos = now
        }

        // The frame driver advances the display progress and exits when it reaches the current text (when the text changes again, this coroutine is canceled and restarted)
        var lastRenderNanos = 0L
        var lastFrameNanos = 0L
        while (shownCodePoints < codePoints) {
            withFrameNanos { frameNanos ->
                if (lastFrameNanos != 0L) {
                    val dtSec = (frameNanos - lastFrameNanos) / 1_000_000_000f
                    // It is only necessary to estimate the upstream rate during the broadcast stage: the upstream has stopped moving during the closing stage.
                    var arrivalRate = 0f
                    if (!draining) {
                        val oldest = arrivals.firstOrNull()
                        if (arrivals.size >= 2 && oldest != null) {
                            val spanSec = (frameNanos - oldest.first) / 1_000_000_000f
                            if (spanSec > 0f) {
                                arrivalRate = (arrivals.last().second - oldest.second) / spanSec
                            }
                        }
                    }
                    val rate = typewriterRate(
                        lag = codePoints - shownCodePoints,
                        arrivalRate = arrivalRate,
                        drainRate = drainRate
                    )
                    shownCodePoints = (shownCodePoints + rate * dtSec)
                        .coerceAtMost(codePoints.toFloat())
                }
                lastFrameNanos = frameNanos

                // Ending hard upper limit: extreme cases (the text is completely replaced, the rendering cannot keep up) must also be tied within this,
                // Otherwise, the tail will always hang in the untied state, and the drop-out message will never wait for the handover.
                if (draining && frameNanos >= drainDeadlineNanos) {
                    shownCodePoints = codePoints.toFloat()
                }

                // Rendering throttling: Snapshot the current display progress at the interval; force rendering of the complete text at the moment of equalization
                val intervalNanos = TYPEWRITER_RENDER_INTERVAL_MS * 1_000_000L
                if (frameNanos - lastRenderNanos >= intervalNanos || shownCodePoints >= codePoints) {
                    val snapshot = truncateToCodePoints(text, shownCodePoints.toInt())
                    if (snapshot != renderText) {
                        lastRenderNanos = frameNanos
                        commitRender(snapshot)
                    }
                }
            }
        }
        // Ensure that the complete text is rendered after tying (while shownCodePoints is available when exiting)
        if (renderText != text) commitRender(text)
    }
    // settled is directly given by "whether the rendered text is equal to the upstream full text": during the closing period, the caller determines the rendering ownership accordingly.
    return TypewriterText(text = renderText, settled = renderText == text)
}

/**
 * Real-time bubbles when the model is speaking in a streaming manner: left-aligned, the same style as the assistant bubbles.
 * A dot with three ticks at the end means it is still being generated. After the round, Luoku's assistant Bubble takes over.
 *
 * The streaming stage is rendered with a typewriter effect (the typing progress is handled by the caller
 * [rememberTypewriterStreamingText] driver, see [AIChatPanel]), the typing speed depends on the model's enunciation
 * Speed adaptive, automatically completes the complete text when the upstream ends, and seamlessly connects with the drop-out message.
 */
@Composable
internal fun StreamingBubble(
    text: String,
    cache: MarkdownRenderCache? = null,
    /** Streaming in progress (typewriter is not tied): MarkdownContent parsing is incrementally throttled, and intermediate snapshots are not written to the cache. */
    streaming: Boolean = false
) {
    val renderText = text
    // It is the same as the main text of the Drop Library Assistant: no container is used, it is laid directly on the background color of the page, and the "Generating" dot is hung at the bottom.
    Column(modifier = Modifier.fillMaxWidth()) {
        MarkdownContent(
            text = renderText,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth(),
            cache = cache,
            streaming = streaming
        )
        Spacer(Modifier.height(Spacing.xs))
        TypingDots(color = MaterialTheme.colorScheme.primary, dotSize = 5.dp)
    }
}

/**
 * Collapse the line of thinking content displayed in the line: take the **last line** while the thinking is in progress (scroll quickly along with what the model is writing),
 * After thinking, take the **first line** (the content has been determined and fixed into one sentence for preview).
 *
 * The caller renders as a single line + ellipsis, so here the Markdown mark (title, list, quote) at the beginning of the line and the closing mark at the end of the line are
 * marks (bold, inline code) are cleared together to avoid source code marks such as `##` / `**` being exposed in the folded line; if the entire line is still too long
 * Leave it to ellipsis truncation. If there is no visible content, an empty string is returned, and the caller falls back to the "thought process" copywriting.
 */
internal fun reasoningPreviewLine(raw: String, live: Boolean): String {
    val line = if (live) {
        // Go back from the end, skipping whitespace and newlines, and cut out the last line. Not the entire string trimEnd(): This function runs every frame in streaming thinking.
        // The entire string of long-thought text is a waste of copying.
        var end = raw.length
        while (end > 0 && raw[end - 1].isWhitespace()) end--
        var start = end
        while (start > 0 && raw[start - 1] != '\n') start--
        raw.substring(start, end)
    } else {
        raw.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
    }
    // Spaces and Markdown symbols appear alternately at both ends (`- **Main points**`, `## title`). Put them in the same collection and peel them off at once.
    return line.trim(*REASONING_PREVIEW_MARKERS)
}

/** Characters to be stripped off at both ends of the collapsed line preview: whitespace + Markdown tokens (title `#`, list `-` `+` `*`, quote `>`, bold and inline code `*` `` ` ``). */
private val REASONING_PREVIEW_MARKERS = charArrayOf(' ', '\t', '#', '*', '-', '>', '`', '+')

/** Think about the maximum height of the expanded window: scroll within the window after exceeding it, instead of infinitely raising the height and dragging away the entire page for scrolling. */
private val ReasoningWindowMaxHeight = 300.dp

/** Consider the height of the fade mask at the bottom of the window (shown only if the content can continue to scroll down). */
private val ReasoningWindowFadeHeight = 28.dp

/**
 * Thinking process folded lines: left-aligned, light-colored, and distinguished from formal replies. **Collapsed by default**, click this line to expand/collapse at any time.
 *
 * The collapsed state only occupies one line: thinking icon at the beginning of the line + one line of content preview (see [reasoningPreviewLine], super-wide ellipsis truncation);
 * Change the expanded state to complete text (Markdown rendering). There is no intermediate state between the two states of "showing the tail lines".
 *
 * [live] means that thinking is still in progress: the preview of the collapsed row takes the last row and scrolls with the content. You can see what the model is thinking without expanding it;
 * After thinking, the preview is fixed to the first line.
 */
@Composable
internal fun ReasoningBubble(
    text: String,
    cache: MarkdownRenderCache? = null,
    showTimer: Boolean = false,
    /** The total time taken to complete thinking (milliseconds). When non-empty and greater than 0, the folded line copy displays the exact time taken. */
    durationMs: Long? = null,
    timerStartMs: Long? = null,
    /** The text has been driven by an external typewriter (streaming tail scene), skipping internal anti-shake and rendering directly. */
    preRendered: Boolean = false,
    /** Think about the session: restart the time when switching sessions, otherwise the starting point of the previous session will be used to calculate the ridiculous duration. */
    sessionKey: String? = null,
    /** Thoughts still in progress: Preview of collapsed rows takes the last row (follows the scroll), see KDoc above. */
    live: Boolean = false,
    /** External override of expanded state (host persistence, see [AIAgentViewModel.reasoningExpansionOverrides]); null = use internal state. */
    expandedOverride: Boolean? = null,
    /** When manually expanded/collapsed, new status is returned and persisted by the upper layer. */
    onExpandedChange: ((Boolean) -> Unit)? = null
) {
    var localExpanded by remember { mutableStateOf(false) }
    val expanded = expandedOverride ?: localExpanded
    val toggleExpanded: (Boolean) -> Unit = { next ->
        if (onExpandedChange != null) onExpandedChange(next) else localExpanded = next
    }
    // Store absolute start timestamp instead of accumulation
    // The number of milliseconds. The real duration will still be displayed after the page is returned or the bubble rolls out of the viewport and is remounted; the start stamp together with the length of the visible text is the same as
    // The fingerprints are saved together. If the text is not a continuation of the same round (the round has changed during the period), the time will be reset when restoring.
    var timerStartMillis by rememberSaveable { mutableStateOf(0L) }
    var timerSeenChars by rememberSaveable { mutableStateOf(0) }
    var timerSeenHead by rememberSaveable { mutableStateOf(0) }
    var elapsedMillis by remember { mutableStateOf(0L) }
    val latestText by rememberUpdatedState(text)
    LaunchedEffect(showTimer, live, sessionKey, timerStartMs) {
        if (!showTimer || !live) return@LaunchedEffect
        if (timerStartMs != null) {
            timerStartMillis = timerStartMs
        } else if (!isStreamContinuation(latestText, timerSeenChars, timerSeenHead)) {
            timerStartMillis = System.currentTimeMillis()
        }
        while (true) {
            elapsedMillis = (System.currentTimeMillis() - timerStartMillis).coerceAtLeast(0L)
            timerSeenChars = latestText.length
            timerSeenHead = streamHeadFingerprint(latestText)
            delay(100)
        }
    }
    // Expand the throttling text for rendering (reduce the md parsing frequency when thinking in a streaming manner); when preRendered, the external rendering text is given according to the rhythm of a typewriter.
    val renderText = if (preRendered) text else rememberThrottledStreamingText(text)
    val effectiveDurationMs = durationMs?.takeIf { it > 0 } ?: elapsedMillis.takeIf { it > 0 }
    val formattedDuration = remember(effectiveDurationMs, live) {
        effectiveDurationMs?.let { ms ->
            val sec = (ms / 1000.0).coerceAtLeast(0.1)
            String.format(java.util.Locale.US, "%.1f", sec)
        }
    }
    // Folding line copy: real-time time consumption is displayed while in progress, and total time consumption is displayed after completion (only "Thinking Complete" is displayed when time-consuming data is not available).
    val label = when {
        live -> {
            val secText = formattedDuration ?: "0.1"
            stringResource(R.string.chat_thinking_running_time, secText)
        }
        formattedDuration != null -> stringResource(R.string.chat_thinking_done_time, formattedDuration)
        else -> stringResource(R.string.chat_thinking_done)
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 28.dp)
                .clickable { toggleExpanded(!expanded) },
            verticalAlignment = Alignment.CenterVertically
        ) {
            // One small glyph carries the whole affordance: a slim brain while the thought is folded,
            // the collapse chevron once the text is open. The swap cross-fades so the row never jumps.
            AnimatedContent(
                targetState = expanded,
                transitionSpec = {
                    (fadeIn(tween(160)) + scaleIn(initialScale = 0.75f)) togetherWith
                        (fadeOut(tween(120)) + scaleOut(targetScale = 0.75f))
                },
                label = "reasoningGlyph"
            ) { open ->
                if (open) {
                    Icon(
                        imageVector = FeatherIcons.ChevronUp,
                        contentDescription = stringResource(R.string.common_collapse),
                        tint = Brand.IconGray,
                        modifier = Modifier.size(ChatStyle.rowIconSize)
                    )
                } else {
                    ThinkingGlyph(tint = Brand.IconGray, iconSize = ChatStyle.rowIconSize)
                }
            }
            Spacer(Modifier.width(Spacing.sm))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
        ) {
            // Indent the open text so it sits clearly under the thought row, the same way the expanded
            // content of a tool group is inset from its header.
            Column(modifier = Modifier.padding(start = Spacing.md)) {
                Spacer(Modifier.height(Spacing.xs))
                val scrollState = rememberScrollState()
                val fadeColor = MaterialTheme.colorScheme.background
                Box(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MarkdownContent(
                        text = renderText,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        cache = cache,
                        compact = true,
                        // Parsing throttling during streaming thinking (external typewriter advances text) + intermediate snapshots do not write cache
                        streaming = live && preRendered,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = ReasoningWindowMaxHeight)
                            .nestedScroll(rememberBoundNestedScrollConnection(scrollState))
                            .verticalScroll(scrollState)
                            .pointerInput(text) {
                                detectTapGestures(
                                    onDoubleTap = { toggleExpanded(false) }
                                )
                            }
                    )
                    // The bottom fades out: Only when it can continue to scroll down will it cover a layer, prompting "There is still content below"
                    if (scrollState.canScrollForward) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .height(ReasoningWindowFadeHeight)
                                .background(Brush.verticalGradient(listOf(Color.Transparent, fadeColor)))
                        )
                    }
                }
            }
        }
    }
}

/**
 * Three looping dots: a universal "typing/generating" indicator that replaces the spinner.
 * The three points bounce up and down in sequence with a fixed phase difference, forming a wave-like rhythm.
 *
 * Performance optimization: Use graphicsLayer { translationY } instead of offset(y), and the animation value changes in the draw stage
 * Process without triggering compose/recompose, eliminating the overhead of infinite animations causing the parent layout to be reorganized every frame.
 * The container height is fixed to prevent layout fluctuations from being passed to LazyColumn.
 */
@Composable
internal fun TypingDots(
    color: Color,
    dotSize: androidx.compose.ui.unit.Dp = 6.dp,
    /** Whether to separately broadcast "Generating" to screen readers: When embedded in [AgentBusyIndicator], it will be uniformly broadcast by the outer status line. */
    announce: Boolean = true
) {
    val transition = rememberInfiniteTransition(label = "typing-dots")
    val label = stringResource(R.string.chat_status_generating)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // Gives screen reading a semantic meaning: the three jumping dots are completely invisible to TalkBack.
        modifier = Modifier
            .height(dotSize + 10.dp)
            .then(
                if (announce) Modifier.semantics { contentDescription = label } else Modifier
            )
    ) {
        repeat(3) { index ->
            val offsetY by transition.animateFloat(
                initialValue = 0f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    animation = keyframes {
                        durationMillis = 900
                        0f at 0
                        -5f at 180
                        0f at 360
                        0f at 900
                    },
                    repeatMode = RepeatMode.Restart,
                    initialStartOffset = StartOffset(index * 150)
                ),
                label = "dot-$index"
            )
            Box(
                modifier = Modifier
                    .graphicsLayer { translationY = offsetY }
                    .size(dotSize)
                    .clip(CircleShape)
                    .background(color)
            )
            if (index < 2) Spacer(Modifier.width(4.dp))
        }
    }
}
