package vyme.ai.agent.feature.agent.presentation.component

import android.content.ClipData
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.Brand
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.theme.semanticColors
import vyme.ai.agent.core.ui.ChevronRotationStyle
import vyme.ai.agent.core.ui.ContentWidth
import vyme.ai.agent.core.ui.ExpandableChevronIcon
import vyme.ai.agent.feature.agent.presentation.AgentUIMessage
import vyme.ai.agent.feature.agent.presentation.hasVisibleContent
import vyme.ai.agent.feature.agent.presentation.MessageRole
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.ChevronUp
import compose.icons.feathericons.Clock
import compose.icons.feathericons.Copy
import compose.icons.feathericons.Database
import compose.icons.feathericons.MoreHorizontal
import compose.icons.feathericons.RotateCcw
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Tool card entry duration (ms) and floating point: move it down slightly and then fade it in place. Only the draw layer is used without affecting the layout. */
private const val MESSAGE_ENTRY_ANIM_MS = 260
private val MESSAGE_ENTRY_RISE = 10.dp

/** Lines a user bubble shows before it collapses behind a fade + "Show more". */
private const val USER_BUBBLE_COLLAPSED_LINES = 8
private val USER_BUBBLE_FADE_HEIGHT = 40.dp

/** Ignore list scrolling this long (ms) after the actions were revealed, so layout growth can't hide them. */
private const val ACTIONS_SCROLL_GRACE_MS = 600L

/** Scroll state of the chat list, provided by AIChatPanel. User bubbles use it to slide their action row away. */
internal val LocalChatListScrolling = compositionLocalOf<State<Boolean>?> { null }

/** The division result of a round of tasks: starting point of the round + all assistant messages in the round (n steps in 1 round) + the one at the end of the round. */
private data class AgentTurn(
    val startMillis: Long,
    val assistantMessages: List<AgentUIMessage>,
    val endMessage: AgentUIMessage
)

/**
 * Total tokens in a round: sum of input/output/cache hits at each step (each LLM call) in the round.
 * and [computeTaskDurations] are hung under the assistant message at the end of the round, see [computeTurnUsage].
 */
internal data class TurnUsage(
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedInputTokens: Int = 0
)

/**
 * Cut the message into rounds by pressing "User Message → Before Next User Message".
 *
 * End of round determination: The first message thereafter is a user message, or it is the last item in the list and the round has ended ([lastTurnFinished],
 * is given by whether the agent is idle). The last round that is still being generated is not counted - the time and usage will not be established until the current round is completed.
 *
 * The anchor/summary inserted by context compression falls within the round (compression occurs before the request). If it participates in the division, the round starting point will be counted to the compression
 * is time-sensitive, so it is eliminated first.
 */
private fun splitTurns(messages: List<AgentUIMessage>, lastTurnFinished: Boolean): List<AgentTurn> {
    val turnMessages = messages.filter {
        !it.isCompactionMarker && !it.isContextSummary && !it.isCompactionFailure
    }
    if (turnMessages.isEmpty()) return emptyList()
    val turns = mutableListOf<AgentTurn>()
    var turnStart: Long? = null
    var assistants = mutableListOf<AgentUIMessage>()
    turnMessages.forEachIndexed { index, message ->
        when (message.role) {
            MessageRole.USER -> {
                turnStart = message.timestamp
                assistants = mutableListOf()
            }
            MessageRole.ASSISTANT -> {
                val start = turnStart ?: return@forEachIndexed
                assistants += message
                val isTurnEnd = if (index == turnMessages.lastIndex) {
                    lastTurnFinished
                } else {
                    turnMessages[index + 1].role == MessageRole.USER
                }
                if (isTurnEnd) {
                    turns += AgentTurn(start, assistants.toList(), message)
                    assistants = mutableListOf()
                }
            }
            MessageRole.TOOL -> Unit
        }
    }
    return turns
}

