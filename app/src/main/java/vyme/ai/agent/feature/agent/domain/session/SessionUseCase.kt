package vyme.ai.agent.feature.agent.domain.session

import vyme.ai.agent.feature.agent.domain.model.AppMode
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.data.local.dao.AgentMessageDao
import vyme.ai.agent.feature.agent.data.local.dao.ChatSessionDao
import vyme.ai.agent.feature.agent.data.local.entity.ChatSessionEntity
import vyme.ai.agent.feature.agent.domain.model.AgentMode
import vyme.ai.agent.feature.agent.domain.model.ReasoningEffort
import vyme.ai.agent.feature.agent.presentation.MessageRole
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SessionUseCase @Inject constructor(
    private val chatSessionDao: ChatSessionDao,
    private val agentMessageDao: AgentMessageDao
) {
    companion object {
        private const val TAG = "SessionUseCase"
        const val TITLE_MAX = 20
        /** Tool placeholder line prefix: Orphans marked "Execution, results not returned", UI and playback will identify them accordingly. */
        const val PENDING_TOOL_MARKER = "[running]"
        /** Historical version emoji prefix; cold start ending and playback still need to be identified. */
        const val LEGACY_PENDING_TOOL_MARKER = "\u23F3"
        /** Historical versions stopped emoji prefixing; UI is compatible when stripping result text. */
        const val LEGACY_STOPPED_TOOL_MARKER = "\u23F9"
        const val INTERRUPTED_TOOL_TEXT = "Execution interrupted (app was closed)"
        const val DEFAULT_TITLE = "New Chat"

        fun displayTitle(title: String): String = when (title.trim()) {
            "New session", "New dialogue", DEFAULT_TITLE -> DEFAULT_TITLE
            else -> title
        }
    }

    /** Cold start ending: If a tool was executing when the last process was killed, its placeholder line will permanently display "Executing". */
    suspend fun initColdStartCleanup() {
        runCatching {
            val n = listOf(PENDING_TOOL_MARKER, LEGACY_PENDING_TOOL_MARKER).sumOf { marker ->
                agentMessageDao.markPendingToolsInterrupted(
                    toolRole = MessageRole.TOOL.name,
                    pendingPrefix = "$marker%",
                    interruptedContent = INTERRUPTED_TOOL_TEXT
                )
            }
            if (n > 0) FileLogger.i(TAG, "Cold start ending $n remaining 'executing' tool behavior has been interrupted")
        }.onFailure { FileLogger.e(TAG, "Failed to recover remaining tool lines during execution", it) }
    }

    fun newSessionEntity(
        workspacePath: String,
        providerId: String? = null,
        model: String? = null,
        reasoningEffort: String = ReasoningEffort.MEDIUM.name,
        appMode: String = AppMode.CODE.name
    ): ChatSessionEntity {
        val now = System.currentTimeMillis()
        return ChatSessionEntity(
            id = UUID.randomUUID().toString(),
            title = DEFAULT_TITLE,
            workspacePath = workspacePath,
            createdAt = now,
            updatedAt = now,
            providerId = providerId,
            model = model,
            reasoningEffort = reasoningEffort,
            appMode = appMode
        )
    }

    fun deriveTitle(request: String): String {
        val clean = request.trim().replace(Regex("\\s+"), " ")
        return if (clean.length <= TITLE_MAX) clean.ifBlank { DEFAULT_TITLE }
        else clean.take(TITLE_MAX) + "…"
    }

    /** Delete the session and all its subagent sessions (messages + session records are deleted). Returns a list of deleted session ids. */
    suspend fun deleteSession(id: String): List<String> {
        val deleted = mutableListOf(id)
        // Recursively collect sub-sessions (v1 only has one layer, just loop)
        chatSessionDao.getSubSessionsByParentOnce(id).forEach { child ->
            agentMessageDao.deleteBySession(child.id)
            chatSessionDao.delete(child.id)
            deleted.add(child.id)
        }
        agentMessageDao.deleteBySession(id)
        chatSessionDao.delete(id)
        return deleted
    }

    /** Delete all sessions (including subagent sessions) and their messages in a certain workspace, and return the number of deleted sessions. */
    suspend fun deleteSessionsByWorkspace(workspacePath: String): Int {
        val sessions = chatSessionDao.getAllSessionsByWorkspaceOnce(workspacePath)
        if (sessions.isEmpty()) return 0
        sessions.forEach { session -> agentMessageDao.deleteBySession(session.id) }
        chatSessionDao.deleteByWorkspace(workspacePath)
        return sessions.size
    }

    suspend fun getFirstSessionOfWorkspace(workspacePath: String, appMode: String? = null): ChatSessionEntity? {
        val list = if (appMode == null) chatSessionDao.getRootSessionsByWorkspaceOnce(workspacePath)
        else chatSessionDao.getRootSessionsByWorkspaceAndModeOnce(workspacePath, appMode)
        return list.firstOrNull()
    }

    /** The most recently updated root session in the workspace (ignore pinned) for entering the latest session when starting. */
    suspend fun getMostRecentSessionOfWorkspace(workspacePath: String, appMode: String? = null): ChatSessionEntity? {
        return if (appMode == null) chatSessionDao.getLatestRootSessionByWorkspace(workspacePath)
        else chatSessionDao.getLatestRootSessionByWorkspaceAndMode(workspacePath, appMode)
    }

    /** Recycle redundant empty sessions (no messages have ever been sent) in the workspace and retain [keepId]; ensure that the list has at most one empty session. */
    suspend fun recycleEmptySessions(workspacePath: String, keepId: String? = null, appMode: String? = null): Int {
        var count = 0
        val roots = if (appMode == null) chatSessionDao.getRootSessionsByWorkspaceOnce(workspacePath)
        else chatSessionDao.getRootSessionsByWorkspaceAndModeOnce(workspacePath, appMode)
        roots.forEach { session ->
            if (session.id != keepId && !agentMessageDao.hasMessages(session.id)) {
                deleteSession(session.id)
                count++
            }
        }
        return count
    }

    /**
     * Create a child agent session, inheriting the parent session's provider/model/reasoningEffort/workspacePath.
     * @param title sub-session title (derived from task description)
     * @param parentId parent session id
     * @param subagentType subagent type id (custom agent name, or default universal subagent identification)
     * @param providerId overrides provider; null means inheriting the parent session
     * @param model overrides the model; null means inheriting the parent session
     * @param reasoningEffort overrides thinking intensity; null means inheriting the parent session
     * @param mode Override the running mode; null means inherit the parent session
     */
    fun newSubSessionEntity(
        title: String,
        parentId: String,
        parent: ChatSessionEntity,
        subagentType: String,
        providerId: String? = null,
        model: String? = null,
        reasoningEffort: String? = null,
        mode: AgentMode? = null
    ): ChatSessionEntity {
        val now = System.currentTimeMillis()
        return ChatSessionEntity(
            id = UUID.randomUUID().toString(),
            title = title,
            workspacePath = parent.workspacePath,
            createdAt = now,
            updatedAt = now,
            // inherits the parent session mode by default: the permission engine determines write interception according to the session mode. By default, BUILD will let PLAN Subagents dispatched in
            // mode bypass the read-only restriction, while subagents dispatched in other modes will in turn disturb users with pop-up authorization windows.
            // Custom subagents can override this default value with a defined mode.
            mode = mode?.name ?: parent.mode,
            providerId = providerId ?: parent.providerId,
            model = model ?: parent.model,
            reasoningEffort = reasoningEffort ?: parent.reasoningEffort,
            parentId = parentId,
            subagentType = subagentType,
            appMode = parent.appMode
        )
    }

    suspend fun upsertSession(entity: ChatSessionEntity) {
        chatSessionDao.upsert(entity)
    }

    suspend fun updateTitle(sessionId: String, title: String) {
        chatSessionDao.updateTitle(sessionId, title)
    }

    suspend fun updatePinned(sessionId: String, pinned: Boolean) {
        chatSessionDao.updatePinned(sessionId, pinned)
    }

    suspend fun touch(sessionId: String, timestamp: Long) {
        chatSessionDao.touch(sessionId, timestamp)
    }

    suspend fun getSessionById(id: String): ChatSessionEntity? {
        return chatSessionDao.getById(id)
    }

    suspend fun updateMode(sessionId: String, mode: String) {
        val s = chatSessionDao.getById(sessionId) ?: return
        val newMode = runCatching { AgentMode.valueOf(mode) }.getOrNull() ?: return
        val currentMode = runCatching { AgentMode.valueOf(s.mode) }.getOrNull()
        // When the user manually enters PLAN, the mode before entry is also recorded, and restored when exiting PLAN (maintaining the same set of semantics as AI auto-switching).
        val modeBeforePlan = when {
            newMode == AgentMode.PLAN && currentMode != AgentMode.PLAN -> currentMode?.name
            newMode == AgentMode.PLAN -> s.modeBeforePlan
            else -> null
        }
        chatSessionDao.upsert(s.copy(mode = newMode.name, modeBeforePlan = modeBeforePlan))
    }

    suspend fun updateProviderModel(sessionId: String, providerId: String?, model: String?) {
        chatSessionDao.updateProviderModel(sessionId, providerId, model)
    }

    suspend fun updateReasoningEffort(sessionId: String, effort: String) {
        chatSessionDao.updateReasoningEffort(sessionId, effort)
    }

    suspend fun isSessionEmpty(sessionId: String): Boolean {
        return !agentMessageDao.hasMessages(sessionId)
    }
}
