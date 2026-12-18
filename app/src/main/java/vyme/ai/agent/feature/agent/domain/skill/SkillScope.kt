package vyme.ai.agent.feature.agent.domain.skill

/** Source scope of skills: global (shared across projects) or project level (valid only in the current workspace). */
enum class SkillScope { GLOBAL, PROJECT }

/** An effective skill entry: skill body + its source scope, for UI to mark "global/project". */
data class SkillEntry(
    val skill: Skill,
    val scope: SkillScope
)
