package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Construction
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import vyme.ai.agent.core.theme.AppFonts
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import vyme.ai.agent.core.theme.Brand
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.theme.semanticColors
import vyme.ai.agent.core.ui.ImageSource
import vyme.ai.agent.core.ui.ImageViewerRequest
import vyme.ai.agent.core.ui.LocalImageViewer
import vyme.ai.agent.feature.agent.domain.session.SessionUseCase
import vyme.ai.agent.feature.agent.presentation.AgentUIMessage
import vyme.ai.agent.core.ui.ExpandableChevronIcon
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.ChevronUp
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.Database
import compose.icons.feathericons.Edit3
import compose.icons.feathericons.FileText
import compose.icons.feathericons.Search
import compose.icons.feathericons.Smartphone
import compose.icons.feathericons.Terminal
import compose.icons.feathericons.Tool
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import vyme.ai.agent.R

internal val DiffAddBg: Color
    @Composable get() = MaterialTheme.semanticColors.diffAddBg

internal val DiffAddText: Color
    @Composable get() = MaterialTheme.semanticColors.diffAdd

internal val DiffRemoveBg: Color
    @Composable get() = MaterialTheme.semanticColors.diffRemoveBg

internal val DiffRemoveText: Color
    @Composable get() = MaterialTheme.semanticColors.diffRemove

internal const val DIFF_COLLAPSE_THRESHOLD = 20
internal const val TOOL_SECTION_LINE_LIMIT = 20

/** The upper limit of characters for static (non-live) tool output rendering: the viewport height limit is 240dp. I can’t finish the long output, but
 *  Text will do layout measurement based on the full text (O characters) - when a 50KB output card is rolled into the viewport, a single layout can take up to 10ms+.
 *  is the direct source of combo spikes/frame drops when scrolling through chats quickly. Excessive truncation is displayed, and the complete content is recorded in the original record.*/
private const val TOOL_SECTION_CHAR_LIMIT = 16_000

/** The maximum height of the tool "Command/Result" expanded window: after it is exceeded, it will scroll within the window and will no longer be infinitely high. */
private val ToolSectionMaxHeight = 240.dp

/** Fade mask height at the bottom of the tool window (only displayed when the content can continue to scroll down). */
private val ToolSectionFadeHeight = 24.dp

/**
 * Tool message (DSH flat row): a row of "tool icon + tool name + path + addition and deletion statistics + arrow", one above the row
 * 1px thin line for separation, no more stroke cards; click to expand to view "Instructions/Results", or editFile/writeFile
 * Expand into a difference card with a white background (header path + copy, footer addition and deletion statistics).
 *
 * The status is no longer expressed only by color: the running icon pulses, an additional warning icon is hung when failed, and screen reading also has status semantics.
 * [liveOutput] Enter "live output" mode when not empty: display line-by-line accumulated output.
 *
 * The expanded state is controlled by [expandedOverride] + [onExpandedChange] (host persistence, see
 * [vyme.ai.agent.feature.agent.presentation.AIAgentViewModel.toolExpansionOverrides]）：
 * Used `remember(message.id)` to exist here. The item rolls out of the viewport and is recycled by LazyColumn or full-screen routing.
 * Dispose the entire chat group and it will return to the default state. null means that the user has not manually switched it on or off - at this time it is **folded by default**,
 * All tools (including difference cards and to-do cards) are treated equally, please click on the details.
 */
