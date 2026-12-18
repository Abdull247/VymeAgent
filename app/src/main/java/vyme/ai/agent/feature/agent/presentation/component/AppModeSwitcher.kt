package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.Code
import compose.icons.feathericons.MessageCircle
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.feature.agent.domain.model.AppMode

private fun AppMode.labelRes(): Int = when (this) {
    AppMode.CHAT -> R.string.app_mode_chat
    AppMode.CODE -> R.string.app_mode_code
}

/**
 * Small pill beside the sidebar logo text: shows the active mode and opens a compact popup
 * (same surface and scale-in motion as the folder/tools popups) with Chat and Code.
 */
@Composable
fun AppModeSwitcher(
    mode: AppMode,
    onModeChange: (AppMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val menu = remember { MutableTransitionState(false) }
    val below = with(LocalDensity.current) { 36.dp.roundToPx() }
    val rotation by animateFloatAsState(
        targetValue = if (menu.targetState) 180f else 0f,
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "app-mode-chevron"
    )

    Box(modifier) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(Radius.pill))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClickLabel = stringResource(R.string.app_mode_switch)) {
                    menu.targetState = !menu.targetState
                }
                .padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(mode.labelRes()),
                style = MaterialTheme.typography.labelLarge.copy(fontFamily = AppFonts.Interface),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                FeatherIcons.ChevronDown,
                null,
                Modifier
                    .size(16.dp)
                    .graphicsLayer { rotationZ = rotation },
                MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (menu.currentState || menu.targetState) {
            Popup(
                alignment = Alignment.TopStart,
                offset = IntOffset(0, below),
                onDismissRequest = { menu.targetState = false },
                properties = PopupProperties(focusable = true)
            ) {
                val corner = TransformOrigin(0f, 0f)
                AnimatedVisibility(
                    visibleState = menu,
                    enter = fadeIn(tween(140)) +
                        scaleIn(tween(200, easing = FastOutSlowInEasing), 0.8f, corner),
                    exit = fadeOut(tween(110)) + scaleOut(tween(110), 0.9f, corner)
                ) {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .widthIn(min = 148.dp)
                            .width(IntrinsicSize.Max)
                    ) {
                        Column(Modifier.padding(6.dp)) {
                            AppMode.values().forEach { m ->
                                ModeRow(
                                    mode = m,
                                    selected = m == mode,
                                    onClick = {
                                        menu.targetState = false
                                        if (m != mode) onModeChange(m)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeRow(mode: AppMode, selected: Boolean, onClick: () -> Unit) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.xxl))
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.md, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (mode == AppMode.CHAT) FeatherIcons.MessageCircle else FeatherIcons.Code,
            null,
            Modifier.size(18.dp),
            tint
        )
        Spacer(Modifier.width(Spacing.md))
        Text(
            text = stringResource(mode.labelRes()),
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Interface),
            color = tint,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(Spacing.lg))
        Box(Modifier.size(16.dp)) {
            if (selected) Icon(FeatherIcons.Check, null, Modifier.size(16.dp), tint)
        }
    }
}
