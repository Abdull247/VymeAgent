#!/usr/bin/env bash
# Vyme: Chat/Code mode switcher + Steps tool UI + bigger chat text + full-width tool ripple.
# Run from anywhere:  bash vyme_mode_patch.sh
# All-or-nothing: if any anchor does not match, NOTHING is modified.
set -e
PROJ=/data/data/org.smartide.code/files/home/projects/CodeBasses/VymeAgent
if [ -d "$PROJ" ]; then cd "$PROJ"; fi
[ -d app/src/main ] || { echo "Not in the VymeAgent project root (app/src/main not found)"; exit 1; }
command -v python3 >/dev/null || { echo "python3 missing (pkg install python)"; exit 1; }

MIGFILE=$(find app/src/main -name '58_*.sql' | head -1)
[ -n "$MIGFILE" ] || { echo "Could not find the 58_*.sql migration (run: find app/src -name '5*_*.sql')"; exit 1; }
MIGDIR=$(dirname "$MIGFILE")
[ ! -e "$MIGDIR/59_add_chat_session_app_mode.sql" ] || { echo "Already applied (59 migration exists)."; exit 1; }

PYF="$PWD/.vyme_patch.py"
trap 'rm -f "$PYF"' EXIT

cat > "$PYF" <<'VYME_EOF'
import os, sys

J = 'app/src/main/java/vyme/ai/agent'
F = J + '/feature/agent'
C = F + '/presentation/component'
files = {}

def rd(p):
    if p not in files:
        if not os.path.isfile(p):
            sys.exit('MISSING FILE: ' + p)
        files[p] = open(p, encoding='utf-8').read()
    return files[p]

def rep(p, old, new, count=1):
    s = rd(p)
    n = s.count(old)
    if n != count:
        sys.exit('ANCHOR MISMATCH (%d found, %d expected) in %s:\n%s' % (n, count, p, old[:300]))
    files[p] = s.replace(old, new)

def imp(p, fq):
    s = rd(p)
    line = 'import %s\n' % fq
    if line in s:
        return
    i = s.index('\nimport ') + 1
    files[p] = s[:i] + line + s[i:]

# ───────────────────────── database / domain ─────────────────────────
ent = F + '/data/local/entity/ChatSessionEntity.kt'
imp(ent, 'vyme.ai.agent.feature.agent.domain.model.AppMode')
rep(ent, '    val subagentType: String? = null\n) {',
    '    val subagentType: String? = null,\n    /** Sidebar flavour (CHAT / CODE). Sessions that existed before the switcher are CODE. */\n    val appMode: String = AppMode.CODE.name\n) {')
rep(ent, '        subagentType = subagentType\n    )\n\n    companion object {',
    '        subagentType = subagentType,\n        appMode = AppMode.parse(appMode)\n    )\n\n    companion object {')
rep(ent, '            subagentType = session.subagentType\n        )',
    '            subagentType = session.subagentType,\n            appMode = session.appMode.name\n        )')

rep(F + '/domain/model/ChatSession.kt',
    '    val subagentType: String? = null\n)',
    '    val subagentType: String? = null,\n    /** Which sidebar mode (Chat / Code) this session belongs to. */\n    val appMode: AppMode = AppMode.CODE\n)')

rep(F + '/data/local/database/AgentDatabase.kt', 'const val SCHEMA_VERSION = 58', 'const val SCHEMA_VERSION = 59')

dao = F + '/data/local/dao/ChatSessionDao.kt'
rep(dao, '    suspend fun getLatestRootSessionByWorkspace(workspacePath: String): ChatSessionEntity?\n',
'''    suspend fun getLatestRootSessionByWorkspace(workspacePath: String): ChatSessionEntity?

    /** Chat / Code keep separate histories: root sessions of one sidebar mode only. */
    @Query("SELECT * FROM chat_sessions WHERE workspacePath = :workspacePath AND appMode = :appMode AND parentId IS NULL ORDER BY isPinned DESC, updatedAt DESC")
    fun getRootSessionsByWorkspaceAndMode(workspacePath: String, appMode: String): Flow<List<ChatSessionEntity>>

    @Query("SELECT * FROM chat_sessions WHERE workspacePath = :workspacePath AND appMode = :appMode AND parentId IS NULL ORDER BY isPinned DESC, updatedAt DESC")
    suspend fun getRootSessionsByWorkspaceAndModeOnce(workspacePath: String, appMode: String): List<ChatSessionEntity>

    @Query("SELECT * FROM chat_sessions WHERE workspacePath = :workspacePath AND appMode = :appMode AND parentId IS NULL ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestRootSessionByWorkspaceAndMode(workspacePath: String, appMode: String): ChatSessionEntity?
''')