@Composable
internal fun ToolMessageBody(
    message: AgentUIMessage,
    liveOutput: String? = null,
    expandedOverride: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    onToggle: (() -> Unit)? = null,
    /** Extra left indent for the row content (group members); the ripple itself always spans the full width. */
    startInset: Dp = 0.dp
) {
    val streaming = liveOutput != null
    val running = message.isToolRunning(liveOutput)
    val edit = if (!running && !message.isError &&
        (message.toolName == "editFile" || message.toolName == "writeFile")
    ) {
        remember(message.id, message.content) { parseEditDiff(message.content) }
    } else null

    val resultText = if (!running) {
        remember(message.id, message.content) { formatToolResult(message.content) }
    } else null
    val argHint = remember(message.toolArgs) { toolArgHint(message.toolArgs) }
    val argsFull = remember(message.toolArgs) { formatToolArgs(message.toolArgs) }

    val todoData = if (message.toolName == "todo" && !running && !message.isError) {
        remember(message.id, message.content) { parseTodoResult(message.content) }
    } else null
    val webSearchData = if (message.toolName == "websearch" && !running && !message.isError) {
        remember(message.id, message.content) { parseWebSearchResult(message.content) }
    } else null
    // Background task/subagent completion notification: The ride is sent to the AI ​​in the results of this tool, and is often displayed to the user.
    val notifications = if (!running) {
        remember(message.id, message.content) { parseToolNotifications(message.content) }
    } else emptyList()
    // renderLayout result: a slim preview row at the bottom of the expanded card opens the PNG full screen.
    val renderData = if (message.toolName == "renderLayout" && !running && !message.isError) {
        remember(message.id, message.content) { parseRenderLayoutResult(message.content) }
    } else null

    // can also be folded/expanded during execution (for example, when bash refreshes the screen, it can be folded to only see the title line), regardless of whether there is currently output; when there is no output, the folded state has no content, but remains clickable and consistent with the arrow.
    val hasLiveOutput = !liveOutput.isNullOrBlank()
    val expandable = streaming || (!running && (edit != null || !resultText.isNullOrBlank() || !argsFull.isNullOrBlank()
            || (todoData != null && todoData.items.isNotEmpty()) || webSearchData != null || renderData != null))
    // All tool calls are closed by default (difference cards and to-do cards are no exception): it is up to the user to click on whether to see the details.
    // Manual switching (expandedOverride is not null) is subject to the user's choice. The expanded state is kept by the host.
    // Therefore, scrolling out of the viewport and switching pages will no longer be lost.
    val effectiveExpanded = expandedOverride == true

    val toolLabel = message.toolName ?: stringResource(R.string.common_tool)
    // File-related tools: Take the path from the structured diff or tool parameters, and display them uniformly according to "tool name + path + file name"
    val filePath = if (edit != null) {
        edit.path
    } else {
        remember(message.toolArgs) { extractFilePathArg(message.toolArgs) }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ChatStyle.toolRowMinHeight)
                .then(
                    // Code mode stays quiet: no ripple on a tool row, the chevron already shows the state.
                    if (expandable) Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = if (effectiveExpanded) {
                            stringResource(R.string.common_collapse_action)
                        } else {
                            stringResource(R.string.common_expand)
                        }
                    ) {
                        onExpandedChange?.invoke(!effectiveExpanded)
                        onToggle?.invoke()
                    } else Modifier
                )
                .padding(start = Spacing.lg + startInset, end = Spacing.lg),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolStatusIcon(running = running, isError = message.isError, toolName = message.toolName)
            Spacer(Modifier.width(Spacing.md))
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!filePath.isNullOrBlank()) {
                    Text(
                        text = toolLabel,
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    // Path segment (can be omitted) + file name segment (always complete, highest priority): fixed-width characters, consistent with the code card header
                    val monoLabel = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = AppFonts.Mono
                    )
                    val pathDir = filePath.substringBeforeLast('/')
                    if (pathDir.isNotEmpty()) {
                        Text(
                            text = pathDir + "/",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = monoLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    Text(
                        text = filePath.substringAfterLast('/'),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = monoLabel,
                        maxLines = 1
                    )
                } else {
                    Text(
                        text = toolLabel,
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!argHint.isNullOrBlank()) {
                        Spacer(Modifier.width(Spacing.sm))
                        Text(
                            text = argHint,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = AppFonts.Mono
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }
            }
            if (running) {
                // This one in action: Use a unified ripple scene copy at the end of the line to explain "what you are doing". Tool name before starting execution
                // has arrived (AgentEvent.ToolCallStarted), so there is no need to stop at the general "execution";
                // You can also see it in its folded state, so you don’t have to unfold it to know it’s running.
                Spacer(Modifier.width(Spacing.sm))
                RippleText(text = stringResource(toolRunningLabelRes(message.toolName)))
            }
            if (edit != null) {
                DiffStat(added = edit.added, removed = edit.removed)
                Spacer(Modifier.width(Spacing.sm))
            }
            if (todoData != null && todoData.total > 0) {
                Text(
                    text = "${todoData.completed}/${todoData.total}",
                    color = if (todoData.completed == todoData.total) DiffAddText
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.width(Spacing.sm))
            }
            if (expandable) {
                ExpandableChevronIcon(
                    expanded = effectiveExpanded,
                    contentDescription = if (effectiveExpanded) stringResource(R.string.common_collapse_action) else stringResource(R.string.common_expand),
                    tint = Brand.IconGray,
                    size = 18.dp
                )
            }
        }
        // Everything below the title row keeps the normal side margins (only the title row bleeds edge to edge).
        Column(modifier = Modifier.padding(start = Spacing.lg + startInset, end = Spacing.lg)) {
        if (streaming) {
            // The expanded state is the same as the dropped card: first "instruction" (tool parameters), then "result" (real-time output tail);
            // Only the title row is retained in the collapsed state. "Still running" is expressed by the ripple scene copy at the end of the title line, which I won't repeat here.
            AnimatedVisibility(
                visible = effectiveExpanded,
                enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                Column {
                    if (!argsFull.isNullOrBlank()) {
                        Spacer(Modifier.height(Spacing.sm))
                        ToolSection(label = stringResource(R.string.tool_instruction), content = argsFull)
                    }
                    if (hasLiveOutput) {
                        val truncated = remember(liveOutput) { liveOutput.takeLastLines(TOOL_SECTION_LINE_LIMIT) }
                        Spacer(Modifier.height(Spacing.sm))
                        ToolSection(label = stringResource(R.string.tool_result), content = truncated, live = true)
                    }
                }
            }
        } else {
            AnimatedVisibility(
                visible = effectiveExpanded,
                enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                Column(
                    modifier = Modifier.pointerInput(message.id) {
                        detectDoubleTapToCollapse {
                            onExpandedChange?.invoke(false)
                            onToggle?.invoke()
                        }
                    }
                ) {
                if (todoData != null && todoData.items.isNotEmpty()) {
                    Spacer(Modifier.height(Spacing.xs))
                    TodoCard(items = todoData.items)
                } else if (webSearchData != null) {
                    Spacer(Modifier.height(Spacing.xs))
                    WebSearchResultCard(result = webSearchData)
                } else if (edit != null) {
                    // Difference card: path and "copy" are given in the header, addition and deletion statistics are given in the footer (DSH's white background stroke card)
                    Spacer(Modifier.height(Spacing.xs))
                    ChatCodeCard(
                        title = edit.path.ifBlank { null },
                        copyText = edit.hunks.joinToString("\n") { it.diff },
                        footer = stringResource(
                            R.string.tool_changed_files_summary,
                            edit.added,
                            edit.removed,
                            if (edit.path.isBlank()) 0 else 1
                        )
                    ) {
                        Column {
                            edit.hunks.forEach { h -> DiffView(diff = h.diff, startLine = h.startLine) }
                            Spacer(Modifier.height(Spacing.xs))
                        }
                    }
                } else {
                    if (!argsFull.isNullOrBlank()) {
                        Spacer(Modifier.height(Spacing.sm))
                        ToolSection(label = stringResource(R.string.tool_instruction), content = argsFull)
                    }
                    if (!resultText.isNullOrBlank()) {
                        Spacer(Modifier.height(Spacing.sm))
                        ToolSection(label = stringResource(R.string.tool_result), content = resultText)
                    }
                    renderData?.let { data ->
                        Spacer(Modifier.height(Spacing.xs))
                        RenderLayoutResultRow(data)
                    }
                }
                }
            }
        }
        if (notifications.isNotEmpty()) {
            Spacer(Modifier.height(Spacing.sm))
            notifications.forEach { ToolNotificationRow(it) }
        }
        // File list: It is always displayed at the bottom of the message after the tool is finished. There is one file per line. Click to open it with the system app.
        if (!running && message.attachments.isNotEmpty()) {
            val opener = LocalAttachmentOpener.current
            MessageAttachmentList(
                attachments = message.attachments,
                onClick = { opener.open(it) }
            )
        }
        }
    }
}

