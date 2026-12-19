package vyme.ai.agent.feature.settings.presentation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.ui.AppSwitch
import vyme.ai.agent.core.ui.AppTextField
import vyme.ai.agent.feature.settings.data.repository.E2bConfig
import vyme.ai.agent.feature.settings.presentation.E2bTestUiState
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.Eye
import compose.icons.feathericons.EyeOff

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun E2bDetailScreen(
    saved: E2bConfig,
    testState: E2bTestUiState,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    onSave: (E2bConfig) -> Unit,
    onTest: (E2bConfig) -> Unit
) {
    var enabled by rememberSaveable(saved.enabled) { mutableStateOf(saved.enabled) }
    var apiKey by rememberSaveable(saved.apiKey) { mutableStateOf(saved.apiKey) }
    var apiUrl by rememberSaveable(saved.apiUrl) { mutableStateOf(saved.apiUrl) }
    var template by rememberSaveable(saved.template) { mutableStateOf(saved.template) }
    var timeoutSec by rememberSaveable(saved.timeoutSec) { mutableStateOf(saved.timeoutSec.toString()) }
    var sandboxId by rememberSaveable(saved.sandboxId) { mutableStateOf(saved.sandboxId) }
    var apiKeyVisible by rememberSaveable { mutableStateOf(false) }

    fun currentConfig() = E2bConfig(
        enabled = enabled,
        apiKey = apiKey,
        apiUrl = apiUrl.ifBlank { E2bConfig.DEFAULT_API_URL },
        template = template.ifBlank { E2bConfig.DEFAULT_TEMPLATE },
        timeoutSec = timeoutSec.toIntOrNull() ?: E2bConfig.DEFAULT_TIMEOUT_SEC,
        sandboxId = sandboxId
    )

    Scaffold(
        containerColor = settingsPageBackground(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = settingsPageBackground(),
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                title = { Text(stringResource(R.string.remote_env_e2b)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(FeatherIcons.ArrowLeft, contentDescription = stringResource(R.string.common_back))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl)
        ) {
            SettingsGroupHeader(text = stringResource(R.string.remote_env_status_header))
            SettingsGroup {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.common_enabled),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = stringResource(R.string.remote_env_e2b_enabled_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    AppSwitch(
                        checked = enabled,
                        onCheckedChange = { enabled = it }
                    )
                }
            }

            SettingsGroupHeader(text = stringResource(R.string.remote_env_keys_header))
            SettingsGroup {
                AppTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = stringResource(R.string.remote_env_api_key),
                    placeholder = stringResource(R.string.remote_env_e2b_api_key_hint),
                    singleLine = true,
                    visualTransformation = if (apiKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Icon(
                            imageVector = if (apiKeyVisible) FeatherIcons.EyeOff else FeatherIcons.Eye,
                            contentDescription = stringResource(
                                if (apiKeyVisible) R.string.provider_hide_api_key else R.string.provider_show_api_key
                            ),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(24.dp)
                                .clickable { apiKeyVisible = !apiKeyVisible }
                                .padding(2.dp)
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
                )
                AppTextField(
                    value = apiUrl,
                    onValueChange = { apiUrl = it },
                    label = stringResource(R.string.remote_env_api_url),
                    placeholder = E2bConfig.DEFAULT_API_URL,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
                )
                AppTextField(
                    value = template,
                    onValueChange = { template = it },
                    label = stringResource(R.string.remote_env_template),
                    placeholder = E2bConfig.DEFAULT_TEMPLATE,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
                )
                AppTextField(
                    value = timeoutSec,
                    onValueChange = { timeoutSec = it.filter(Char::isDigit) },
                    label = stringResource(R.string.remote_env_e2b_timeout),
                    placeholder = E2bConfig.DEFAULT_TIMEOUT_SEC.toString(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
                )
                AppTextField(
                    value = sandboxId,
                    onValueChange = { sandboxId = it },
                    label = stringResource(R.string.remote_env_e2b_sandbox_id),
                    placeholder = stringResource(R.string.remote_env_e2b_sandbox_id_hint),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
                )
                Spacer(Modifier.height(Spacing.sm))
            }

            Spacer(Modifier.height(Spacing.md))
            Button(
                onClick = { onSave(currentConfig()) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.common_save))
            }

            SettingsGroupHeader(text = stringResource(R.string.remote_env_probe_header))
            SettingsGroup {
                Column(modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md)) {
                    Text(
                        text = stringResource(R.string.remote_env_e2b_probe_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(Spacing.md))
                    Button(
                        onClick = { onTest(currentConfig()) },
                        enabled = testState !is E2bTestUiState.Running && apiKey.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (testState is E2bTestUiState.Running) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(Spacing.sm))
                        }
                        Text(stringResource(R.string.remote_env_test_connection))
                    }
                    when (val state = testState) {
                        is E2bTestUiState.Success -> {
                            Spacer(Modifier.height(Spacing.sm))
                            Text(
                                text = state.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        is E2bTestUiState.Failure -> {
                            Spacer(Modifier.height(Spacing.sm))
                            Text(
                                text = state.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        else -> {}
                    }
                }
            }

            SettingsGroupHeader(text = stringResource(R.string.remote_env_arsenal_header))
            SettingsGroup {
                E2bAbilityRow(
                    titleRes = R.string.remote_env_e2b_ability_lifecycle,
                    bodyRes = R.string.remote_env_e2b_ability_lifecycle_desc
                )
                SettingsDivider()
                E2bAbilityRow(
                    titleRes = R.string.remote_env_e2b_ability_shell,
                    bodyRes = R.string.remote_env_e2b_ability_shell_desc
                )
                SettingsDivider()
                E2bAbilityRow(
                    titleRes = R.string.remote_env_e2b_ability_files,
                    bodyRes = R.string.remote_env_e2b_ability_files_desc
                )
            }
            Text(
                text = stringResource(R.string.remote_env_e2b_ability_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Spacing.md, top = Spacing.sm, end = Spacing.md)
            )
        }
    }
}

@Composable
private fun E2bAbilityRow(titleRes: Int, bodyRes: Int) {
    Column(modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 10.dp)) {
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
        )
        Text(
            text = stringResource(bodyRes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
