package vyme.ai.agent.feature.settings.presentation.component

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
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import compose.icons.FeatherIcons
import compose.icons.feathericons.Plus
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.feature.settings.data.local.ProviderPreset
import vyme.ai.agent.feature.settings.data.local.ProviderPresetLibrary

/** Top-bar "+" button that hosts the add-provider popup so it anchors right under it. */
@Composable
internal fun ProvidersAddAction(
    visible: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onSelectCustom: () -> Unit,
    onSelectOfficial: (ProviderPreset) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier) {
        IconButton(onClick = onOpen) {
            Icon(FeatherIcons.Plus, contentDescription = stringResource(R.string.settings_add_provider))
        }
        if (visible) {
            ProviderAddMenu(
                onDismiss = onDismiss,
                onSelectCustom = onSelectCustom,
                onSelectOfficial = onSelectOfficial
            )
        }
    }
}

/**
 * Add-provider popup (same look/motion as the chat tools menu): icon + name rows,
 * wrap-content width, capped height with scrolling. Order: Error404Apis, Custom, built-ins.
 */
@Composable
internal fun ProviderAddMenu(
    onDismiss: () -> Unit,
    onSelectCustom: () -> Unit,
    onSelectOfficial: (ProviderPreset) -> Unit
) {
    val context = LocalContext.current
    val official = remember { ProviderPresetLibrary.loadOfficial(context) }
    val pinned = ProviderPresetLibrary.ERROR404_APIS
    val rest = remember(official) { official.filter { it.id != pinned.id } }

    val menu = remember { MutableTransitionState(false).apply { targetState = true } }
    val density = LocalDensity.current
    val below = with(density) { 48.dp.roundToPx() }
    val inset = with(density) { 8.dp.roundToPx() }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.6f).dp.coerceAtMost(480.dp)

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
                        .heightIn(max = maxHeight)
                        .verticalScroll(rememberScrollState())
                        .padding(6.dp)
                ) {
                    AddMenuRow(
                        name = pinned.name,
                        logo = { Spacer(Modifier.size(20.dp)) },
                        onClick = { onSelectOfficial(pinned) }
                    )
                    AddMenuRow(
                        name = stringResource(R.string.provider_custom),
                        logo = { ModelLogoIcon(modelName = "openai", size = 20.dp) },
                        onClick = onSelectCustom
                    )
                    if (rest.isNotEmpty()) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = Spacing.md, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                    }
                    rest.forEach { preset ->
                        AddMenuRow(
                            name = preset.name,
                            logo = { ModelLogoIcon(modelName = preset.name, size = 20.dp) },
                            onClick = { onSelectOfficial(preset) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddMenuRow(name: String, logo: @Composable () -> Unit, onClick: () -> Unit) {
    val tint = MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.xxl))
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.md, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { logo() }
        Spacer(Modifier.width(Spacing.md))
        Text(
            text = name,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Interface),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(Spacing.xl))
    }
}
