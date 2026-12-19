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
        /** Onboarding interests that point at a technical user, so Code mode fits better. */
        private val TECHNICAL_INTERESTS = setOf("programming", "technology", "science")

        fun parse(name: String?, default: AppMode = CODE): AppMode =
            values().firstOrNull { it.name == name } ?: default

        /**
         * Guesses the mode from the onboarding interests: a picked technical interest opens Code,
         * everything else stays in Chat. Empty list (skipped question) also stays in Chat.
         */
        fun forInterests(interests: Collection<String>): AppMode =
            if (interests.any { it.trim().lowercase() in TECHNICAL_INTERESTS }) CODE else CHAT
    }
}
