package vyme.ai.agent.feature.workspace.presentation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.ui.AdaptiveModalBottomSheet
import vyme.ai.agent.feature.settings.presentation.component.SettingsGroup
import vyme.ai.agent.feature.settings.presentation.component.SettingsRow
import compose.icons.FeatherIcons
import compose.icons.feathericons.Smartphone

/**
 * Android project type selection bottom bar: Currently only native-xml (Java + XML, framework Activity).
 * After selecting, enter the Sketchware style details page and fill in the name/package name/color.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AndroidTemplateSheet(
    onPickNativeXml: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState()
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = stringResource(R.string.workspace_android_template_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(bottom = Spacing.md)
            )
            SettingsGroup {
                SettingsRow(
                    icon = FeatherIcons.Smartphone,
                    title = stringResource(R.string.workspace_android_template_native_xml),
                    subtitle = stringResource(R.string.workspace_android_template_native_xml_desc),
                    onClick = {
                        onDismiss()
                        onPickNativeXml()
                    }
                )
            }
        }
    }
}