su = F + '/domain/session/SessionUseCase.kt'
imp(su, 'vyme.ai.agent.feature.agent.domain.model.AppMode')
rep(su, '        reasoningEffort: String = ReasoningEffort.MEDIUM.name\n    ): ChatSessionEntity {',
    '        reasoningEffort: String = ReasoningEffort.MEDIUM.name,\n        appMode: String = AppMode.CODE.name\n    ): ChatSessionEntity {')
rep(su, '            model = model,\n            reasoningEffort = reasoningEffort\n        )\n    }\n\n    fun deriveTitle',
    '            model = model,\n            reasoningEffort = reasoningEffort,\n            appMode = appMode\n        )\n    }\n\n    fun deriveTitle')
rep(su, '            parentId = parentId,\n            subagentType = subagentType\n        )',
    '            parentId = parentId,\n            subagentType = subagentType,\n            appMode = parent.appMode\n        )')
rep(su, '''    suspend fun getFirstSessionOfWorkspace(workspacePath: String): ChatSessionEntity? {
        return chatSessionDao.getRootSessionsByWorkspaceOnce(workspacePath).firstOrNull()
    }''', '''    suspend fun getFirstSessionOfWorkspace(workspacePath: String, appMode: String? = null): ChatSessionEntity? {
        val list = if (appMode == null) chatSessionDao.getRootSessionsByWorkspaceOnce(workspacePath)
        else chatSessionDao.getRootSessionsByWorkspaceAndModeOnce(workspacePath, appMode)
        return list.firstOrNull()
    }''')
rep(su, '''    suspend fun getMostRecentSessionOfWorkspace(workspacePath: String): ChatSessionEntity? {
        return chatSessionDao.getLatestRootSessionByWorkspace(workspacePath)
    }''', '''    suspend fun getMostRecentSessionOfWorkspace(workspacePath: String, appMode: String? = null): ChatSessionEntity? {
        return if (appMode == null) chatSessionDao.getLatestRootSessionByWorkspace(workspacePath)
        else chatSessionDao.getLatestRootSessionByWorkspaceAndMode(workspacePath, appMode)
    }''')
rep(su, '''    suspend fun recycleEmptySessions(workspacePath: String, keepId: String? = null): Int {
        var count = 0
        chatSessionDao.getRootSessionsByWorkspaceOnce(workspacePath).forEach { session ->''',
'''    suspend fun recycleEmptySessions(workspacePath: String, keepId: String? = null, appMode: String? = null): Int {
        var count = 0
        val roots = if (appMode == null) chatSessionDao.getRootSessionsByWorkspaceOnce(workspacePath)
        else chatSessionDao.getRootSessionsByWorkspaceAndModeOnce(workspacePath, appMode)
        roots.forEach { session ->''')

# ───────────────────────── view model ─────────────────────────
vm = F + '/presentation/AIAgentViewModel.kt'
imp(vm, 'vyme.ai.agent.feature.agent.domain.model.AppMode')
rep(vm, '''    val sessions: StateFlow<List<ChatSession>> = _currentWorkspace
        .flatMapLatest { path ->
            if (path.isBlank()) flowOf(emptyList())
            else chatSessionDao.getRootSessionsByWorkspace(path)
                .map { list -> list.map { it.toDomain() } }
        }''', '''    /** Sidebar mode (Chat / Code). Each mode has its own session history; the last choice survives restarts. */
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
        }''')
rep(vm, '''        viewModelScope.launch {
            _currentWorkspace.collectLatest { path ->
                if (path.isBlank()) return@collectLatest
                val recent = sessionUseCase.getMostRecentSessionOfWorkspace(path)''',
'''        viewModelScope.launch {
            var lastMode: AppMode? = null
            kotlinx.coroutines.flow.combine(_currentWorkspace, _appMode) { p, m -> p to m }.collectLatest { (path, mode) ->
                if (path.isBlank()) return@collectLatest
                // Switching Chat <-> Code always reopens that mode's most recent session (never spawns a new one).
                val modeSwitched = lastMode != null && lastMode != mode
                lastMode = mode
                val recent = sessionUseCase.getMostRecentSessionOfWorkspace(path, mode.name)''')
