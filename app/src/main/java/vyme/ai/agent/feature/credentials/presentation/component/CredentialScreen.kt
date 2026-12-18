package vyme.ai.agent.feature.credentials.presentation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import vyme.ai.agent.core.ui.AppSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.theme.semanticColors
import vyme.ai.agent.core.ui.FloatingTabBar
import vyme.ai.agent.core.ui.FloatingTabItem
import vyme.ai.agent.core.ui.SwipeToDeleteRow
import vyme.ai.agent.feature.credentials.domain.model.GitCredential
import vyme.ai.agent.feature.credentials.presentation.CredentialViewModel
import vyme.ai.agent.feature.git.presentation.component.SectionHeader
import vyme.ai.agent.feature.settings.presentation.component.SettingsDivider
import vyme.ai.agent.feature.settings.presentation.component.SettingsGroup
import vyme.ai.agent.feature.settings.presentation.component.SettingsGroup
import vyme.ai.agent.feature.settings.presentation.component.SettingsRow
import vyme.ai.agent.feature.settings.presentation.component.settingsLightMode
import vyme.ai.agent.feature.settings.presentation.component.settingsPageBackground
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Github
import compose.icons.feathericons.Key
import compose.icons.feathericons.Plus
import compose.icons.feathericons.User

/**
 * Separate pages for credentials and signatures: Use the floating tab at the bottom to switch between the "Signature" and "Credentials" tabs.
 * Add "+" in the top bar to add a credential, and use [CredentialEditorSheet] to pop up in the edit/new mode.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CredentialScreen(
    viewModel: CredentialViewModel,
    onNavigateBack: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // Re-read the signature every time you enter: The user may change the project-level/global signature in the terminal to avoid echoing stale null values.
    LaunchedEffect(Unit) { viewModel.refreshIdentity() }

    // toast → Snackbar One-time consumption.
    LaunchedEffect(state.toast) {
        state.toast?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeToast()
        }
    }

    // The scrolling status of the two tabs is raised to the page level, and "whether it is scrolling" is aggregated to weaken the scrolling of the bottom tab bar.
    val identityScrollState = rememberScrollState()
    val credentialListState = rememberLazyListState()
    val pagerState = rememberPagerState(initialPage = 0) { 2 }
    val tabsScrolling by remember {
        derivedStateOf {
            identityScrollState.isScrollInProgress || credentialListState.isScrollInProgress
        }
    }

    // editingCredential != null -> edit existing; editingCredential == null && isAddingCredential -> add new; otherwise list state.
    var editingCredential by remember { mutableStateOf<GitCredential?>(null) }
    var isAddingCredential by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = settingsPageBackground(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.git_credentials_and_identity)) },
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
                    IconButton(onClick = { isAddingCredential = true }) {
                        Icon(FeatherIcons.Plus, contentDescription = stringResource(R.string.credential_add))
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { tab ->
                when (tab) {
                    0 -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(identityScrollState)
                            .padding(horizontal = Spacing.lg)
                            // Leave the height of the floating tab bar at the bottom: when scrolling, the content can scroll through the tab area and be faded by the mask.
                            // When scrolling to the bottom, the last item stops above the tab and is not blocked.
                            .padding(bottom = 70.dp)
                    ) {
                        GitUserIdentityCard(
                            initialName = state.userName,
                            initialEmail = state.userEmail,
                            initialRepoUrl = state.repoUrl,
                            globalHint = state.globalUserName,
                            onSave = viewModel::saveUserIdentity
                        )
                        if (state.isRemote) {
                            Spacer(Modifier.height(Spacing.md))
                            SettingsGroup {
                                SettingsRow(
                                    icon = FeatherIcons.Key,
                                    title = stringResource(R.string.credential_auto_inject_title),
                                    subtitle = stringResource(R.string.credential_auto_inject_hint),
                                    trailing = {
                                        AppSwitch(
                                            checked = state.autoInjectEnabled,
                                            onCheckedChange = viewModel::setAutoInject
                                        )
                                    }
                                )
                            }
                        }
                    }
                    1 -> if (state.credentials.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(Spacing.lg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.credential_empty_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            state = credentialListState,
                            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, bottom = 70.dp),
                            verticalArrangement = Arrangement.spacedBy(Spacing.md)
                        ) {
                            item(key = "header") {
                                SectionHeader(stringResource(R.string.git_credentials_count, state.credentials.size))
                            }
                            item(key = "credential-group") {
                                SettingsGroup {
                                    state.credentials.forEachIndexed { index, cred ->
                                        if (index > 0) SettingsDivider()
                                        CredentialItem(
                                            credential = cred,
                                            onEdit = { editingCredential = cred },
                                            onDelete = { viewModel.deleteCredential(cred.id) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            FloatingTabBar(
                pagerState = pagerState,
                items = listOf(
                    FloatingTabItem(FeatherIcons.User, stringResource(R.string.git_tab_identity)),
                    FloatingTabItem(FeatherIcons.Key, stringResource(R.string.git_tab_credentials))
                ),
                maskColor = settingsPageBackground(),
                isScrolling = tabsScrolling,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }

    val editing = editingCredential
    if (editing != null) {
        CredentialEditorSheet(
            initial = editing,
            onDismiss = { editingCredential = null },
            onSave = { viewModel.saveCredential(it); editingCredential = null }
        )
    }

    if (isAddingCredential) {
        CredentialEditorSheet(
            initial = null,
            onDismiss = { isAddingCredential = false },
            onSave = { viewModel.saveCredential(it); isAddingCredential = false }
        )
    }

    // Entering the server for the first time in remote mode: Ask if you need vyme to automatically inject credentials
    if (state.showAutoInjectPrompt) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissAutoInjectPrompt(false) },
            title = { Text(stringResource(R.string.credential_auto_inject_prompt_title)) },
            text = { Text(stringResource(R.string.credential_auto_inject_prompt_body)) },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissAutoInjectPrompt(true) }) {
                    Text(stringResource(R.string.credential_auto_inject_enable))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissAutoInjectPrompt(false) }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@Composable
private fun CredentialItem(
    credential: GitCredential,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    SwipeToDeleteRow(
        onDelete = onDelete,
        onClick = onEdit
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // The icon square on the left: consistent with the container/remote connection line, the icon displays the platform logo (github/gitee) according to host, and the rest fall back to Key.
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                PlatformIcon(
                    host = credential.host,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(Modifier.width(Spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = credential.host,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Normal,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    HostBadge(host = credential.host)
                }
                Text(
                    text = credential.username,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // The greater than sign on the right: It is consistent with the remote connection/MCP line. Click to edit the entire line.
            Icon(
                imageVector = FeatherIcons.ChevronRight,
                contentDescription = stringResource(R.string.common_edit),
                tint = MaterialTheme.semanticColors.subtleText,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * Platform icon: Press host to display the corresponding Git hosting service logo (currently supports GitHub / Gitee),
 * The rest of the fallback universal key icons. A single color tint, consistent with the container/image page system logo.
 */
