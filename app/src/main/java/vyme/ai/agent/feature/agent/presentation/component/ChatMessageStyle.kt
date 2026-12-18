package vyme.ai.agent.feature.agent.presentation.component

import android.content.ClipData
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.Spacing
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.Copy
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Common dimensions and color palette for message areas (DSH flat document flow style).
 *
 * Design baseline: The entire dialogue area is no longer stacked with "one stroke card for each paragraph of text", but a **one-page document**——
 * The assistant text is laid directly on the page background, the user message is a light-colored pill, and the tool call is a flat line with a 1px thin line.
 * Only "content blocks" such as code/differences rise up and become white background cards with strokes.
 *
 * All colors are taken from the semantic slots of the current theme (not hard-coded hex), so there are four sets of presets + dark mode + Monet color selection
 * can automatically adapt; the color scale relationship under dark colors is obtained by superimposing `copy(alpha)` on the subject surface, which is isomorphic with light colors.
 */
internal object ChatStyle {
    /** Thin line/stroke width: the only means of separation in flat style. */
    val hairline = 1.dp

    /** User Pill Rounded Corners. */
    val bubbleCorner = 14.dp

    /** User message bubble corner (big, soft pill). */
    val userBubbleCorner = 26.dp

    /** Code card/difference card with rounded corners. */
    val cardCorner = 10.dp

    /** Inline small panels (commands, results) have rounded corners. */
    val panelCorner = 8.dp

    // ——— Pre-built shared Shape ———
    // In the combination period, RoundedCornerShape(...) creates a new CornerBasedShape (containing 4
    // CornerSize). It can be seen during fast fling that items are repeatedly reorganized, accumulating into thousands of allocations per second → heap sawtooth → GC pauses
    // Dropped frames. These rounded corners are compile-time constants. Shape itself is immutable and stateless, and can be shared globally safely.
    val bubbleShape = RoundedCornerShape(bubbleCorner)
    val userBubbleShape = RoundedCornerShape(userBubbleCorner)
    val cardShape = RoundedCornerShape(cardCorner)
    val panelShape = RoundedCornerShape(panelCorner)

    /** Minimum height of the tool row: ensure that the fingertips can be clicked and the layout is compact and not loose. */
    val toolRowMinHeight = 48.dp

    /** Code card head height. */
    val codeHeaderHeight = 36.dp

    /** Line header icon format: The thinking row/tool ​​row/tool ​​grouping header share the same grid width, so the icons and subsequent text in the three rows will be aligned left and right. */
    val rowIconSize = 16.dp
}

/** User message background color: The light theme is the theme container color (the default blue is the light blue in the reference picture), and it automatically becomes darker under the dark theme. */
@Composable
internal fun chatUserBubbleColor(): Color = MaterialTheme.colorScheme.primaryContainer

/** User message text: The dark text pressed on the light pill is no longer highlighted in white. */
@Composable
internal fun chatUserBubbleTextColor(): Color = MaterialTheme.colorScheme.onPrimaryContainer

/** 1px thin line: the only grouping method in flat style. */
@Composable
internal fun chatHairlineColor(): Color = MaterialTheme.colorScheme.outlineVariant

/** Weak panel background color (tool results, code area bottom): close to `#F9FAFB` in light color. */
@Composable
internal fun chatMutedSurfaceColor(): Color =
    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)

/** Content card background color (difference/code card): The light color is white background + thin lines, and the dark color drops one level to become "paper surface". */
@Composable
internal fun chatCardSurfaceColor(): Color = MaterialTheme.colorScheme.surface

/** A thin 1px horizontal line that fills the available width. */
@Composable
internal fun ChatHairline(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(ChatStyle.hairline)
            .background(chatHairlineColor())
    )
}

/** The time/token/time-consuming small print below the message is in unified 12sp weakened gray. */
@Composable
internal fun ChatMetaText(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 1
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = AppFonts.Mono),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