rep(vm, '''                    recent == null -> createAndUpsertSession(path)
                    generalSettingsRepository.startupSessionMode()''',
'''                    recent == null -> createAndUpsertSession(path)
                    modeSwitched -> recent.id
                    generalSettingsRepository.startupSessionMode()''')
rep(vm, 'sessionUseCase.recycleEmptySessions(path, keepId = targetId)',
    'sessionUseCase.recycleEmptySessions(path, keepId = targetId, appMode = mode.name)')
rep(vm, 'sessionUseCase.getFirstSessionOfWorkspace(ws)', 'sessionUseCase.getFirstSessionOfWorkspace(ws, _appMode.value.name)', count=3)
rep(vm, '''        return sessionUseCase.newSessionEntity(
            workspacePath = workspacePath,''', '''        return sessionUseCase.newSessionEntity(
            appMode = _appMode.value.name,
            workspacePath = workspacePath,''')

# ───────────────────────── MainActivity / drawer ─────────────────────────
ma = J + '/MainActivity.kt'
imp(ma, 'vyme.ai.agent.feature.agent.domain.model.AppMode')
rep(ma, '    val sessions by agentViewModel.sessions.collectAsStateWithLifecycle()\n',
    '    val sessions by agentViewModel.sessions.collectAsStateWithLifecycle()\n    val appMode by agentViewModel.appMode.collectAsStateWithLifecycle()\n')
rep(ma, '            onNewChat = { agentViewModel.newSession(); closeDrawer() },\n',
    '            onNewChat = { agentViewModel.newSession(); closeDrawer() },\n            appMode = appMode,\n            onAppModeChange = { agentViewModel.setAppMode(it) },\n')

dr = C + '/ChatDrawer.kt'
imp(dr, 'vyme.ai.agent.feature.agent.domain.model.AppMode')
rep(dr, '    onNewChat: () -> Unit,\n    sessions: List<ChatSession>,',
    '    onNewChat: () -> Unit,\n    appMode: AppMode = AppMode.CHAT,\n    onAppModeChange: (AppMode) -> Unit = {},\n    sessions: List<ChatSession>,')
rep(dr, '''        Text(
            text = "Vyme",
            style = MaterialTheme.typography.headlineMedium.copy(
                fontFamily = AppFonts.Display,
                letterSpacing = 1.sp
            ),
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = Spacing.md, top = Spacing.md, bottom = Spacing.md)
        )''', '''        Row(
            modifier = Modifier
                .fillMaxWidth()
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
        }''')

# ───────────────────────── shared style ─────────────────────────
rep(C + '/ChatMessageStyle.kt', 'val toolRowMinHeight = 32.dp', 'val toolRowMinHeight = 48.dp')

md = C + '/MarkdownContent.kt'
rep(md, '    val body = (if (compact) typography.bodySmall else typography.bodyMedium).copy(fontFamily = proseFont)\n    val bodyLineHeight = if (compact) 18.sp else 20.sp\n    val codeSize = if (compact) 12.sp else 13.sp',
    '    val body = (if (compact) typography.bodySmall else typography.bodyMedium.copy(fontSize = 16.sp)).copy(fontFamily = proseFont)\n    val bodyLineHeight = if (compact) 18.sp else 25.sp\n    val codeSize = if (compact) 12.sp else 14.sp')
rep(md, 'h3 = (if (compact) typography.bodyLarge else typography.titleMedium).copy(',
    'h3 = (if (compact) typography.bodyLarge else typography.titleMedium.copy(fontSize = 17.sp)).copy(')
rep(md, 'h4 = (if (compact) typography.bodyMedium else typography.titleSmall).copy(',
    'h4 = (if (compact) typography.bodyMedium else typography.titleSmall.copy(fontSize = 16.sp)).copy(')

# ───────────────────────── tool rows (full-width ripple) ─────────────────────────
tm = C + '/ToolMessageComponents.kt'
imp(tm, 'androidx.compose.ui.unit.Dp')
imp(tm, 'androidx.compose.ui.unit.sp')
rep(tm, '    onToggle: (() -> Unit)? = null\n) {\n    val streaming = liveOutput != null',
    '    onToggle: (() -> Unit)? = null,\n    /** Extra left indent for the row content (group members); the ripple itself always spans the full width. */\n    startInset: Dp = 0.dp\n) {\n    val streaming = liveOutput != null')
