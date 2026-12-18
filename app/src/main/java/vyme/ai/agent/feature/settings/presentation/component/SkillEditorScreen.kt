package vyme.ai.agent.feature.settings.presentation.component

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.ui.AppTextField
import vyme.ai.agent.feature.agent.domain.skill.SkillForm
import vyme.ai.agent.feature.agent.domain.skill.SkillSaveError
import vyme.ai.agent.feature.agent.domain.skill.SkillScope
import vyme.ai.agent.feature.settings.presentation.SkillSaveState
import vyme.ai.agent.feature.settings.presentation.SkillUiEntry
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft

/**
 * Skill new/edit page: comes with its own top bar (consistent with [SubAgentEditorScreen], cannot be embedded in the Scaffold of the settings page).
 *
 * The form field corresponds to the frontmatter and text of `SKILL.md` and is written back to the file by SkillParser.serialize when saving.
 * Therefore, the skills built into the App are completely equivalent to the handwriting skills, and you can continue to use the text editor to modify them.
 *
 * @param initial editing target; null means new.
 * @param onSaved Called back after successful saving, bringing back the name after saving (the changed name is the new name) for the caller to locate the details page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SkillEditorScreen(
    initial: SkillUiEntry?,
    saveState: SkillSaveState,
    onSave: (SkillForm, SkillScope) -> Unit,
    onSaved: (String) -> Unit,
    onNavigateBack: () -> Unit,
    defaultScope: SkillScope = SkillScope.GLOBAL
) {
    var name by rememberSaveable { mutableStateOf(initial?.name ?: "") }
    var description by rememberSaveable { mutableStateOf(initial?.description ?: "") }
    var instructions by rememberSaveable { mutableStateOf(initial?.instructions ?: "") }
    var scopeIsGlobal by rememberSaveable {
        mutableStateOf(initial?.scope?.let { it == SkillScope.GLOBAL } ?: (defaultScope == SkillScope.GLOBAL))
    }

    LaunchedEffect(saveState) {
        if (saveState is SkillSaveState.Saved) onSaved(name.trim())
    }

    BackHandler { onNavigateBack() }

    val scope = if (scopeIsGlobal) SkillScope.GLOBAL else SkillScope.PROJECT
    val canSave = name.isNotBlank() && instructions.isNotBlank()

    Scaffold(
        containerColor = settingsPageBackground(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            if (initial == null) R.string.skills_editor_new else R.string.skills_editor_edit
                        )
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = settingsPageBackground(),
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(FeatherIcons.ArrowLeft, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    TextButton(
                        enabled = canSave && saveState !is SkillSaveState.Saving,
                        onClick = {
                            onSave(
                                SkillForm(
                                    name = name.trim(),
                                    description = description.trim(),
                                    instructions = instructions.trim(),
                                    requiredTools = initial?.requiredTools ?: emptyList()
                                ),
                                scope
                            )
                        }
                    ) {
                        if (saveState is SkillSaveState.Saving) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Text(stringResource(R.string.common_save))
                        }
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
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            (saveState as? SkillSaveState.Failed)?.let { failed ->
                Text(
                    text = stringResource(failed.error.messageRes()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = Spacing.sm)
                )
            }

            SettingsGroupHeader(text = stringResource(R.string.skills_editor_basic))
            SettingsGroup {
                Column(
                    modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md)
                ) {
                    AppTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = stringResource(R.string.common_name),
                        placeholder = stringResource(R.string.skills_name_hint),
                        singleLine = true
                    )
                    AppTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = stringResource(R.string.skills_description),
                        placeholder = stringResource(R.string.skills_description_hint),
                        singleLine = false,
                        minLines = 2,
                        maxLines = 4
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        Text(
                            text = stringResource(R.string.skills_editor_scope),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        // The scope determines where the skill directory is located. Changing the scope of an existing skill is equivalent to moving the directory. This option is only allowed when creating a new one.
                        FilterChip(
                            selected = !scopeIsGlobal,
                            enabled = initial == null,
                            onClick = { scopeIsGlobal = false },
                            label = { Text(stringResource(R.string.skills_scope_project)) }
                        )
                        FilterChip(
                            selected = scopeIsGlobal,
                            enabled = initial == null,
                            onClick = { scopeIsGlobal = true },
                            label = { Text(stringResource(R.string.skills_scope_global)) }
                        )
                    }
                }
            }

            SettingsGroupHeader(text = stringResource(R.string.skills_instructions))
            SettingsGroup {
                AppTextField(
                    value = instructions,
                    onValueChange = { instructions = it },
                    placeholder = stringResource(R.string.skills_instructions_hint),
                    singleLine = false,
                    minLines = 8,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = 12.dp)
                )
            }
        }
    }
}

private fun SkillSaveError.messageRes(): Int = when (this) {
    SkillSaveError.INVALID_NAME -> R.string.skills_editor_error_invalid_name
    SkillSaveError.EMPTY_INSTRUCTIONS -> R.string.skills_editor_error_empty_instructions
    SkillSaveError.NAME_CONFLICT -> R.string.skills_editor_error_name_conflict
    SkillSaveError.IO_FAILED -> R.string.skills_editor_error_io
}
