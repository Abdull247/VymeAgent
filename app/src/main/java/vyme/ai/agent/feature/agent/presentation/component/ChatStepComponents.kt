package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
 * One entry inside a step: a short piece of the model's thinking, or a tool call.
 * A step is a run of tool calls (plus the thinking between them) that happens between two
 * visible assistant messages. Used by Chat mode.
 */
internal sealed interface StepEntry {
    data class Thought(val id: String, val text: String) : StepEntry
    data class Tool(val message: AgentUIMessage) : StepEntry
}

private val StepEntry.isTool: Boolean get() = this is StepEntry.Tool

/** Step title: first line of the thinking when there is one, else the tool, else "N steps". */
@Composable
private fun stepTitle(entries: List<StepEntry>): String {
    val thought = entries.firstNotNullOfOrNull { (it as? StepEntry.Thought)?.text }
        ?.let { reasoningPreviewLine(it, live = false) }
        ?.takeIf { it.isNotBlank() }
    if (thought != null) return thought
    val tools = entries.filterIsInstance<StepEntry.Tool>().map { it.message }
    val last = tools.lastOrNull()
    if (tools.size <= 1 && last != null) {
        val name = last.toolName ?: stringResource(R.string.common_tool)
        val hint = toolArgHint(last.toolArgs)
        return if (hint.isNullOrBlank()) name else "$name $hint"
    }
    return stringResource(R.string.chat_steps_count, tools.size)
}

/**
 * Step row in the chat list: icon of the last tool in the step, a one-line title and a chevron.
 * The ripple runs edge to edge (the row has no outer horizontal margin, it pads its own content).
 * Tapping opens [ChatStepsSheet].
 */
@Composable
internal fun ToolStepRow(
    entries: List<StepEntry>,
    running: Boolean,
    onClick: () -> Unit
) {
    val last = entries.lastOrNull { it.isTool } as? StepEntry.Tool
    val title = stepTitle(entries)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ChatStyle.toolRowMinHeight)
            .clickable(onClickLabel = stringResource(R.string.common_expand), onClick = onClick)
            .padding(horizontal = Spacing.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (last != null) {
            ToolStatusIcon(
                running = running,
                isError = last.message.isError,
                toolName = last.message.toolName
            )
        } else {
            ThinkingGlyph(tint = Brand.IconGray, iconSize = ChatStyle.rowIconSize)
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

/**
 * Bottom sheet listing everything that happened inside a step. Thinking shows as a dot + text,
 * every tool is a normal expandable tool row (same expand state as everywhere else).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatStepsSheet(
    entries: List<StepEntry>,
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
            entries.forEach { entry ->
                when (entry) {
                    is StepEntry.Thought -> StepThoughtRow(entry.text)
                    is StepEntry.Tool -> {
                        val m = entry.message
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

@Composable
private fun StepThoughtRow(raw: String) {
    val text = raw.lineSequence()
        .map { it.trim(' ', '\t', '#', '*', '-', '>', '`', '+') }
        .filter { it.isNotBlank() }
        .take(4)
        .joinToString(" ")
    if (text.isBlank()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .padding(top = 9.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(Brand.IconGray)
        )
        Spacer(Modifier.width(Spacing.md))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 5,
            overflow = TextOverflow.Ellipsis
        )
    }
}
