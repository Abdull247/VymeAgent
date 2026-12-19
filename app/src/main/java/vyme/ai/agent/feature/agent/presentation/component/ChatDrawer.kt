package vyme.ai.agent.feature.agent.presentation.component

import vyme.ai.agent.feature.agent.domain.model.AppMode
import android.os.SystemClock
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import vyme.ai.agent.core.ui.AdaptiveModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import vyme.ai.agent.feature.agent.domain.session.SessionUseCase
import vyme.ai.agent.feature.onboarding.domain.OnboardingStep
import vyme.ai.agent.feature.onboarding.presentation.onboardingTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.theme.semanticColors
import vyme.ai.agent.core.ui.SegmentedTabs
import vyme.ai.agent.core.ui.rememberImeBottomInset
import vyme.ai.agent.feature.settings.presentation.component.ModelSearchField
import vyme.ai.agent.feature.settings.presentation.component.SettingsDivider
import vyme.ai.agent.feature.settings.presentation.component.SettingsGroup
import vyme.ai.agent.feature.settings.presentation.component.SettingsGroupHeader
import vyme.ai.agent.feature.settings.presentation.component.SettingsRow
import vyme.ai.agent.feature.settings.presentation.component.settingsPageBackground
import vyme.ai.agent.feature.agent.domain.model.ChatSession
import vyme.ai.agent.feature.agent.presentation.AgentUIState
import vyme.ai.agent.feature.agent.presentation.ChatSearchHit
import vyme.ai.agent.feature.agent.presentation.ChatSearchState
import vyme.ai.agent.feature.agent.presentation.BrowseClipboard
import vyme.ai.agent.feature.agent.presentation.FileBrowseState
import vyme.ai.agent.feature.agent.presentation.FileTreeNode
import vyme.ai.agent.feature.workspace.domain.isValidFileEntryName
import vyme.ai.agent.core.ui.ChevronRotationStyle
import vyme.ai.agent.core.ui.ExpandableChevronIcon
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.CheckSquare
import compose.icons.feathericons.Clipboard
import compose.icons.feathericons.Copy
import compose.icons.feathericons.Download
import compose.icons.feathericons.Edit2
import compose.icons.feathericons.FilePlus
import compose.icons.feathericons.Folder
import compose.icons.feathericons.FolderPlus
import compose.icons.feathericons.RefreshCw
import compose.icons.feathericons.Settings
import compose.icons.feathericons.Trash2
import compose.icons.feathericons.X
import androidx.compose.ui.res.stringResource
import vyme.ai.agent.R
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import vyme.ai.agent.feature.workspace.domain.model.Workspace
import vyme.ai.agent.feature.workspace.domain.model.WorkspaceEnvironment
import compose.icons.feathericons.Archive
import compose.icons.feathericons.Check
import compose.icons.feathericons.Code
import compose.icons.feathericons.Edit
import compose.icons.feathericons.GitBranch
import compose.icons.feathericons.Grid
import compose.icons.feathericons.Cloud
import compose.icons.feathericons.Server
import compose.icons.feathericons.Smartphone
import compose.icons.feathericons.Terminal

/**
 * Sidebar content: Tab at the top to switch "Session"/"File", and "Settings" entry card at the bottom.
 * Tab0 is the root session list, and session rows with subagents can be expanded in place; Tab1 is the file tree of the current workspace.
 */
