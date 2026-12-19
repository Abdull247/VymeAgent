package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Icon
import androidx.compose.ui.unit.sp
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.Radius
import compose.icons.feathericons.Check
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.theme.semanticColors
import vyme.ai.agent.feature.agent.domain.model.ChatSession
import vyme.ai.agent.feature.agent.domain.session.SessionUseCase
import compose.icons.FeatherIcons

/**
 * Single conversation line: short press to select, long press to pop up the function menu (top/rename/export/delete). For reuse in the sidebar history list.
 * The pinned session displays a light blue background (primaryContainer).
 * [trailing] is used for extra controls at the end of a row (such as the subagent expand arrow), which on its own click should not trigger the selection of the entire row.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatSessionRow(
    session: ChatSession,
    selected: Boolean,
    isExecuting: Boolean = false,
    awaitingPermission: Boolean = false,
    pinned: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    selectionMode: Boolean = false,
    checked: Boolean = false,
    onCheckedChange: ((Boolean) -> Unit)? = null,
    /** Subagent sessions use compact style: the font size and line height are one notch smaller than the main session. */
    compact: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.lg))
            .background(
                if (selected) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                else Color.Transparent
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .heightIn(min = if (compact) 40.dp else 48.dp)
            .padding(horizontal = Spacing.md, vertical = if (compact) Spacing.sm else Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            Checkbox(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.primary,
                    uncheckedColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
            Spacer(Modifier.width(Spacing.xs))
        }
        if (awaitingPermission) {
            // Waiting for user authorization: A solid orange dot, with a priority higher than the executing green pulse, indicates that the session has been suspended for processing.
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.semanticColors.warning)
            )
            Spacer(Modifier.width(Spacing.md))
        } else if (isExecuting) {
            val transition = rememberInfiniteTransition(label = "tool-status-dot")
            val alpha by transition.animateFloat(
                initialValue = 1f,
                targetValue = 0.25f,
                animationSpec = infiniteRepeatable(animation = tween(650), repeatMode = RepeatMode.Reverse),
                label = "tool-status-dot-alpha"
            )
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.semanticColors.success.copy(alpha = alpha))
            )
            Spacer(Modifier.width(Spacing.md))
        }
        TypingText(
            text = SessionUseCase.displayTitle(session.title),
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = if (compact) 15.sp else 17.sp,
                fontFamily = AppFonts.Sans
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        trailing?.invoke()
        if (selected) {
            Spacer(Modifier.width(Spacing.sm))
            Icon(FeatherIcons.Check, null, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurface)
        }
    }
}