rep(tm, '''                        onToggle?.invoke()
                    } else Modifier
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolStatusIcon(running = running, isError = message.isError, toolName = message.toolName)
            Spacer(Modifier.width(Spacing.sm))''', '''                        onToggle?.invoke()
                    } else Modifier
                )
                .padding(start = Spacing.lg + startInset, end = Spacing.lg),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolStatusIcon(running = running, isError = message.isError, toolName = message.toolName)
            Spacer(Modifier.width(Spacing.md))''')
rep(tm, '                        style = MaterialTheme.typography.labelLarge,\n                        fontWeight = FontWeight.Medium,',
    '                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),\n                        fontWeight = FontWeight.Normal,', count=2)
rep(tm, '        if (streaming) {\n            // The expanded state is the same as the dropped card',
    '        // Everything below the title row keeps the normal side margins (only the title row bleeds edge to edge).\n        Column(modifier = Modifier.padding(start = Spacing.lg + startInset, end = Spacing.lg)) {\n        if (streaming) {\n            // The expanded state is the same as the dropped card')
rep(tm, '''                onClick = { opener.open(it) }
            )
        }
    }
}

internal data class ToolNotificationInfo(''', '''                onClick = { opener.open(it) }
            )
        }
        }
    }
}

internal data class ToolNotificationInfo(''')
# group header
rep(tm, '''            .heightIn(min = ChatStyle.toolRowMinHeight)
            .clip(ChatStyle.panelShape)
            .clickable(
                // Accessibility: Clicking this line will expand or collapse it, and you can pronounce it by reading the screen (the expanded state itself is expressed by the count text)
                onClickLabel = stringResource(
                    if (expanded) R.string.common_collapse_action else R.string.common_expand
                ),
                onClick = onToggle
            ),
        verticalAlignment = Alignment.CenterVertically''', '''            .heightIn(min = ChatStyle.toolRowMinHeight)
            .clickable(
                // Accessibility: Clicking this line will expand or collapse it, and you can pronounce it by reading the screen (the expanded state itself is expressed by the count text)
                onClickLabel = stringResource(
                    if (expanded) R.string.common_collapse_action else R.string.common_expand
                ),
                onClick = onToggle
            )
            .padding(horizontal = Spacing.lg),
        verticalAlignment = Alignment.CenterVertically''')
rep(tm, '''            modifier = Modifier.size(ChatStyle.rowIconSize)
        )
        Spacer(Modifier.width(Spacing.sm))
        // The weight is hung in the outer layer''', '''            modifier = Modifier.size(ChatStyle.rowIconSize)
        )
        Spacer(Modifier.width(Spacing.md))
        // The weight is hung in the outer layer''')
rep(tm, '''                text = stringResource(R.string.chat_tool_calls_count, count),
                highlight = if (running) Color.White else null''', '''                text = stringResource(R.string.chat_tool_calls_count, count),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                highlight = if (running) Color.White else null''')

mb = C + '/MessageBubbles.kt'
rep(mb, '        CompactionSummaryCard(message, markdownCache)\n',
    '        Box(Modifier.padding(horizontal = Spacing.lg)) { CompactionSummaryCard(message, markdownCache) }\n')
rep(mb, '        CompactionFailureCard(message)\n',
    '        Box(Modifier.padding(horizontal = Spacing.lg)) { CompactionFailureCard(message) }\n')
rep(mb, '        BackgroundNotificationBar(message)\n',
    '        Box(Modifier.padding(horizontal = Spacing.lg)) { BackgroundNotificationBar(message) }\n')
rep(mb, '            .padding(contentPadding)\n            // LazyColumn is no longer unified',
    '            // Tool rows span the full width (edge-to-edge ripple) and pad their own content; everything else gets the side margin here.\n            .padding(if (message.role == MessageRole.TOOL) PaddingValues(0.dp) else contentPadding)\n            .padding(horizontal = if (message.role == MessageRole.TOOL) 0.dp else Spacing.lg)\n            // LazyColumn is no longer unified')
rep(mb, '''                                    onExpandedChange = onToolExpandedChange,
                                    onToggle = onToolToggle
                                )''', '''                                    onExpandedChange = onToolExpandedChange,
                                    onToggle = onToolToggle,
                                    startInset = contentPadding.calculateStartPadding(androidx.compose.ui.platform.LocalLayoutDirection.current)
                                )''')