internal data class ToolNotificationInfo(val summary: String, val succeeded: Boolean, val isMessage: Boolean = false)

/**
 * Extract ride notifications from the `notifications` field at the top level of the tool result transport JSON (background task/subagent completed).
 * This field is injected by [vyme.ai.agent.feature.agent.domain.workflow.StatefulAgentWorkflow] when the AI ​​is busy.
 */
internal fun parseToolNotifications(raw: String): List<ToolNotificationInfo> {
    val array = parseToolTransport(raw.withoutToolStatusPrefix())?.get("notifications") as? JsonArray
        ?: return emptyList()
    return array.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val summary = (obj["summary"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        val status = (obj["status"] as? JsonPrimitive)?.contentOrNull
        ToolNotificationInfo(
            summary = summary,
            succeeded = status == "completed",
            isMessage = status == "message"
        )
    }
}

/** The ride notification prompt bar at the bottom of the tool card: status point + summary. */
@Composable
private fun ToolNotificationRow(info: ToolNotificationInfo) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(
                    when {
                        info.isMessage -> MaterialTheme.colorScheme.primary
                        info.succeeded -> MaterialTheme.semanticColors.success
                        else -> MaterialTheme.colorScheme.error
                    }
                )
        )
        Text(
            text = info.summary,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

internal data class RenderLayoutResultInfo(
    val name: String,
    val containerPath: String,
    val status: String
)

/**
 * Extracts render preview PNG metadata from a renderLayout transport JSON result. Returns
 * null for records without a valid render payload (older sessions, failed renders): the
 * tool card then keeps its plain shape without a preview row.
 */
internal fun parseRenderLayoutResult(raw: String): RenderLayoutResultInfo? {
    val json = parseToolTransport(raw.withoutToolStatusPrefix()) ?: return null
    val render = json["render"] as? JsonObject ?: return null
    val name = (render["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: return null
    val containerPath = (render["container_path"] as? JsonPrimitive)?.contentOrNull
        ?.takeIf { it.isNotBlank() } ?: return null
    val status = (json["status"] as? JsonPrimitive)?.contentOrNull
    return RenderLayoutResultInfo(
        name = name,
        containerPath = containerPath,
        status = if (status == "success") "success" else "approximate"
    )
}

/**
 * Slim preview row at the bottom of an expanded renderLayout card: small rounded icon chip
 * + file name + hint, deliberately flatter than the sendFile attachment rows. Tapping feeds
 * the rendered PNG to the built-in full-screen image viewer (same gesture as image
 * attachments), so the user sees exactly what the AI rendered.
 */
@Composable
private fun RenderLayoutResultRow(data: RenderLayoutResultInfo) {
    val viewer = LocalImageViewer.current
    Surface(
        shape = RoundedCornerShape(Radius.sm),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                viewer.show(
                    ImageViewerRequest(
                        sources = listOf(ImageSource.ContainerPath(data.containerPath)),
                        title = data.name
                    )
                )
            }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs + 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(RoundedCornerShape(Radius.xs))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    FeatherIcons.Smartphone,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(13.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = data.name,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        if (data.status != "success") {
                            append(stringResource(R.string.tool_render_approximate))
                            append(" · ")
                        }
                        append(stringResource(R.string.tool_render_row_hint))
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                FeatherIcons.ChevronRight,
                contentDescription = null,
                tint = Brand.IconGray,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

private fun String.takeLastLines(maxLines: Int): String {
    if (maxLines <= 0 || isEmpty()) return ""
    var seen = 0
    for (i in lastIndex downTo 0) {
        if (this[i] == '\n' && ++seen == maxLines) {
            return substring(i + 1)
        }
    }
    return this
}

/**
 * Double-click folding detection: detectTapGestures’ awaitFirstDown defaults to requireUnconsumed=true,
 * The expansion area content package will be consumed down in SelectionContainer / clickable, causing the first click to be ignored.
 * Double click never triggers. The first hit here does not require unconsumed consumption, only the "quickly connect two clicks" judgment is made.
 */
private suspend fun PointerInputScope.detectDoubleTapToCollapse(onDoubleTap: () -> Unit) {
    val viewConfig = viewConfiguration
    awaitEachGesture {
        val firstDown = awaitFirstDown(requireUnconsumed = false)
        // If significant displacement occurs between two clicks (the user is sliding), the double-click determination will be abandoned.
        if (!awaitTapOrSwipe(firstDown.id, firstDown.position, viewConfig.touchSlop)) return@awaitEachGesture
        val secondDown = withTimeoutOrNull(viewConfig.doubleTapTimeoutMillis) {
            awaitFirstDown(requireUnconsumed = false)
        } ?: return@awaitEachGesture
        if (secondDown.uptimeMillis - firstDown.uptimeMillis < viewConfig.doubleTapMinTimeMillis) {
            return@awaitEachGesture
        }
        if ((secondDown.position - firstDown.position).getDistance() > viewConfig.touchSlop) {
            return@awaitEachGesture
        }
        if (!awaitTapOrSwipe(secondDown.id, secondDown.position, viewConfig.touchSlop)) return@awaitEachGesture
        onDoubleTap()
    }
}

/** Wait for the specified pointer to lift; during this period, if the displacement exceeds slop (slip occurs), false is returned. */
private suspend fun AwaitPointerEventScope.awaitTapOrSwipe(
    pointerId: PointerId,
    downPosition: Offset,
    slop: Float
): Boolean {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Main)
        val change = event.changes.firstOrNull { it.id == pointerId } ?: continue
        if ((change.position - downPosition).getDistance() > slop) return false
        if (!change.pressed) return true
    }
}

/**
 * Tool status icons: Glyphs given by tool type (File/Terminal/Search/Task…) and colored by status -
 * Pulses during operation, the entire icon turns red when failed, and returns to neutral color when successful (a full screen of green will grab attention).
 *
 * There will no longer be an additional warning icon for failure: the first icon grid of the line maintains a glyph, and the status is only expressed by color and screen reading semantics.
 * Prevent two icons from appearing on the same line and the first position of the line jumping with success or failure. Color-impaired users rely on [statusLabel] (screen reading) to distinguish success or failure.
 */
@Composable
internal fun ToolStatusIcon(running: Boolean, isError: Boolean, toolName: String?) {
    // Tool rows carry the tool accent (Brand.Tool) so every call reads as one family: brighter while it runs,
    // slightly muted once it is done, red only on failure.
    val tint = when {
        isError -> DiffRemoveText
        running -> Brand.Tool
        else -> Brand.Tool.copy(alpha = 0.78f)
    }
    val pulseAlpha = if (running) {
        val transition = rememberInfiniteTransition(label = "tool-status-pulse")
        transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.35f,
            animationSpec = infiniteRepeatable(animation = tween(650), repeatMode = RepeatMode.Reverse),
            label = "tool-status-pulse-alpha"
        ).value
    } else {
        1f
    }
    val statusLabel = stringResource(
        when {
            running -> R.string.chat_tool_running
            isError -> R.string.chat_tool_failed
            else -> R.string.chat_tool_succeeded
        }
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = toolIcon(toolName),
            contentDescription = statusLabel,
            tint = tint,
            modifier = Modifier
                // The same width as the thinking line: the center of the icon in the two lines must be aligned with the left edge of the subsequent text
                .size(ChatStyle.rowIconSize)
                .graphicsLayer { alpha = pulseAlpha }
        )
    }
}

/** Tool name morphology mapping: the key is consistent with the [vyme.ai.agent.feature.agent.domain.tool.ToolRegistry] registration name (case is ignored when comparing). */
private fun toolIcon(toolName: String?): ImageVector = when (toolName?.lowercase()) {
    "editfile", "writefile", "generateimage" -> FeatherIcons.Edit3
    "readfile", "list", "sendfile", "viewimage" -> FeatherIcons.FileText
    "search", "websearch", "webfetch", "browser" -> FeatherIcons.Search
    "bash", "terminal" -> FeatherIcons.Terminal
    "todo" -> FeatherIcons.Check
    "task" -> FeatherIcons.Cpu
    "memory" -> FeatherIcons.Database
    else -> FeatherIcons.Tool
}

/**
 * Scene copywriting during tool execution: classify the tool name into "what it is doing" that users can understand at a glance, and provide a unified busy indicator
 * ([AgentBusyIndicator] / [RippleText]) used. The
 *
 * key is consistent with [toolIcon] (the registered name of the tool, ignoring case). The classification principle is "user perspective" rather than "implementation perspective":
 * Reading files and listing directories are both considered "reading files", and searching on the Internet and grabbing web pages are both considered "Searching on the Internet". Tool name before execution
 * has arrived (`AgentEvent.ToolCallStarted`), so the copywriter can follow the actual actions without stopping at "thinking".
 * MCP dynamic registration tools, custom tools and other uncategorized tools will all fall back to [R.string.chat_status_calling_tool].
 */
@StringRes
internal fun toolRunningLabelRes(toolName: String?): Int = when (toolName?.lowercase()) {
    "editfile", "writefile" -> R.string.chat_status_editing_file
    "readfile", "list", "sendfile", "viewimage" -> R.string.chat_status_reading_file
    "search", "websearch", "webfetch", "browser" -> R.string.chat_status_searching_web
    "bash", "terminal" -> R.string.chat_status_running_command
    "generateimage" -> R.string.chat_status_generating_image
    "todo" -> R.string.chat_status_updating_todo
    "task" -> R.string.chat_status_starting_subagent
    "memory" -> R.string.chat_status_reading_memory
    "renderlayout" -> R.string.chat_status_rendering_layout
    else -> R.string.chat_status_calling_tool
}

/**
 * Whether the tool is still executing: real-time output, or the result is still a pending placeholder.
 * [AIChatPanel] Reuse this item when determining whether the tool call group should remain expanded to avoid two judgment drifts.
 */
internal fun AgentUIMessage.isToolRunning(liveOutput: String?): Boolean =
    liveOutput != null ||
        content.startsWith(SessionUseCase.PENDING_TOOL_MARKER) ||
        content.startsWith(SessionUseCase.LEGACY_PENDING_TOOL_MARKER)

/**
 * "N tool calls" group header: DSH folds consecutive tool calls in a round of tasks into one line, **folded by default**,
 * Click to manually expand/collapse (it will not automatically pop up during operation).
 * Layout Alignment Think Line: Left Tool Icon (Hammer/Construction) + Middle Call Count + Collapse Arrow.
 *
 * When [running] is true, the line "N tool calls" will be highlighted with ripples, indicating that this batch of calls is still running.
 * No more three jumping points, no more scene copy here ("editing file" refers to **which specific tool**,
 * After expansion, the running status of each tool line is given, see [ToolMessageBody]).
 */
@Composable
internal fun ToolCallGroupHeader(
    count: Int,
    running: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = ChatStyle.toolRowMinHeight)
            // No ripple here either: a code-mode tool list must stay visually quiet.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                // Accessibility: Clicking this line will expand or collapse it, and you can pronounce it by reading the screen (the expanded state itself is expressed by the count text)
                onClickLabel = stringResource(
                    if (expanded) R.string.common_collapse_action else R.string.common_expand
                ),
                onClick = onToggle
            )
            .padding(horizontal = Spacing.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.Construction,
            contentDescription = null,
            tint = Brand.Tool,
            modifier = Modifier.size(ChatStyle.rowIconSize)
        )
        Spacer(Modifier.width(Spacing.md))
        // The weight is hung in the outer layer, and the ripples are drawn on the size of the text itself: the light strip only scans the words "N tool calls".
        // will not slowly crawl across the entire line of whitespace (see Modifier.rippleHighlight).
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            RippleText(
                text = stringResource(R.string.chat_tool_calls_count, count),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                highlight = if (running) Color.White else null
            )
        }
        ExpandableChevronIcon(
            expanded = expanded,
            contentDescription = if (expanded) stringResource(R.string.common_collapse_action) else stringResource(R.string.common_expand),
            tint = Brand.IconGray,
            size = 18.dp
        )
    }
}