/**
 * The total time spent on each round of tasks (milliseconds): the time when the assistant message is dropped at the end of the round − the time when the user message is sent in this round, that is, when the user presses Send
 * The wall clock time until the current AI round ends (including the time for tool execution and waiting for user authorization). Return "message id → time taken",
 * Only the assistant message at the end of the round has an entry.
 */
internal fun computeTaskDurations(
    messages: List<AgentUIMessage>,
    lastTurnFinished: Boolean
): Map<String, Long> = splitTurns(messages, lastTurnFinished)
    .filter { it.endMessage.timestamp > it.startMillis }
    .associate { it.endMessage.id to (it.endMessage.timestamp - it.startMillis) }

/**
 * Total token of each round of tasks: sum of input/output/cache hits of **all steps** in the round, return "message id → [TurnUsage]",
 * Likewise, only the assistant message at the end of the round has an entry.
 *
 * The caliber is "how much did it cost in total in this round", not "how much did it cost in this step": the model may be adjusted n times (tool cycle) in one round,
 * Displaying step by step will break the cost of a task into pieces, and the numbers of intermediate steps will not be meaningful to the user.
 */
internal fun computeTurnUsage(
    messages: List<AgentUIMessage>,
    lastTurnFinished: Boolean
): Map<String, TurnUsage> = splitTurns(messages, lastTurnFinished).associate { turn ->
    turn.endMessage.id to TurnUsage(
        inputTokens = turn.assistantMessages.sumOf { it.inputTokens },
        outputTokens = turn.assistantMessages.sumOf { it.outputTokens },
        cachedInputTokens = turn.assistantMessages.sumOf { it.cachedInputTokens }
    )
}

/** Task time-consuming formatting: less than 1 minute displays `12s`, less than 1 hour displays `2:05`, and longer displays `1:02:05`. */
internal fun formatTaskDuration(millis: Long): String {
    val totalSeconds = ((millis + 500) / 1000).coerceAtLeast(1)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    val paddedSeconds = seconds.toString().padStart(2, '0')
    return when {
        hours > 0 -> "$hours:${minutes.toString().padStart(2, '0')}:$paddedSeconds"
        minutes > 0 -> "$minutes:$paddedSeconds"
        else -> "${seconds}s"
    }
}

/**
 * The cache hit rate of a single message: the input that hits the cache/total input (inputTokens includes the cache hit part), which is the same as the Token statistics on the settings page.
 * If there is no input statistics or the cache is not hit this time, null will be returned (no placeholder is used to avoid misrepresenting "the channel does not report cache data" as a 0% hit).
 */
internal fun formatCacheHitRate(inputTokens: Int, cachedInputTokens: Int): String? {
    if (inputTokens <= 0 || cachedInputTokens <= 0) return null
    val rate = (cachedInputTokens * 100.0 / inputTokens).coerceAtMost(100.0)
    return "${rate.roundToInt()}%"
}

