package vyme.ai.agent.feature.agent.domain.model

/**
 * Limits of a single user turn in Chat mode.
 *
 * Chat mode is the light conversation surface: it may chat and call a few tools, but it is not meant
 * for long autonomous work. A turn stops receiving tools after [MAX_TOOL_CALLS_PER_TURN] calls, and the
 * UI starts warning the user at [WARN_AT_TOOL_CALLS] so they can switch to Code mode before the cap hits.
 *
 * The prompt fragments (`agent/chat-mode.md`, `agent/code-mode.md`) quote the same numbers; keep them in sync.
 */
object ChatModeLimits {
    /** Maximum number of tool calls the agent may run in one turn in Chat mode. */
    const val MAX_TOOL_CALLS_PER_TURN = 25

    /** Tool-call count at which the UI shows the "almost at the cap" banner. */
    const val WARN_AT_TOOL_CALLS = 20
}