@Composable
private fun PlatformIcon(host: String, modifier: Modifier = Modifier) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    when {
        host.contains("github", ignoreCase = true) ->
            Icon(FeatherIcons.Github, contentDescription = null, tint = tint, modifier = modifier)
        host.contains("gitee", ignoreCase = true) ->
            Icon(painterResource(R.drawable.logo_gitee), contentDescription = null, tint = tint, modifier = modifier)
        else ->
            Icon(FeatherIcons.Key, contentDescription = null, tint = tint, modifier = modifier)
    }
}

/** Remote host brand badge: Identify common Git hosting services by host and display the brand name. If unknown, take the first domain name of the host. */
@Composable
private fun HostBadge(host: String) {
    val label = remember(host) { hostBadgeLabel(host) }
    val color = MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(Radius.pill))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1
        )
    }
}

private fun hostBadgeLabel(host: String): String {
    val clean = host
        .removePrefix("https://")
        .removePrefix("http://")
        .substringBefore('/')
        .substringBefore(':')
    return when {
        clean.contains("github", ignoreCase = true) -> "GitHub"
        clean.contains("gitlab", ignoreCase = true) -> "GitLab"
        clean.contains("gitee", ignoreCase = true) -> "Gitee"
        clean.contains("bitbucket", ignoreCase = true) -> "Bitbucket"
        clean.contains("codeberg", ignoreCase = true) -> "Codeberg"
        clean.contains("azure", ignoreCase = true) || clean.contains("visualstudio", ignoreCase = true) -> "Azure DevOps"
        else -> clean.substringBefore('.').ifBlank { clean }.replaceFirstChar { it.uppercase() }
    }
}