@Composable
internal fun AgentMessageItem(
    message: AgentUIMessage,
    /** Is it the latest message in the entire session (only it has "Copy/More"). User messages are not subject to this restriction: each message is permanent
     *  In this row of buttons, you can copy or rewind your own words at any time; the assistant message only displays the latest one to avoid historical replies being filled up.
     *  Repeat button to cut the chat history into pieces. Timestamps, usage, and time-consuming are information and are not controlled by it.*/
    showActions: Boolean = false,
    liveOutput: String? = null,
    markdownCache: MarkdownRenderCache? = null,
    onRewindClick: ((String) -> Unit)? = null,
    onMoreClick: ((AgentUIMessage) -> Unit)? = null,
    onToolToggle: (() -> Unit)? = null,
    /** Persistence override of tool row expanded state (null = not manually switched yet, default according to content type); see [ToolMessageBody]. */
    toolExpandedOverride: Boolean? = null,
    /** When the tool line is manually expanded/collapsed, the new status is returned, which is persisted by the upper layer. */
    onToolExpandedChange: ((Boolean) -> Unit)? = null,
    /** The outer inner margin of the content of this item: the indentation is passed in by [AIChatPanel] when the tool calls the group expansion, which is used to distinguish levels. */
    contentPadding: PaddingValues = PaddingValues(0.dp),
    /** Total task time of this round (ms): only the assistant message at the end of the round is not empty, see [computeTaskDurations]. */
    taskDurationMs: Long? = null,
    /** Total tokens of this round of tasks (sum of n steps in 1 round): only the assistant message at the end of the round is not empty, see [computeTurnUsage]. */
    turnUsage: TurnUsage? = null,
    /** New message entry animation delay (ms): null means historical messages are displayed directly; when non-null, the first combination is delayed and then fades in and expanded. */
    entryDelayMs: Long? = null,
    /** Long message segmented rendering: When it is non-null, the body MarkdownContent will only render the segment.
     *  The bubbles between the blocks are seamlessly connected (the first block has reflections, the last block has operation lines and bottom rounded corners), and the copy button still copies the entire message.content.*/
    contentSlice: String? = null,
    /** Whether it is the first block of blocks (rendering block, top rounded corners); non-blocked messages are always true. */
    isChunkHeader: Boolean = true,
    /** Whether to render the thinking block that comes with this message. The default is true; when the whole round of folding is used to extract thinking into independent process items, false is passed to avoid duplication. */
    reasoningVisible: Boolean = true,
    /** Time spent in thinking process (ms): The actual time spent in thinking recorded by the upper level. */
    reasoningDurationMs: Long? = null,
    /** Whether it is the last block of the block (rendering operation line, bottom rounded corner, and the distance from the next list item); the non-blocked message is always true. */
    isChunkFooter: Boolean = true,
) {
    if (message.isCompactionMarker) {
        // Compressed internal anchors no longer render dividers: Summary cards have provided compression feedback to avoid duplication with cards.
        return
    }

    if (message.isContextSummary) {
        Box(Modifier.padding(horizontal = Spacing.lg)) { CompactionSummaryCard(message, markdownCache) }
        return
    }

    if (message.isCompactionFailure) {
        Box(Modifier.padding(horizontal = Spacing.lg)) { CompactionFailureCard(message) }
        return
    }

    if (message.isBackgroundNotification) {
        Box(Modifier.padding(horizontal = Spacing.lg)) { BackgroundNotificationBar(message) }
        return
    }

    val hasReasoning = message.role == MessageRole.ASSISTANT && !message.reasoning.isNullOrEmpty()
    val hasContent = message.content.hasVisibleContent()
    val hasAttachments = message.attachments.isNotEmpty()
    // Pictures directly output from the model are stored as attachments. Pure picture messages do not have text or reflections and must be displayed as well (cannot be returned in advance).
    if (message.role == MessageRole.ASSISTANT && !hasContent && !hasReasoning && !hasAttachments) return

    val isUser = message.role == MessageRole.USER
    // Chunked messages: Only one paragraph spacing is left between blocks, and it is still visually a continuous piece of text (DSH flat documents no longer have stroked seams).
    val chunked = contentSlice != null
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    // The user bubble is expanded along with the text, up to the same width as the AI ​​bubble (message column width - padding on both sides of the list).
    // The message bar under the large screen has been limited in width and centered, and the upper limit of the bubble has been narrowed accordingly, and the entire screen width can no longer be counted.
    val maxUserBubbleWidth = remember(screenWidthDp) {
        minOf(screenWidthDp.dp, ContentWidth.readable) - Spacing.lg * 2
    }
    var copied by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val copyScope = rememberCoroutineScope()

    // User bubbles keep their action row hidden until tapped; it slides away again when the list scrolls.
    var actionsRevealed by remember(message.id) { mutableStateOf(false) }
    var bubbleExpanded by remember(message.id) { mutableStateOf(false) }
    var bubbleOverflows by remember(message.id, message.content) { mutableStateOf(false) }
    val revealedAt = remember(message.id) { longArrayOf(0L) }
    val listScrolling = LocalChatListScrolling.current
    if (isUser && listScrolling != null) {
        LaunchedEffect(listScrolling) {
            snapshotFlow { listScrolling.value }.collect { scrolling ->
                if (scrolling && System.currentTimeMillis() - revealedAt[0] > ACTIONS_SCROLL_GRACE_MS) {
                    actionsRevealed = false
                }
            }
        }
    }

    // Tool card entry: only the newly added messages during this browsing period are played (entryDelayMs is not empty),
    // History, page switching and return, item recycling and remounting are all displayed directly (who should enter is determined by MessageEntryScheduler).
    // Only alpha and translationY are changed when entering the market (effective in the draw stage), and the height of the card is in place from the frame of insertion:
    // If AnimatedVisibility is used, the cards that have not been entered will not occupy any space at all. Each card entering will cause the list height to jump once.
    // Superimposed with the scrollToItem following the bottom is a series of jitters - and that is what this animation is supposed to eliminate.
    // Now the height of the list only changes once when the message is inserted, and then the entire animation does not touch the layout.
    var entered by rememberSaveable(message.id) { mutableStateOf(entryDelayMs == null) }
    LaunchedEffect(message.id) {
        if (entered) return@LaunchedEffect
        val delayMs = entryDelayMs ?: return@LaunchedEffect
        if (delayMs > 0) delay(delayMs)
        entered = true
    }
    val entryProgress by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(durationMillis = MESSAGE_ENTRY_ANIM_MS, easing = LinearOutSlowInEasing),
        label = "tool-entry"
    )

    // The super-long assistant message is split into multiple bounded items (blocks) for rendering by AIChatPanel, and no height-limited internal scrolling is performed here;
    // Each block is treated as a section of an ordinary message: the text is rendered in blocks, thoughts are only in the first block, and action lines are only in the last block.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // Hierarchical indentation of group members (see contentPadding annotation): Added to the outermost layer, the separate thin line that comes with the card and
            // The "Command/Result" panel has been retracted, and the group header will not appear to be flush with the starting position of the member row.
            // Tool rows span the full width (edge-to-edge ripple) and pad their own content; everything else gets the side margin here.
            .padding(if (message.role == MessageRole.TOOL) PaddingValues(0.dp) else contentPadding)
            .padding(horizontal = if (message.role == MessageRole.TOOL) 0.dp else Spacing.lg)
            // LazyColumn is no longer unified spacedBy: the last block (or non-blocked message) comes with its own spacing from the next item.
            // The adjacent blocks are seamlessly connected with zero spacing, and the entire long reply is still a continuous segment in appearance.
            // The flat document flows down and there are no bubble borders between the main text, and the "rounds" are clearly defined in a compact arrangement.
            .padding(bottom = if (isChunkFooter) Spacing.sm else 0.dp),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        if (hasReasoning && isChunkHeader && reasoningVisible) {
            // Thinking is closed by default: the folded line only occupies one line (the first line of thinking is displayed), you have to click to open it manually to read the full text
            ReasoningBubble(
                text = message.reasoning.orEmpty(),
                cache = markdownCache,
                durationMs = reasoningDurationMs
            )
        }
        if (hasContent || hasAttachments || message.role != MessageRole.ASSISTANT) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                // Assistant messages are aligned left and user messages are aligned right
                horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
            ) {
                if (hasContent || message.role == MessageRole.TOOL) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (message.role == MessageRole.TOOL) {
                            // The tool bar comes with 1px thin line and status icon; here it is only responsible for the entrance animation (only the draw layer is changed, the layout is not changed)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        alpha = entryProgress
                                        translationY = (1f - entryProgress) * MESSAGE_ENTRY_RISE.toPx()
                                    }
                            ) {
                                ToolMessageBody(
                                    message = message,
                                    liveOutput = liveOutput,
                                    expandedOverride = toolExpandedOverride,
                                    onExpandedChange = onToolExpandedChange,
                                    onToggle = onToolToggle,
                                    startInset = contentPadding.calculateStartPadding(androidx.compose.ui.platform.LocalLayoutDirection.current)
                                )
                            }
                        } else if (isUser) {
                            UserMessageBubble(
                                text = message.content,
                                maxWidth = maxUserBubbleWidth,
                                expanded = bubbleExpanded,
                                onExpandedChange = { bubbleExpanded = it },
                                overflowing = bubbleOverflows,
                                onOverflow = { bubbleOverflows = true },
                                onClick = {
                                    revealedAt[0] = System.currentTimeMillis()
                                    actionsRevealed = !actionsRevealed
                                }
                            )
                        } else {
                            // Assistant text: No container, directly laid on the page background (document flow). Leave only one paragraph space between blocks.
                            // The entire message still looks like a continuous text.
                            SelectionContainer {
                                CompositionLocalProvider(
                                    LocalTextSelectionColors provides TextSelectionColors(
                                        handleColor = MaterialTheme.colorScheme.primary,
                                        backgroundColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.32f),
                                    )
                                ) {
                                    MarkdownContent(
                                        text = contentSlice ?: message.content,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.fillMaxWidth(),
                                        cache = markdownCache,
                                    )
                                }
                            }
                        }
                    }
                }
                if ((isUser || message.role == MessageRole.ASSISTANT) && hasAttachments) {
                    MessageAttachmentList(attachments = message.attachments)
                }
                // Meta information line under the bubble (tool messages are not displayed): Each user message is resident in "Time + Copy/Rewind/More",
                // The assistant message only displays the latest one in the entire conversation, preventing a row of buttons hanging below each reply from cutting up the chat history.
                // The arrangement is fixed as "Statistics (usage/cache/time consumption) → Copy → More options": information comes first, and the operation entry is at the end of the line.
                //
                // The usage and time consumption are based on the **total of this round** (the sum of all calls in n steps of 1 round) and are hung on the assistant message at the end of the round:
                // Displaying step by step will break the cost of a task into pieces, and the numbers of intermediate steps will not be meaningful to the user.
                val tokenStats = turnUsage
                    ?.takeIf { it.inputTokens > 0 || it.outputTokens > 0 }
                    ?.let {
                        val inStr = formatTokenCount(it.inputTokens.toLong())
                        val outStr = formatTokenCount(it.outputTokens.toLong())
                        "↑$inStr ↓$outStr"
                    }
                val cacheHitRate = turnUsage?.let {
                    formatCacheHitRate(it.inputTokens, it.cachedInputTokens)
                }
                val durationText = taskDurationMs?.let { formatTaskDuration(it) }
                val hasMeta = isUser || tokenStats != null || cacheHitRate != null || durationText != null
                val actionsVisible = isUser || showActions
                if ((hasContent || hasAttachments) && message.role != MessageRole.TOOL && isChunkFooter &&
                    (actionsVisible || hasMeta)
                ) {
                    val metaRow: @Composable () -> Unit = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val iconTint = MaterialTheme.colorScheme.onSurfaceVariant
                        // Fill in the space after the content has been sorted, otherwise the first element in this line will be indented by one space out of thin air.
                        var emitted = false
                        // User message: The timestamp is ranked before the copy button (alignment refers to "17:55 ⧉" under the bubble in the picture)
                        if (isUser) {
                            ChatMetaText(text = formatClockTime(message.timestamp))
                            emitted = true
                        }
                        val copyButton: @Composable () -> Unit = {
                            MessageActionIconButton(
                                icon = if (copied) FeatherIcons.Check else FeatherIcons.Copy,
                                contentDescription = if (copied) stringResource(R.string.chat_copied) else stringResource(R.string.chat_copy),
                                tint = iconTint,
                                onClick = {
                                    copyScope.launch {
                                        clipboard.setClipEntry(
                                            ClipEntry(ClipData.newPlainText("message", message.content))
                                        )
                                        copied = true
                                    }
                                }
                            )
                        }
                        // User message: Copy immediately following the timestamp, and the back button after it (maintain the original order)
                        if (isUser && actionsVisible) {
                            if (emitted) Spacer(Modifier.width(Spacing.xs))
                            if (hasContent) copyButton()
                            if (onRewindClick != null) {
                                MessageActionIconButton(
                                    icon = FeatherIcons.RotateCcw,
                                    contentDescription = stringResource(R.string.checkpoint_rewind_title),
                                    tint = iconTint,
                                    onClick = { onRewindClick(message.id) }
                                )
                            }
                            emitted = true
                        }
                        if (tokenStats != null) {
                            if (emitted) Spacer(Modifier.width(Spacing.sm))
                            ChatMetaText(text = tokenStats)
                            emitted = true
                        }
                        if (cacheHitRate != null) {
                            if (emitted) Spacer(Modifier.width(Spacing.sm))
                            Icon(
                                FeatherIcons.Database,
                                contentDescription = stringResource(R.string.chat_cache_hit_rate, cacheHitRate),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(Modifier.width(2.dp))
                            ChatMetaText(text = cacheHitRate)
                            emitted = true
                        }
                        if (durationText != null) {
                            if (emitted) Spacer(Modifier.width(Spacing.sm))
                            Icon(
                                FeatherIcons.Clock,
                                contentDescription = stringResource(R.string.chat_task_duration, durationText),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(Modifier.width(2.dp))
                            ChatMetaText(text = durationText)
                            emitted = true
                        }
                        // The copy button of the assistant message is arranged to the left of "More Options" (after statistics)
                        if (!isUser && actionsVisible && hasContent) {
                            if (emitted) Spacer(Modifier.width(Spacing.xs))
                            copyButton()
                            emitted = true
                        }
                        // "More options" is ranked **last** in this line: it follows the copy button in the assistant message (give the information first,
                        // Give the operation entrance again); the user message has no statistical items, it is naturally followed by the back button, and the spacing is consistent with the button group.
                        if (actionsVisible && onMoreClick != null) {
                            if (emitted) Spacer(Modifier.width(Spacing.xs))
                            MessageActionIconButton(
                                icon = FeatherIcons.MoreHorizontal,
                                contentDescription = stringResource(R.string.chat_more_options),
                                tint = iconTint,
                                onClick = { onMoreClick(message) }
                            )
                        }
                    }
                    }
                    if (isUser) {
                        AnimatedVisibility(
                            visible = actionsRevealed,
                            enter = expandVertically(tween(240, easing = FastOutSlowInEasing), expandFrom = Alignment.Top) +
                                slideInVertically(tween(240, easing = FastOutSlowInEasing)) { -it / 2 } +
                                fadeIn(tween(200)),
                            exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Top) +
                                slideOutVertically(tween(200, easing = FastOutSlowInEasing)) { -it / 2 } +
                                fadeOut(tween(140))
                        ) { metaRow() }
                    } else {
                        metaRow()
                    }
                    // The icon will be restored after 1.5s after successful copying.
                    if (copied) {
                        LaunchedEffect(copied) {
                            delay(1500)
                            copied = false
                        }
                    }
                }
            }
        }
    }
}