rep(mb, '''            .heightIn(min = ChatStyle.toolRowMinHeight)
            .clip(ChatStyle.panelShape)
            .clickable(
                onClickLabel = stringResource(
                    if (expanded) R.string.common_collapse_action else R.string.common_expand
                ),
                onClick = onToggle
            ),
        verticalAlignment = Alignment.CenterVertically''', '''            .heightIn(min = ChatStyle.toolRowMinHeight)
            .clickable(
                onClickLabel = stringResource(
                    if (expanded) R.string.common_collapse_action else R.string.common_expand
                ),
                onClick = onToggle
            )
            .padding(horizontal = Spacing.lg),
        verticalAlignment = Alignment.CenterVertically''')
rep(mb, '''            style = MaterialTheme.typography.labelMedium.copy(fontFamily = AppFonts.Interface),
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(Spacing.xs))
        ExpandableChevronIcon(
            expanded = expanded,
            style = ChevronRotationStyle.RIGHT_DOWN,''', '''            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Interface, fontSize = 15.sp),
            fontWeight = FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(Spacing.xs))
        ExpandableChevronIcon(
            expanded = expanded,
            style = ChevronRotationStyle.RIGHT_DOWN,''')

# ───────────────────────── chat panel ─────────────────────────
cp = C + '/AIChatPanel.kt'
imp(cp, 'vyme.ai.agent.feature.agent.domain.model.AppMode')
rep(cp, '    val reasoningVisible: Boolean = true,\n)',
    '    val reasoningVisible: Boolean = true,\n    /** Chat mode: a "step" row (thinking + tool calls between two visible assistant texts); tap opens the steps sheet. */\n    val stepEntries: List<StepEntry>? = null,\n)')
rep(cp, '    activeTurnKey: String? = null,\n): List<ChatRenderItem> {',
    '    activeTurnKey: String? = null,\n    chatMode: Boolean = false,\n): List<ChatRenderItem> {')
rep(cp, '    for (turn in turns) {\n        items += messageRenderItems(turn.userMessage)\n        val endAssistant',
    '    for (turn in turns) {\n        items += messageRenderItems(turn.userMessage)\n        if (chatMode) {\n            // Chat mode: no "Completed" header; text and Steps rows flow inline like the Claude app.\n            items += buildChatModeTurnItems(turn.messages)\n            continue\n        }\n        val endAssistant')
rep(cp, '/** Assistant text that exceeds this length (characters) is split into multiple bounded chunks. */',
'''/**
 * Chat mode: walk one turn in order. Visible assistant text stays an ordinary item; every run of tool calls
 * (plus the thinking in between) collapses into one step row. Always-visible items break the run.
 */
private fun buildChatModeTurnItems(messages: List<AgentUIMessage>): List<ChatRenderItem> {
    val out = ArrayList<ChatRenderItem>(messages.size)
    val step = ArrayList<StepEntry>()
    var firstMsg: AgentUIMessage? = null
    fun flush() {
        val anchor = firstMsg
        if (step.isNotEmpty() && anchor != null) {
            val entries = step.toList()
            val firstId = when (val e = entries.first()) {
                is StepEntry.Thought -> e.id
                is StepEntry.Tool -> e.message.id
            }
            out += ChatRenderItem(
                message = anchor,
                key = "step:$firstId",
                contentType = "tool-step",
                stepEntries = entries,
            )
        }
        step.clear()
        firstMsg = null
    }
    for (m in messages) {
        when {
            m.isGroupableTool() -> {
                if (firstMsg == null) firstMsg = m
                step += StepEntry.Tool(m)
            }
            m.isPersistentInTurn() -> {
                flush()
                out += messageRenderItems(m)
            }
            m.role == MessageRole.ASSISTANT -> {
                val reasoning = m.reasoning
                if (!reasoning.isNullOrBlank()) {
                    if (firstMsg == null) firstMsg = m
                    step += StepEntry.Thought(m.id, reasoning)
                }
                if (m.content.hasVisibleContent() || m.attachments.isNotEmpty()) {
                    flush()
                    messageRenderItems(m).forEach { out += it.copy(reasoningVisible = false) }
                }
            }
            else -> {
                flush()
                out += messageRenderItems(m)
            }
        }
    }
    flush()
    return out
}

/** Assistant text that exceeds this length (characters) is split into multiple bounded chunks. */''')

rep(cp, '    val currentSessionId by viewModel.currentSessionId.collectAsStateWithLifecycle()\n',
    '    val currentSessionId by viewModel.currentSessionId.collectAsStateWithLifecycle()\n    val appMode by viewModel.appMode.collectAsStateWithLifecycle()\n')
