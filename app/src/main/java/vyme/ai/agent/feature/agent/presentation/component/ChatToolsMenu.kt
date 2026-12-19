package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import compose.icons.FeatherIcons
import compose.icons.feathericons.Download
import compose.icons.feathericons.Edit2
import compose.icons.feathericons.GitBranch
import compose.icons.feathericons.Globe
import compose.icons.feathericons.Key
import compose.icons.feathericons.Package
import compose.icons.feathericons.Send
import compose.icons.feathericons.Sliders
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing

/**
 * Tools popup anchored under the header "more" button. Same look and motion as the
 * project popup opened by the folder icon in the sidebar (rounded surface, outline,
 * scale-in from the top-right corner).
 *
 * Must be called inside the Box that wraps the anchor button (see ChatHeader's toolsMenu slot).
 * [onDismiss] fires after the exit animation, or the caller can drop it from composition at any time.
 */
@Composable
fun ChatToolsMenu(
    isAndroidProject: Boolean,
    isPinned: Boolean,
    onRenameChat: () -> Unit,
    onTogglePinChat: () -> Unit,
    onExportChat: () -> Unit,
    onAppConfigurations: () -> Unit,
    onBuildApk: () -> Unit,
    onBrowser: () -> Unit,
    onGit: () -> Unit,
    onNetwork: () -> Unit,
    onCredentials: () -> Unit,
    onDismiss: () -> Unit
) {
    val menu = remember { MutableTransitionState(false).apply { targetState = true } }
    val density = LocalDensity.current
    val below = with(density) { 48.dp.roundToPx() }
    val inset = with(density) { 8.dp.roundToPx() }

    // Remove the popup once the exit animation has finished.
    LaunchedEffect(menu.currentState, menu.targetState) {
        if (!menu.currentState && !menu.targetState) onDismiss()
    }

    Popup(
        alignment = Alignment.TopEnd,
        offset = IntOffset(-inset, below),
        onDismissRequest = { menu.targetState = false },
        properties = PopupProperties(focusable = true)
    ) {
        val corner = TransformOrigin(1f, 0f)
        AnimatedVisibility(
            visibleState = menu,
            enter = fadeIn(tween(150)) +
                scaleIn(tween(220, easing = FastOutSlowInEasing), 0.7f, corner),
            exit = fadeOut(tween(120)) + scaleOut(tween(120), 0.85f, corner)
        ) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .widthIn(min = 200.dp, max = 280.dp)
                    .width(IntrinsicSize.Max)
            ) {
                Column(
                    modifier = Modifier
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(6.dp)
                ) {
                    ToolsMenuRow(FeatherIcons.Edit2, stringResource(R.string.common_rename), onRenameChat)
                    ToolsMenuRow(
                        Icons.Outlined.PushPin,
                        stringResource(if (isPinned) R.string.chat_unpin_session else R.string.chat_pin_session),
                        onTogglePinChat
                    )
                    ToolsMenuRow(FeatherIcons.Download, stringResource(R.string.chat_export_session), onExportChat)
                    if (isAndroidProject) {
                        ToolsMenuDivider()
                        ToolsMenuRow(FeatherIcons.Sliders, stringResource(R.string.chat_tools_app_config), onAppConfigurations)
                        ToolsMenuRow(FeatherIcons.Package, stringResource(R.string.chat_tools_build_apk), onBuildApk)
                    }
                    ToolsMenuDivider()
                    ToolsMenuRow(FeatherIcons.Globe, stringResource(R.string.browser_title), onBrowser)
                    ToolsMenuRow(FeatherIcons.GitBranch, stringResource(R.string.git_title), onGit)
                    ToolsMenuDivider()
                    ToolsMenuRow(FeatherIcons.Send, stringResource(R.string.network_request_title), onNetwork)
                    ToolsMenuRow(FeatherIcons.Key, stringResource(R.string.chat_tools_credentials), onCredentials)
                }
            }
        }
    }
}

@Composable
private fun ToolsMenuRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    val tint = MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.xxl))
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.md, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint)
        Spacer(Modifier.width(Spacing.md))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Interface),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(Spacing.xl))
    }
}

@Composable
private fun ToolsMenuDivider() {
    ChatHairline(Modifier.padding(horizontal = Spacing.md, vertical = 4.dp))
}
