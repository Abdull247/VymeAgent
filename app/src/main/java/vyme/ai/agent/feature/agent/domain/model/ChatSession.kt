package vyme.ai.agent.feature.agent.domain.model

/**
 * Agent’s working mode (aligned with Claude Code’s Build / Plan / Ask three-stage formula):
 * - [BUILD] Build: can read and write files, execute commands; whether pop-up authorization is determined by permission settings such as "authorization level + high-risk rules",
 *   The mode itself no longer has a built-in release strategy (the "full release" semantics of the original AUTO is assumed by the "full permission" gear).
 * - [PLAN] Plan: Read-only exploration + output implementation plan, enter build execution only after approval by plan review panel.
 * - [ASK] Question: Read-only question and answer, prohibit all write operations, do not enter the plan execution process (aligned with Claude Code's Ask).
 */
enum class AgentMode {
    BUILD, // Build mode (default): All authorization operations are allowed. For specific authorization caliber, see ToolPermissionPolicyEngine
    PLAN,  // Plan mode, intercept modification operations, mainly read-only/exploration
    ASK    // Question mode, read-only Q&A; write operations are physically blocked, and AI is not allowed to switch to plan mode on its own
}

/**
 * An independent chat session. Messages are attributed to sessions through sessionId, and switching sessions means switching chat history.
 */
data class ChatSession(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val workspacePath: String = "",
    val mode: AgentMode = AgentMode.BUILD,
    /** Mode before entering PLAN (BUILD or ASK); restored when exiting PLAN, null is regarded as BUILD. */
    val modeBeforePlan: AgentMode? = null,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.MEDIUM,
    val providerId: String? = null,
    val model: String? = null,
    val totalInputTokens: Int = 0,
    val totalOutputTokens: Int = 0,
    val lastInputTokens: Int = 0,
    val isPinned: Boolean = false,
    /** Child agent session: parent session id; null represents a normal root session. */
    val parentId: String? = null,
    /** Subagent session: The type of derived subagent (such as coder / researcher); null represents a normal root session. */
    val subagentType: String? = null,
    /** Which sidebar mode (Chat / Code) this session belongs to. */
    val appMode: AppMode = AppMode.CODE
)