rep(cp, '    val markdownCache = remember { MarkdownRenderCache() }\n',
    '    val markdownCache = remember { MarkdownRenderCache() }\n    // Chat mode: which step row has its bottom sheet open (item key); cleared when the session changes.\n    var openStepKey by remember(currentSessionId) { mutableStateOf<String?>(null) }\n')
rep(cp, '''    val chatItems = remember(messages, toolGroupOverrideSnapshot, turnOverrideSnapshot, activeTurnKey) {
        buildChatItems(
            messages = messages,
            groupOverrides = toolGroupOverrideSnapshot,
            turnOverrides = turnOverrideSnapshot,
            activeTurnKey = activeTurnKey,
        )''', '''    val chatItems = remember(messages, toolGroupOverrideSnapshot, turnOverrideSnapshot, activeTurnKey, appMode) {
        buildChatItems(
            messages = messages,
            groupOverrides = toolGroupOverrideSnapshot,
            turnOverrides = turnOverrideSnapshot,
            activeTurnKey = activeTurnKey,
            chatMode = appMode == AppMode.CHAT,
        )''')
rep(cp, '        val header = item.turnHeader\n        val group = item.toolGroup\n        when {',
    '        val header = item.turnHeader\n        val group = item.toolGroup\n        val steps = item.stepEntries\n        when {')
rep(cp, '            item.contentType == REASONING_CONTENT_TYPE -> {',
'''            steps != null -> {
                val stepRunning = steps.any {
                    it is StepEntry.Tool && (it.message.id in runningToolIds || it.message.isToolRunning(null))
                }
                ToolStepRow(
                    entries = steps,
                    running = stepRunning,
                    onClick = { openStepKey = item.key }
                )
            }
            item.contentType == REASONING_CONTENT_TYPE -> {''')
rep(cp, '''                ReasoningBubble(
                    text = item.message.reasoning.orEmpty(),
                    cache = markdownCache,
                    durationMs = reasoningDurations[item.message.id],
                    expandedOverride = reasoningOverrideSnapshot[item.message.id],
                    onExpandedChange = { viewModel.setReasoningExpanded(item.message.id, it) }
                )''', '''                Box(Modifier.padding(horizontal = Spacing.lg)) {
                    ReasoningBubble(
                        text = item.message.reasoning.orEmpty(),
                        cache = markdownCache,
                        durationMs = reasoningDurations[item.message.id],
                        expandedOverride = reasoningOverrideSnapshot[item.message.id],
                        onExpandedChange = { viewModel.setReasoningExpanded(item.message.id, it) }
                    )
                }''')
rep(cp, '''                        contentPadding = PaddingValues(
                            start = Spacing.lg,
                            end = Spacing.lg,''', '''                        // No side padding on the list: tool rows must bleed edge to edge (full-width ripple),
                        // every other item adds its own Spacing.lg margin.
                        contentPadding = PaddingValues(
                            start = 0.dp,
                            end = 0.dp,''')
rep(cp, '                            Column {\n                                if (showReasoning) {',
    '                            Column(modifier = Modifier.padding(horizontal = Spacing.lg)) {\n                                if (showReasoning) {')
rep(cp, '''        LocalChatListScrolling provides listScrolling
    ) {
        Scaffold(''', '''        LocalChatListScrolling provides listScrolling
    ) {
        val stepSheetEntries = openStepKey?.let { key -> chatItems.firstOrNull { it.key == key }?.stepEntries }
        if (stepSheetEntries != null) {
            ChatStepsSheet(
                entries = stepSheetEntries,
                liveOutputOf = { id -> runningTool.firstOrNull { it.messageId == id }?.text },
                markdownCache = markdownCache,
                expandedOverrideOf = { id -> toolGroupOverrideSnapshot[id] },
                onToolExpandedChange = { id, expanded -> viewModel.setToolExpanded(id, expanded) },
                onDismiss = { openStepKey = null }
            )
        }
        Scaffold(''')

# ───────────────────────── strings ─────────────────────────
rep('app/src/main/res/values/strings.xml', '</resources>',
'''    <string name="app_mode_chat">Chat</string>
    <string name="app_mode_code">Code</string>
    <string name="app_mode_switch">Switch mode</string>
    <string name="chat_steps_count">%1$d steps</string>
    <string name="chat_steps_sheet_title">Summary</string>
</resources>''')

