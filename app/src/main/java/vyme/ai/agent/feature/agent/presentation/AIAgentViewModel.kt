package vyme.ai.agent.feature.agent.presentation

import vyme.ai.agent.feature.agent.domain.model.AppMode
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import vyme.ai.agent.MainActivity
import vyme.ai.agent.R
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.core.util.GitIgnoreMatcher
import vyme.ai.agent.core.util.toUserMessage
import vyme.ai.agent.core.util.formatCostUsd
import vyme.ai.agent.feature.agent.data.local.dao.AgentMessageDao
import vyme.ai.agent.feature.agent.domain.checkpoint.CheckpointManager
import vyme.ai.agent.feature.agent.domain.device.RootNetworkGuard
import vyme.ai.agent.feature.agent.data.local.dao.CheckpointDao
import vyme.ai.agent.feature.agent.data.local.dao.ChatSessionDao
import vyme.ai.agent.feature.agent.data.local.dao.LlmCallRecordDao
import vyme.ai.agent.feature.agent.data.local.dao.TodoItemDao
import vyme.ai.agent.feature.agent.domain.model.TodoItem
import vyme.ai.agent.feature.agent.domain.memory.personal.PersonalMemoryRepository
import vyme.ai.agent.feature.agent.domain.memory.personal.PersonalOnboardingState
import vyme.ai.agent.feature.agent.data.local.entity.ChatSessionEntity
import vyme.ai.agent.feature.agent.domain.container.ContainerInitState
import vyme.ai.agent.feature.agent.domain.container.LinuxContainerEngine
import vyme.ai.agent.feature.settings.domain.model.ProviderType
import vyme.ai.agent.feature.settings.domain.service.ModelCostCalculator
import vyme.ai.agent.feature.settings.domain.repository.AIProviderRepository
import vyme.ai.agent.feature.settings.data.repository.AgentSoundSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.DefaultModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.GeneralSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.KeepaliveSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.ModelReasoningEffortRepository
import vyme.ai.agent.feature.settings.data.repository.StartupSessionMode
import vyme.ai.agent.feature.agent.domain.model.AgentContext
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.model.AgentMessage
import vyme.ai.agent.feature.agent.domain.model.AgentMode
import vyme.ai.agent.feature.agent.domain.model.ChatSession
import vyme.ai.agent.feature.agent.domain.model.ReasoningEffort
import vyme.ai.agent.feature.agent.domain.notification.AgentNotificationCenter
import vyme.ai.agent.feature.agent.domain.notification.AgentNotificationFormatter
import vyme.ai.agent.feature.agent.domain.notification.AgentNotificationKind
import vyme.ai.agent.feature.agent.domain.notification.NotificationOutcome
import vyme.ai.agent.feature.agent.domain.notification.PendingNotification
import vyme.ai.agent.feature.agent.domain.permission.PermissionChoice
import vyme.ai.agent.feature.agent.domain.mcp.McpManager
import vyme.ai.agent.feature.agent.domain.subagent.AgentDefinition
import vyme.ai.agent.feature.agent.domain.subagent.AgentDefinitionRepository
import vyme.ai.agent.feature.agent.domain.subagent.SubAgentEvent
import vyme.ai.agent.feature.agent.domain.subagent.SubAgentEventBus
import vyme.ai.agent.core.watch.FileChangeBatch
import vyme.ai.agent.core.watch.FileChangeHub
import vyme.ai.agent.core.watch.asDirtySignal
import vyme.ai.agent.feature.agent.domain.subagent.SubAgentEventType
import vyme.ai.agent.feature.agent.domain.workflow.AgentWorkflow
import vyme.ai.agent.feature.terminal.domain.TabFinishedEvent
import vyme.ai.agent.feature.terminal.domain.TerminalKeepaliveService
import vyme.ai.agent.feature.terminal.domain.TerminalSessionManager
import vyme.ai.agent.feature.terminal.domain.takeTailLines
import vyme.ai.agent.feature.workspace.domain.DirectoryListingCache
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import vyme.ai.agent.feature.workspace.domain.FileEntry
import vyme.ai.agent.feature.workspace.domain.UriPathResolver
import vyme.ai.agent.feature.workspace.domain.WorkspacePathMapper
import vyme.ai.agent.feature.workspace.domain.isValidFileEntryName
import vyme.ai.agent.feature.workspace.domain.planBrowseInvalidation
import vyme.ai.agent.feature.agent.domain.workflow.AgentEvent
import vyme.ai.agent.feature.agent.domain.tool.ToolPermissionManager
import vyme.ai.agent.feature.agent.domain.tool.ToolRegistry
import vyme.ai.agent.feature.agent.domain.tool.mode.PlanApprovalChoice
import vyme.ai.agent.feature.agent.domain.tool.mode.PlanApprovalManager
import vyme.ai.agent.feature.agent.domain.tool.mode.PlanApprovalRequest
import vyme.ai.agent.feature.agent.domain.tool.question.AskUserQuestionManager
import vyme.ai.agent.feature.agent.domain.tool.question.UserQuestionAnswer
import vyme.ai.agent.feature.agent.domain.session.SessionUseCase
import vyme.ai.agent.feature.agent.domain.session.MessagePersistenceUseCase
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import vyme.ai.agent.feature.backup.domain.BackupManager
import vyme.ai.agent.feature.agent.domain.command.SlashCommand
import vyme.ai.agent.feature.agent.domain.command.SlashCommandContext
import vyme.ai.agent.feature.agent.domain.command.SlashCommandRegistry
import vyme.ai.agent.feature.agent.domain.command.SlashCommandRegistry.ResolvedCommand
import vyme.ai.agent.feature.agent.domain.skill.Skill
import vyme.ai.agent.feature.agent.presentation.AgentAttachment
import vyme.ai.agent.feature.agent.presentation.component.RewindOption
import vyme.ai.agent.feature.agent.presentation.component.formatTokenCount
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.io.OutputStream
import java.util.Calendar
import java.util.UUID
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class AIAgentViewModel @Inject constructor(
    private val agentWorkflow: AgentWorkflow,
    private val toolRegistry: ToolRegistry,
    private val agentMessageDao: AgentMessageDao,
    private val chatSessionDao: ChatSessionDao,
    private val llmCallRecordDao: LlmCallRecordDao,
    private val modelCostCalculator: ModelCostCalculator,
    private val aiProviderRepository: AIProviderRepository,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val modelReasoningEffortRepository: ModelReasoningEffortRepository,
    private val toolPermissionManager: ToolPermissionManager,
    private val askUserQuestionManager: AskUserQuestionManager,
    private val containerEngine: LinuxContainerEngine,
    private val sessionUseCase: SessionUseCase,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val planApprovalManager: PlanApprovalManager,
    private val terminalSessionManager: TerminalSessionManager,
    private val slashCommandRegistry: SlashCommandRegistry,
    private val checkpointManager: CheckpointManager,
    private val checkpointDao: CheckpointDao,
    private val backupManager: BackupManager,
    private val mcpManager: McpManager,
    private val agentSoundSettings: AgentSoundSettingsRepository,
    private val generalSettingsRepository: GeneralSettingsRepository,
    private val keepaliveSettings: KeepaliveSettingsRepository,
    private val subAgentEventBus: SubAgentEventBus,
    private val agentNotificationCenter: AgentNotificationCenter,
    private val agentDefinitionRepository: AgentDefinitionRepository,
    private val todoItemDao: TodoItemDao,
    val fileAccess: FileAccessProvider,
    private val fileChangeHub: FileChangeHub,
    private val rootNetworkGuard: RootNetworkGuard,
    private val remoteEnvironmentSettings: vyme.ai.agent.feature.settings.data.repository.RemoteEnvironmentSettingsRepository,
    private val workspaceEnvironmentRepository: vyme.ai.agent.feature.workspace.data.repository.WorkspaceEnvironmentRepository,
    private val personalMemoryRepository: PersonalMemoryRepository,
    @param:ApplicationContext private val context: Context
) : ViewModel(), SlashCommandContext {

    private val sessionJobs = mutableMapOf<String, Job>()

    /**
     * CPU wake lock held during agent execution: After the screen is turned off, the system will suspend the process, causing streaming responses to be interrupted and tool calls to be stuck.
     * No counting (setReferenceCounted(false)), multiple sessions share one lock, and it is released uniformly when the last task ends.
     */
    private val wakeLock by lazy {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Vyme:AgentWorkflow")
            .apply { setReferenceCounted(false) }
    }

    /** The user manually turns on the resident keep-alive in the settings; it cannot be turned off when the agent task ends. */
    @Volatile
    private var userKeepaliveEnabled = false

    private val _currentSessionId = MutableStateFlow<String?>(null)
    val currentSessionId: StateFlow<String?> = _currentSessionId.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val currentSessionTodoItems: StateFlow<List<TodoItem>> = _currentSessionId
        .flatMapLatest { id ->
            if (id.isNullOrBlank()) flowOf(emptyList())
            else todoItemDao.getBySession(id).map { entities -> entities.map { it.toDomain() } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _agentStates = MutableStateFlow<Map<String, AgentUIState>>(emptyMap())
    val agentStates: StateFlow<Map<String, AgentUIState>> = _agentStates.asStateFlow()

    /**
     * Each session "Whether the last round was completed normally": Only if it ends normally (receives the completion mark), "Copy / More" will be displayed under the end-of-round reply.
     * button; it will not hang even if it pauses / makes an error / has not started, to avoid the button hanging on half of the output.
     */
    private val _completedSessions = MutableStateFlow<Set<String>>(emptySet())
    val completedSessions: StateFlow<Set<String>> = _completedSessions.asStateFlow()

    val agentState: StateFlow<AgentUIState> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(AgentUIState.Idle)
            else _agentStates.map { it[id] ?: AgentUIState.Idle }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AgentUIState.Idle)

    private fun setAgentState(sessionId: String, state: AgentUIState) {
        _agentStates.value = _agentStates.value + (sessionId to state)
    }

    /**
     * Failure copy: Use localized description when the server gives a type code (such as rejection/context exceeded).
     * Attach the specific reason from the server (if any); if there is no type code, the original error text will be displayed directly.
     */
    private fun describeFailure(event: AgentEvent.Failed): String {
        val localized = when (event.reasonCode) {
            // Gemini’s finishReason is all capitalized, which are synonymous with Anthropic’s refusal (content policy interception).
            "refusal", "SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII" ->
                context.getString(R.string.agent_stop_refusal)
            "model_context_window_exceeded" -> context.getString(R.string.agent_stop_context_exceeded)
            "input_budget_exceeded" -> context.getString(R.string.agent_input_budget_exceeded)
            else -> null
        } ?: return event.error
        return if (event.error.isBlank()) localized else "$localized\n${event.error}"
    }

    private val _messageLimit = MutableStateFlow<Map<String, Int>>(emptyMap())
    private val defaultLimit = 30

    /** Chat history search: maximum number of hits, input anti-shake, fragment context width, paging margin reserved during positioning. */
    private val chatSearchLimit = 50
    private val chatSearchDebounceMs = 300L
    private val snippetContext = 40
    private val messageLimitMargin = 5

    /**
     * The input drafts of each session are persisted to disk according to sessions: the drafts are still retained after the process is restarted.
     * In the past, there was only one global copy. If you cut to A and B, the other half of the conversation would follow.
     */
    private val draftPrefs = context.getSharedPreferences("agent_input_drafts", Context.MODE_PRIVATE)
    private val _inputDrafts = MutableStateFlow<Map<String, String>>(
        draftPrefs.all.mapNotNull { (k, v) ->
            (v as? String)?.takeIf { it.isNotEmpty() }?.let { k to it }
        }.toMap()
    )
    val inputDraft: StateFlow<String> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf("") else _inputDrafts.map { it[id].orEmpty() }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun updateInputDraft(text: String) {
        val id = _currentSessionId.value ?: return
        val editor = draftPrefs.edit()
        if (text.isEmpty()) {
            _inputDrafts.value = _inputDrafts.value - id
            editor.remove(id)
        } else {
            _inputDrafts.value = _inputDrafts.value + (id to text)
            editor.putString(id, text)
        }
        editor.apply()
    }

    fun clearInputDraft() {
        val id = _currentSessionId.value ?: return
        _inputDrafts.value = _inputDrafts.value - id
        draftPrefs.edit().remove(id).apply()
    }

    /**
     * Manual expansion state of tool call (group header and single tool card): key = group key (`toolgroup:<The first message in the group id>`)
     * or a single message id.
     *
     * Place it in the ViewModel instead of the combination: when you open Settings/Terminal/Git/Editor under a narrow window, it will be a full-screen route, and the chat page will be full-screen. The
     * combination is disposed, and the map of `remember` and the remember by message.id will be lost together - the expanded tool
     * Retracts to the default state as soon as it leaves the line of sight (scrolls out of the screen and is recycled, switches pages to return). Here, the memory of the App process is reserved.
     * Sessions do not affect each other (the key takes the message id, which is globally unique) and does not drop to disk.
     */
    val toolExpansionOverrides = mutableStateMapOf<String, Boolean>()

    /** Record a manual expansion/collapse (the value is passed in by the caller after inverting the current visible state). */
    fun setToolExpanded(key: String, expanded: Boolean) {
        toolExpansionOverrides[key] = expanded
    }

    /**
     * The manual expansion state of the entire round of task folding (the outer "Executing/Completed" header): key = `turn:<First round news id>`.
     *
     * Same as [toolExpansionOverrides]: memory is reserved according to the App process and will not be dropped to disk. When there is no record, click "Expand by default during the final run.
     * Push the default value (see activeTurnKey of AIChatPanel.buildChatItems); once the user manually clicks it,
     * It is based on its selection, and it will not be overwritten even if the task is completed and automatically folded.
     */
    val turnExpansionOverrides = mutableStateMapOf<String, Boolean>()

    /**
     * Bumped each time the AI writes the final title of a chat. The chat header types the title
     * only on such a rewrite: the temporary title from the first message and a session switch
     * show at once.
     */
    var aiTitleRewriteToken by mutableStateOf(0)
        private set

    /** Record a full round of manual unfolding/folding. */
    fun setTurnExpanded(key: String, expanded: Boolean) {
        turnExpansionOverrides[key] = expanded
    }

    /**
     * Manual selection of the expanded state of the thinking process: key = assistant message id. Same as [toolExpansionOverrides] (process memory, not disk),
     * Make the thinking card remain expanded/collapsed after being drawn out of the viewport and recycled, and the page is cut and returned.
     */
    val reasoningExpansionOverrides = mutableStateMapOf<String, Boolean>()

    /** Record the expansion/folding of thinking cards. */
    fun setReasoningExpanded(messageId: String, expanded: Boolean) {
        reasoningExpansionOverrides[messageId] = expanded
    }

    /** Time spent in thinking process (milliseconds): key = assistant message id. Record the actual time taken for flow thinking, and display the number of seconds to one decimal place on the cards after they are dropped. */
    val reasoningDurations = mutableStateMapOf<String, Long>()

    fun loadMoreMessages() {
        val sid = _currentSessionId.value ?: return
        val currentLimit = _messageLimit.value[sid] ?: defaultLimit
        _messageLimit.value = _messageLimit.value + (sid to (currentLimit + 30))
    }

    /** Real-time progress of container initialization (decompression/deployment/packaging), bubble display at the bottom of the AI ​​page. */
    val containerInit: StateFlow<ContainerInitState> = containerEngine.initProgress

    private val _currentWorkspace = MutableStateFlow<String>("")
    fun setWorkspace(path: String) {
        if (path.isBlank() || _currentWorkspace.value == path) return
        _currentWorkspace.value = path
        // Switch to a new workspace: the container path has the same name but the host directory is different, and the directory enumeration cache and gitignore rules are all invalid.
        dirListingCache.clear()
        gitignoreCache = null
        // Restore the last persisted expansion state of the workspace (if there is no record, only the root will be expanded).
        _expandedPaths.value = loadExpansion(path)
        // The search is limited to the current work area. After the area is cut, the old results are meaningless and will be cleared together.
        _chatSearchQuery.value = ""
    }

    /** Sidebar mode (Chat / Code). Each mode has its own session history; the last choice survives restarts. */
    private val appModePrefs = context.getSharedPreferences("app_mode_prefs", Context.MODE_PRIVATE)
    private val _appMode = MutableStateFlow(AppMode.parse(appModePrefs.getString("app_mode", null), AppMode.CHAT))
    val appMode: StateFlow<AppMode> = _appMode.asStateFlow()

    fun setAppMode(mode: AppMode) {
        if (_appMode.value == mode) return
        appModePrefs.edit().putString("app_mode", mode.name).apply()
        _appMode.value = mode
    }

    val sessions: StateFlow<List<ChatSession>> = kotlinx.coroutines.flow.combine(_currentWorkspace, _appMode) { p, m -> p to m }
        .flatMapLatest { (path, mode) ->
            if (path.isBlank()) flowOf(emptyList())
            else chatSessionDao.getRootSessionsByWorkspaceAndMode(path, mode.name)
                .map { list -> list.map { it.toDomain() } }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * All root session's subagents, grouped by parent session id, for in-place expansion of sidebar session rows.
     * Use full query instead of row-by-row lazy loading: the same table is read in one go, avoiding the subscription storm of opening a Flow for each expanded row.
     */
    val subSessionsByParent: StateFlow<Map<String, List<ChatSession>>> = _currentWorkspace
        .flatMapLatest { path ->
            if (path.isBlank()) flowOf(emptyMap())
            else chatSessionDao.getAllSessionsByWorkspace(path).map { list ->
                list.filter { it.parentId != null }
                    .groupBy({ it.parentId!! }, { it.toDomain() })
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    // ── Global search of chat history (limited to current workspace)──
    private val _chatSearchQuery = MutableStateFlow("")
    val chatSearchQuery: StateFlow<String> = _chatSearchQuery.asStateFlow()

    /** Message to be located (session id to message id); consumption is cleared after the chat page is scrolled in place or confirmed that it cannot be located. */
    private val _pendingScrollMessage = MutableStateFlow<Pair<String, String>?>(null)
    val pendingScrollMessage: StateFlow<Pair<String, String>?> = _pendingScrollMessage.asStateFlow()

    /**
     * Search status: Query after anti-shake when the workspace and keywords change, and the hit map is a UI model with fragments.
     * Query the IO scheduler to avoid LIKE full table scanning from blocking the main thread.
     */
    val chatSearchState: StateFlow<ChatSearchState> =
        combine(_currentWorkspace, _chatSearchQuery) { ws, q -> ws to q }
            .debounce(chatSearchDebounceMs)
            .flatMapLatest { (workspace, query) ->
                val keyword = query.trim()
                if (workspace.isBlank() || keyword.isEmpty()) {
                    flowOf(ChatSearchState(query = query))
                } else {
                    flow {
                        emit(ChatSearchState(query = query, loading = true))
                        val hits = withContext(Dispatchers.IO) {
                            agentMessageDao.searchInWorkspace(
                                workspace,
                                escapeLike(keyword),
                                chatSearchLimit
                            ).map { m ->
                                ChatSearchHit(
                                    sessionId = m.sessionId,
                                    sessionTitle = m.sessionTitle,
                                    messageId = m.messageId,
                                    snippet = buildSnippet(m.content, keyword),
                                    timestamp = m.timestamp
                                )
                            }
                        }
                        emit(ChatSearchState(query = query, hits = hits))
                    }
                }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, ChatSearchState())

    fun updateChatSearchQuery(query: String) {
        _chatSearchQuery.value = query
    }

    fun clearChatSearch() {
        _chatSearchQuery.value = ""
        _pendingScrollMessage.value = null
    }

    /**
     * Open a search hit: switch to the corresponding session, raise the paging limit of the session to enough to include the target message, and register the message to be located.
     * The actual scrolling is done by the chat page after the message is ready. The search terms and results are retained, and the sidebar will still stay in the results list when you reopen it.
     */
    fun openChatSearchHit(hit: ChatSearchHit) {
        selectSession(hit.sessionId)
        viewModelScope.launch {
            val timestamp = withContext(Dispatchers.IO) {
                agentMessageDao.getMessageById(hit.messageId)?.timestamp
            }
            if (timestamp != null) {
                val needed = withContext(Dispatchers.IO) {
                    agentMessageDao.countMessagesFromTimestamp(hit.sessionId, timestamp)
                } + messageLimitMargin
                val current = _messageLimit.value[hit.sessionId] ?: defaultLimit
                if (needed > current) {
                    _messageLimit.value = _messageLimit.value + (hit.sessionId to needed)
                }
            }
            _pendingScrollMessage.value = hit.sessionId to hit.messageId
        }
    }

    fun consumePendingScroll() {
        _pendingScrollMessage.value = null
    }

    /** Escape the LIKE wildcard character in conjunction with ESCAPE '!' in SQL (the escape character itself needs to be processed first). */
    private fun escapeLike(raw: String): String =
        raw.replace("!", "!!").replace("%", "!%").replace("_", "!_")

    /** Intercept the fragment with the hit word as the center: fold the new line and add ellipses at both ends as needed; return to the beginning paragraph if there is no hit. */
    private fun buildSnippet(content: String, keyword: String): String {
        val flat = content.replace(Regex("\\s+"), " ").trim()
        val index = flat.indexOf(keyword, ignoreCase = true)
        if (index < 0) return flat.take(snippetContext * 2)
        val start = (index - snippetContext).coerceAtLeast(0)
        val end = (index + keyword.length + snippetContext).coerceAtMost(flat.length)
        return buildString {
            if (start > 0) append('\u2026')
            append(flat, start, end)
            if (end < flat.length) append('\u2026')
        }
    }

    /** Sidebar "File" Tab Expanded directory collection (container path). Contains workspace root: The root can also be collapsed and expanded by default; persisted by workspace. */
    private val _expandedPaths = MutableStateFlow(setOf(WorkspacePathMapper.CONTAINER_ROOT))

    /** The file tree expansion status is persisted according to the workspace (retained after restart); the key is the workspace path, and the value is the set of expanded container paths. */
    private val expansionPrefs = context.getSharedPreferences("file_tree_expansion", Context.MODE_PRIVATE)

    /** Read the persistent expansion set of a certain workspace; when there is no record, only the workspace root is expanded by default. */
    private fun loadExpansion(workspace: String): Set<String> =
        expansionPrefs.getStringSet(workspace, null)?.toSet()
            ?: setOf(WorkspacePathMapper.CONTAINER_ROOT)

    /** Persist the expanded set of the current workspace (transfer a new set copy, SharedPreferences prohibits reusing existing instances). */
    private fun saveExpansion(workspace: String, paths: Set<String>) {
        if (workspace.isBlank()) return
        expansionPrefs.edit().putStringSet(workspace, HashSet(paths)).apply()
    }
    val expandedPaths: StateFlow<Set<String>> = _expandedPaths.asStateFlow()

    /** The directory path is being expanded and waiting for the list directory to be returned (listFiles may take several seconds under remote SSH); the UI displays a waiting animation on this line. */
    private val _expandingPath = MutableStateFlow<String?>(null)
    val expandingPath: StateFlow<String?> = _expandingPath.asStateFlow()

    /** A collection of entry paths that are performing write operations (new/rename/delete/copy/move); the UI displays a waiting animation on the corresponding line and toolbar. */
    private val _fileOpPaths = MutableStateFlow<Set<String>>(emptySet())
    val fileOpPaths: StateFlow<Set<String>> = _fileOpPaths.asStateFlow()

    /** Manual refresh signal: remote mode does not have inotify, you can only rely on it; local mode is used as a backup. */
    private val _browseRefresh = MutableStateFlow(0)

    /**
     * Directory enumeration cache (container path → entry snapshot): Allow "expand → collapse → expand" with zero IO for unaffected directories.
     * Invalidation is entirely driven by change events (see [applyBrowseInvalidation]); it is cleared when switching workspaces and manually refreshing.
     */
    private val dirListingCache = DirectoryListingCache()

    /** Root `.gitignore` Parsing result cache, null means not cached; cleared by gitignoreTouched invalidation and workspace switching. */
    private var gitignoreCache: List<String>? = null

    /**
     * Flattened visible file tree. listFiles blocks IO locally and is a network call remotely, so it must run the IO scheduler.
     * Monitors the workspace root and all expanded directories: any changes (not limited to AI, terminals and other apps count equally) or manual refresh will rebuild the tree.
     * only monitors the expanding directory and does not recurse the entire tree to avoid opening a large number of inotify handles in large warehouses.
     *
     * Rebuilding is not equal to rereading: the tree is only assembled from [dirListingCache], misses are true listFiles; inotify single-layer semantics
     * (direct children) just covers all situations where "the expanded directory list will change", so here we explicitly turn off FileChangeHub
     * Snapshot polling fallback (fallbackPoll=false) - polling listFiles + itemized stat for each expanded directory every 2 seconds is continuous
     * IO tax, and the drawer tree is inherently insensitive to deep recursive changes. In ROOT/SSH mode, the host watch is not available and needs to be refreshed manually.
     */
    val browseState: StateFlow<FileBrowseState> = _expandedPaths
        .flatMapLatest { expanded ->
            val watched = expanded + WorkspacePathMapper.CONTAINER_ROOT
            val triggers = merge(
                watched.map {
                    fileChangeHub.watchWorkspace(it, fallbackPoll = false)
                        .onEach { batch -> applyBrowseInvalidation(batch) }
                        .asDirtySignal()
                }.merge().debounce(BROWSE_DEBOUNCE_MS),
                // drop(1) Drop the current value when StateFlow is rebuilt, otherwise it will be read one more time just after expansion.
                _browseRefresh.drop(1).map { }
            )
            flow {
                // Before the first output, the initial value of stateIn is occupied by Loading; subsequent expansion/collapse/refresh will no longer return to Loading.
                // StateFlow retains the previous Success until the new tree is ready to avoid flash loading animation and scroll position loss.
                emit(buildBrowseTree(expanded))
                triggers.collect { emit(buildBrowseTree(expanded)) }
            }.flowOn(Dispatchers.IO)
        }
        // The new tree is ready: clear the expansion waiting state (regardless of success/error, clear it to avoid getting stuck in circles).
        .onEach { _expandingPath.value = null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FileBrowseState.Loading)

    /**
     * Exactly invalidate [dirListingCache] and gitignore rules according to change batches. Each batch within the anti-shake window is executed immediately.
     * Ensure that the cache is already in the post-invalidation state when the assembly is rebuilt (onEach is sequentially earlier than the downstream collect is rebuilt).
     */
    private fun applyBrowseInvalidation(batch: FileChangeBatch) {
        val plan = planBrowseInvalidation(batch, WorkspacePathMapper.CONTAINER_ROOT)
        if (plan.fullRefresh) {
            dirListingCache.clear()
            gitignoreCache = null
            return
        }
        plan.relistDirs.forEach { dirListingCache.invalidate(it) }
        plan.dropTrees.forEach { dirListingCache.invalidateTree(it) }
        if (plan.gitignoreTouched) gitignoreCache = null
    }

    /** Read the workspace root and press [expanded] to recursively expand it to produce a flat list of visible nodes; if the root reading fails, an overall error will be reported. */
    private fun buildBrowseTree(expanded: Set<String>): FileBrowseState {
        val startedAt = System.currentTimeMillis()
        listingCounter.set(0)
        val root = WorkspacePathMapper.CONTAINER_ROOT
        val rootEntries = listDirCached(root) ?: run {
            FileLogger.w(TAG, "Failed to list directory: $root")
            return FileBrowseState.Error("Cannot read the workspace root directory")
        }
        val ignorePatterns = cachedRootGitignore(root)
        val rootExpanded = root in expanded
        val nodes = mutableListOf<FileTreeNode>()
        nodes += FileTreeNode(
            entry = FileEntry(name = "workspace", isDirectory = true, size = 0, lastModified = 0),
            path = root,
            depth = 0,
            isRoot = true,
            isExpanded = rootExpanded
        )
        if (rootExpanded) {
            appendBrowseChildren(root, rootEntries, depth = 1, expanded = expanded, ignorePatterns = ignorePatterns, relParts = emptyList(), out = nodes)
        }
        val listed = listingCounter.get()
        FileLogger.d(TAG, "File tree reconstruction: Hit cache directory=${dirListingCache.size()} Real column directory=$listed Node=${nodes.size} Time consumption=${System.currentTimeMillis() - startedAt}ms")
        return FileBrowseState.Success(nodes)
    }

    /** Each rebuild counts from 0, only for diagnostic logs (see [buildBrowseTree]); isolated by thread, concurrent rebuilds do not interfere with each other. */
    private val listingCounter = ThreadLocal.withInitial { 0 }

    /**
     * Directory enumeration with cache: a snapshot will be returned directly if it hits; listFiles will be true only if it misses and the cache will be backfilled.
     * If the enumeration fails, null will be returned and **not entered into the cache** (naturally retry next time when rebuilding). The caller decides how to present the error.
     */
    private fun listDirCached(path: String): List<FileEntry>? {
        dirListingCache.get(path)?.let { return it }
        val entries = runCatching { fileAccess.listFiles(path) }.getOrNull() ?: return null
        dirListingCache.put(path, entries)
        listingCounter.set(listingCounter.get() + 1)
        return entries
    }

    /**
     * Read the workspace root .gitignore (both local/remote); remove blank lines/comments/negative lines, if not read, leave it empty. Root .gitignore only, nesting is not handled.
     * Results cached by invalidation: change batch hits root .gitignore([applyBrowseInvalidation]), switch workspace,
     * Cleared during manual refresh; avoid exists+readFile once every rebuild (this is two su forks in ROOT mode).
     */
    private fun cachedRootGitignore(root: String): List<String> {
        gitignoreCache?.let { return it }
        val patterns = runCatching {
            val path = "$root/.gitignore"
            if (!fileAccess.exists(path)) return emptyList()
            fileAccess.readFile(path).lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }
                .map { it.removeSuffix("/") }
                .toList()
        }.getOrDefault(emptyList())
        gitignoreCache = patterns
        return patterns
    }

    private fun appendBrowseChildren(
        parent: String,
        entries: List<FileEntry>,
        depth: Int,
        expanded: Set<String>,
        ignorePatterns: List<String>,
        relParts: List<String>,
        out: MutableList<FileTreeNode>
    ) {
        // Deduplication by name: file system’s readdir may return the same entry repeatedly on FUSE storage (external workspace/emulated storage),
        // AOSP's ReaddirHelper also does the same thing. Entries with the same name will produce duplicate node paths, destroying the LazyColumn key.
        for (entry in entries.distinctBy { it.name }.sortedWith(BROWSE_ORDER)) {
            val path = "$parent/${entry.name}"
            val parts = relParts + entry.name
            val ignored = ignorePatterns.isNotEmpty() &&
                GitIgnoreMatcher.isIgnored(ignorePatterns, parts)
            val open = entry.isDirectory && path in expanded
            if (!open) {
                out += FileTreeNode(entry, path, depth, isRoot = false, isExpanded = false, ignored = ignored)
                continue
            }
            val children = listDirCached(path)
            out += FileTreeNode(entry, path, depth, isRoot = false, isExpanded = true, hasError = children == null, ignored = ignored)
            if (children != null) appendBrowseChildren(path, children, depth + 1, expanded, ignorePatterns, parts, out)
        }
    }

    /** Manual full refresh: trigger a rebuild after clearing the directory cache to ensure that the display is consistent with the disk (the only source of truth in remote mode). */
    fun refreshBrowse() {
        dirListingCache.clear()
        gitignoreCache = null
        _browseRefresh.value++
    }

    /** triggers a rebuild but clears the cache (accurate failure scenario after write operation; user-visible full refresh [refreshBrowse]). */
    private fun rebuildBrowseAfterWrite() {
        _browseRefresh.value++
    }

    /** Expand/collapse the directory; when folding, all its descendants are removed from the expansion set to avoid residual monitoring and accidental deep opening when re-expanding. Changes are persisted by workspace.
     *  The expansion needs to wait for the column directory to return. During the period, mark [expandingPath] to let the UI display the waiting animation and ignore repeated clicks on the same directory (otherwise it will be folded back).*/
    fun toggleExpand(path: String) {
        if (path == _expandingPath.value) return
        val current = _expandedPaths.value
        val updated = if (path in current) {
            current.filterNot { it == path || it.startsWith("$path/") }.toSet()
        } else {
            _expandingPath.value = path
            current + path
        }
        _expandedPaths.value = updated
        saveExpansion(_currentWorkspace.value, updated)
    }

    /**
     * The write operations of file browsing share a common package: run the IO scheduler, and actively reread the directory after success (no inotify in remote mode).
     * [busyPaths] is the entry path involved in this operation. During the operation, add [fileOpPaths] to let the UI display the waiting animation.
     * [block] Returning false means the name is illegal or the same name already exists. Throwing an exception means IO failed. Both of them report failure.
     */
    private fun mutateBrowse(
        busyPaths: Set<String> = emptySet(),
        onResult: (Boolean) -> Unit,
        block: () -> Boolean
    ) = viewModelScope.launch {
        if (busyPaths.isNotEmpty()) _fileOpPaths.value = _fileOpPaths.value + busyPaths
        try {
            val success = withContext(Dispatchers.IO) {
                runCatching(block)
                    .onFailure { FileLogger.w(TAG, "File operation failed", it) }
                    .getOrDefault(false)
            }
            if (success) {
                // Accurate invalidation: only the directory involved in this operation is reread (especially important when ROOT/SSH does not have inotify),
                // The rest of the cache is left intact - a small operation no longer triggers a full tree requery.
                busyPaths.forEach { path ->
                    dirListingCache.invalidate(path.substringBeforeLast('/', ""))
                    dirListingCache.invalidateTree(path)
                }
                rebuildBrowseAfterWrite()
            }
            onResult(success)
        } finally {
            if (busyPaths.isNotEmpty()) _fileOpPaths.value = _fileOpPaths.value - busyPaths
        }
    }

    /** Subpath under the [parent] directory; returns null if the name is illegal. */
    private fun browseChildPath(parent: String, name: String): String? =
        if (isValidFileEntryName(name)) "$parent/${name.trim()}" else null

    /** Create a new empty file in the [parent] directory. */
    fun createBrowseFile(parent: String, name: String, onResult: (Boolean) -> Unit) {
        val target = browseChildPath(parent, name)
        mutateBrowse(busyPaths = target?.let { setOf(it) } ?: emptySet(), onResult = onResult) {
            if (target == null || fileAccess.exists(target)) {
                false
            } else {
                fileAccess.writeFile(target, "", overwrite = false)
                true
            }
        }
    }

    /** Create a new folder in the [parent] directory. */
    fun createBrowseFolder(parent: String, name: String, onResult: (Boolean) -> Unit) {
        val target = browseChildPath(parent, name)
        mutateBrowse(busyPaths = target?.let { setOf(it) } ?: emptySet(), onResult = onResult) {
            if (target == null || fileAccess.exists(target)) {
                false
            } else {
                fileAccess.mkdirs(target)
                fileAccess.isDirectory(target)
            }
        }
    }

    /** Rename entries (only rename within the same directory, not move across directories). */
    fun renameBrowseEntry(path: String, newName: String, onResult: (Boolean) -> Unit) =
        mutateBrowse(busyPaths = setOf(path), onResult = onResult) {
            val parent = path.substringBeforeLast('/', "")
            if (parent.isEmpty() || !isValidFileEntryName(newName)) {
                false
            } else {
                fileAccess.rename(path, "$parent/${newName.trim()}")
                true
            }
        }

    /** Delete entries; directories are deleted recursively along with their contents. */
    fun deleteBrowseEntry(path: String, onResult: (Boolean) -> Unit) =
        mutateBrowse(busyPaths = setOf(path), onResult = onResult) {
            fileAccess.deleteRecursively(path)
            true
        }

    /** Copy picked files into [parent]. Existing names get a numeric suffix. */
    fun importBrowseFiles(
        parent: String,
        uris: List<Uri>,
        resolverContext: Context,
        onResult: (Boolean) -> Unit
    ) {
        if (uris.isEmpty()) {
            onResult(false)
            return
        }
        mutateBrowse(busyPaths = setOf(parent), onResult = onResult) {
            var any = false
            for (uri in uris) {
                val name = uniqueBrowseName(
                    parent,
                    sanitizeBrowseEntryName(uriDisplayName(resolverContext, uri))
                )
                if (!isValidFileEntryName(name)) continue
                val copied = resolverContext.contentResolver.openInputStream(uri)?.use { input ->
                    fileAccess.writeStream("$parent/$name", input, overwrite = false)
                    true
                } ?: false
                if (copied) any = true
            }
            any
        }
    }

    /** Copy a device folder into [parent]. Existing names get a numeric suffix. */
    fun importBrowseFolder(
        parent: String,
        treeUri: Uri,
        resolverContext: Context,
        onResult: (Boolean) -> Unit
    ) {
        mutateBrowse(busyPaths = setOf(parent), onResult = onResult) {
            val sourcePath = UriPathResolver.toFilePath(resolverContext, treeUri) ?: return@mutateBrowse false
            val source = File(sourcePath)
            if (!source.isDirectory) return@mutateBrowse false
            val destName = uniqueBrowseName(
                parent,
                sanitizeBrowseEntryName(source.name.ifBlank { "folder" })
            )
            if (!isValidFileEntryName(destName)) return@mutateBrowse false
            copyLocalTreeIntoBrowse(source, "$parent/$destName")
            true
        }
    }

    private fun copyLocalTreeIntoBrowse(source: File, destPath: String) {
        if (source.isDirectory) {
            fileAccess.mkdirs(destPath)
            source.listFiles()?.forEach { child ->
                val childName = sanitizeBrowseEntryName(child.name)
                if (isValidFileEntryName(childName)) {
                    copyLocalTreeIntoBrowse(child, "$destPath/$childName")
                }
            }
        } else {
            source.inputStream().use { input ->
                fileAccess.writeStream(destPath, input, overwrite = false)
            }
        }
    }

    private fun uriDisplayName(resolverContext: Context, uri: Uri): String {
        val queried = resolverContext.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index).orEmpty() else ""
        }.orEmpty()
        if (queried.isNotBlank()) return queried
        return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    private fun sanitizeBrowseEntryName(name: String): String {
        val cleaned = name
            .map { ch -> if (ch.code < 32 || ch in "\\/:*?\"<>|") '_' else ch }
            .joinToString("")
            .trim()
            .trim('.')
        return cleaned.ifBlank { "file" }.take(160)
    }

    private fun uniqueBrowseName(dir: String, fileName: String): String {
        if (!fileAccess.exists("$dir/$fileName")) return fileName
        val dotIndex = fileName.lastIndexOf('.')
        val stem = if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
        val extension = if (dotIndex > 0) fileName.substring(dotIndex) else ""
        var index = 1
        while (fileAccess.exists("$dir/$stem-$index$extension")) {
            index += 1
        }
        return "$stem-$index$extension"
    }

    // region file copy/cut/paste

    /** File browsing clipboard: After copying or cutting, the source entries are temporarily saved for pasting into other directories. */
    private val _browseClipboard = MutableStateFlow<BrowseClipboard?>(null)
    val browseClipboard: StateFlow<BrowseClipboard?> = _browseClipboard.asStateFlow()

    /** Copy the entry to the clipboard (the clipboard can only store one item, overwrite the old one directly). */
    fun copyBrowseEntry(path: String, name: String) {
        _browseClipboard.value = BrowseClipboard(path, name, isCut = false)
    }

    /** Cut the entry into the clipboard (the source will be deleted after successful pasting, and only one paste is allowed). */
    fun cutBrowseEntry(path: String, name: String) {
        _browseClipboard.value = BrowseClipboard(path, name, isCut = true)
    }

    /** Clear the clipboard. */
    fun clearBrowseClipboard() {
        _browseClipboard.value = null
    }

    /** Paste conflict (the target already has an item with the same name) and needs to be overwritten by the user. Hold the source path and target directory, and adjust [pasteBrowseEntryOverwrite] after confirmation. */
    private val _pasteConflict = MutableStateFlow<Pair<String, String>?>(null)
    val pasteConflict: StateFlow<Pair<String, String>?> = _pasteConflict.asStateFlow()

    /** Paste the clipboard contents into [targetDir]. When an item with the same name already exists in the target, send [pasteConflict] to have the UI pop-up window ask whether to overwrite it.
     *  Do not perform pasting; otherwise paste directly. If the paste is successful, the clipboard will be cleared (regardless of copy/cut, it will be invalid after one paste). If it fails, it will be retained for retry.*/
    fun pasteBrowseEntry(targetDir: String, onResult: (Boolean) -> Unit) = viewModelScope.launch {
        val clip = _browseClipboard.value ?: return@launch onResult(false)
        if (clip.sourcePath == targetDir) return@launch onResult(false)
        val name = clip.sourceName
        if (!isValidFileEntryName(name)) return@launch onResult(false)
        val target = "$targetDir/$name"
        if (target == clip.sourcePath || target.startsWith("${clip.sourcePath.trimEnd('/')}/")) {
            return@launch onResult(false)
        }
        if (withContext(Dispatchers.IO) { fileAccess.exists(target) }) {
            _pasteConflict.value = clip.sourcePath to target
            return@launch
        }
        performPaste(clip, target, overwrite = false, onResult)
    }

    /** After the user confirms the overwriting, it is forced to be pasted (the target item that already has the same name will also be overwritten). */
    fun pasteBrowseEntryOverwrite() {
        val conflict = _pasteConflict.value ?: return
        val clip = _browseClipboard.value ?: return
        _pasteConflict.value = null
        performPaste(clip, conflict.second, overwrite = true) {}
    }

    /** Clear the pending confirmation status of pasting conflicts (when the user clicks "Cancel"). */
    fun clearPasteConflict() {
        _pasteConflict.value = null
    }

    private fun performPaste(clip: BrowseClipboard, target: String, overwrite: Boolean, onResult: (Boolean) -> Unit) {
        val busyPaths = if (clip.isCut) setOf(clip.sourcePath, target) else setOf(target)
        mutateBrowse(busyPaths = busyPaths, onResult = { success ->
            // Regardless of copying or cutting, if the paste is successful, the clipboard will be cleared to avoid repeated pasting; if it fails, it will be retained and retry is allowed.
            if (success) _browseClipboard.value = null
            onResult(success)
        }) {
            if (clip.isCut) {
                fileAccess.move(clip.sourcePath, target, overwrite)
                true
            } else {
                fileAccess.copy(clip.sourcePath, target, overwrite)
                true
            }
        }
    }

    // endregion

    /** Complete information of the current session (common to root sessions and sub-sessions; null means the session has not been resolved yet). */
    val currentSessionState: StateFlow<ChatSession?> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(null)
            else chatSessionDao.getByIdFlow(id).map { it?.toDomain() }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val currentSessionMode: StateFlow<AgentMode> = currentSessionState.map { it?.mode ?: AgentMode.BUILD }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AgentMode.BUILD)

    /** The thinking intensity of the current session (default MEDIUM). */
    val currentSessionReasoningEffort: StateFlow<ReasoningEffort> =
        currentSessionState.map { it?.reasoningEffort ?: ReasoningEffort.MEDIUM }
            .stateIn(viewModelScope, SharingStarted.Eagerly, ReasoningEffort.MEDIUM)

    /** The providerId/model bound to the current session (null means not bound, falling back to the global active provider). */
    val currentSessionProviderModel: StateFlow<Pair<String?, String?>> =
        currentSessionState.map { s -> (s?.providerId ?: "") to (s?.model ?: "") }
            .stateIn(viewModelScope, SharingStarted.Eagerly, Pair(null, null))

    /**
     * The message status of the current session: automatically switches to the corresponding history when the session is switched, and carries the session id and loaded flag.
     * Enable the UI to distinguish between "switching/cold start loading" and "empty session" - to avoid flashing Welcome or previous session messages first and then suddenly refreshing.
     * Filter out empty assistant lines that are "pure tool calls" (content is empty, only used for playback pairing, and should not be displayed as bubbles).
     */
    val messagesState: StateFlow<ChatMessagesState> = combine(
        _currentSessionId,
        _messageLimit
    ) { id, limitMap -> id to (limitMap[id] ?: defaultLimit) }
        .flatMapLatest { (id, limit) ->
            if (id == null) flowOf(ChatMessagesState(null, emptyList(), loaded = false))
            else agentMessageDao.getMessagesBySessionPaged(id, limit).map { list ->
                ChatMessagesState(
                    sessionId = id,
                    messages = list.asSequence()
                        .filterNot {
                            it.role == MessageRole.ASSISTANT.name &&
                                !it.content.hasVisibleContent() &&
                                it.reasoning.isNullOrEmpty()
                        }
                        .map { entity -> entity.toUIMessage() }
                        .toList(),
                    loaded = true,
                    hasMore = list.size >= limit,
                    isLoadingMore = false
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ChatMessagesState(null, emptyList(), loaded = false))


    private val _runningTools = MutableStateFlow<Map<String, Map<String, RunningToolOutput>>>(emptyMap())
    val runningTool: StateFlow<List<RunningToolOutput>> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(emptyList())
            else _runningTools.map { it[id]?.values?.toList() ?: emptyList() }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Add/update a running tool (located by msgId, supports multiple tools in parallel). */
    private fun setRunningTool(sessionId: String, msgId: String, tool: RunningToolOutput) {
        val sessionTools = _runningTools.value[sessionId] ?: emptyMap()
        _runningTools.value = _runningTools.value + (sessionId to (sessionTools + (msgId to tool)))
    }

    /** Remove a running tool; clear the session entry when there are no running tools left in the session. */
    private fun removeRunningTool(sessionId: String, msgId: String) {
        val sessionTools = _runningTools.value[sessionId] ?: return
        val updated = sessionTools - msgId
        _runningTools.value = if (updated.isEmpty()) {
            _runningTools.value - sessionId
        } else {
            _runningTools.value + (sessionId to updated)
        }
    }

    private val _preparingTools = MutableStateFlow<Map<String, String>>(emptyMap())

    /**
     * The name of the tool (such as `editFile`) where the model is being streamed and has not yet been executed.
     *
     * The parameter streaming of the long parameter tool (write the entire file, long command) may last for several seconds, during which there is no text and no increment of thinking.
     * The UI can only display a general "thinking". The upstream reports the tool name as soon as it appears ([AgentEvent.ToolCallPreparing]),
     * UI changes the status to the specific scene ("editing file") accordingly. [runningTool] takes over after the tool actually starts executing.
     */
    val preparingTool: StateFlow<String?> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(null)
            else _preparingTools.map { it[id] }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun setPreparingTool(sessionId: String, toolName: String?) {
        val current = _preparingTools.value
        if (toolName == null) {
            if (current.containsKey(sessionId)) _preparingTools.value = current - sessionId
        } else if (current[sessionId] != toolName) {
            _preparingTools.value = current + (sessionId to toolName)
        }
    }

    private val _compactingSessions = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    private val _contextUsages = MutableStateFlow<Map<String, AgentEvent.ContextUsage>>(emptyMap())
    val contextUsages: StateFlow<Map<String, AgentEvent.ContextUsage>> = _contextUsages.asStateFlow()

    private val _llmCallEvents = MutableSharedFlow<LlmCallEvent>(extraBufferCapacity = 16)
    /** Each single LLM request returns an event (carrying single Token statistics). */
    val llmCallEvents: SharedFlow<LlmCallEvent> = _llmCallEvents.asSharedFlow()
    val isCompacting: StateFlow<Boolean> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(false)
            else _compactingSessions.map { it[id] == true }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private fun setCompacting(sessionId: String, compacting: Boolean) {
        _compactingSessions.value = if (compacting) {
            _compactingSessions.value + (sessionId to true)
        } else {
            _compactingSessions.value - sessionId
        }
    }

    private val _streamingTexts = MutableStateFlow<Map<String, String?>>(emptyMap())
    val streamingText: StateFlow<String?> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(null)
            else _streamingTexts.map { it[id] }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun setStreamingText(sessionId: String, text: String?) {
        _streamingTexts.value = if (text == null) _streamingTexts.value - sessionId else _streamingTexts.value + (sessionId to text)
    }

    private val _reasoningTimings = MutableStateFlow<Map<String, Pair<Long, Long?>>>(emptyMap())
    val reasoningTiming: StateFlow<Pair<Long, Long?>?> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(null) else _reasoningTimings.map { it[id] }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _streamingReasonings = MutableStateFlow<Map<String, String?>>(emptyMap())
    val streamingReasoning: StateFlow<String?> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(null)
            else _streamingReasonings.map { it[id] }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun setStreamingReasoning(sessionId: String, text: String?) {
        if (text == null) _reasoningTimings.value = _reasoningTimings.value - sessionId
        _streamingReasonings.value = if (text == null) _streamingReasonings.value - sessionId else _streamingReasonings.value + (sessionId to text)
    }

    /** Retry status maintained by sessionId; set to null after streaming resumes or ends. */
    private val _retryStates = MutableStateFlow<Map<String, RetryState?>>(emptyMap())
    val retryState: StateFlow<RetryState?> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(null)
            else _retryStates.map { it[id] }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun setRetryState(sessionId: String, state: RetryState?) {
        _retryStates.value = if (state == null) _retryStates.value - sessionId else _retryStates.value + (sessionId to state)
    }

    /** Multi-Key switching prompt maintained by sessionId; set to null when the content is re-distributed or the current round ends. */
    private val _keySwitchStates = MutableStateFlow<Map<String, KeySwitchState?>>(emptyMap())
    val keySwitchState: StateFlow<KeySwitchState?> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(null)
            else _keySwitchStates.map { it[id] }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun setKeySwitchState(sessionId: String, state: KeySwitchState?) {
        _keySwitchStates.value = if (state == null) _keySwitchStates.value - sessionId else _keySwitchStates.value + (sessionId to state)
    }

    val pendingToolPermission = toolPermissionManager.pendingRequest

    /** The session title to which the currently displayed authorization pop-up window belongs (for pop-up windows to mark when multiple sessions are running in parallel). Returns an empty string if the session does not exist. */
    val pendingToolPermissionSessionTitle: StateFlow<String> = combine(
        toolPermissionManager.pendingRequest,
        sessions,
        subSessionsByParent
    ) { req, roots, subs ->
        val sid = req?.sessionId.orEmpty()
        if (sid.isBlank()) return@combine ""
        val title = roots.firstOrNull { it.id == sid }?.title
            ?: subs.values.asSequence().flatten().firstOrNull { it.id == sid }?.title
        title.orEmpty()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    /** A collection of session ids waiting for user authorization for the sidebar session row to light up orange. */
    val awaitingPermissionSessionIds: StateFlow<Set<String>> = toolPermissionManager.awaitingSessionIds

    val pendingUserQuestion = askUserQuestionManager.pendingQuestion

    private val _queuedRequests = MutableStateFlow<Map<String, List<QueuedRequest>>>(emptyMap())
    // The set of sessions that are executing the slash command: it is also considered busy during the command execution (
    // does not register sessionJobs, otherwise the internal self-test of /compress and other commands will be mistakenly judged as running),
    // Used in enqueueAgentRequest to determine that new messages should be enqueued rather than executed in parallel.
    private val _runningCommandSessions = MutableStateFlow<Set<String>>(emptySet())
    val queuedRequests: StateFlow<List<QueuedRequest>> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(emptyList())
            else _queuedRequests.map { it[id] ?: emptyList() }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val pendingPlanApproval: StateFlow<PlanApprovalRequest?> = planApprovalManager.pendingApproval

    // Tool call incoming parameters (argsPreview) are temporarily stored according to the dropout message id: ToolCallStarted After dropout,
    // ToolCallFinished / User stop will use the entire line REPLACE with the same id, and the parameters need to be carried here to subsequent drop-in.
    private val toolArgsByMsgId = mutableMapOf<String, String>()

    /** Whether there are agent tasks that are running and can be interrupted. */
    val isRunning: Boolean get() {
        val sid = _currentSessionId.value ?: return false
        return sessionJobs[sid]?.isActive == true
    }

    fun hasRunningSessionsInCurrentWorkspace(): Boolean {
        if (sessions.value.any { sessionJobs[it.id]?.isActive == true }) return true
        // Subagent sessions are not in sessions (only root sessions): missing them will cause the parent agent to
        // Release the wake lock and foreground service in advance, and the subagent that is still running will be suspended by the system.
        return subSessionsByParent.value.values.any { subs ->
            subs.any { sessionJobs[it.id]?.isActive == true }
        }
    }

    /**
     * Task starts: start the foreground keep-alive service (registered as an active session) and obtain the CPU wake lock,
     * Ensure that the process is not suspended by the system and network I/O is continuous when switching to the background/turning off the screen.
     *
     * Use startSession(ACTION_START_SESSION) instead of enablePersistent:
     * - startSession increments sessionCount, and the front-end service knows that there is an active session running;
     * - startSession is started with startForegroundService, and Android 8+ can be started correctly when resuming from the background;
     * - ensureForeground displays "N sessions running" based on sessionCount > 0 instead of the general "keep-alive is on".
     */
    private fun acquireKeepalive() {
        TerminalKeepaliveService.startSession(context)
        // When there is ROOT, the background network restrictions on the system side will be lifted (netpolicy/standby/appops);
        // Skip silently without ROOT. Take the IO thread: the su subprocess must be forked internally and the main thread cannot be touched.
        viewModelScope.launch(Dispatchers.IO) { rootNetworkGuard.applyIfRooted() }
        if (wakeLock.isHeld) return
        runCatching { wakeLock.acquire(KEEPALIVE_TIMEOUT_MS) }
            .onFailure { FileLogger.e(TAG, "acquire wakeLock failed", it) }
    }

    /**
     * Task ending: release wake lock; end active session count (sessionCount is decremented).
     * Stop the foreground service only when there are no background terminal tasks and the user does not manually enable keep-alive.
     */
    private fun releaseKeepalive() {
        if (wakeLock.isHeld) {
            runCatching { wakeLock.release() }
                .onFailure { FileLogger.e(TAG, "release wakeLock failed", it) }
        }
        TerminalKeepaliveService.stopSession(context)
        if (!userKeepaliveEnabled && !terminalSessionManager.hasBackgroundTabs()) {
            TerminalKeepaliveService.disablePersistent(context)
        }
    }

    /** When the App retreats to the background, the Agent is completed, and a clickable system notification pops up (title = task completed, text = user message). */
    private fun showAgentCompletedNotification(userRequest: String) {
        val openAppIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, AGENT_COMPLETE_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle(context.getString(R.string.agent_complete_notification_title))
            .setContentText(agentCompleteNotificationBody(userRequest))
            .setContentIntent(openAppIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(AGENT_COMPLETE_NOTIFICATION_ID, notification)
        }.onFailure { FileLogger.e(TAG, "Failed to send agent completion notification", it) }
    }

    /**
     * System notification text: Ordinary user messages are displayed directly; rounds triggered by background callbacks are not exposed
     * "[System Notification - Non-User Input]..." internally constructs text and displays the task title instead.
     */
    private fun agentCompleteNotificationBody(userRequest: String): String {
        if (userRequest.startsWith(BACKGROUND_NOTIFICATION_PREFIX)) {
            val titles = TASK_NOTIFICATION_TITLE_REGEX.findAll(userRequest)
                .map { it.groupValues[1] }
                .filter { it.isNotBlank() }
                .toList()
            return when {
                titles.isEmpty() -> context.getString(R.string.agent_complete_notification_body)
                titles.size == 1 -> context.getString(
                    R.string.agent_complete_notification_background_body, titles.first()
                )
                else -> context.getString(
                    R.string.agent_complete_notification_background_multi_body, titles.size
                )
            }
        }
        return userRequest.ifBlank { context.getString(R.string.agent_complete_notification_body) }
    }

    private companion object {
        const val TAG = "AIAgentViewModel"
        const val AGENT_COMPLETE_CHANNEL = "agent_complete"
        const val AGENT_COMPLETE_NOTIFICATION_ID = 100
        /** wakeLock timeout insurance: It often takes more than ten minutes to build and install dependent tools, and a full 60 minutes will be given; the task will be automatically released when it ends normally. */
        const val KEEPALIVE_TIMEOUT_MS = 60 * 60 * 1000L
        /** Extract the <title> content from the background task notification text for system notification text display. */
        val TASK_NOTIFICATION_TITLE_REGEX = Regex("<title>([^<]+)</title>")
        /** File browsing sorting: Directory first, similar names are case-insensitive. */
        val BROWSE_ORDER: Comparator<FileEntry> =
            compareByDescending<FileEntry> { it.isDirectory }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }

        /** Writing files will trigger multiple inotify events in succession, and then re-read the directory after merging. */
        const val BROWSE_DEBOUNCE_MS = 300L
    }

    init {
        // Cold start ending: The remaining "Executing" tool when the last process was killed is backfilled to "Interrupted". Execute in the background without blocking the first screen and session display.
        viewModelScope.launch(Dispatchers.IO) {
            sessionUseCase.initColdStartCleanup()
        }

        // First launch: after onboarding, pick the default sidebar mode from the picked interests
        // (a technical user opens in Code). The pref is written at once, so a later manual switch wins.
        viewModelScope.launch {
            personalMemoryRepository.onboarding.collect { state ->
                if (state !is PersonalOnboardingState.Completed) return@collect
                if (appModePrefs.contains("app_mode")) return@collect
                val guessed = AppMode.forInterests(personalMemoryRepository.interests())
                appModePrefs.edit().putString("app_mode", guessed.name).apply()
                _appMode.value = guessed
            }
        }

        // Rescan skills when starting up and switching between workspaces (project-level skills change with the workspace), and refresh the `/` command menu.
        viewModelScope.launch {
            _currentWorkspace.collect { slashCommandRegistry.refresh() }
        }

        viewModelScope.launch {
            var lastMode: AppMode? = null
            kotlinx.coroutines.flow.combine(_currentWorkspace, _appMode) { p, m -> p to m }.collectLatest { (path, mode) ->
                if (path.isBlank()) return@collectLatest
                // Switching Chat <-> Code always reopens that mode's most recent session (never spawns a new one).
                val modeSwitched = lastMode != null && lastMode != mode
                lastMode = mode
                val recent = sessionUseCase.getMostRecentSessionOfWorkspace(path, mode.name)
                // Immediately determine and set the current session, ensuring that the first frame UI opens in seconds and a new session appears immediately in the sidebar, completely eliminating lag in circles.
                // "Open recent conversation" If you have history, go directly to the most recent one (press updatedAt, it will not be affected by the pin);
                // "New session" reuses empty sessions that have not yet sent messages (to avoid piling up an empty session every time it is started), and creates new ones in other cases.
                val targetId = when {
                    recent == null -> createAndUpsertSession(path)
                    modeSwitched -> recent.id
                    generalSettingsRepository.startupSessionMode() == StartupSessionMode.RECENT_SESSION -> recent.id
                    sessionUseCase.isSessionEmpty(recent.id) -> recent.id
                    else -> createAndUpsertSession(path)
                }
                _currentSessionId.value = targetId

                // Asynchronously recycles redundant empty sessions (retaining the current targetId) and executes them in the background without blocking the main thread and first frame rendering.
                if (recent != null) {
                    launch(Dispatchers.IO) {
                        sessionUseCase.recycleEmptySessions(path, keepId = targetId, appMode = mode.name)
                    }
                }
            }
        }

        // Subscribe to the background command completion event: after the notify=true command ends, the message is automatically injected and a new round of AI is triggered.
        // Events arriving during the busy period of the session will be cached and merged into one to send after the end of this round (see [flushMergedNotifications]).
        viewModelScope.launch {
            terminalSessionManager.tabFinishedEvents.collect { event ->
                handleBackgroundCommandFinished(event)
            }
        }

        viewModelScope.launch {
            keepaliveSettings.enabledFlow.collect { userKeepaliveEnabled = it }
        }

        // Subscribe to subagent life cycle events (analogous to terminal’s notify=true asynchronous callback):
        // - SPAWNED: The task tool has created a sub-session and sent messages on behalf of the user. Here, the AI workflow is automatically started on the sub-session;
        // - STOPPED: task(action="stop") requests to stop the subagent and cancel the AI task of the corresponding session;
        // - COMPLETED/FAILED: Emitted when the sub-session workflow ends (see handleSubAgentFinished), injecting parent session notifications.
        viewModelScope.launch {
            subAgentEventBus.events.collect { event ->
                when (event.type) {
                    SubAgentEventType.SPAWNED -> spawnSubAgentWorkflow(event)
                    SubAgentEventType.STOPPED -> stopAgentSession(event.subSessionId)
                    SubAgentEventType.COMPLETED, SubAgentEventType.FAILED -> {
                        enqueueSubAgentNotification(event)
                    }
                    SubAgentEventType.MESSAGE_FROM_PARENT -> deliverMessageToSubAgent(event)
                    SubAgentEventType.MESSAGE_FROM_SUB -> deliverMessageToParent(event)
                }
            }
        }
    }

    /**
     * Subagent created (task tool created subsession): Start the AI ​​workflow on the subsession.
     * The messages are uniformly logged into the database by executeAgentRequestStream (consistent with the user manually sending messages).
     * The title retains the description passed in by task (skipTitleUpdate).
     */
    private suspend fun spawnSubAgentWorkflow(event: SubAgentEvent) {
        val parentSession = sessionUseCase.getSessionById(event.parentSessionId)
        if (parentSession == null) {
            FileLogger.w(TAG, "Subagent parent session does not exist: ${event.parentSessionId}")
            return
        }
        // The subsession may have been deleted by the user, skipping
        if (sessionUseCase.getSessionById(event.subSessionId) == null) {
            FileLogger.w(TAG, "Subagent session deleted, startup skipped: ${event.subSessionId}")
            return
        }
        // Repeated startup is not allowed while the subagent is running (there is already an active job in the same session)
        if (sessionJobs[event.subSessionId]?.isActive == true) return

        executeAgentRequestStream(
            request = event.detail,
            projectRoot = parentSession.workspacePath,
            targetSessionId = event.subSessionId,
            skipTitleUpdate = true
        )
    }

    /**
     * Subagent completion/failure notification: When the parent session is busy, it will be queued first (delivered by the next batch of tool results in this round, see
     * [vyme.ai.agent.feature.agent.domain.workflow.StatefulAgentWorkflow]), immediately injects a system notification message to trigger a new round when idle.
     * The parent agent knows that the child agent has ended, and can use task(action="read") to retrieve the result. The same mechanism as terminal background notification.
     */
    private fun enqueueSubAgentNotification(event: SubAgentEvent) {
        viewModelScope.launch {
            val title = sessionUseCase.getSessionById(event.subSessionId)?.title ?: "Subagent"
            notifyParentSubAgentFinished(
                parentSessionId = event.parentSessionId,
                subSessionId = event.subSessionId,
                title = title,
                outcome = if (event.type == SubAgentEventType.FAILED) {
                    NotificationOutcome.FAILED
                } else {
                    NotificationOutcome.COMPLETED
                },
                detail = event.detail.takeIf { it.isNotBlank() && event.type == SubAgentEventType.FAILED }
            )
        }
    }

    /**
     * Message sent by the main session to the running/completed subagent: join the queue when the recipient is busy and trigger a new round when idle.
     * has the same distribution logic as [notifyParentSubAgentFinished], but in the opposite direction.
     */
    private suspend fun deliverMessageToSubAgent(event: SubAgentEvent) {
        val senderTitle = sessionUseCase.getSessionById(event.parentSessionId)?.title ?: "Parent session"
        deliverAgentMessage(
            recipientSessionId = event.subSessionId,
            senderSessionId = event.parentSessionId,
            senderTitle = senderTitle,
            message = event.detail,
            fromParent = true
        )
    }

    /** Message sent by the subagent to the main session: Same as above, the recipient is the main session. */
    private suspend fun deliverMessageToParent(event: SubAgentEvent) {
        val senderTitle = sessionUseCase.getSessionById(event.subSessionId)?.title ?: "Subagent"
        deliverAgentMessage(
            recipientSessionId = event.parentSessionId,
            senderSessionId = event.subSessionId,
            senderTitle = senderTitle,
            message = event.detail,
            fromParent = false
        )
    }

    /**
     * Deliver an agent-to-agent message: enter [AgentNotificationCenter] when the recipient is busy (the tool results in this round, or the whole round ends),
     * triggers its new round with a notification message when idle. The text of the message is delivered together with the notification, and the recipient does not need to read it separately.
     */
    private suspend fun deliverAgentMessage(
        recipientSessionId: String,
        senderSessionId: String,
        senderTitle: String,
        message: String,
        fromParent: Boolean
    ) {
        if (message.isBlank()) return
        if (sessionUseCase.getSessionById(recipientSessionId) == null) return
        val item = PendingNotification(
            kind = AgentNotificationKind.AGENT_MESSAGE,
            sourceId = senderSessionId,
            title = senderTitle,
            outcome = NotificationOutcome.COMPLETED,
            message = message,
            fromParent = fromParent
        )
        deliverSystemEvent(recipientSessionId, item)
    }

    /**
     * Deliver a child agent end notification to the parent session: join the queue when the parent session is busy, and immediately inject it to trigger a new round when it is idle.
     * There must be a reason for failure and termination, otherwise the parent agent will only know "failed" and will have to read again to get the clue.
     */
    private suspend fun notifyParentSubAgentFinished(
        parentSessionId: String,
        subSessionId: String,
        title: String,
        outcome: NotificationOutcome,
        detail: String?
    ) {
        val item = PendingNotification(
            kind = AgentNotificationKind.SUBAGENT,
            sourceId = subSessionId,
            title = title,
            outcome = outcome,
            detail = detail
        )
        deliverSystemEvent(parentSessionId, item)
    }

    /**
     * Callback after the background command (notify=true) ends.
     *
     * - Session is busy: join the queue [agentNotificationCenter], and the next batch of tool results in this round will be delivered by ride (AI can sense it in this round,
     *   Save the LLM round trip of "waiting for the end of this round and starting another round"); when there are no tool calls in the whole round, [flushPendingNotifications] will take care of it.
     * - Session Idle: Immediately trigger a new round of Agent with a system notification message.
     *
     * Use the user message instead of the assistant(tool_call) + tool_result message pair: the latter will be called by the original terminal tool
     * tool results are misplaced in the order of dropping into the library (the background callback is triggered asynchronously and may be dropped into the library before the original terminal results), resulting in messages
     * Violates the pairing constraint of OpenAI "assistant(tool_calls) → tool result follows", and the upstream returns 400. user message does not need to be
     * Any tool_call pairing will naturally not destroy the order. The notification text is fenced to prevent AI from misjudging it as the user’s new instruction or approval;
     * AI accordingly uses terminal(read) to retrieve the complete output.
     *
     * does not persist the notification by itself, use isAutoTrigger=false to follow the enqueueAgentRequest normal process:
     * executeAgentRequestStream uniformly persists this user message, the same one appended by the InitRequest of the workflow
     * UserMessage is it to avoid repeated dropping or empty placeholder messages.
     */
    private fun handleBackgroundCommandFinished(event: TabFinishedEvent) {
        val sessionId = event.sourceSessionId ?: return
        val jobActive = sessionJobs[sessionId]?.isActive == true
        val currentSid = _currentSessionId.value
        FileLogger.d(TAG, "handleBgFinished: eventSid=$sessionId currentSid=$currentSid jobActive=$jobActive state=${_agentStates.value[sessionId]}")
        val item = event.toPendingNotification()
        deliverSystemEvent(sessionId, item)
    }

    /**
     * Uniformly delivers a system event to the specified session: if busy, enter [agentNotificationCenter], and the tool results in this round will be delivered;
     * If idle, a new round will be triggered with a system notification message. Background task completion, sub-agent termination, inter-agent messages, and mode switching share this distribution.
     * Avoid repeated busy/idle judgments everywhere.
     */
    private fun deliverSystemEvent(sessionId: String, item: PendingNotification) {
        if (sessionJobs[sessionId]?.isActive == true) {
            agentNotificationCenter.enqueue(sessionId, item)
            return
        }
        viewModelScope.launch {
            enqueueAgentRequest(
                request = AgentNotificationFormatter.buildMessage(listOf(item)),
                projectRoot = _currentWorkspace.value,
                targetSessionId = sessionId
            )
        }
    }

    private fun TabFinishedEvent.toPendingNotification() = PendingNotification(
        kind = AgentNotificationKind.BACKGROUND_TASK,
        sourceId = tabId,
        title = title,
        outcome = if (exitCode == 0) NotificationOutcome.COMPLETED else NotificationOutcome.FAILED,
        command = command,
        exitCode = exitCode,
        tailOutput = tailOutput
    )

    /**
     * Full delivery after the end of this round: merge the notifications still in the queue into one message and send it.
     * Notifications that have been delivered by tool results have been ack removed at this time, and nothing will be done if they are empty.
     */
    private fun flushPendingNotifications(sessionId: String) {
        val items = agentNotificationCenter.drain(sessionId)
        if (items.isEmpty()) return
        FileLogger.d(TAG, "flushPendingNotifications: sid=$sessionId items=${items.size} state=${_agentStates.value[sessionId]}")
        viewModelScope.launch {
            enqueueAgentRequest(
                request = AgentNotificationFormatter.buildMessage(items),
                projectRoot = _currentWorkspace.value,
                targetSessionId = sessionId
            )
        }
    }

    fun enqueueAgentRequest(
        request: String,
        modelRequest: String = request,
        currentFile: String? = null,
        selectedCode: String? = null,
        projectRoot: String = "",
        inputImages: List<AgentImage> = emptyList(),
        inputAttachments: List<AgentAttachment> = emptyList(),
        isAutoTrigger: Boolean = false,
        targetSessionId: String? = null
    ) {
        val sid = targetSessionId ?: _currentSessionId.value
        val isCurrentRunning = sid != null &&
            (sessionJobs[sid]?.isActive == true || sid in _runningCommandSessions.value)
        if (isCurrentRunning) {
            val req = QueuedRequest(
                id = UUID.randomUUID().toString(),
                request = request,
                modelRequest = modelRequest,
                currentFile = currentFile,
                selectedCode = selectedCode,
                projectRoot = projectRoot,
                inputImages = inputImages,
                inputAttachments = inputAttachments,
                isAutoTrigger = isAutoTrigger
            )
            val currentList = _queuedRequests.value[sid] ?: emptyList()
            _queuedRequests.value = _queuedRequests.value + (sid to (currentList + req))
        } else {
            executeAgentRequestStream(
                request = request,
                modelRequest = modelRequest,
                currentFile = currentFile,
                selectedCode = selectedCode,
                projectRoot = projectRoot,
                inputImages = inputImages,
                inputAttachments = inputAttachments,
                targetSessionId = sid,
                isAutoTrigger = isAutoTrigger
            )
        }
    }

    /** Remove the specified entry from the current session queue (queue panel delete button). */
    fun removeQueuedRequest(id: String) {
        val sid = _currentSessionId.value ?: return
        val queue = _queuedRequests.value[sid] ?: return
        _queuedRequests.value = _queuedRequests.value + (sid to queue.filterNot { it.id == id })
    }

    /** Adjust the order of the current session queue entries (drag and drop sorting in the queue panel). */
    fun moveQueuedRequest(fromIndex: Int, toIndex: Int) {
        val sid = _currentSessionId.value ?: return
        val queue = _queuedRequests.value[sid] ?: return
        if (fromIndex !in queue.indices || toIndex !in queue.indices || fromIndex == toIndex) return
        val reordered = queue.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        _queuedRequests.value = _queuedRequests.value + (sid to reordered)
    }

    /** Edit the text of the current session queue entry (Queue Panel Editing). */
    fun updateQueuedRequest(id: String, newText: String) {
        val text = newText.trim()
        if (text.isEmpty()) return
        val sid = _currentSessionId.value ?: return
        val queue = _queuedRequests.value[sid] ?: return
        _queuedRequests.value = _queuedRequests.value + (sid to queue.map { req ->
            if (req.id != id) req
            else req.copy(request = text, modelRequest = syncQueuedModelRequest(req, text))
        })
    }

    /**
     * Rebuild modelRequest with the edited text: synchronize with request when there is no attachment injection; when there is attachment injection
     * (spelled as `request + "\n\n" + Accessory list`) Replace only the text prefix and keep the attachment part.
     */
    private fun syncQueuedModelRequest(req: QueuedRequest, newText: String): String {
        if (req.modelRequest == req.request) return newText
        val prefix = req.request.trimEnd()
        return if (req.modelRequest.startsWith(prefix)) {
            newText.trimEnd() + req.modelRequest.removePrefix(prefix)
        } else {
            newText
        }
    }

    /**
     * Immediately insert a message in the current session queue into the running round: remove it from the queue and turn it into a user interrupt notification.
     * [deliverSystemEvent]——When busy, the results of this batch of tools are injected into the vehicle, and the AI can sense them in the current round; when idle, it will be used as
     * A new round of user messages are sent.
     */
    fun interjectQueuedRequest(id: String) {
        val sid = _currentSessionId.value ?: return
        val queue = _queuedRequests.value[sid] ?: return
        val req = queue.firstOrNull { it.id == id } ?: return
        _queuedRequests.value = _queuedRequests.value + (sid to queue.filterNot { it.id == id })
        deliverSystemEvent(
            sid,
            PendingNotification(
                kind = AgentNotificationKind.USER_MESSAGE,
                sourceId = sid,
                title = "",
                outcome = NotificationOutcome.COMPLETED,
                message = req.request
            )
        )
    }

    private fun processNextInQueue(sessionId: String) {
        // There is no consumption when there is already an active job (maybe started by notification merge/flush and other entrances before the end of this time).
        // Prevent the queue from being consumed repeatedly by multiple ending entries and the same session running two jobs at the same time.
        if (sessionJobs[sessionId]?.isActive == true) return
        val queue = _queuedRequests.value[sessionId] ?: return
        val next = queue.firstOrNull() ?: return
        _queuedRequests.value = _queuedRequests.value + (sessionId to queue.drop(1))
        executeAgentRequestStream(
            request = next.request,
            modelRequest = next.modelRequest,
            currentFile = next.currentFile,
            selectedCode = next.selectedCode,
            projectRoot = next.projectRoot,
            inputImages = next.inputImages,
            inputAttachments = next.inputAttachments,
            targetSessionId = sessionId,
            isAutoTrigger = next.isAutoTrigger
        )
    }

    /**
     * Execute the slash command: first save the command text as a user message (enter the conversation context), and then dispatch it by type——
     * The built-in commands perform local actions, and the skills use their text as the command of this round to trigger the agent round.
     * Marked as command occupied during execution (to prevent parallel execution of new messages), and after completion, the next message in the queue will be continued.
     */
    private fun runResolvedCommand(resolved: ResolvedCommand, input: String, sessionId: String) {
        viewModelScope.launch {
            _runningCommandSessions.value = _runningCommandSessions.value + sessionId
            try {
                messagePersistenceUseCase.persist(sessionId, MessageRole.USER, input)
                sessionUseCase.touch(sessionId, messagePersistenceUseCase.nextTimestamp())
                when (resolved) {
                    is ResolvedCommand.Action -> resolved.handler.execute(this@AIAgentViewModel, resolved.args)
                    is ResolvedCommand.SkillCommand -> runSkill(resolved.skill, resolved.args)
                }
            } finally {
                _runningCommandSessions.value = _runningCommandSessions.value - sessionId
                processNextInQueue(sessionId)
            }
        }
    }

    fun executeAgentRequestStream(
        request: String,
        modelRequest: String = request,
        currentFile: String? = null,
        selectedCode: String? = null,
        projectRoot: String = "",
        inputImages: List<AgentImage> = emptyList(),
        inputAttachments: List<AgentAttachment> = emptyList(),
        targetSessionId: String? = null,
        isAutoTrigger: Boolean = false,
        /** Scenarios such as sub-agents: The session title has been preset, skipping the title derivation/generation of the first message, and retaining the preset title. */
        skipTitleUpdate: Boolean = false
    ): Job = viewModelScope.launch {
        val sessionId = targetSessionId ?: ensureSession()
        if (sessionId.isBlank()) {
            FileLogger.w(TAG, "The workspace is not ready, the request is skipped")
            return@launch
        }
        // Command diversion: When a slash command (built-in command or skill) is hit, the command operation is executed directly without going through the agent workflow.
        // (The command text has been saved as a user message and entered the conversation context). Do not register sessionJobs,
        // Therefore isRunning remains false, and the self-tests inside commands such as /compress can work normally.
        if (request.startsWith("/")) {
            slashCommandRegistry.resolve(request)?.let { command ->
                runResolvedCommand(command, request, sessionId)
                return@launch
            }
        }
        // Compatible with historical sessions: If the session has not been persistently bound to providerId/model, it will be solidified when sending a message to avoid subsequent default model changes affecting existing sessions.
        val currentSession = sessionUseCase.getSessionById(sessionId)
        if (currentSession != null && (currentSession.providerId.isNullOrBlank() || currentSession.model.isNullOrBlank())) {
            val defaultProviderId = defaultModelSettingsRepository.getDefaultProviderId().takeIf { it.isNotBlank() }
            val defaultModel = defaultModelSettingsRepository.getDefaultModel().takeIf { it.isNotBlank() }
            if (defaultProviderId != null && defaultModel != null) {
                sessionUseCase.updateProviderModel(sessionId, defaultProviderId, defaultModel)
            }
        }

        coroutineContext[Job]?.let { sessionJobs[sessionId] = it }
        FileLogger.d(TAG, "stream start: sid=$sessionId prevState=${_agentStates.value[sessionId]} isAutoTrigger=$isAutoTrigger")
        setAgentState(sessionId, AgentUIState.Streaming)
        acquireKeepalive()

        try {
            var failed = false
            // The history must be read before inserting this user message: the workflow will add(userRequest) itself to avoid duplication.
            val history = messagePersistenceUseCase.buildHistory(sessionId, SessionUseCase.PENDING_TOOL_MARKER)
            val isFirst = history.isEmpty()

            val userMsgId = UUID.randomUUID().toString()
            if (!isAutoTrigger) {
                messagePersistenceUseCase.persist(sessionId, MessageRole.USER, request, id = userMsgId, attachments = inputAttachments)
                checkpointManager.createCheckpoint(sessionId, userMsgId, request)
                if (isFirst && !skipTitleUpdate) {
                    sessionUseCase.updateTitle(sessionId, sessionUseCase.deriveTitle(request))
                    // Use LLM asynchronously in the background to generate a more appropriate title to replace the temporary title; retain the temporary title when it fails/cannot be retrieved
                    viewModelScope.launch {
                        agentWorkflow.generateTitle(sessionId, request)?.let {
                            sessionUseCase.updateTitle(sessionId, it)
                            aiTitleRewriteToken += 1
                        }
                    }
                }
            } else {
                messagePersistenceUseCase.persist(sessionId, MessageRole.USER, modelRequest, id = userMsgId,
                    attachments = inputAttachments)
            }
            messagePersistenceUseCase.invalidateHistory(sessionId)
            sessionUseCase.touch(sessionId, messagePersistenceUseCase.nextTimestamp())

            val sessionEntity = sessionUseCase.getSessionById(sessionId)
            val sessionDomain = sessionEntity?.toDomain()
            val mode = sessionDomain?.mode ?: AgentMode.BUILD
            // The subagentType of the subsession stores a custom agent name; when the definition can be found, the prompt words and tool set are assembled according to it.
            val agentDefinition = sessionEntity?.takeIf { it.parentId != null }
                ?.subagentType
                ?.let { agentDefinitionRepository.findIncludingDisabled(it) }

            val agentContext = AgentContext(
                currentFile = currentFile,
                selectedCode = selectedCode,
                projectRoot = projectRoot,
                language = currentFile?.let { detectLanguage(it) },
                history = history,
                inputImages = inputImages,
                sessionId = sessionId,
                inputMessageId = userMsgId,
                lastInputTokens = sessionEntity?.lastInputTokens ?: 0,
                mode = mode,
                appMode = _appMode.value,
                modeBeforePlan = sessionDomain?.modeBeforePlan,
                reasoningEffort = sessionDomain?.reasoningEffort?.apiValue,
                agentDefinition = agentDefinition,
                workspaceEnvironment = workspaceEnvironmentRepository.get(projectRoot)
            )

            val allTools = toolRegistry.getAvailableTools()
            val isSub = sessionEntity?.parentId != null
            val instaboxReady = remoteEnvironmentSettings.getInstaboxConfig().isReady
            val e2bReady = remoteEnvironmentSettings.getE2bConfig().isReady
            val tools = when {
                agentDefinition != null -> {
                    val allowed = agentDefinition.filterToolNames(allTools.map { it.name }).toSet()
                    allTools.filter { it.name in allowed }
                }
                isSub -> allTools.filterNot { it.name == AgentDefinition.NESTED_TOOL }
                else -> allTools.filterNot { it.name == AgentDefinition.PARENT_MESSAGE_TOOL }
            }.let { list ->
                list.filterNot { tool ->
                    (tool.name == "linux_machine" && !instaboxReady) ||
                        (tool.name == "e2b_sandbox" && !e2bReady)
                }
            }

            var currentReasoningStart: Long? = null
            var currentReasoningEnd: Long? = null
            fun finishReasoning() {
                val start = currentReasoningStart ?: return
                if (currentReasoningEnd == null) {
                    val end = System.currentTimeMillis()
                    currentReasoningEnd = end
                    _reasoningTimings.value = _reasoningTimings.value + (sessionId to (start to end))
                }
            }
            agentWorkflow.executeEvents(
                userRequest = modelRequest,
                context = agentContext,
                tools = tools
            ).collect { event ->
                when (event) {
                    is AgentEvent.AssistantDelta -> {
                        if (event.accumulated.hasVisibleContent()) finishReasoning()
                        setRetryState(sessionId, null)
                        setKeySwitchState(sessionId, null)
                        setStreamingText(sessionId, event.accumulated)
                    }
                    is AgentEvent.ReasoningDelta -> {
                        setRetryState(sessionId, null)
                        setKeySwitchState(sessionId, null)
                        if (currentReasoningStart == null) {
                            currentReasoningStart = System.currentTimeMillis()
                            currentReasoningEnd = null
                        }
                        _reasoningTimings.value = _reasoningTimings.value +
                            (sessionId to (currentReasoningStart!! to currentReasoningEnd))
                        setStreamingReasoning(sessionId, event.accumulated)
                    }
                    is AgentEvent.ToolCallPreparing -> {
                        finishReasoning()
                        // The tool name arrives before the parameters: let the UI replace "thinking" with a specific scene ("editing a file").
                        // After the parameter flow is completed and the tool actually starts executing, it will be cleared by ToolCallStarted and expressed by the tool line instead.
                        setPreparingTool(sessionId, event.toolName)
                    }
                    is AgentEvent.Retrying -> {
                        currentReasoningStart = null
                        currentReasoningEnd = null
                        setRetryState(sessionId, RetryState(event.attempt, event.maxRetries, event.error))
                        // Retry will re-stream the output from the beginning: clear the displayed text/thought chain bubbles,
                        // Otherwise, after reconnection, the thought chain will be regenerated and the old text will remain (the workflow has synchronously cleared the accumulator).
                        setStreamingText(sessionId, null)
                        setStreamingReasoning(sessionId, null)
                        setKeySwitchState(sessionId, null)
                    }
                    is AgentEvent.KeySwitched -> {
                        currentReasoningStart = null
                        currentReasoningEnd = null
                        setKeySwitchState(sessionId, KeySwitchState(event.newIndex, event.total))
                        setStreamingText(sessionId, null)
                        setStreamingReasoning(sessionId, null)
                    }
                    is AgentEvent.CompactionStarted -> {
                        currentReasoningStart = null
                        currentReasoningEnd = null
                        setRetryState(sessionId, null)
                        setKeySwitchState(sessionId, null)
                        setStreamingText(sessionId, null)
                        setStreamingReasoning(sessionId, null)
                        setCompacting(sessionId, true)
                    }
                    AgentEvent.CompactionFinished -> {
                        setCompacting(sessionId, false)
                        _contextUsages.value = _contextUsages.value - sessionId
                    }
                    is AgentEvent.ContextUsage -> {
                        _contextUsages.value = _contextUsages.value + (sessionId to event)
                    }
                    is AgentEvent.CompactionFailed -> {
                        setCompacting(sessionId, false)
                        // The dropped library is a TOOL message without matching: UI rendering failed card, buildHistory playback is automatically discarded, and does not enter the model context.
                        messagePersistenceUseCase.persist(
                            sessionId,
                            MessageRole.TOOL,
                            event.reason,
                            toolName = COMPACTION_FAILURE_TOOL_NAME,
                            isError = true
                        )
                    }
                    is AgentEvent.AssistantText -> {
                        finishReasoning()
                        val reasoningDuration = currentReasoningStart?.let { start ->
                            currentReasoningEnd?.minus(start)
                        }
                        currentReasoningStart = null
                        currentReasoningEnd = null

                        // Streaming ending: Before dropping the library and triggering the update of UI messages, the streaming status is cleared synchronously.
                        // Avoid the time difference in the UI caused by "dropping messages and streaming bubbles coexisting on the same screen" when the drop-out message is fired first.
                        setStreamingReasoning(sessionId, null)
                        setStreamingText(sessionId, null)
                        if (event.toolCalls.isEmpty()) {
                            setPreparingTool(sessionId, null)
                        }

                        val normalized = if (event.content.hasVisibleContent()) event.content else ""
                        val reasoning = event.reasoning.takeIf { it.hasVisibleContent() }
                        val msgId = event.messageId
                        if (reasoningDuration != null && reasoningDuration > 0) {
                            reasoningDurations[msgId] = reasoningDuration
                        }
                        messagePersistenceUseCase.persist(
                            sessionId,
                            MessageRole.ASSISTANT,
                            normalized,
                            id = msgId,
                            toolCalls = event.toolCalls,
                            reasoning = reasoning,
                            signature = event.signature.ifEmpty { null },
                            thinkingBlocksJson = event.thinkingBlocksJson.ifEmpty { null },
                            attachments = event.attachments,
                            inputTokens = event.inputTokens,
                            outputTokens = event.outputTokens,
                            cachedInputTokens = event.cachedInputTokens
                        )
                        if (event.inputTokens > 0 || event.outputTokens > 0) {
                            _llmCallEvents.tryEmit(LlmCallEvent(sessionId, event.inputTokens, event.outputTokens, event.cachedInputTokens))
                            // Synchronous writing to the library: the tool will reread lastInputTokens to determine compression before looping the next round of CallLlm.
                            // The asynchronous writing library may read the old large value before compression, causing compression to be triggered repeatedly.
                            runCatching {
                                chatSessionDao.addTokenUsage(sessionId, event.inputTokens, event.outputTokens)
                                if (event.inputTokens > 0) {
                                    chatSessionDao.updateLastInputTokens(sessionId, event.inputTokens)
                                }
                            }
                        }
                        event.persisted?.complete(Unit)
                    }
                    is AgentEvent.ToolCallStarted -> {
                        val msgId = "tool_${event.id}"
                        setStreamingText(sessionId, null)
                        setPreparingTool(sessionId, null)
                        toolArgsByMsgId[msgId] = event.argsPreview
                        messagePersistenceUseCase.persist(
                            sessionId,
                            MessageRole.TOOL,
                            "${SessionUseCase.PENDING_TOOL_MARKER} ${context.getString(R.string.agent_tool_executing, event.toolName)}",
                            id = msgId,
                            toolCallId = event.id,
                            toolName = event.toolName,
                            toolArgs = event.argsPreview,
                            isError = false
                        )
                        setRunningTool(sessionId, msgId, RunningToolOutput(msgId, "", event.toolName, event.argsPreview))
                    }
                    is AgentEvent.ToolCallProgress -> {
                        val msgId = "tool_${event.id}"
                        setRunningTool(sessionId, msgId, RunningToolOutput(
                            msgId,
                            event.accumulated,
                            event.toolName,
                            toolArgsByMsgId[msgId] ?: ""
                        ))
                    }
                    is AgentEvent.ToolCallFinished -> {
                        val msgId = "tool_${event.id}"
                        messagePersistenceUseCase.persist(
                            sessionId,
                            MessageRole.TOOL,
                            event.result,
                            id = msgId,
                            toolCallId = event.id,
                            toolName = event.toolName,
                            toolArgs = event.argsPreview ?: toolArgsByMsgId[msgId],
                            isError = event.isError,
                            attachments = event.attachments
                        )
                        toolArgsByMsgId.remove(msgId)
                        removeRunningTool(sessionId, msgId)
                        event.persisted?.complete(Unit)
                    }
                    is AgentEvent.Failed -> {
                        failed = true
                        setCompacting(sessionId, false)
                        setAgentState(sessionId, AgentUIState.Error(describeFailure(event)))
                        // Notify parent session when subagent session fails
                        if (isSub) {
                            sessionUseCase.getSessionById(sessionId)?.parentId?.let { parentId ->
                                subAgentEventBus.emit(
                                    SubAgentEvent(
                                        subSessionId = sessionId,
                                        parentSessionId = parentId,
                                        type = SubAgentEventType.FAILED,
                                        detail = event.error
                                    )
                                )
                            }
                        }
                    }
                    AgentEvent.Completed -> {
                        setRetryState(sessionId, null)
                        setKeySwitchState(sessionId, null)
                        setCompacting(sessionId, false)
                        // Notify parent session when child agent session is completed (asynchronous callback)
                        if (isSub) {
                            sessionUseCase.getSessionById(sessionId)?.parentId?.let { parentId ->
                                subAgentEventBus.emit(
                                    SubAgentEvent(
                                        subSessionId = sessionId,
                                        parentSessionId = parentId,
                                        type = SubAgentEventType.COMPLETED
                                    )
                                )
                            }
                        }
                        // Only send agent completion notification when the App is not in the foreground (to avoid disturbing users who are watching the conversation).
                        val inForeground = ProcessLifecycleOwner.get().lifecycle.currentState
                            .isAtLeast(Lifecycle.State.STARTED)
                        if (!inForeground && agentSoundSettings.isEnabled()) {
                            showAgentCompletedNotification(modelRequest)
                        }
                    }
                    is AgentEvent.ModeChanged -> {
                        // Mode switching event: PlanApprovalManager has been suspended at the workflow level waiting for user approval
                        // Only the streamingText display is updated here
                    }
                }
            }

            sessionUseCase.touch(sessionId, messagePersistenceUseCase.nextTimestamp())
            // The completed state is only set when this job is still busy: in concurrent scenarios, the queue/notification may have started a new job
            // And change the status to Streaming. It cannot be accidentally overwritten to Result by the job that ends first (the button will change back to Send in advance).
            val finishedState = _agentStates.value[sessionId]
            if (!failed && (finishedState is AgentUIState.Loading || finishedState is AgentUIState.Streaming)) {
                setAgentState(sessionId, AgentUIState.Result(WorkflowStatus.SUCCESS))
                _completedSessions.value = _completedSessions.value + sessionId
            }
            setStreamingText(sessionId, null)

        } catch (e: CancellationException) {
            val cancelledState = _agentStates.value[sessionId]
            val isOwnJob = sessionJobs[sessionId] == coroutineContext[Job]
            FileLogger.d(TAG, "stream cancelled: sid=$sessionId isOwnJob=$isOwnJob state=$cancelledState")
            if (isOwnJob &&
                (cancelledState is AgentUIState.Loading || cancelledState is AgentUIState.Streaming)
            ) {
                setAgentState(sessionId, AgentUIState.Idle)
                _completedSessions.value = _completedSessions.value - sessionId
            }
            throw e
        } catch (e: Exception) {
             FileLogger.e(TAG, "executeAgentRequestStream failed: request=$request", e)
             setAgentState(sessionId, AgentUIState.Error(e.toUserMessage()))
             _completedSessions.value = _completedSessions.value - sessionId
        } finally {
            val isOwnJob = sessionJobs[sessionId] == coroutineContext[Job]
            FileLogger.d(TAG, "stream finally: sid=$sessionId isOwnJob=$isOwnJob state=${_agentStates.value[sessionId]}")
            if (isOwnJob) {
                sessionJobs.remove(sessionId)
            }
            _runningTools.value = _runningTools.value - sessionId
            setStreamingText(sessionId, null)
            setStreamingReasoning(sessionId, null)
            setPreparingTool(sessionId, null)
            setCompacting(sessionId, false)
            setRetryState(sessionId, null)
            setKeySwitchState(sessionId, null)

            // Background notification of failed delivery in this round: After this round ends and the job has been removed, merge it into one and send it
            flushPendingNotifications(sessionId)

            // When completed normally, return to Idle first and then process the queue; if there is a next round in the queue, it will be reset to Streaming
            val currentState = _agentStates.value[sessionId]
            if (currentState !is AgentUIState.Error && currentState !is AgentUIState.Loading && currentState !is AgentUIState.Streaming) {
                setAgentState(sessionId, AgentUIState.Idle)
            }
            if (currentState !is AgentUIState.Loading && currentState !is AgentUIState.Streaming) {
                processNextInQueue(sessionId)
            }
            // is placed after queue processing: flushPendingNotifications / processNextInQueue will synchronously register the replacement job.
            // At this time, hasRunningSessions can reflect the true status and will not be immediately reacquired after being released.
            if (!hasRunningSessionsInCurrentWorkspace()) {
                releaseKeepalive()
            }
        }
    }.also { job ->
        // Synchronous registration of jobs: sessionJobs assignment in launch is asynchronous, flushPendingNotifications in finally
        // and processNextInQueue will see isActive=false before assignment, and double consumption starts two jobs.
        // The job that ends first sets the status to Idle/Result and overwrites the Streaming of the job that is still running.
        if (targetSessionId != null && slashCommandRegistry.resolve(request) == null) {
            sessionJobs[targetSessionId] = job
        }
    }

    fun resolveToolPermission(id: String, choice: PermissionChoice) {
        toolPermissionManager.resolve(id, choice)
    }

    fun resolveUserQuestion(id: String, answer: UserQuestionAnswer) {
        askUserQuestionManager.resolve(id, answer)
    }

    /** Stops all running AI sessions in the current workspace and closes all terminal tabs (called before switching workspaces). */
    fun stopAllAndCloseTerminal() {
        stopAllAgents()
        terminalSessionManager.tabs.value.map { it.id }.forEach { terminalSessionManager.closeTab(it) }
    }

    /** Stop all running AI sessions in the current workspace (called before switching workspaces). */
    fun stopAllAgents() {
        val jobs = sessionJobs.values.filter { it.isActive }
        jobs.forEach { it.cancel() }
        sessionJobs.clear()
        agentNotificationCenter.clearAll()
        _queuedRequests.value = emptyMap()
        _runningCommandSessions.value = emptySet()
        _agentStates.value = _agentStates.value.mapValues { AgentUIState.Idle }
        _streamingTexts.value = emptyMap()
        _streamingReasonings.value = emptyMap()
        _reasoningTimings.value = emptyMap()
        _runningTools.value = emptyMap()
        _retryStates.value = emptyMap()
        releaseKeepalive()
    }

    /**
     * Actively interrupt the running agent of the current session: cancel the coroutine (the pending network request and container command process will also be canceled),
     * And end the "Executing" tool placeholder line with "Stopped" to avoid hanging spinner and orphan records.
     */
    fun stopAgent() {
        val sessionId = _currentSessionId.value ?: return
        stopAgentSession(sessionId)
    }

    /**
     * Stop the AI ​​task for the specified session (subagent stop/user manual stop sharing).
     * Cancel the job and save the unfinished streaming content as "stopped"; the next item in the queue will be executed as usual.
     */
    fun stopAgentSession(sessionId: String) {
        val job = sessionJobs[sessionId] ?: return
        if (!job.isActive) return
        // The user manually stops the running sub-agent on the interface: returns the concurrent slot and informs the parent agent, otherwise the slot will be leaked until the process is restarted.
        // And the parent agent will wait for a completion notification that never arrives. TaskTool's stop/del has been released during emit(STOPPED),
        // Release returns false in that path and will not be notified repeatedly.
        if (subAgentEventBus.release(sessionId)) {
            viewModelScope.launch {
                val sub = sessionUseCase.getSessionById(sessionId)
                val parentId = sub?.parentId
                if (parentId != null) {
                    notifyParentSubAgentFinished(
                        parentSessionId = parentId,
                        subSessionId = sessionId,
                        title = sub.title,
                        outcome = NotificationOutcome.STOPPED,
                        detail = "The user stopped this subagent from the UI; the task did not finish."
                    )
                }
            }
        }
        val runningTools = _runningTools.value[sessionId]?.values?.toList() ?: emptyList()
        val streamingText = _streamingTexts.value[sessionId]
        val streamingReasoning = _streamingReasonings.value[sessionId]
        val pendingPermission = toolPermissionManager.pendingForSession(sessionId)
        val stoppedText = context.getString(R.string.agent_stopped_by_user)
        val pendingNotifs = agentNotificationCenter.pendingCount(sessionId)
        FileLogger.d(TAG, "stopAgent: sid=$sessionId runningTools=${runningTools.size} pendingPerm=${pendingPermission?.id} pendingNotifs=$pendingNotifs state=${_agentStates.value[sessionId]}")
        // cancel() on Dispatchers.Main.immediate may immediately resume a suspended coroutine
        // (such as awaitApproval's CompletableDeferred.await), old job's finally →
        // flushPendingNotifications is executed synchronously in the cancel() call stack and may start a new job.
        // Do not preclear pending notifications - they should be finally flushed normally for new jobs to handle.
        job.cancel()
        // cancel may have been executed synchronously and finally (flush started a new job and registered it in sessionJobs),
        // At this time, the status of the new job can no longer be overwritten; cleanup will only be done when no new job takes over.
        if (sessionJobs[sessionId]?.isActive != true) {
            agentNotificationCenter.clear(sessionId)
            setAgentState(sessionId, AgentUIState.Idle)
        }
        _runningTools.value = _runningTools.value - sessionId
        setStreamingText(sessionId, null)
        setStreamingReasoning(sessionId, null)
        setCompacting(sessionId, false)
        setRetryState(sessionId, null)
        viewModelScope.launch {
            if (runningTools.isNotEmpty()) {
                // Parallel execution is aborted: all unfinished tools are logged as "Stopped"
                runningTools.forEach { running ->
                    val partial = running.text.trimEnd()
                    val content = if (partial.isNotEmpty()) "$partial\n\n$stoppedText" else stoppedText
                    messagePersistenceUseCase.persist(
                        sessionId = sessionId,
                        role = MessageRole.TOOL,
                        content = content,
                        id = running.messageId,
                        toolCallId = running.messageId.removePrefix("tool_"),
                        toolName = running.toolName.ifBlank { null },
                        toolArgs = running.toolArgs.ifBlank { toolArgsByMsgId[running.messageId] },
                        isError = true
                    )
                    toolArgsByMsgId.remove(running.messageId)
                }
            } else if (!streamingText.isNullOrEmpty() || !streamingReasoning.isNullOrEmpty()) {
                val partial = (streamingText ?: "").trimEnd()
                val content = if (partial.isNotEmpty()) "$partial\n\n$stoppedText" else stoppedText
                val reasoning = streamingReasoning?.takeIf { it.hasVisibleContent() }
                messagePersistenceUseCase.persist(
                    sessionId = sessionId,
                    role = MessageRole.ASSISTANT,
                    content = content,
                    reasoning = reasoning
                )
            }
            // Tool call in pending authorization pop-up window: awaitApproval _runningTools is empty during the pending period
            // (ToolCallStarted is issued after the authorization is passed), but AssistantText has been dropped from the library.
            // assistant message declared by tool_call. Failure to complement the result will cause the tool_call to become
            // Orphaned records are filtered out by the intersection of validIds in buildHistory, and AI does not know that it has been called.
            if (pendingPermission != null) {
                val msgId = "tool_${pendingPermission.id}"
                messagePersistenceUseCase.persist(
                    sessionId = sessionId,
                    role = MessageRole.TOOL,
                    content = stoppedText,
                    id = msgId,
                    toolCallId = pendingPermission.id,
                    toolName = pendingPermission.toolName,
                    isError = true
                )
            }
            setStreamingText(sessionId, null)
            setStreamingReasoning(sessionId, null)
            setCompacting(sessionId, false)
            setRetryState(sessionId, null)
            // Click "Stop" = skip the current round and execute the next item in the queue immediately
            processNextInQueue(sessionId)
        }
    }

    // region session management

    /** Create a new session; if the current session is still empty, reuse it directly to avoid accumulation of empty sessions. */
    fun newSession() = viewModelScope.launch {
        if (_currentWorkspace.value.isBlank()) return@launch
        val curId = _currentSessionId.value
        if (curId != null && sessionUseCase.isSessionEmpty(curId)) {
            setAgentState(curId, AgentUIState.Idle)
            return@launch
        }
        // Asynchronously reconnects the unconnected MCP server during a new session, so that the new configuration of manageMcp can truly take effect;
        // Does not block session creation - "New session" cannot be stuck when the MCP environment is not ready/times out.
        mcpManager.reconnectUnconnectedAsync()
        val sid = createAndUpsertSession(_currentWorkspace.value)
        _currentSessionId.value = sid
    }

    fun setCurrentSessionId(id: String) {
        if (_currentSessionId.value == id) return
        _currentSessionId.value = id
    }

    fun setSessionMode(mode: AgentMode) {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            sessionUseCase.updateMode(sid, mode.name)
            // Switching during work: Deliver the new mode as a system event to the running agent, which will take effect immediately in this round (see StatefulAgentWorkflow).
            // No need to deliver when idle - a reminder will be injected according to the new mode in the next open round.
            if (sessionJobs[sid]?.isActive == true) {
                agentNotificationCenter.enqueue(
                    sid,
                    PendingNotification(
                        kind = AgentNotificationKind.MODE_CHANGE,
                        sourceId = "user",
                        title = mode.name,
                        outcome = NotificationOutcome.COMPLETED,
                        newMode = mode
                    )
                )
            }
        }
    }

    fun setSessionReasoningEffort(effort: ReasoningEffort) {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            sessionUseCase.updateReasoningEffort(sid, effort.name)
            // Synchronize memory to model-level default gear for subsequent new sessions to use.
            val s = sessionUseCase.getSessionById(sid)?.toDomain()
            val pid = s?.providerId
            val model = s?.model
            if (!pid.isNullOrBlank() && !model.isNullOrBlank()) {
                modelReasoningEffortRepository.set(pid, model, effort.name)
            }
        }
    }

    fun setSessionProviderModel(providerId: String, model: String) {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            sessionUseCase.updateProviderModel(sid, providerId, model)
            _contextUsages.value = _contextUsages.value - sid
            // The selection in the empty session is regarded as the "new session default model" and can be used for the next new session.
            if (sessionUseCase.isSessionEmpty(sid)) {
                defaultModelSettingsRepository.setDefaultModel(providerId, model)
            }
        }
    }

    /** Exposed to UI: Command list displayed by input box `/` menu (built-in commands + enabled skills). */
    val slashCommands: StateFlow<List<SlashCommand>> get() = slashCommandRegistry.commands

    /** Rescans skills and refreshes the command menu; called when entering the `/` menu to reflect the addition, deletion and modification of skills. */
    fun refreshSlashCommands() {
        viewModelScope.launch { slashCommandRegistry.refresh() }
    }

    /** /init - Triggers the agent round, analyzes the code base and generates/improves the project rules file. */
    override fun initProject(prompt: String) {
        val sid = _currentSessionId.value ?: return
        executeAgentRequestStream(
            request = prompt,
            projectRoot = _currentWorkspace.value,
            targetSessionId = sid,
            isAutoTrigger = true
        )
    }

    /** Skill trigger - execute the skill text as the command of this round. */
    override fun runSkill(skill: Skill, args: String) {
        val sid = _currentSessionId.value ?: return
        executeAgentRequestStream(
            request = SlashCommandRegistry.buildSkillPrompt(skill, args),
            projectRoot = _currentWorkspace.value,
            targetSessionId = sid,
            isAutoTrigger = true
        )
    }

    /** /usage - Output today's and cumulative number of calls, token usage and estimated costs in a Markdown table. */
    override fun showUsage() {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val todayStart = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val today = loadUsageSummary(todayStart)
            val allTime = loadUsageSummary(0L)
            val table = buildString {
                appendLine("| Item | Today | All time |")
                appendLine("|---|---|---|")
                appendLine("| Calls | ${today.calls} | ${allTime.calls} |")
                appendLine("| Input tokens | ${formatTokenCount(today.inputTokens)} | ${formatTokenCount(allTime.inputTokens)} |")
                appendLine("| Output tokens | ${formatTokenCount(today.outputTokens)} | ${formatTokenCount(allTime.outputTokens)} |")
                appendLine("| Cached input tokens | ${formatTokenCount(today.cachedInputTokens)} | ${formatTokenCount(allTime.cachedInputTokens)} |")
                appendLine("| Est. cost | ${formatCostUsd(today.costUsd)} | ${formatCostUsd(allTime.costUsd)} |")
            }
            sessionUseCase.touch(sid, messagePersistenceUseCase.nextTimestamp())
            messagePersistenceUseCase.persist(sid, MessageRole.ASSISTANT, table.trimEnd(), isContextExcluded = true)
        }
    }

    private data class UsageSummary(
        val calls: Int,
        val inputTokens: Long,
        val outputTokens: Long,
        val cachedInputTokens: Long,
        val costUsd: Double
    )

    /** Summarize the number of calls, tokens and estimated costs since [start]; costs are estimated group by group according to "channel + model" to obtain the custom unit price. */
    private suspend fun loadUsageSummary(start: Long): UsageSummary = withContext(Dispatchers.IO) {
        val summary = llmCallRecordDao.getSummary(start).first()
        val providerTypes = aiProviderRepository.getAllProviders().first().associate { it.id to it.type }
        val cost = llmCallRecordDao.getModelProviderCostStats(start).first().sumOf { stat ->
            val model = stat.model ?: return@sumOf 0.0
            modelCostCalculator.costUsd(
                providerId = stat.providerId.orEmpty(),
                providerType = stat.providerId?.let { providerTypes[it] } ?: ProviderType.OPENAI,
                model = model,
                inputTokens = stat.inputTokens,
                cachedInputTokens = stat.cachedInputTokens,
                outputTokens = stat.outputTokens,
                cacheCreationTokens = stat.cacheCreationTokens
            ) ?: 0.0
        }
        UsageSummary(summary.calls, summary.inputTokens, summary.outputTokens, summary.cachedInputTokens, cost)
    }

    /** /compress – Manually trigger context compression for the current session. */
    override fun compactCurrentSession() {
        val sid = _currentSessionId.value ?: return
        if (isRunning) return
        sessionJobs[sid]?.let { if (it.isActive) return }
        val job = viewModelScope.launch {
            setCompacting(sid, true)
            var failed = false
            try {
                val changed = agentWorkflow.compactSession(sid) { event ->
                    when (event) {
                        is AgentEvent.CompactionStarted -> setCompacting(sid, true)
                        AgentEvent.CompactionFinished -> {
                            setCompacting(sid, false)
                            _contextUsages.value = _contextUsages.value - sid
                        }
                        is AgentEvent.CompactionFailed -> {
                            failed = true
                            setCompacting(sid, false)
                            // Consistent with automatic compression: there is no matching TOOL message in the library, the rendering fails, and the buildHistory playback is discarded.
                            messagePersistenceUseCase.persist(
                                sessionId = sid,
                                role = MessageRole.TOOL,
                                content = event.reason,
                                toolName = COMPACTION_FAILURE_TOOL_NAME,
                                isError = true
                            )
                        }
                        else -> {}
                    }
                }
                // When the compression is successful, the marker separator + summary card has provided feedback, and duplicate prompt bubbles will no longer be dropped;
                // Only give a prompt when "no compression required" (head is empty/no compressible content).
                if (!failed && !changed) {
                    messagePersistenceUseCase.persist(
                        sessionId = sid,
                        role = MessageRole.ASSISTANT,
                        content = context.getString(R.string.agent_context_no_compaction)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.e(TAG, "Manual compression failed: session=$sid", e)
                messagePersistenceUseCase.persist(
                    sessionId = sid,
                    role = MessageRole.ASSISTANT,
                    content = context.getString(R.string.agent_compaction_failed, e.message)
                )
            } finally {
                setCompacting(sid, false)
                // Compression is an asynchronous process, and after the end, the next item in the queue will be continued.
                processNextInQueue(sid)
            }
        }
        sessionJobs[sid] = job
    }

    /** The user approves the plan and wakes up the workflow to continue executing in BUILD mode. */
    fun approvePlanAndBuild() {
        planApprovalManager.resolve(PlanApprovalChoice.APPROVE)
    }

    /** The user chooses to continue feedback, wakes up the workflow and rolls back to PLAN mode. */
    fun refinePlan() {
        planApprovalManager.resolve(PlanApprovalChoice.REFINE)
    }

    fun selectSession(id: String) {
        if (_currentSessionId.value == id) return
        _currentSessionId.value = id
    }

    fun deleteSessions(ids: Set<String>) = viewModelScope.launch {
        if (ids.isEmpty()) return@launch
        val allDeletedIds = mutableSetOf<String>()
        ids.forEach { id ->
            val deletedSession = sessionUseCase.getSessionById(id)
            if (deletedSession?.parentId != null) {
                subAgentEventBus.release(id)
            }
            checkpointManager.clearSessionCheckpoints(id)
            val deleted = sessionUseCase.deleteSession(id)
            allDeletedIds.addAll(deleted)
        }

        allDeletedIds.forEach { sid ->
            subAgentEventBus.release(sid)
            sessionJobs[sid]?.cancel()
            sessionJobs.remove(sid)
            _agentStates.value = _agentStates.value - sid
            _streamingTexts.value = _streamingTexts.value - sid
            setStreamingReasoning(sid, null)
            _runningTools.value = _runningTools.value - sid
            _retryStates.value = _retryStates.value - sid
            _queuedRequests.value = _queuedRequests.value - sid
            _inputDrafts.value = _inputDrafts.value - sid
            draftPrefs.edit().remove(sid).apply()
            agentNotificationCenter.clear(sid)
        }

        if (_currentSessionId.value in allDeletedIds) {
            val ws = _currentWorkspace.value
            if (ws.isBlank()) {
                _currentSessionId.value = null
            } else {
                val remaining = sessionUseCase.getFirstSessionOfWorkspace(ws, _appMode.value.name)
                if (remaining != null) {
                    _currentSessionId.value = remaining.id
                } else {
                    _currentSessionId.value = createAndUpsertSession(ws)
                }
            }
        }
    }

    fun deleteSession(id: String) = viewModelScope.launch {
        // When deleting a running sub-agent, first get its parent session and title (you cannot get it after deleting the database), and then inform the parent agent later.
        // There is no need to notify when the parent session is deleted (the parent session itself is gone), but the child sessions deleted by cascade still need to be returned to the concurrency slot.
        val deletedSession = sessionUseCase.getSessionById(id)
        val stoppedSubAgent = deletedSession?.takeIf { it.parentId != null && subAgentEventBus.release(id) }

        checkpointManager.clearSessionCheckpoints(id)
        val deletedIds = sessionUseCase.deleteSession(id)

        deletedIds.forEach { sid ->
            subAgentEventBus.release(sid)
            sessionJobs[sid]?.cancel()
            sessionJobs.remove(sid)
            _agentStates.value = _agentStates.value - sid
            _streamingTexts.value = _streamingTexts.value - sid
            setStreamingReasoning(sid, null)
            _runningTools.value = _runningTools.value - sid
            _retryStates.value = _retryStates.value - sid
            _queuedRequests.value = _queuedRequests.value - sid
            _inputDrafts.value = _inputDrafts.value - sid
            draftPrefs.edit().remove(sid).apply()
            agentNotificationCenter.clear(sid)
        }

        if (_currentSessionId.value in deletedIds) {
            val ws = _currentWorkspace.value
            if (ws.isBlank()) {
                _currentSessionId.value = null
            } else {
                val remaining = sessionUseCase.getFirstSessionOfWorkspace(ws, _appMode.value.name)
                if (remaining != null) {
                    _currentSessionId.value = remaining.id
                } else {
                    _currentSessionId.value = createAndUpsertSession(ws)
                }
            }
        }

        stoppedSubAgent?.let { sub ->
            notifyParentSubAgentFinished(
                parentSessionId = sub.parentId!!,
                subSessionId = sub.id,
                title = sub.title,
                outcome = NotificationOutcome.STOPPED,
                detail = "The user deleted this subagent session; the task did not finish and its conversation is no longer readable."
            )
        }
    }

    // Checkpoint Rewind selected target message id
    private val _targetRewindMessageId = MutableStateFlow<String?>(null)
    val targetRewindMessageId: StateFlow<String?> = _targetRewindMessageId.asStateFlow()

    fun openRewindMenu(messageId: String) {
        _targetRewindMessageId.value = messageId
    }

    fun dismissRewindMenu() {
        _targetRewindMessageId.value = null
    }

    fun executeRewindOption(
        messageId: String,
        option: RewindOption,
        onFillPrompt: (String, List<AgentAttachment>) -> Unit
    ) = viewModelScope.launch {
        val sessionId = _currentSessionId.value ?: return@launch
        dismissRewindMenu()

        // 1. Stop the currently running Agent task and subsequent queuing
        _queuedRequests.value = _queuedRequests.value + (sessionId to emptyList())
        agentNotificationCenter.clear(sessionId)
        val runningJob = sessionJobs[sessionId]
        if (runningJob != null && runningJob.isActive) {
            runningJob.cancelAndJoin()
        }
        sessionJobs.remove(sessionId)

        // 2. Reset session running, streaming and checkpoint status
        setAgentState(sessionId, AgentUIState.Idle)
        _runningTools.value = _runningTools.value - sessionId
        setStreamingText(sessionId, null)
        setStreamingReasoning(sessionId, null)
        setCompacting(sessionId, false)
        _contextUsages.value = _contextUsages.value - sessionId
        setRetryState(sessionId, null)
        checkpointManager.setActiveCheckpointId(sessionId, null)

        val checkpoint = checkpointDao.getCheckpointBySessionAndMessage(sessionId, messageId)
        val targetMsgEntity = agentMessageDao.getMessageById(messageId) ?: return@launch
        val attachments = targetMsgEntity.toUIMessage().attachments

        when (option) {
            RewindOption.RESTORE_CODE_AND_CONVERSATION -> {
                if (checkpoint != null) {
                    checkpointManager.restoreCodeToCheckpoint(sessionId, checkpoint.id)
                }
                messagePersistenceUseCase.rewindConversation(sessionId, targetMsgEntity.timestamp)
                withContext(Dispatchers.Main) { onFillPrompt(targetMsgEntity.content, attachments) }
            }
            RewindOption.RESTORE_CONVERSATION -> {
                messagePersistenceUseCase.rewindConversation(sessionId, targetMsgEntity.timestamp)
                withContext(Dispatchers.Main) { onFillPrompt(targetMsgEntity.content, attachments) }
            }
            RewindOption.RESTORE_CODE -> {
                if (checkpoint != null) {
                    checkpointManager.restoreCodeToCheckpoint(sessionId, checkpoint.id)
                }
            }
        }
    }

    /** Rename session title. Only title is updated, updatedAt is not changed, and the order of the list remains unchanged. */
    fun renameSession(id: String, newTitle: String) = viewModelScope.launch {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return@launch
        sessionUseCase.updateTitle(id, trimmed)
    }

    /** Pin/unpin conversation. After being pinned, it will be ranked at the top of the list (pinned group), and updatedAt will not be changed. */
    fun togglePinSession(id: String) = viewModelScope.launch {
        val pinned = sessions.value.find { it.id == id }?.isPinned ?: return@launch
        sessionUseCase.updatePinned(id, !pinned)
    }

    /** Export a single session to a passwordless backup format (tar.gz) and write streaming [output] (the caller opens it, this method is responsible for closing it). Callback true if successful, false if failed. */
    fun exportSession(sessionId: String, output: OutputStream, onResult: (Boolean) -> Unit) = viewModelScope.launch {
        try {
            backupManager.exportSession(sessionId, output)
            onResult(true)
        } catch (e: Exception) {
            FileLogger.e("AIAgentViewModel", "exportSession failed", e)
            onResult(false)
        } finally {
            runCatching { output.close() }
        }
    }

    private suspend fun ensureSession(): String {
        _currentSessionId.value?.let { return it }
        val ws = _currentWorkspace.value
        if (ws.isBlank()) return ""
        val id = sessionUseCase.getFirstSessionOfWorkspace(ws, _appMode.value.name)?.id ?: createAndUpsertSession(ws)
        _currentSessionId.value = id
        return id
    }

    /** Create a new session and log it into the database, returning the id. */
    private suspend fun createAndUpsertSession(workspacePath: String): String {
        val s = createSession(workspacePath)
        sessionUseCase.upsertSession(s)
        return s.id
    }

    /**
     * Create a new session and bind the provider/model according to the "New Session Default Model"; fall back to the global active provider if the default is not set.
     * All entrances to new sessions (cold start, new, delete, ensureSession) go here.
     */
    private suspend fun createSession(workspacePath: String): ChatSessionEntity {
        val providerId = defaultModelSettingsRepository.getDefaultProviderId().takeIf { it.isNotBlank() }
        val model = defaultModelSettingsRepository.getDefaultModel().takeIf { it.isNotBlank() }
        val effort = if (providerId != null && model != null) {
            modelReasoningEffortRepository.get(providerId, model) ?: ReasoningEffort.MEDIUM.name
        } else {
            ReasoningEffort.MEDIUM.name
        }
        return sessionUseCase.newSessionEntity(
            appMode = _appMode.value.name,
            workspacePath = workspacePath,
            providerId = providerId,
            model = model,
            reasoningEffort = effort
        )
    }

    // endregion

    fun updateMessageContent(messageId: String, newContent: String) = viewModelScope.launch {
        try {
            messagePersistenceUseCase.updateContent(messageId, newContent)
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to update message", e)
        }
    }

    fun deleteMessage(messageId: String) = viewModelScope.launch {
        try {
            val msg = agentMessageDao.getMessageById(messageId)
            if (msg != null && msg.role == MessageRole.USER.name) {
                agentMessageDao.deleteMessagesAfterTimestamp(msg.sessionId, msg.timestamp)
            }
            agentMessageDao.deleteMessageById(messageId)
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to delete message", e)
        }
    }

    private fun detectLanguage(filePath: String): String {
        return when (filePath.substringAfterLast(".").lowercase()) {
            "kt", "kotlin" -> "kotlin"
            "java" -> "java"
            "dart" -> "dart"
            "py" -> "python"
            "js" -> "javascript"
            "ts" -> "typescript"
            "tsx" -> "typescript"
            "jsx" -> "javascript"
            "go" -> "go"
            "rs" -> "rust"
            else -> "text"
        }
    }
}