/**
 * User message bubble: big rounded pill, tap ripple, and long messages collapse behind a
 * bottom fade with a "Show more" label (same placement as the reference bubble).
 */
@Composable
private fun UserMessageBubble(
    text: String,
    maxWidth: Dp,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    overflowing: Boolean,
    onOverflow: () -> Unit,
    onClick: () -> Unit
) {
    val bubbleColor = chatUserBubbleColor()
    val textColor = chatUserBubbleTextColor()
    Surface(
        onClick = onClick,
        shape = ChatStyle.userBubbleShape,
        color = bubbleColor,
        modifier = Modifier
            .widthIn(max = maxWidth)
            .animateContentSize(tween(220, easing = FastOutSlowInEasing))
    ) {
        Column {
            Box {
                SelectionContainer {
                    CompositionLocalProvider(
                        LocalTextSelectionColors provides TextSelectionColors(
                            handleColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            backgroundColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.24f),
                        )
                    ) {
                        Text(
                            text = text,
                            color = textColor,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                lineHeight = 20.sp,
                                fontFamily = AppFonts.Sans
                            ),
                            maxLines = if (expanded) Int.MAX_VALUE else USER_BUBBLE_COLLAPSED_LINES,
                            overflow = TextOverflow.Clip,
                            onTextLayout = { if (it.hasVisualOverflow) onOverflow() },
                            modifier = Modifier.padding(
                                start = 16.dp,
                                end = 16.dp,
                                top = 12.dp,
                                bottom = if (overflowing) 0.dp else 12.dp
                            )
                        )
                    }
                }
                // Upward shadow: text dissolves into the bubble colour right above "Show more".
                if (overflowing && !expanded) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(USER_BUBBLE_FADE_HEIGHT)
                            .background(
                                Brush.verticalGradient(
                                    0f to bubbleColor.copy(alpha = 0f),
                                    1f to bubbleColor
                                )
                            )
                    )
                }
            }
            if (overflowing) {
                Text(
                    text = stringResource(if (expanded) R.string.chat_show_less else R.string.chat_show_more),
                    color = textColor.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = AppFonts.Sans,
                        fontWeight = FontWeight.SemiBold
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onExpandedChange(!expanded) }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                )
            }
        }
    }
}

