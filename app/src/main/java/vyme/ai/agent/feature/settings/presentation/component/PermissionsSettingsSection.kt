package vyme.ai.agent.feature.settings.presentation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.ui.AppSwitch
import vyme.ai.agent.core.ui.AppTextField
import vyme.ai.agent.core.ui.SegmentedTabs
import vyme.ai.agent.core.ui.SwipeToDeleteRow
import vyme.ai.agent.feature.agent.domain.permission.HighRiskMatchType
import vyme.ai.agent.feature.agent.domain.permission.HighRiskRule
import vyme.ai.agent.feature.settings.data.repository.CommandAuthLevel
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertTriangle
import compose.icons.feathericons.Check
import compose.icons.feathericons.Filter
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Zap
import kotlinx.coroutines.delay

/**
 * "Tool Authorization" secondary page: iOS group list consistent with other secondary pages of the settings page.
 * At the top are the three levels of "Command Authorization" (autonomous execution/rule interception/full authority);
 * Below it is the management of "high-risk interception rules" (default + user-created, can be switched/edited/delete/restored to default).
 *
 * The old "Safety Protection" switch and "Current Project/Global" memory rules have been completely removed: the authorization caliber has been unified to the third gear +
 * Regarding the mechanism of high-risk rules - the old project/global ALLOW rules will take effect before the gear, which is equivalent to bypassing high-risk interception and causing semantic conflicts.
 */
