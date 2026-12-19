package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import compose.icons.FeatherIcons
import compose.icons.feathericons.X
import compose.icons.feathericons.Zap
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.theme.semanticColors

/**
 * Slim warning strip for the Chat mode tool cap.
 *
 * It floats above the input bar in the same spot as [ToolPermissionPanel] and, when both are visible, sits
 * directly above the permission panel (they live in the same bottom column). Layout: warning tint, one line of
 * copy that also states where Code mode is, a "Switch" pill and a dismiss icon. It is intentionally short: a
 * pill-shaped row, not a card, so it never covers the message the user is reading.
 */
@Composable
internal fun ChatModeToolCapBanner(
    usedCalls: Int,
    maxCalls: Int,
    onSwitchToCode: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val warning = MaterialTheme.semanticColors.warning
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(Radius.pill),
        border = BorderStroke(1.dp, warning.copy(alpha = 0.55f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .padding(start = Spacing.md, end = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = FeatherIcons.Zap,
                contentDescription = null,
                tint = warning,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(Spacing.sm))
            Text(
                text = stringResource(R.string.chat_mode_cap_warning, usedCalls, maxCalls),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(Spacing.sm))
            // The switch is a compact pill on the warning tint, so the call to action reads as one piece with the copy.
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(Radius.pill))
                    .background(warning.copy(alpha = 0.16f))
                    .clickable(onClick = onSwitchToCode)
                    .padding(horizontal = Spacing.md, vertical = 6.dp)
            ) {
                Text(
                    text = stringResource(R.string.chat_mode_cap_switch),
                    color = warning,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(
                        onClickLabel = stringResource(R.string.chat_mode_cap_dismiss),
                        onClick = onDismiss
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = FeatherIcons.X,
                    contentDescription = stringResource(R.string.chat_mode_cap_dismiss),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