/**
 * Full round task folding header (outermost layer): a line of "Executing/Completed Xs + Arrow", click to expand/collapse the entire round process.
 *
 * Use the right arrow (ChevronRight) to collapse the state, and use the down arrow (ChevronDown) to expand the state - consistent with the reference picture;
 * When running ([running]), only "Executing" is displayed. After completion, the time taken for this round is displayed. Style Alignment [ToolCallGroupHeader].
 */
@Composable
internal fun TurnCollapseHeader(
    running: Boolean,
    durationMs: Long?,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                onClickLabel = stringResource(
                    if (expanded) R.string.common_collapse_action else R.string.common_expand
                ),
                onClick = onToggle
            )
            .padding(horizontal = Spacing.lg, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (running) {
                stringResource(R.string.chat_turn_running)
            } else {
                stringResource(R.string.chat_turn_completed, durationMs?.let { formatTaskDuration(it) } ?: "")
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Interface, fontSize = 15.sp),
            fontWeight = FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(Spacing.xs))
        ExpandableChevronIcon(
            expanded = expanded,
            style = ChevronRotationStyle.RIGHT_DOWN,
            contentDescription = if (expanded) stringResource(R.string.common_collapse_action) else stringResource(R.string.common_expand),
            tint = Brand.IconGray,
            size = 18.dp
        )
    }
}

