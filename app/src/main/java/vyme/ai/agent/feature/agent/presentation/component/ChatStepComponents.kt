package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.X
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Brand
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.ui.AdaptiveModalBottomSheet
import vyme.ai.agent.feature.agent.presentation.AgentUIMessage

/**
 * "name hint" of the last tool, or "N steps" when the step has more than one tool.
 *
 * A step only holds tool calls: thinking renders on its own in the chat list, never inside a step (Chat mode).
 */
@Composable
private fun toolLine(last: AgentUIMessage?, toolCount: Int): String {
    val message = last
    if (toolCount <= 1 && message != null) {
        val name = message.toolName ?: stringResource(R.string.common_tool)
        val hint = toolArgHint(message.toolArgs)
        return if (hint.isNullOrBlank()) name else "$name $hint"
    }
    return stringResource(R.string.chat_steps_count, toolCount)
}

/**
 * Step row in the chat list: icon of the last tool in the step, a one-line title and a chevron.
 * The ripple runs edge to edge (the row has no outer horizontal margin, it pads its own content).
 * Tapping opens [ChatStepsSheet].
 *
 * While the last tool of the step runs, the row switches to the thinking glyph and the running copy, so the
 * new tool lands inside the step at once instead of showing up as a second "thinking" row under it.
 */
@Composable
internal fun ToolStepRow(
    messages: List<AgentUIMessage>,
    running: Boolean,
    lastToolRunning: Boolean = false,
    onClick: () -> Unit
) {
    val last = messages.lastOrNull()
    val title = toolLine(last, messages.size)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ChatStyle.toolRowMinHeight)
            .clickable(onClickLabel = stringResource(R.string.common_expand), onClick = onClick)
            .padding(horizontal = Spacing.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (lastToolRunning) {
            StepThinkingGlyph()
        } else if (last != null) {
            ToolStatusIcon(
                running = running,
                isError = last.message.isError,
                toolName = last.message.toolName
            )
        } else {
            ThinkingGlyph(tint = Brand.Tool, iconSize = ChatStyle.rowIconSize)
        }
        Spacer(Modifier.width(Spacing.md))
        Row(modifier = Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically) {
            RippleText(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                highlight = if (running) Color.White else null
            )
        }
        Spacer(Modifier.width(Spacing.xs))
        Icon(
            FeatherIcons.ChevronRight,
            contentDescription = null,
            tint = Brand.IconGray,
            modifier = Modifier.size(18.dp)
        )
    }
}

/** Thinking glyph with the same pulse as a running tool icon, in the tool accent color. */
@Composable
private fun StepThinkingGlyph() {
    val transition = rememberInfiniteTransition(label = "step-thinking-pulse")
    val pulseAlpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(animation = tween(650), repeatMode = RepeatMode.Reverse),
        label = "step-thinking-pulse-alpha"
    )
    ThinkingGlyph(
        tint = Brand.Tool,
        iconSize = ChatStyle.rowIconSize,
        modifier = Modifier.graphicsLayer { alpha = pulseAlpha }
    )
}

/**
 * Bottom sheet listing everything that happened inside a step: every tool is a normal expandable tool row,
 * and new entries slide in instead of popping. Thinking is not shown here any more, it renders out in the
 * chat list, which keeps this sheet light to open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatStepsSheet(
    messages: List<AgentUIMessage>,
    liveOutputOf: (String) -> String?,
    markdownCache: MarkdownRenderCache?,
    expandedOverrideOf: (String) -> Boolean?,
    onToolExpandedChange: (String, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = Spacing.sm),
            contentAlignment = Alignment.Center
        ) {
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterStart)) {
                Icon(
                    FeatherIcons.X,
                    contentDescription = stringResource(R.string.common_cancel),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = stringResource(R.string.chat_steps_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(bottom = Spacing.xl)
        ) {
            messages.forEach { m ->
                // Keyed on the message id: a new tool fades in instead of popping.
                androidx.compose.runtime.key(m.id) {
                    AnimatedStepEntry {
                        AgentMessageItem(
                            message = m,
                            liveOutput = liveOutputOf(m.id),
                            markdownCache = markdownCache,
                            toolExpandedOverride = expandedOverrideOf(m.id),
                            onToolExpandedChange = { onToolExpandedChange(m.id, it) }
                        )
                    }
                }
            }
        }
    }
}

/** Fades and expands one step entry the first time it appears, so appended tools do not pop into the sheet. */
@Composable
private fun AnimatedStepEntry(content: @Composable () -> Unit) {
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    AnimatedVisibility(
        visible = appeared,
        enter = fadeIn(tween(220, easing = FastOutSlowInEasing)) +
            expandVertically(tween(240, easing = FastOutSlowInEasing), expandFrom = Alignment.Top),
        exit = fadeOut(tween(120)) + shrinkVertically(tween(160), shrinkTowards = Alignment.Top)
    ) {
        content()
    }
}