private val CHAT_CLOCK_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** The timestamp below the bubble (e.g. `17:55`). */
internal fun formatClockTime(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(CHAT_CLOCK_FORMATTER)

/**
 * "Think" glyph: vector atom/think icon (aligned with user reference image).
 * The resource is loaded into R.drawable.ic_thinking, the color follows the theme color tint given by the caller, and is scaled to the specified size.
 */
@Composable
internal fun ThinkingGlyph(
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    iconSize: Dp = 16.dp
) {
    Icon(
        painter = painterResource(R.drawable.ic_thinking),
        contentDescription = null,
        tint = tint,
        modifier = modifier.size(iconSize)
    )
}

/**
 * Content card: white background + 1px thin line + optional header (title + copy) and footer statistics.
 *
 * Refer to the block below "Write .dsh-write-test.txt" in the picture: put the file path and "Copy" in the header line.
 * The main text is a fixed-width code/difference, and the footer gives `+3 −0 · 1 files` this kind of summary.
 */
@Composable
internal fun ChatCodeCard(
    title: String?,
    copyText: String?,
    modifier: Modifier = Modifier,
    footer: String? = null,
    content: @Composable () -> Unit
) {
    val shape = ChatStyle.cardShape
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(chatCardSurfaceColor())
            .border(ChatStyle.hairline, chatHairlineColor(), shape)
    ) {
        if (!title.isNullOrBlank() || !copyText.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = ChatStyle.codeHeaderHeight)
                    .padding(start = Spacing.sm, end = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title.orEmpty(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = AppFonts.Mono
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (!copyText.isNullOrBlank()) {
                    ChatCopyAction(copyText = copyText)
                }
            }
            ChatHairline()
        }
        content()
        if (!footer.isNullOrBlank()) {
            ChatHairline()
            Text(
                text = footer,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = AppFonts.Interface),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs)
            )
        }
    }
}

/** Inline fixed-width small panel: secondary content blocks such as tool "command" and "result" that do not require copy buttons. */
@Composable
internal fun ChatMonoPanel(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier
            .fillMaxWidth()
            .clip(ChatStyle.panelShape)
            .background(chatMutedSurfaceColor())
            .padding(horizontal = Spacing.sm, vertical = Spacing.sm)
    ) {
        content()
    }
}

/**
 * Finger dragging is allowed to relay the outer layer at the boundary; the inertia after letting go must not cross the inner window.
 */
@Composable
internal fun rememberBoundNestedScrollConnection(scrollState: ScrollState): NestedScrollConnection {
    return remember(scrollState) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset = if (source == NestedScrollSource.SideEffect) Offset(0f, available.y) else Offset.Zero

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                Velocity(0f, available.y)
        }
    }
}

/** Compatible with old reference backends. */
internal val InnerScrollConsumeRemainder = object : NestedScrollConnection {
    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = available
}

/**
 * The "Copy" text button at the head of the card: After clicking, it will briefly change to "Copied".
 *
 * The height is 32dp (the hit area after including inner margin is about 36dp): This is a secondary action in a very dense message area.
 * staggers the level with the 40dp main hit area of the tool row to prevent the entire screen from being filled with 44dp large buttons.
 */
@Composable
internal fun ChatCopyAction(
    copyText: String,
    modifier: Modifier = Modifier,
    label: String = stringResource(R.string.chat_copy)
) {
    var copied by remember(copyText) { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Row(
        modifier = modifier
            .clip(ChatStyle.panelShape)
            .clickable {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("chat-copy", copyText)))
                    copied = true
                }
            }
            .heightIn(min = 32.dp)
            .padding(horizontal = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Icon(
            imageVector = if (copied) FeatherIcons.Check else FeatherIcons.Copy,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(12.dp)
        )
        Text(
            text = if (copied) stringResource(R.string.chat_copied) else label,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = AppFonts.Interface),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (copied) {
        LaunchedEffect(copied) {
            delay(1500)
            copied = false
        }
    }
}