/** A content block with a subtitle in the expanded area (such as "Instructions" and "Results"): a small panel with a weak bottom and equal width, which scrolls within the window after exceeding the height limit. */
@Composable
internal fun ToolSection(label: String, content: String, live: Boolean = false) {
    Text(
        text = label,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold
    )
    Spacer(Modifier.height(2.dp))

    val scrollState = rememberScrollState()
    var followLive by remember { mutableStateOf(true) }
    var displayedContent by remember { mutableStateOf(content) }
    LaunchedEffect(scrollState, live) {
        if (!live) return@LaunchedEffect
        scrollState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) followLive = false
        }
    }
    LaunchedEffect(scrollState, live) {
        if (!live) return@LaunchedEffect
        snapshotFlow { scrollState.isScrollInProgress to scrollState.canScrollForward }
            .collect { (scrolling, canScrollForward) ->
                if (!scrolling && !canScrollForward) followLive = true
            }
    }
    LaunchedEffect(content, live, followLive, scrollState.isScrollInProgress) {
        if (!live || (followLive && !scrollState.isScrollInProgress)) displayedContent = content
    }
    val fadeColor = MaterialTheme.colorScheme.background
    // Static overlong output truncation (see TOOL_SECTION_CHAR_LIMIT); live is controlled by caller takeLastLines.
    val renderContent = remember(content, live) {
        if (!live && content.length > TOOL_SECTION_CHAR_LIMIT) {
            content.take(TOOL_SECTION_CHAR_LIMIT) + "\n…(output too long, truncated)"
        } else {
            content
        }
    }
    Box {
        ChatMonoPanel(
            modifier = Modifier
                .heightIn(max = ToolSectionMaxHeight)
                .nestedScroll(rememberBoundNestedScrollConnection(scrollState))
                .verticalScroll(scrollState)
        ) {
            SelectionContainer {
                HighlightedMonoText(text = if (live) displayedContent else renderContent)
            }
        }
        // The bottom fades out: Only when it can continue to scroll down will it cover a layer, prompting "There is still content below"
        if (scrollState.canScrollForward) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(ToolSectionFadeHeight)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, fadeColor)))
            )
        }
    }
}