# ───────────────────────── write ─────────────────────────
for p, s in files.items():
    open(p, 'w', encoding='utf-8').write(s)
print('patched %d files OK' % len(files))
VYME_EOF
python3 "$PYF"

# ---- new files (only written after every patch above succeeded) ----
echo "ALTER TABLE chat_sessions ADD COLUMN appMode TEXT NOT NULL DEFAULT 'CODE';" > "$MIGDIR/59_add_chat_session_app_mode.sql"
cat > "app/src/main/java/vyme/ai/agent/feature/agent/domain/model/AppMode.kt" <<'VYME_EOF'
package vyme.ai.agent.feature.agent.domain.model

/**
 * Sidebar flavour of a session. Chat and Code keep completely separate histories:
 * the session list, "new chat" and startup restore only look at sessions of the active mode.
 * Sessions created before this existed are CODE.
 */
enum class AppMode {
    CHAT,
    CODE;

    companion object {
        fun parse(name: String?, default: AppMode = CODE): AppMode =
            values().firstOrNull { it.name == name } ?: default
    }
}
VYME_EOF
cat > "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/AppModeSwitcher.kt" <<'VYME_EOF'
package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.Code
import compose.icons.feathericons.MessageCircle
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.feature.agent.domain.model.AppMode

private fun AppMode.labelRes(): Int = when (this) {
    AppMode.CHAT -> R.string.app_mode_chat
    AppMode.CODE -> R.string.app_mode_code
}

/**
 * Small pill beside the sidebar logo text: shows the active mode and opens a compact popup
 * (same surface and scale-in motion as the folder/tools popups) with Chat and Code.
 */
@Composable
fun AppModeSwitcher(
    mode: AppMode,
    onModeChange: (AppMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val menu = remember { MutableTransitionState(false) }
    val below = with(LocalDensity.current) { 36.dp.roundToPx() }
    val rotation by animateFloatAsState(
        targetValue = if (menu.targetState) 180f else 0f,
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "app-mode-chevron"
    )

    Box(modifier) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(Radius.pill))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClickLabel = stringResource(R.string.app_mode_switch)) {
                    menu.targetState = !menu.targetState
                }
                .padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(mode.labelRes()),
                style = MaterialTheme.typography.labelLarge.copy(fontFamily = AppFonts.Interface),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                FeatherIcons.ChevronDown,
                null,
                Modifier
                    .size(16.dp)
                    .graphicsLayer { rotationZ = rotation },
                MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (menu.currentState || menu.targetState) {
            Popup(
                alignment = Alignment.TopStart,
                offset = IntOffset(0, below),
                onDismissRequest = { menu.targetState = false },
                properties = PopupProperties(focusable = true)
            ) {
                val corner = TransformOrigin(0f, 0f)
                AnimatedVisibility(
                    visibleState = menu,
                    enter = fadeIn(tween(140)) +
                        scaleIn(tween(200, easing = FastOutSlowInEasing), 0.8f, corner),
                    exit = fadeOut(tween(110)) + scaleOut(tween(110), 0.9f, corner)
                ) {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .widthIn(min = 148.dp)
                            .width(IntrinsicSize.Max)
                    ) {
                        Column(Modifier.padding(6.dp)) {
                            AppMode.values().forEach { m ->
                                ModeRow(
                                    mode = m,
                                    selected = m == mode,
                                    onClick = {
                                        menu.targetState = false
                                        if (m != mode) onModeChange(m)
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

@Composable
private fun ModeRow(mode: AppMode, selected: Boolean, onClick: () -> Unit) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.xxl))
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.md, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (mode == AppMode.CHAT) FeatherIcons.MessageCircle else FeatherIcons.Code,
            null,
            Modifier.size(18.dp),
            tint
        )
        Spacer(Modifier.width(Spacing.md))
        Text(
            text = stringResource(mode.labelRes()),
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Interface),
            color = tint,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(Spacing.lg))
        Box(Modifier.size(16.dp)) {
            if (selected) Icon(FeatherIcons.Check, null, Modifier.size(16.dp), tint)
        }
    }
}
VYME_EOF
cat > "app/src/main/java/vyme/ai/agent/feature/agent/presentation/component/ChatStepComponents.kt" <<'VYME_EOF'
package vyme.ai.agent.feature.agent.presentation.component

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.X
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Brand
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.ui.AdaptiveModalBottomSheet
import vyme.ai.agent.feature.agent.presentation.AgentUIMessage

/**
 * One entry inside a step: a short piece of the model's thinking, or a tool call.
 * A step is a run of tool calls (plus the thinking between them) that happens between two
 * visible assistant messages. Used by Chat mode.
 */
internal sealed interface StepEntry {
    data class Thought(val id: String, val text: String) : StepEntry
    data class Tool(val message: AgentUIMessage) : StepEntry
}

private val StepEntry.isTool: Boolean get() = this is StepEntry.Tool

/** Step title: first line of the thinking when there is one, else the tool, else "N steps". */
@Composable
private fun stepTitle(entries: List<StepEntry>): String {
    val thought = entries.firstNotNullOfOrNull { (it as? StepEntry.Thought)?.text }
        ?.let { reasoningPreviewLine(it, live = false) }
        ?.takeIf { it.isNotBlank() }
    if (thought != null) return thought
    val tools = entries.filterIsInstance<StepEntry.Tool>().map { it.message }
    val last = tools.lastOrNull()
    if (tools.size <= 1 && last != null) {
        val name = last.toolName ?: stringResource(R.string.common_tool)
        val hint = toolArgHint(last.toolArgs)
        return if (hint.isNullOrBlank()) name else "$name $hint"
    }
    return stringResource(R.string.chat_steps_count, tools.size)
}

/**
 * Step row in the chat list: icon of the last tool in the step, a one-line title and a chevron.
 * The ripple runs edge to edge (the row has no outer horizontal margin, it pads its own content).
 * Tapping opens [ChatStepsSheet].
 */
@Composable
internal fun ToolStepRow(
    entries: List<StepEntry>,
    running: Boolean,
    onClick: () -> Unit
) {
    val last = entries.lastOrNull { it.isTool } as? StepEntry.Tool
    val title = stepTitle(entries)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ChatStyle.toolRowMinHeight)
            .clickable(onClickLabel = stringResource(R.string.common_expand), onClick = onClick)
            .padding(horizontal = Spacing.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (last != null) {
            ToolStatusIcon(
                running = running,
                isError = last.message.isError,
                toolName = last.message.toolName
            )
        } else {
            ThinkingGlyph(tint = Brand.IconGray, iconSize = ChatStyle.rowIconSize)
        }
        Spacer(Modifier.width(Spacing.md))
        Row(modifier = Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically) {
            RippleText(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                highlight = if (running) Color.White else null
            )
        }
        Spacer(Modifier.width(Spacing.xs))
        Icon(
            FeatherIcons.ChevronRight,
            contentDescription = null,
            tint = Brand.IconGray,
            modifier = Modifier.size(18.dp)
        )
    }
}

