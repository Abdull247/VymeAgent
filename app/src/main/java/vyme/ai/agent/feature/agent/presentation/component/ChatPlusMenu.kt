package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import vyme.ai.agent.core.theme.AppFonts
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.theme.chatChromeColor
import vyme.ai.agent.core.theme.semanticColors
import vyme.ai.agent.feature.agent.domain.model.AgentMode
import vyme.ai.agent.feature.workspace.presentation.WorkspaceViewModel
import compose.icons.FeatherIcons
import compose.icons.feathericons.Camera
import compose.icons.feathericons.Check
import compose.icons.feathericons.FilePlus
import compose.icons.feathericons.Folder
import compose.icons.feathericons.Image
import compose.icons.feathericons.Map
import compose.icons.feathericons.MessageCircle
import compose.icons.feathericons.Play
import compose.icons.feathericons.Plus

private val MENU_WIDTH = 232.dp

@Composable
internal fun chatFloatingBorderColor(): Color =
    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)

@Composable
internal fun chatButtonFillColor(): Color =
    MaterialTheme.semanticColors.chatButtonFill
        ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)

@Composable
internal fun PlusButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(chatButtonFillColor())
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            FeatherIcons.Plus,
            contentDescription = stringResource(R.string.chat_add_attachment),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp)
        )
    }
}

/** Places the menu just above the plus button, left edges aligned. */
private class AboveAnchor(private val gapPx: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val x = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.left
        else anchorBounds.right - popupContentSize.width
        return IntOffset(
            x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            (anchorBounds.top - popupContentSize.height - gapPx).coerceAtLeast(0)
        )
    }
}

@Composable
internal fun ChatPlusMenu(
    workspaceViewModel: WorkspaceViewModel?,
    currentMode: AgentMode,
    canUploadFiles: Boolean,
    canUploadImages: Boolean,
    onTakePhoto: () -> Unit,
    onUploadImage: () -> Unit,
    onUploadFile: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onSelectMode: (AgentMode) -> Unit,
    onDismiss: () -> Unit
) {
    val gapPx = with(LocalDensity.current) { Spacing.sm.roundToPx() }
    val position = remember(gapPx) { AboveAnchor(gapPx) }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(140)) }

    fun pick(action: () -> Unit) {
        onDismiss()
        action()
    }

    Popup(
        popupPositionProvider = position,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true)
    ) {
        Surface(
            modifier = Modifier
                .width(MENU_WIDTH)
                .graphicsLayer {
                    alpha = progress.value
                    scaleX = 0.92f + 0.08f * progress.value
                    scaleY = 0.92f + 0.08f * progress.value
                    transformOrigin = TransformOrigin(0f, 1f)
                },
            shape = RoundedCornerShape(Radius.xxl),
            color = chatChromeColor(),
            border = BorderStroke(1.dp, chatFloatingBorderColor())
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = Spacing.sm)
            ) {
                MenuRow(FeatherIcons.Camera, stringResource(R.string.chat_menu_camera), canUploadImages) {
                    pick(onTakePhoto)
                }
                MenuRow(FeatherIcons.Image, stringResource(R.string.chat_menu_photos), canUploadImages) {
                    pick(onUploadImage)
                }
                MenuRow(FeatherIcons.FilePlus, stringResource(R.string.chat_menu_files), canUploadFiles) {
                    pick(onUploadFile)
                }
                if (workspaceViewModel != null) {
                    val current by workspaceViewModel.current.collectAsStateWithLifecycle()
                    MenuRow(
                        FeatherIcons.Folder,
                        stringResource(R.string.chat_menu_project),
                        detail = current?.name
                    ) { pick(onOpenWorkspace) }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = Spacing.xl, vertical = Spacing.sm),
                    color = MaterialTheme.colorScheme.outlineVariant
                )

                AgentMode.entries.forEach { mode ->
                    val icon = when (mode) {
                        AgentMode.BUILD -> FeatherIcons.Play
                        AgentMode.PLAN -> FeatherIcons.Map
                        AgentMode.ASK -> FeatherIcons.MessageCircle
                    }
                    val label = when (mode) {
                        AgentMode.BUILD -> R.string.chat_mode_build
                        AgentMode.PLAN -> R.string.chat_mode_plan
                        AgentMode.ASK -> R.string.chat_mode_ask
                    }
                    MenuRow(icon, stringResource(label), selected = mode == currentMode) {
                        pick { onSelectMode(mode) }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuRow(
    icon: ImageVector,
    title: String,
    enabled: Boolean = true,
    selected: Boolean = false,
    detail: String? = null,
    onClick: () -> Unit
) {
    val tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = Spacing.xl),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Spacing.lg))
        Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontFamily = AppFonts.Sans), color = tint, maxLines = 1)
        Spacer(Modifier.width(Spacing.sm))
        Text(
            text = detail.orEmpty(),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = AppFonts.Sans),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (selected) {
            Icon(FeatherIcons.Check, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        }
    }
}
