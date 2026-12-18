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