@Composable
internal fun PermissionsSection(
    commandAuthLevel: CommandAuthLevel,
    highRiskRules: List<HighRiskRule>,
    onSelectAuthLevel: (CommandAuthLevel) -> Unit,
    onToggleHighRiskRule: (HighRiskRule, Boolean) -> Unit,
    onSaveHighRiskRule: (HighRiskRule, Boolean) -> Unit,
    onDeleteHighRiskRule: (HighRiskRule) -> Unit,
    onResetHighRiskRules: () -> Unit
) {
    // Forced confirmation (countdown) before switching to "Full Permission".
    var showFullAccessConfirm by remember { mutableStateOf(false) }
    // High-risk rule editing/adding pop-up target; isNew distinguishes between adding and editing.
    var editingHighRiskRule by remember { mutableStateOf<HighRiskRule?>(null) }
    var editingIsNew by remember { mutableStateOf(false) }
    var showResetPresetsConfirm by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.lg)
            .padding(bottom = Spacing.xl),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        // ── Command authorization gear ──
        SettingsGroupHeader(text = stringResource(R.string.perm_auth_group))
        SettingsGroup {
            AuthLevelRow(
                icon = FeatherIcons.Zap,
                title = stringResource(R.string.perm_auth_autonomous),
                subtitle = stringResource(R.string.perm_auth_autonomous_desc),
                selected = commandAuthLevel == CommandAuthLevel.AUTONOMOUS,
                onClick = { onSelectAuthLevel(CommandAuthLevel.AUTONOMOUS) }
            )
            SettingsDivider()
            AuthLevelRow(
                icon = FeatherIcons.Filter,
                title = stringResource(R.string.perm_auth_rule_based),
                subtitle = stringResource(R.string.perm_auth_rule_based_desc),
                selected = commandAuthLevel == CommandAuthLevel.RULE_BASED,
                onClick = { onSelectAuthLevel(CommandAuthLevel.RULE_BASED) }
            )
            SettingsDivider()
            AuthLevelRow(
                icon = FeatherIcons.AlertTriangle,
                title = stringResource(R.string.perm_auth_full_access),
                subtitle = stringResource(R.string.perm_auth_full_access_desc),
                selected = commandAuthLevel == CommandAuthLevel.FULL_ACCESS,
                danger = true,
                onClick = {
                    if (commandAuthLevel == CommandAuthLevel.FULL_ACCESS) {
                        Unit
                    } else {
                        showFullAccessConfirm = true
                    }
                }
            )
        }

        // ── High-risk interception rules──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsGroupHeader(
                text = stringResource(R.string.perm_high_risk_group),
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(R.string.perm_high_risk_reset),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { showResetPresetsConfirm = true }
            )
        }
        if (commandAuthLevel != CommandAuthLevel.RULE_BASED) {
            Text(
                text = stringResource(R.string.perm_high_risk_note_inactive),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Spacing.md)
            )
        }
        SettingsGroup {
            if (highRiskRules.isEmpty()) {
                RuleEmptyHint(stringResource(R.string.perm_high_risk_empty))
            } else {
                highRiskRules.forEachIndexed { index, rule ->
                    if (index > 0) SettingsDivider()
                    HighRiskRuleRow(
                        rule = rule,
                        onToggle = { enabled -> onToggleHighRiskRule(rule, enabled) },
                        onClick = {
                            editingHighRiskRule = rule
                            editingIsNew = false
                        },
                        onDelete = { onDeleteHighRiskRule(rule) }
                    )
                }
            }
            SettingsDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        editingHighRiskRule = HighRiskRule(
                            id = "user-${System.currentTimeMillis()}",
                            pattern = "",
                            matchType = HighRiskMatchType.PREFIX,
                            category = "",
                            description = "",
                            enabled = true,
                            builtin = false
                        )
                        editingIsNew = true
                    }
                    .padding(horizontal = Spacing.lg, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = FeatherIcons.Plus,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(Spacing.md))
                Text(
                    text = stringResource(R.string.perm_high_risk_add),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

    }

    if (showFullAccessConfirm) {
        CountdownConfirmDialog(
            title = stringResource(R.string.perm_full_access_confirm_title),
            message = stringResource(R.string.perm_full_access_confirm_message),
            onConfirm = {
                onSelectAuthLevel(CommandAuthLevel.FULL_ACCESS)
                showFullAccessConfirm = false
            },
            onDismiss = { showFullAccessConfirm = false }
        )
    }

    if (showResetPresetsConfirm) {
        AlertDialog(
            onDismissRequest = { showResetPresetsConfirm = false },
            title = { Text(stringResource(R.string.perm_high_risk_reset_confirm_title)) },
            text = { Text(stringResource(R.string.perm_high_risk_reset_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    onResetHighRiskRules()
                    showResetPresetsConfirm = false
                }) { Text(stringResource(R.string.perm_high_risk_reset)) }
            },
            dismissButton = {
                TextButton(onClick = { showResetPresetsConfirm = false }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    editingHighRiskRule?.let { rule ->
        HighRiskRuleEditDialog(
            initial = rule,
            isNew = editingIsNew,
            onDismiss = { editingHighRiskRule = null },
            onConfirm = { saved ->
                onSaveHighRiskRule(saved, editingIsNew)
                editingHighRiskRule = null
            }
        )
    }
}

/** Gear radio selection row: icon + title/subtitle, check mark on the right side; use the wrong color for dangerous item titles. */
@Composable
private fun AuthLevelRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    danger: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.lg, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = when {
                danger -> MaterialTheme.colorScheme.error
                selected -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(Spacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        if (selected) {
            Spacer(Modifier.width(Spacing.sm))
            Icon(
                imageVector = FeatherIcons.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * High-risk rule row: Classification logo + Hazard description (primary) + Matching mode/type (secondary), enable switch on the right;
 * Click to enter the editing pop-up window, swipe left to delete (after deleting the default, you can use "Restore Default" to retrieve it).
 */
@Composable
private fun HighRiskRuleRow(
    rule: HighRiskRule,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    SwipeToDeleteRow(onDelete = onDelete, onClick = onClick) {
        // Consistent with other sliding rows in the project: Spacing.lg left and right, 12.dp vertically
        // (The original end=Spacing.xs will make the switch 12dp more to the right than the "Command Authorization Gear" rows).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CategoryBadge(text = rule.category.ifBlank { stringResource(R.string.perm_high_risk_custom_category) })
                    if (rule.builtin) {
                        Spacer(Modifier.width(Spacing.xs))
                        CategoryBadge(
                            text = stringResource(R.string.perm_high_risk_builtin_badge),
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
                Text(
                    text = rule.description.ifBlank { rule.pattern },
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Text(
                    text = rule.pattern + " · " + stringResource(
                        if (rule.matchType == HighRiskMatchType.REGEX) {
                            R.string.perm_high_risk_match_regex
                        } else {
                            R.string.perm_high_risk_match_prefix
                        }
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            AppSwitch(checked = rule.enabled, onCheckedChange = onToggle)
        }
    }
}

/** Category/Default logo: Capsule small letters on a light background in theme color. */
@Composable
private fun CategoryBadge(text: String, color: Color = MaterialTheme.colorScheme.primary) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(Radius.pill))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
    }
}

/** High-risk rule editing/new pop-up window: matching mode + prefix/regular switching + danger description + classification. */
@Composable
private fun HighRiskRuleEditDialog(
    initial: HighRiskRule,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (HighRiskRule) -> Unit
) {
    var pattern by remember { mutableStateOf(initial.pattern) }
    var matchType by remember { mutableStateOf(initial.matchType) }
    var description by remember { mutableStateOf(initial.description) }
    var category by remember { mutableStateOf(initial.category) }
    val matchTypes = HighRiskMatchType.values()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (isNew) R.string.perm_high_risk_add else R.string.perm_high_risk_edit
                )
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AppTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = stringResource(R.string.perm_high_risk_pattern),
                    placeholder = stringResource(R.string.perm_high_risk_pattern_hint),
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth()
                )
                SegmentedTabs(
                    selected = matchTypes.indexOf(matchType).coerceAtLeast(0),
                    labels = listOf(
                        stringResource(R.string.perm_high_risk_match_prefix),
                        stringResource(R.string.perm_high_risk_match_regex)
                    ),
                    onSelect = { matchType = matchTypes[it] }
                )
                AppTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = stringResource(R.string.perm_high_risk_desc),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                AppTextField(
                    value = category,
                    onValueChange = { category = it },
                    label = stringResource(R.string.perm_high_risk_category),
                    placeholder = stringResource(R.string.perm_high_risk_custom_category),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        initial.copy(
                            pattern = pattern.trim(),
                            matchType = matchType,
                            description = description.trim(),
                            category = category.trim()
                        )
                    )
                },
                enabled = pattern.isNotBlank()
            ) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

/** Countdown seconds for the "Disable Security Interception" confirmation box. */
private const val SAFETY_CONFIRM_COUNTDOWN_SECONDS = 5

/** Mandatory confirmation box for high-risk operations: The confirmation button has a 5-second countdown and cannot be clicked before the countdown ends. */
@Composable
internal fun CountdownConfirmDialog(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    var secondsLeft by remember { mutableIntStateOf(SAFETY_CONFIRM_COUNTDOWN_SECONDS) }
    LaunchedEffect(Unit) {
        while (secondsLeft > 0) {
            delay(1_000)
            secondsLeft--
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = secondsLeft == 0
            ) {
                Text(
                    if (secondsLeft > 0) {
                        stringResource(R.string.perm_safety_confirm_action, secondsLeft)
                    } else {
                        stringResource(R.string.perm_safety_confirm_action_ready)
                    }
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

/** Empty state in the group: one line of gray text, aligned with the line content. */
@Composable
private fun RuleEmptyHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 12.dp)
    )
}