@Composable
private fun MessageActionIconButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(24.dp),
        colors = IconButtonDefaults.iconButtonColors(contentColor = tint),
    ) {
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(14.dp))
    }
}

/**
 * Lightweight prompt bar for background task completion notification: not displayed as a bubble for ordinary users, only informing users in the form of a compact horizontal bar
 * Which background command ended and whether it was successful or not. Extract the <status>/<summary> fields from the notification text.
 */
@Composable
private fun BackgroundNotificationBar(message: AgentUIMessage) {
    val content = message.content
    val statuses = Regex("<status>(.*?)</status>")
        .findAll(content).map { it.groupValues.getOrNull(1)?.trim()?.lowercase() }.filterNotNull().toList()
    val summaries = Regex("<summary>(.*?)</summary>")
        .findAll(content).map { it.groupValues.getOrNull(1)?.trim() }.filterNotNull().toList()
    val dotColor = when {
        // Those with status "message" are messages between agents (non-failure), and use the main color; the others that are not completed are considered failures.
        statuses.any { it != "completed" && it != "message" } -> MaterialTheme.colorScheme.error
        statuses.any { it == "message" } -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.semanticColors.success
    }
    val label = when {
        summaries.size <= 1 -> summaries.firstOrNull() ?: stringResource(R.string.chat_bg_command_done)
        else -> {
            // The original summary is generated by the domain layer (the same copy is fed to the AI). Here, the string is not cut according to the Chinese mark to get the task name——
            // If you change the copy or switch to the English interface, this analysis will be invalid. If there are multiple entries, only the number and failure number will be reported.
            val failedCount = statuses.count { it != "completed" }
            if (failedCount > 0) {
                stringResource(R.string.chat_bg_commands_partial_failed, summaries.size, failedCount)
            } else {
                stringResource(R.string.chat_bg_commands_done, summaries.size)
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs)) {
        ChatHairline()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ChatStyle.toolRowMinHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Context compression successful row: The default collapse is "dot + context compressed + arrow", click to expand to view the full text of the summary.
 * Flat row + weak bottom panel, isomorphic to the tool row, only using dot colors to distinguish event types.
 */
@Composable
private fun CompactionSummaryCard(message: AgentUIMessage, markdownCache: MarkdownRenderCache?) {
    var expanded by remember(message.id) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs)) {
        ChatHairline()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ChatStyle.panelShape)
                .background(chatMutedSurfaceColor())
                .clickable { expanded = !expanded }
                .padding(horizontal = Spacing.sm, vertical = Spacing.sm)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = stringResource(R.string.chat_context_compressed),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                ExpandableChevronIcon(
                    expanded = expanded,
                    contentDescription = if (expanded) stringResource(R.string.common_collapse_action) else stringResource(R.string.common_expand),
                    tint = Brand.IconGray,
                    size = 16.dp
                )
            }
            if (expanded && message.content.hasVisibleContent()) {
                Spacer(Modifier.height(Spacing.xs))
                MarkdownContent(
                    text = message.content,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                    cache = markdownCache
                )
            }
        }
    }
}