/** Monospace tool output with light syntax highlight: paths, quoted strings, diff lines and status words. */
@Composable
private fun HighlightedMonoText(text: String) {
    val colors = snippetHighlightColors()
    // Very long blocks stay plain: the highlight is a per-chunk cost and adds nothing to a wall of log text.
    val highlighted = remember(text, colors.base, colors.code, colors.path) {
        if (text.length > HIGHLIGHT_CHAR_LIMIT) {
            null
        } else {
            highlightSnippet(text, colors, monoCode = false)
        }
    }
    Text(
        text = highlighted ?: AnnotatedString(text),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = AppFonts.Mono)
    )
}

/** Above this size a tool output block is shown without the colour pass. */
private const val HIGHLIGHT_CHAR_LIMIT = 6_000

/** Addition and deletion statistics capsules: green "+N" and red "-M". */
@Composable
internal fun DiffStat(added: Int, removed: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (added > 0) {
            Text(
                text = "+$added",
                color = DiffAddText,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (added > 0 && removed > 0) Spacer(Modifier.width(Spacing.xs))
        if (removed > 0) {
            Text(
                text = "−$removed",
                color = DiffRemoveText,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/**
 * Colorful row-level difference view
 */
@Composable
internal fun DiffView(diff: String, startLine: Int) {
    val lines = remember(diff) { diff.split("\n") }
    val collapsible = lines.size > DIFF_COLLAPSE_THRESHOLD
    var expanded by remember(diff) { mutableStateOf(false) }
    val visibleLines = if (collapsible && !expanded) lines.take(DIFF_COLLAPSE_THRESHOLD) else lines

    val mono = MaterialTheme.typography.bodySmall.copy(
        fontFamily = AppFonts.Mono
    )
    val removeCount = lines.count { it.startsWith("-") }
    val addCount = lines.count { it.startsWith("+") }
    val maxLineNo = startLine + lines.size - removeCount - addCount + maxOf(removeCount, addCount)
    val gutterChars = maxOf(2, maxLineNo.toString().length)
    val gutterColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)

    Column(modifier = Modifier.fillMaxWidth()) {
        // The horizontal scrolling container is on the outer layer and the text selection is on the inner layer: scrolling gestures take priority.
        // Avoid SelectionContainer accidentally preempting left and right sliding (drag the selected word to consume after the selection mode is activated).
        // The background color and rounded corners are provided by the outer ChatCodeCard, which is only responsible for row rendering and horizontal sliding.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            SelectionContainer {
                Column {
                    var oldLineNo = startLine
                    var newLineNo = startLine
                    visibleLines.forEach { line ->
                        val marker = line.firstOrNull()
                        val (bg, fg) = when (marker) {
                            '+' -> DiffAddBg to DiffAddText
                            '-' -> DiffRemoveBg to DiffRemoveText
                            else -> Color.Transparent to MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        val lineNo = when (marker) {
                            '-' -> oldLineNo++
                            '+' -> newLineNo++
                            else -> { val n = newLineNo; oldLineNo++; newLineNo++; n }
                        }
                        val gutter = lineNo.toString().padStart(gutterChars)
                        val styled = buildAnnotatedString {
                            withStyle(SpanStyle(color = gutterColor)) {
                                append(gutter)
                                append("  ")
                            }
                            withStyle(SpanStyle(color = fg)) {
                                append(line.ifEmpty { " " })
                            }
                        }
                        Text(
                            text = styled,
                            style = mono,
                            softWrap = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(bg)
                                .padding(horizontal = Spacing.sm, vertical = 1.dp)
                        )
                    }
                }
            }
        }
        if (collapsible) {
            DiffExpandToggle(
                expanded = expanded,
                hiddenCount = lines.size - DIFF_COLLAPSE_THRESHOLD,
                onToggle = { expanded = !expanded }
            )
        }
    }
}

/** Footer switching for long differences */
@Composable
internal fun DiffExpandToggle(expanded: Boolean, hiddenCount: Int, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.sm))
            .clickable(onClick = onToggle)
            .padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        ExpandableChevronIcon(
            expanded = expanded,
            contentDescription = if (expanded) stringResource(R.string.common_collapse_action) else stringResource(R.string.common_expand),
            tint = Brand.IconGray,
            size = 16.dp
        )
        Spacer(Modifier.width(Spacing.xs))
        Text(
            text = if (expanded) stringResource(R.string.common_collapse_action) else stringResource(R.string.tool_expand_remaining, hiddenCount),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium
        )
    }
}