/**
 * Bottom sheet listing everything that happened inside a step. Thinking shows as a dot + text,
 * every tool is a normal expandable tool row (same expand state as everywhere else).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatStepsSheet(
    entries: List<StepEntry>,
    liveOutputOf: (String) -> String?,
    markdownCache: MarkdownRenderCache?,
    expandedOverrideOf: (String) -> Boolean?,
    onToolExpandedChange: (String, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = Spacing.sm),
            contentAlignment = Alignment.Center
        ) {
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterStart)) {
                Icon(
                    FeatherIcons.X,
                    contentDescription = stringResource(R.string.common_cancel),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = stringResource(R.string.chat_steps_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(bottom = Spacing.xl)
        ) {
            entries.forEach { entry ->
                when (entry) {
                    is StepEntry.Thought -> StepThoughtRow(entry.text)
                    is StepEntry.Tool -> {
                        val m = entry.message
                        AgentMessageItem(
                            message = m,
                            liveOutput = liveOutputOf(m.id),
                            markdownCache = markdownCache,
                            toolExpandedOverride = expandedOverrideOf(m.id),
                            onToolExpandedChange = { onToolExpandedChange(m.id, it) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StepThoughtRow(raw: String) {
    val text = raw.lineSequence()
        .map { it.trim(' ', '\t', '#', '*', '-', '>', '`', '+') }
        .filter { it.isNotBlank() }
        .take(4)
        .joinToString(" ")
    if (text.isBlank()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .padding(top = 9.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(Brand.IconGray)
        )
        Spacer(Modifier.width(Spacing.md))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 5,
            overflow = TextOverflow.Ellipsis
        )
    }
}
VYME_EOF

echo "Done. Migration: $MIGDIR/59_add_chat_session_app_mode.sql"
git status --short