/**
 * Context compression failure line: The default collapse is "dot + compression failure + reason first line + arrow", click to expand to view the complete reason.
 * A flat row isomorphic to the tool row, distinguished by error-colored dots.
 */
@Composable
private fun CompactionFailureCard(message: AgentUIMessage) {
    var expanded by remember(message.id) { mutableStateOf(false) }
    val reason = message.content.ifBlank { stringResource(R.string.chat_compaction_failed) }
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs)) {
        ChatHairline()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ChatStyle.panelShape)
                .background(chatMutedSurfaceColor())
                .clickable { expanded = !expanded }
                .padding(horizontal = Spacing.sm, vertical = Spacing.sm)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error)
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = stringResource(R.string.chat_compaction_failed),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium
                )
                if (!expanded) {
                    Spacer(Modifier.width(Spacing.sm))
                    Text(
                        text = reason.replace("\n", " ").trim(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                ExpandableChevronIcon(
                    expanded = expanded,
                    contentDescription = if (expanded) stringResource(R.string.common_collapse_action) else stringResource(R.string.common_expand),
                    tint = Brand.IconGray,
                    size = 16.dp
                )
            }
            if (expanded && reason.isNotBlank()) {
                Spacer(Modifier.height(Spacing.xs))
                ChatMonoPanel {
                    Text(
                        text = reason,
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = AppFonts.Mono)
                    )
                }
            }
        }
    }
}