@Composable
fun ChatDrawerContent(
    workspaces: List<Workspace>,
    currentWorkspaceName: String?,
    onSelectWorkspace: (String) -> Unit,
    onProjectMenuOpened: () -> Unit,
    hasRunningSessions: () -> Boolean,
    onOpenProjects: () -> Unit,
    onOpenEditor: () -> Unit,
    onOpenGit: () -> Unit,
    onOpenTerminal: () -> Unit = {},
    selectedEnvironment: WorkspaceEnvironment = WorkspaceEnvironment.DEVICE,
    instaboxReady: Boolean = false,
    e2bReady: Boolean = false,
    onSelectEnvironment: (WorkspaceEnvironment) -> Unit = {},
    onOpenRemoteEnvironments: () -> Unit = {},
    onNewChat: () -> Unit,
    appMode: AppMode = AppMode.CHAT,
    onAppModeChange: (AppMode) -> Unit = {},
    sessions: List<ChatSession>,
    currentSessionId: String?,
    agentStates: Map<String, AgentUIState>,
    awaitingPermissionSessionIds: Set<String> = emptySet(),
    onSelect: (ChatSession) -> Unit,
    onDelete: (ChatSession) -> Unit,
    onDeleteSessions: ((Set<String>) -> Unit)? = null,
    onRename: (ChatSession, String) -> Unit,
    onTogglePin: (ChatSession) -> Unit,
    onExport: (ChatSession) -> Unit,
    subSessionsByParent: Map<String, List<ChatSession>> = emptyMap(),
    browseState: FileBrowseState,
    expandedPaths: Set<String>,
    expandingPath: String? = null,
    fileOpPaths: Set<String> = emptySet(),
    clipboard: BrowseClipboard? = null,
    pasteConflict: Pair<String, String>? = null,
    onToggleExpand: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onRefreshBrowse: () -> Unit,
    onCreateFile: (String, String) -> Unit,
    onCreateFolder: (String, String) -> Unit,
    onRenameEntry: (String, String) -> Unit,
    onDeleteEntry: (String) -> Unit,
    onCopyEntry: (String, String) -> Unit,
    onCutEntry: (String, String) -> Unit,
    onPasteEntry: (String, (Boolean) -> Unit) -> Unit,
    onPasteOverwrite: () -> Unit,
    onCancelPasteOverwrite: () -> Unit,
    onClearClipboard: () -> Unit,
    onImportFiles: (String) -> Unit = {},
    onImportFolder: (String) -> Unit = {},
    onCopyPath: (String) -> Unit = {},
    onNavigateToSettings: () -> Unit,
    searchQuery: String,
    searchState: ChatSearchState,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onOpenSearchHit: (ChatSearchHit) -> Unit,
    modifier: Modifier = Modifier
) {
    // tab and expanded state are saveable: after the sidebar is retracted under the large screen, the entire subtree will leave the combination (see MainActivity's
    // SaveableStateProvider), saving with remember will reset it back to the "Conversation" page every time you return to the chat page.
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    var isSelectionMode by rememberSaveable { mutableStateOf(false) }
    val selectedSessionIds = remember { mutableStateListOf<String>() }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<ChatSession?>(null) }
    var pendingRename by remember { mutableStateOf<ChatSession?>(null) }
    var menuSession by remember { mutableStateOf<ChatSession?>(null) }
    val listState = rememberLazyListState()

    BackHandler(enabled = isSelectionMode) {
        isSelectionMode = false
        selectedSessionIds.clear()
    }

    // Click on the conversation/reopen the sidebar to keep the original scroll position; only scroll back to the top when the last reply time of the same conversation changes (message sent/reply received).
    var lastTouched by remember { mutableStateOf<Pair<String?, Long?>?>(null) }
    val currentUpdatedAt = sessions.firstOrNull { it.id == currentSessionId }?.updatedAt
    LaunchedEffect(currentSessionId, currentUpdatedAt) {
        val cur = currentSessionId to currentUpdatedAt
        val prev = lastTouched
        lastTouched = cur
        if (prev != null && prev.first == cur.first && prev.second != cur.second) {
            listState.scrollToItem(0)
        }
    }

    val edgeColor = MaterialTheme.colorScheme.outlineVariant
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(settingsPageBackground())
            .drawWithContent {
                drawContent()
                val s = 1.dp.toPx()
                val r = 28.dp.toPx()
                val x = size.width - s / 2
                val edge = Path().apply {
                    moveTo(x - r, s / 2)
                    quadraticBezierTo(x, s / 2, x, r)
                    lineTo(x, size.height - r)
                    quadraticBezierTo(x, size.height - s / 2, x - r, size.height - s / 2)
                }
                drawPath(edge, edgeColor, style = Stroke(s))
            }
            .windowInsetsPadding(
                WindowInsets.systemBars.only(
                    WindowInsetsSides.Horizontal + WindowInsetsSides.Top + WindowInsetsSides.Bottom
                )
            )
            .padding(horizontal = Spacing.md)
            .padding(bottom = Spacing.lg),
        // The bars sit flush against their fades; the body content brings its own spacing.
        verticalArrangement = Arrangement.Top
    ) {
        val drawerPageColor = settingsPageBackground()
        // Top Tab Switch: fixed. The body below scrolls under a short fade.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(drawerPageColor)
                .padding(start = Spacing.md, top = Spacing.md, bottom = Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Vyme",
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontFamily = AppFonts.Display,
                    letterSpacing = 1.sp
                ),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.width(Spacing.md))
            AppModeSwitcher(mode = appMode, onModeChange = onAppModeChange)
        }
        DrawerDockFade(color = drawerPageColor, fadeFromTop = true)

        if (isSelectionMode) {
            Surface(
                color = MaterialTheme.semanticColors.cardSurface,
                shape = RoundedCornerShape(Radius.mdLarge),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.md, vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            isSelectionMode = false
                            selectedSessionIds.clear()
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = FeatherIcons.X,
                            contentDescription = stringResource(R.string.common_cancel),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(Modifier.width(Spacing.xs))
                    Text(
                        text = stringResource(R.string.chat_sessions_selected_count, selectedSessionIds.size),
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = AppFonts.Interface),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    val allSessionIds: List<String> = remember(sessions, subSessionsByParent) {
                        val ids = mutableListOf<String>()
                        sessions.forEach { s ->
                            ids.add(s.id)
                            subSessionsByParent[s.id]?.forEach { sub -> ids.add(sub.id) }
                        }
                        ids
                    }
                    val allSelected = allSessionIds.isNotEmpty() && selectedSessionIds.size == allSessionIds.size
                    TextButton(onClick = {
                        if (allSelected) {
                            selectedSessionIds.clear()
                        } else {
                            selectedSessionIds.clear()
                            selectedSessionIds.addAll(allSessionIds)
                        }
                    }) {
                        Text(stringResource(if (allSelected) R.string.provider_models_deselect_all else R.string.provider_models_select_all))
                    }
                    IconButton(
                        onClick = { showBatchDeleteConfirm = true },
                        enabled = selectedSessionIds.isNotEmpty(),
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = FeatherIcons.Trash2,
                            contentDescription = stringResource(R.string.chat_batch_delete_title),
                            modifier = Modifier.size(18.dp),
                            tint = if (selectedSessionIds.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                        )
                    }
                }
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            SessionListContent(
                sessions = sessions,
                currentSessionId = currentSessionId,
                agentStates = agentStates,
                awaitingPermissionSessionIds = awaitingPermissionSessionIds,
                subSessionsByParent = subSessionsByParent,
                listState = listState,
                selectionMode = isSelectionMode,
                selectedSessionIds = selectedSessionIds,
                onToggleSelectSession = { s ->
                    if (s.id in selectedSessionIds) selectedSessionIds.remove(s.id)
                    else selectedSessionIds.add(s.id)
                },
                onSelect = onSelect,
                onLongClick = { menuSession = it },
                // The nav rows and the project picker scroll with the sessions: the whole body is
                // one list, so the drawer behaves like a nested scroll view.
                header = {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        DrawerRow(FeatherIcons.Archive, stringResource(R.string.projects_title), onOpenProjects)
                        DrawerRow(FeatherIcons.Grid, stringResource(R.string.drawer_connectors)) {}
                        EnvironmentRow(
                            selected = selectedEnvironment,
                            instaboxReady = instaboxReady,
                            e2bReady = e2bReady,
                            onSelect = onSelectEnvironment,
                            onOpenSettings = onOpenRemoteEnvironments
                        )
                        DrawerRow(FeatherIcons.Code, stringResource(R.string.drawer_editor), onOpenEditor)
                        DrawerRow(FeatherIcons.Terminal, stringResource(R.string.terminal_title), onOpenTerminal)
                        DrawerRow(FeatherIcons.GitBranch, stringResource(R.string.git_title), onOpenGit)
                        if (!isSelectionMode) {
                            ProjectHeader(
                                workspaces = workspaces,
                                currentName = currentWorkspaceName,
                                onOpen = onProjectMenuOpened,
                                hasRunningSessions = hasRunningSessions,
                                onSelect = onSelectWorkspace
                            )
                            Spacer(Modifier.height(Spacing.xs))
                        }
                    }
                }
            )
        }

        DrawerDockFade(color = drawerPageColor, fadeFromTop = false)

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xs),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            RoundButton(
                icon = FeatherIcons.Settings,
                label = stringResource(R.string.chat_settings),
                container = MaterialTheme.colorScheme.surfaceVariant,
                content = MaterialTheme.colorScheme.onSurface,
                onClick = onNavigateToSettings,
                modifier = Modifier.onboardingTarget(OnboardingStep.ENTER_SETTINGS)
            )
            RoundButton(
                icon = FeatherIcons.Edit,
                label = stringResource(R.string.chat_new_session_btn),
                container = MaterialTheme.colorScheme.primary,
                content = MaterialTheme.colorScheme.onPrimary,
                onClick = onNewChat
            )
        }
    }

    pasteConflict?.let { (_, targetPath) ->
        AlertDialog(
            onDismissRequest = onCancelPasteOverwrite,
            title = { Text(stringResource(R.string.file_browser_paste_conflict_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.file_browser_paste_conflict_message,
                        targetPath.substringAfterLast('/')
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = onPasteOverwrite) { Text(stringResource(R.string.common_overwrite)) }
            },
            dismissButton = {
                TextButton(onClick = onCancelPasteOverwrite) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    pendingDelete?.let { session ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.chat_delete_session)) },
            text = { Text(stringResource(R.string.chat_delete_session_confirm, SessionUseCase.displayTitle(session.title))) },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(session)
                    pendingDelete = null
                }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    menuSession?.let { session ->
        SessionActionSheet(
            session = session,
            onTogglePin = {
                menuSession = null
                onTogglePin(session)
            },
            onRename = {
                menuSession = null
                pendingRename = session
            },
            onExport = {
                menuSession = null
                onExport(session)
            },
            onBatchSelect = {
                menuSession = null
                isSelectionMode = true
                selectedSessionIds.clear()
                selectedSessionIds.add(session.id)
            },
            onDelete = {
                menuSession = null
                pendingDelete = session
            },
            onDismiss = { menuSession = null }
        )
    }

    if (showBatchDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = { Text(stringResource(R.string.chat_batch_delete_title)) },
            text = {
                Text(stringResource(R.string.chat_batch_delete_confirm, selectedSessionIds.size))
            },
            confirmButton = {
                TextButton(onClick = {
                    showBatchDeleteConfirm = false
                    val toDelete = selectedSessionIds.toSet()
                    selectedSessionIds.clear()
                    isSelectionMode = false
                    if (onDeleteSessions != null) {
                        onDeleteSessions(toDelete)
                    } else {
                        toDelete.forEach { sid: String ->
                            sessions.firstOrNull { it.id == sid }?.let { onDelete(it) }
                        }
                    }
                }) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    pendingRename?.let { session ->
        ChatRenameDialog(
            title = SessionUseCase.displayTitle(session.title),
            onConfirm = { newTitle ->
                onRename(session, newTitle)
                pendingRename = null
            },
            onDismiss = { pendingRename = null }
        )
    }
}

/**
 * Tab0: Session list. When the search term is not empty, the list area switches to cross-session search results.
 */
@Composable
private fun SessionListTab(
    sessions: List<ChatSession>,
    currentSessionId: String?,
    agentStates: Map<String, AgentUIState>,
    awaitingPermissionSessionIds: Set<String>,
    subSessionsByParent: Map<String, List<ChatSession>>,
    listState: LazyListState,
    searchQuery: String,
    searchState: ChatSearchState,
    selectionMode: Boolean = false,
    selectedSessionIds: List<String> = emptyList(),
    onToggleSelectSession: (ChatSession) -> Unit = {},
    onSelect: (ChatSession) -> Unit,
    onLongClick: (ChatSession) -> Unit,
    onOpenSearchHit: (ChatSearchHit) -> Unit
) {
    if (searchQuery.isBlank()) {
        SessionListContent(
            sessions = sessions,
            currentSessionId = currentSessionId,
            agentStates = agentStates,
            awaitingPermissionSessionIds = awaitingPermissionSessionIds,
            subSessionsByParent = subSessionsByParent,
            listState = listState,
            selectionMode = selectionMode,
            selectedSessionIds = selectedSessionIds,
            onToggleSelectSession = onToggleSelectSession,
            onSelect = onSelect,
            onLongClick = onLongClick
        )
    } else {
        ChatSearchResults(state = searchState, onOpenHit = onOpenSearchHit)
    }
}

/** Height of the fade under the drawer top bar and above the bottom dock. */
private val DRAWER_DOCK_FADE = 22.dp

/**
 * Short fade behind the fixed drawer bars, like the chat top bar: the list slides under it instead
 * of meeting a hard edge. [fadeFromTop] puts the solid end at the top.
 */
@Composable
private fun DrawerDockFade(color: Color, fadeFromTop: Boolean, modifier: Modifier = Modifier) {
    val stops = if (fadeFromTop) {
        arrayOf(0f to color, 1f to color.copy(alpha = 0f))
    } else {
        arrayOf(0f to color.copy(alpha = 0f), 1f to color)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(DRAWER_DOCK_FADE)
            .background(Brush.verticalGradient(*stops))
    )
}

/** Row fade/placement duration of the drawer list. */
private const val SESSION_ROW_ANIM_MS = 220

/** Rows composed within this window after the drawer opens get the staggered entrance; later scrolls do not. */
private const val SESSION_ENTER_WINDOW_MS = 700L

/** Conversation list body for Tab0 (grouped by last reply time). Session lines with subagents have an expand arrow at the end, and the subagents are listed indented below it. */
@Composable
private fun SessionListContent(
    sessions: List<ChatSession>,
    currentSessionId: String?,
    agentStates: Map<String, AgentUIState>,
    awaitingPermissionSessionIds: Set<String>,
    subSessionsByParent: Map<String, List<ChatSession>>,
    listState: LazyListState,
    selectionMode: Boolean = false,
    selectedSessionIds: List<String> = emptyList(),
    onToggleSelectSession: (ChatSession) -> Unit = {},
    onSelect: (ChatSession) -> Unit,
    onLongClick: (ChatSession) -> Unit,
    /** Content above the sessions that scrolls with them, such as the drawer nav rows. */
    header: (@Composable () -> Unit)? = null
) {
    if (sessions.isEmpty() && header == null) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                stringResource(R.string.chat_no_sessions_hint),
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Sans),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.md)
            )
        }
        return
    }
    var expandedIds by rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() }
        )
    ) { mutableStateOf(emptySet<String>()) }
    val groups = remember(sessions) {
        val now = System.currentTimeMillis()
        val pinned = sessions.filter { it.isPinned }
        val unpinned = sessions.filterNot { it.isPinned }
        buildList {
            if (pinned.isNotEmpty()) add(SessionGroup("pinned", pinned))
            addAll(buildSessionGroups(unpinned, now))
        }
    }
    // First frame of the list: rows composed inside the window below animate in, the rest appear at rest.
    val entranceWindowStart = remember { SystemClock.elapsedRealtime() }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize()
    ) {
        if (header != null) {
            item(key = "drawer-header", contentType = "drawer-header") { header() }
        }
        if (sessions.isEmpty()) {
            item(key = "drawer-empty", contentType = "drawer-empty") {
                Text(
                    stringResource(R.string.chat_no_sessions_hint),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Sans),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(Spacing.md)
                )
            }
        }
        // Each group occupies one item, and full rendering of forEach in the group will cause LazyColumn to lose its inertia:
        // When there are hundreds of sessions in the "last 30 days" group, one item will need to be combined into hundreds of rows. The packet header and session each become items.
        groups.forEach { group ->
            itemsIndexed(
                items = group.sessions,
                key = { _, session -> session.id },
                contentType = { _, _ -> "session" }
            ) { index, session ->
                // Rows fade and rise in when the drawer fills, and glide to their new place when the
                // list is reordered (pin, new chat, sub-agent expand).
                Column(
                    modifier = Modifier
                        .animateItem(
                            fadeInSpec = tween(SESSION_ROW_ANIM_MS, easing = FastOutSlowInEasing),
                            fadeOutSpec = tween(140, easing = FastOutSlowInEasing),
                            placementSpec = tween(SESSION_ROW_ANIM_MS, easing = FastOutSlowInEasing)
                        )
                        .then(
                            itemEnterModifier(
                                index = index,
                                enabled = SystemClock.elapsedRealtime() - entranceWindowStart <
                                    SESSION_ENTER_WINDOW_MS
                            )
                        )
                ) {
                    val state = agentStates[session.id]
                    val isExecuting = state is AgentUIState.Loading || state is AgentUIState.Streaming
                    val subSessions = subSessionsByParent[session.id].orEmpty()
                    val expanded = session.id in expandedIds
                    ChatSessionRow(
                        session = session,
                        selected = if (selectionMode) false else session.id == currentSessionId,
                        isExecuting = isExecuting,
                        awaitingPermission = session.id in awaitingPermissionSessionIds,
                        pinned = session.isPinned,
                        selectionMode = selectionMode,
                        checked = session.id in selectedSessionIds,
                        onCheckedChange = { onToggleSelectSession(session) },
                        onClick = {
                            if (selectionMode) {
                                onToggleSelectSession(session)
                            } else {
                                onSelect(session)
                            }
                        },
                        onLongClick = {
                            if (selectionMode) {
                                onToggleSelectSession(session)
                            } else {
                                onLongClick(session)
                            }
                        },
                        trailing = if (subSessions.isEmpty()) null else {
                            {
                                SubAgentExpandToggle(
                                    expanded = expanded,
                                    count = subSessions.size,
                                    onToggle = {
                                        expandedIds = if (expanded) {
                                            expandedIds - session.id
                                        } else {
                                            expandedIds + session.id
                                        }
                                    }
                                )
                            }
                        }
                    )
                    AnimatedVisibility(
                        visible = expanded,
                        enter = expandVertically(expandFrom = androidx.compose.ui.Alignment.Top) + fadeIn(),
                        exit = shrinkVertically(shrinkTowards = androidx.compose.ui.Alignment.Top) + fadeOut()
                    ) {
                        Column {
                            subSessions.forEach { sub ->
                                val subState = agentStates[sub.id]
                                Row(modifier = Modifier.padding(start = Spacing.lg)) {
                                    ChatSessionRow(
                                        session = sub,
                                        selected = if (selectionMode) false else sub.id == currentSessionId,
                                        isExecuting = subState is AgentUIState.Loading ||
                                            subState is AgentUIState.Streaming,
                                        awaitingPermission = sub.id in awaitingPermissionSessionIds,
                                        pinned = false,
                                        selectionMode = selectionMode,
                                        checked = sub.id in selectedSessionIds,
                                        onCheckedChange = { onToggleSelectSession(sub) },
                                        compact = true,
                                        onClick = {
                                            if (selectionMode) {
                                                onToggleSelectSession(sub)
                                            } else {
                                                onSelect(sub)
                                            }
                                        },
                                        onLongClick = {
                                            if (selectionMode) {
                                                onToggleSelectSession(sub)
                                            } else {
                                                onLongClick(sub)
                                            }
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
}

/** Tab0 bottom search box: reuse the capsule search box on the settings page, with a clear button when it is not empty. */
@Composable
private fun ChatSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit
) {
    ModelSearchField(
        query = query,
        onQueryChange = onQueryChange,
        placeholder = stringResource(R.string.chat_search_hint),
        modifier = Modifier.fillMaxWidth(),
        trailing = if (query.isEmpty()) null else {
            {
                IconButton(onClick = onClear, modifier = Modifier.size(24.dp)) {
                    Icon(
                        imageVector = FeatherIcons.X,
                        contentDescription = stringResource(R.string.chat_search_clear),
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    )
}

/** Search results area: loading / no results / hit list three states. */
@Composable
private fun ChatSearchResults(
    state: ChatSearchState,
    onOpenHit: (ChatSearchHit) -> Unit
) {
    when {
        state.hits.isEmpty() && state.loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        state.hits.isEmpty() -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.chat_search_no_result),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Sans),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.md)
                )
            }
        }
        else -> {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(state.hits, key = { it.messageId }) { hit ->
                    ChatSearchResultRow(
                        hit = hit,
                        query = state.query,
                        onClick = { onOpenHit(hit) }
                    )
                    SettingsDivider()
                }
            }
        }
    }
}

/** Single search result row: session title + hit segment (keyword highlighting), click to jump and locate. */
@Composable
private fun ChatSearchResultRow(
    hit: ChatSearchHit,
    query: String,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm)
    ) {
        Text(
            text = hit.sessionTitle,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = AppFonts.Interface),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = highlightSnippet(
                snippet = hit.snippet,
                query = query,
                highlight = SpanStyle(
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            ),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = AppFonts.Sans),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Mark all hit words in the clip in highlight style. */
private fun highlightSnippet(snippet: String, query: String, highlight: SpanStyle): AnnotatedString =
    buildAnnotatedString {
        append(snippet)
        if (query.isBlank()) return@buildAnnotatedString
        var start = 0
        while (true) {
            val index = snippet.indexOf(query, start, ignoreCase = true)
            if (index < 0) break
            addStyle(highlight, index, index + query.length)
            start = index + query.length
        }
    }

/** Sub-agent expansion switch at the end of the session row: display the number and arrow, consume clicks by yourself, and do not trigger the selection of the entire row. */
@Composable
private fun SubAgentExpandToggle(
    expanded: Boolean,
    count: Int,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(Radius.pill))
            .clickable(onClick = onToggle)
            .padding(horizontal = Spacing.sm, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = AppFonts.Numeric),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ExpandableChevronIcon(
            expanded = expanded,
            style = ChevronRotationStyle.RIGHT_DOWN,
            contentDescription = stringResource(
                if (expanded) R.string.drawer_collapse_subagents else R.string.drawer_expand_subagents
            ),
            size = 16.dp,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}


/**
 * Long press on the conversation line to pop up the function menu: Pin/Rename/Export/Delete. The bottom sheet style refers to the RefActionSheet of the git branch.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionActionSheet(
    session: ChatSession,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onBatchSelect: () -> Unit,
    onDelete: () -> Unit,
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
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = SessionUseCase.displayTitle(session.title),
                style = MaterialTheme.typography.titleSmall.copy(fontFamily = AppFonts.Serif),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = Spacing.lg)
                    .padding(bottom = Spacing.md)
            )
            SheetActionRow(
                icon = Icons.Outlined.PushPin,
                label = stringResource(if (session.isPinned) R.string.chat_unpin_session else R.string.chat_pin_session),
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = {
                    onDismiss()
                    onTogglePin()
                }
            )
            SheetActionRow(
                icon = FeatherIcons.Edit2,
                label = stringResource(R.string.common_rename),
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = {
                    onDismiss()
                    onRename()
                }
            )
            SheetActionRow(
                icon = FeatherIcons.Download,
                label = stringResource(R.string.chat_export_session),
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = {
                    onDismiss()
                    onExport()
                }
            )
            SheetActionRow(
                icon = FeatherIcons.CheckSquare,
                label = stringResource(R.string.chat_batch_select),
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = {
                    onDismiss()
                    onBatchSelect()
                }
            )
            SheetActionRow(
                icon = FeatherIcons.Trash2,
                label = stringResource(R.string.common_delete),
                tint = MaterialTheme.colorScheme.error,
                onClick = {
                    onDismiss()
                    onDelete()
                }
            )
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Surface(onClick = onClick, color = Color.Transparent) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = tint
            )
            Spacer(Modifier.width(Spacing.lg))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge.copy(fontFamily = AppFonts.Interface),
                color = tint
            )
        }
    }
}

/** Sidebar conversation grouping: Conversations within the same time group (today/yesterday/within 7 days/within 30 days/month), in descending order by last reply time. */
internal data class SessionGroup(
    val groupKey: String,
    val sessions: List<ChatSession>
)

/**
 * Conversation list grouped by last reply time (updatedAt) in descending order: today / yesterday / within 7 days / within 30 days / earlier by month.
 */
internal fun buildSessionGroups(sessions: List<ChatSession>, now: Long): List<SessionGroup> {
    val groups = mutableListOf<SessionGroup>()
    for (session in sessions) {
        val groupKey = sessionGroupKey(session.updatedAt, now)
        val lastIndex = groups.lastIndex
        if (lastIndex >= 0 && groups[lastIndex].groupKey == groupKey) {
            groups[lastIndex] = groups[lastIndex].copy(sessions = groups[lastIndex].sessions + session)
        } else {
            groups += SessionGroup(groupKey, listOf(session))
        }
    }
    return groups
}

/** Returns the group key to which the session belongs; the month group is ISO year and month (such as 2026-05), and the rest are fixed literals. */
internal fun sessionGroupKey(updatedAt: Long, now: Long): String {
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(updatedAt).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val days = ChronoUnit.DAYS.between(day, today)
    return when {
        days <= 0L -> "today"
        days == 1L -> "yesterday"
        days <= 7L -> "7d"
        days <= 30L -> "30d"
        else -> YearMonth.from(day).toString()
    }
}

@Composable
private fun sessionGroupLabel(groupKey: String, anchorSession: ChatSession): String = when (groupKey) {
    "pinned" -> stringResource(R.string.session_group_pinned)
    "today" -> stringResource(R.string.session_group_today)
    "yesterday" -> stringResource(R.string.session_group_yesterday)
    "7d" -> stringResource(R.string.session_group_last_7_days)
    "30d" -> stringResource(R.string.session_group_last_30_days)
    else -> SimpleDateFormat(
        stringResource(R.string.session_group_month_format),
        Locale.getDefault()
    ).format(Date(anchorSession.updatedAt))
}

@Composable
private fun DrawerRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.mdLarge))
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.md, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(22.dp), MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(Spacing.xl))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontFamily = AppFonts.Interface),
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun environmentLabel(environment: WorkspaceEnvironment): String = when (environment) {
    WorkspaceEnvironment.DEVICE -> stringResource(R.string.environment_device)
    WorkspaceEnvironment.INSTABOX -> stringResource(R.string.environment_instabox)
    WorkspaceEnvironment.E2B -> stringResource(R.string.environment_e2b)
}