/** editFile The difference fragment edited in a single place. */
internal data class EditHunk(val startLine: Int, val diff: String)

/** Structural differences parsed in editFile results */
internal data class EditDiff(
    val path: String,
    val added: Int,
    val removed: Int,
    val hunks: List<EditHunk>
)

/**
 * Parse structured differences of editFile / writeFile from persisted TOOL content
 */
internal fun parseEditDiff(content: String): EditDiff? {
    val dataObj = extractToolDataObject(content)
    if (dataObj != null) {
        return parseEditDiffObject(dataObj)
    }

    val start = content.indexOf('{')
    val end = content.lastIndexOf('}')
    if (start < 0 || end <= start) return null
    return runCatching {
        parseEditDiffObject(Json.parseToJsonElement(content.substring(start, end + 1)).jsonObject)
    }.getOrNull()
}

private fun parseEditDiffObject(obj: JsonObject): EditDiff? {
    val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: ""
    val added = obj["added_lines"]?.jsonPrimitive?.intOrNull ?: 0
    val removed = obj["removed_lines"]?.jsonPrimitive?.intOrNull ?: 0

    val hunks = obj["hunks"]?.jsonArray?.mapNotNull { el ->
        val ho = el.jsonObject
        val d = ho["diff"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        EditHunk(startLine = ho["start_line"]?.jsonPrimitive?.intOrNull ?: 1, diff = d)
    } ?: run {
        val d = obj["diff"]?.jsonPrimitive?.contentOrNull ?: return null
        listOf(EditHunk(startLine = obj["start_line"]?.jsonPrimitive?.intOrNull ?: 1, diff = d))
    }
    if (hunks.isEmpty()) return null
    return EditDiff(path = path, added = added, removed = removed, hunks = hunks)
}

/**
 * Clean the original tool results dropped into readable text
 */
internal fun formatToolResult(raw: String): String {
    val s = raw.withoutToolStatusPrefix()
    parseToolTransport(s)?.let { obj ->
        return when (obj["status"]?.jsonPrimitive?.contentOrNull) {
            "error" -> obj["message"]?.jsonPrimitive?.contentOrNull ?: s
            "success", "partial" -> formatToolData(obj["data"]) ?: s
            else -> s
        }
    }

    when {
        s.startsWith("Error(") -> {
            val msgIdx = s.indexOf("message=")
            if (msgIdx >= 0) {
                var body = s.substring(msgIdx + "message=".length)
                val codeIdx = body.lastIndexOf(", code=")
                body = if (codeIdx >= 0) body.substring(0, codeIdx) else body.removeSuffix(")")
                return body.trim()
            }
        }
        s.startsWith("Success(data=") -> {
            val inner = s.removePrefix("Success(data=").removeSuffix(")")
            return formatJsonData(inner) ?: inner.trim()
        }
        s.startsWith("Partial(data=") -> {
            var inner = s.removePrefix("Partial(data=")
            val msgIdx = inner.lastIndexOf(", message=")
            inner = if (msgIdx >= 0) inner.substring(0, msgIdx) else inner.removeSuffix(")")
            return formatJsonData(inner) ?: inner.trim()
        }
    }
    return s
}

private fun parseToolTransport(raw: String): JsonObject? {
    return runCatching {
        val obj = Json.parseToJsonElement(raw.trim()).jsonObject
        if (obj["status"] != null) obj else null
    }.getOrNull()
}

private fun extractToolDataObject(raw: String): JsonObject? {
    return (parseToolTransport(raw)?.get("data") as? JsonObject)
}

private fun formatToolData(data: JsonElement?): String? {
    return when (data) {
        is JsonPrimitive -> data.contentOrNull ?: data.toString()
        is JsonObject -> {
            val main = data["content"] ?: data["output"] ?: data["stdout"] ?: data["text"]
            val mainStr = (main as? JsonPrimitive)?.contentOrNull
            mainStr ?: data.entries.joinToString("\n") { (k, v) ->
                val vv = (v as? JsonPrimitive)?.contentOrNull ?: v.toString()
                "$k: $vv"
            }
        }
        null -> null
        else -> data.toString()
    }
}

internal fun String.withoutToolStatusPrefix(): String = trim()
    .removePrefix(SessionUseCase.LEGACY_STOPPED_TOOL_MARKER)
    .removePrefix(SessionUseCase.LEGACY_PENDING_TOOL_MARKER)
    .removePrefix(SessionUseCase.PENDING_TOOL_MARKER)
    .trim()

/**
 * Render the JsonElement text in `data=` into a readable result
 */
internal fun formatJsonData(jsonStr: String): String? = runCatching {
    when (val el = Json.parseToJsonElement(jsonStr.trim())) {
        is JsonPrimitive -> formatToolData(el) ?: jsonStr.trim()
        is JsonObject -> formatToolData(el) ?: jsonStr.trim()
        else -> jsonStr.trim()
    }
}.getOrNull()

/** List the incoming parameter JSON into `key: value` multiple lines */
internal fun formatToolArgs(argsJson: String?): String? {
    if (argsJson.isNullOrBlank()) return null
    return runCatching {
        val obj = Json.parseToJsonElement(argsJson).jsonObject
        if (obj.isEmpty()) return null
        obj.entries.joinToString("\n") { (k, v) ->
            val vv = (v as? JsonPrimitive)?.contentOrNull ?: v.toString()
            "$k: $vv"
        }
    }.getOrNull() ?: argsJson.trim()
}

/** Parameter summary inline in header row */
internal fun toolArgHint(argsJson: String?): String? {
    if (argsJson.isNullOrBlank()) return null
    return runCatching {
        val obj = Json.parseToJsonElement(argsJson).jsonObject
        val preferred = listOf("command", "cmd", "path", "file_path", "file", "query", "pattern", "url", "name")
        val v = preferred.firstNotNullOfOrNull { obj[it] } ?: obj.values.firstOrNull()
        val str = (v as? JsonPrimitive)?.contentOrNull ?: v?.toString()
        str?.replace("\n", " ")?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}

/** Extract the file path from the tool parameters JSON (path parameter of readFile/editFile/writeFile). */
private fun extractFilePathArg(argsJson: String?): String? {
    if (argsJson.isNullOrBlank()) return null
    return runCatching {
        val obj = Json.parseToJsonElement(argsJson).jsonObject
        listOf("path", "file_path", "file").firstNotNullOfOrNull { key ->
            (obj[key] as? JsonPrimitive)?.contentOrNull
        }
    }.getOrNull()
}
