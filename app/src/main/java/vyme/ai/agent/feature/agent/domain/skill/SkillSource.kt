package vyme.ai.agent.feature.agent.domain.skill

/**
 * Skill data source abstract interface supports multi-channel loading (local directory, remote URL, etc.).
 */
interface SkillSource {
    /** Scan and return all current legal Skills under this data source. */
    fun listSkills(): List<Skill>

    /** Read the complete command text of the specified skill; returns null if it does not exist or fails to parse. */
    fun loadInstructions(name: String): String?
}