private fun environmentIcon(environment: WorkspaceEnvironment): ImageVector = when (environment) {
    WorkspaceEnvironment.DEVICE -> FeatherIcons.Smartphone
    WorkspaceEnvironment.INSTABOX -> FeatherIcons.Server
    WorkspaceEnvironment.E2B -> FeatherIcons.Cloud
}

/**
 * Sidebar "Environments": the row opens the same kind of popup as the project header menu.
 * Device is always available; a remote sandbox is selectable only when it is set up in settings.
 */
@Composable
private fun EnvironmentRow(
    selected: WorkspaceEnvironment,
    instaboxReady: Boolean,
    e2bReady: Boolean,
    onSelect: (WorkspaceEnvironment) -> Unit,
    onOpenSettings: () -> Unit
) {
    val menu = remember { MutableTransitionState(false) }
    val below = with(LocalDensity.current) { 44.dp.roundToPx() }
    val subtle = MaterialTheme.semanticColors.subtleText

    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radius.mdLarge))
                .clickable { menu.targetState = true }
                .padding(horizontal = Spacing.md, vertical = Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(FeatherIcons.Server, null, Modifier.size(22.dp), MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(Spacing.xl))
            Text(
                stringResource(R.string.drawer_environments),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontFamily = AppFonts.Interface),
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.weight(1f))
            Text(
                environmentLabel(selected),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = AppFonts.Interface),
                color = subtle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(Spacing.xs))
            Icon(FeatherIcons.ChevronDown, null, Modifier.size(16.dp), subtle)
        }

        if (menu.currentState || menu.targetState) {
            Popup(
                alignment = Alignment.TopStart,
                offset = IntOffset(with(LocalDensity.current) { 40.dp.roundToPx() }, below),
                onDismissRequest = { menu.targetState = false },
                properties = PopupProperties(focusable = true)
            ) {
                val corner = TransformOrigin(0f, 0f)
                androidx.compose.animation.AnimatedVisibility(
                    visibleState = menu,
                    enter = fadeIn(tween(150)) +
                        scaleIn(tween(220, easing = FastOutSlowInEasing), 0.7f, corner),
                    exit = fadeOut(tween(120)) + scaleOut(tween(120), 0.85f, corner)
                ) {
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp, MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier.widthIn(min = 220.dp, max = 300.dp)
                    ) {
                        Column(modifier = Modifier.padding(6.dp)) {
                            WorkspaceEnvironment.entries.forEach { environment ->
                                val ready = when (environment) {
                                    WorkspaceEnvironment.DEVICE -> true
                                    WorkspaceEnvironment.INSTABOX -> instaboxReady
                                    WorkspaceEnvironment.E2B -> e2bReady
                                }
                                val isSelected = environment == selected
                                val tint = when {
                                    !ready -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                    isSelected -> MaterialTheme.semanticColors.info
                                    else -> MaterialTheme.colorScheme.onSurface
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(Radius.xxl))
                                        .background(
                                            if (isSelected) MaterialTheme.semanticColors.info.copy(alpha = 0.12f)
                                            else Color.Transparent
                                        )
                                        .clickable {
                                            menu.targetState = false
                                            if (ready) onSelect(environment) else onOpenSettings()
                                        }
                                        .padding(horizontal = Spacing.md, vertical = Spacing.md),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(environmentIcon(environment), null, Modifier.size(20.dp), tint)
                                    Spacer(Modifier.width(Spacing.md))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            environmentLabel(environment),
                                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Interface),
                                            color = tint,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (!ready) {
                                            Text(
                                                stringResource(R.string.environment_set_up_hint),
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = AppFonts.Interface),
                                                color = subtle
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(Spacing.xl))
                                    Box(Modifier.size(18.dp)) {
                                        if (isSelected) Icon(FeatherIcons.Check, null, Modifier.size(18.dp), tint)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoundButton(
    icon: ImageVector,
    label: String,
    container: Color,
    content: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(onClick = onClick, shape = CircleShape, color = container, modifier = modifier.size(48.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(22.dp), content)
        }
    }
}

/** Selected project name plus the folder button that opens the project popup. */
@Composable
private fun ProjectHeader(
    workspaces: List<Workspace>,
    currentName: String?,
    onOpen: () -> Unit,
    hasRunningSessions: () -> Boolean,
    onSelect: (String) -> Unit
) {
    val menu = remember { MutableTransitionState(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    val below = with(LocalDensity.current) { 44.dp.roundToPx() }

    Row(
        modifier = Modifier.fillMaxWidth().padding(start = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = currentName ?: stringResource(R.string.projects_title),
            style = MaterialTheme.typography.titleSmall.copy(fontFamily = AppFonts.Serif),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Box {
            IconButton(onClick = { onOpen(); menu.targetState = true }) {
                Icon(
                    FeatherIcons.Folder,
                    stringResource(R.string.projects_title),
                    Modifier.size(20.dp),
                    MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (menu.currentState || menu.targetState) {
                Popup(
                    alignment = Alignment.TopEnd,
                    offset = IntOffset(0, below),
                    onDismissRequest = { menu.targetState = false },
                    properties = PopupProperties(focusable = true)
                ) {
                    val corner = TransformOrigin(1f, 0f)
                    androidx.compose.animation.AnimatedVisibility(
                        visibleState = menu,
                        enter = fadeIn(tween(150)) +
                            scaleIn(tween(220, easing = FastOutSlowInEasing), 0.7f, corner),
                        exit = fadeOut(tween(120)) + scaleOut(tween(120), 0.85f, corner)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(28.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp, MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .widthIn(min = 168.dp, max = 264.dp)
                                .width(IntrinsicSize.Max)
                        ) {
                            Column(
                                modifier = Modifier
                                    .heightIn(max = 320.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(6.dp)
                            ) {
                                workspaces.forEach { ws ->
                                    val selected = ws.name == currentName
                                    val tint = when {
                                        !ws.available -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                        selected -> MaterialTheme.semanticColors.info
                                        else -> MaterialTheme.colorScheme.onSurface
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(Radius.xxl))
                                            .background(
                                                if (selected) MaterialTheme.semanticColors.info.copy(alpha = 0.12f)
                                                else Color.Transparent
                                            )
                                            .clickable(enabled = ws.available) {
                                                menu.targetState = false
                                                if (!selected) {
                                                    if (hasRunningSessions()) pending = ws.name else onSelect(ws.name)
                                                }
                                            }
                                            .padding(horizontal = Spacing.md, vertical = Spacing.md),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(FeatherIcons.Folder, null, Modifier.size(20.dp), tint)
                                        Spacer(Modifier.width(Spacing.md))
                                        Text(
                                            ws.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Interface),
                                            color = tint,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(Modifier.width(Spacing.xl))
                                        Box(Modifier.size(18.dp)) {
                                            if (selected) Icon(FeatherIcons.Check, null, Modifier.size(18.dp), tint)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pending?.let { name ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.workspace_switch)) },
            text = { Text(stringResource(R.string.workspace_switch_confirm)) },
            confirmButton = {
                TextButton(onClick = { pending = null; onSelect(name) }) {
                    Text(stringResource(R.string.workspace_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }
}
