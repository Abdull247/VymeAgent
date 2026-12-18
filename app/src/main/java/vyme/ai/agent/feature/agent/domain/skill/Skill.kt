package vyme.ai.agent.feature.agent.domain.skill

/**
 * Parsed single Skill model.
 *
 * @param name Skill name (unique identifier for large model calls)
 * @param description Skill description (when to use this skill)
 * @param requiredTools List of exclusive tools required for this skill (optional)
 * @param dirPath The container path of the directory where the skill is located (local/remote unified perspective, such as `~/workspace/.vyme/skills/foo`)
 * @param instructions Skill instruction text (content after stripping off Frontmatter)
 */
data class Skill(
    val name: String,
    val description: String,
    val requiredTools: List<String> = emptyList(),
    val dirPath: String? = null,
    val instructions: String
)

/** Snapshot of the form submitted when creating/editing skills on the settings page. */
data class SkillForm(
    val name: String,
    val description: String,
    val instructions: String,
    /** In the handwriting skill `required_tools`, the editing page is not exposed but written back as it is to avoid losing fields after saving. */
    val requiredTools: List<String> = emptyList()
)

/** Reason for failure to save skills. */
enum class SkillSaveError {
    /** The name is empty, too long, or contains characters that cannot be used as directory names. */
    INVALID_NAME,

    /** The command text is empty: This skill is loaded and has no guiding value to the AI. */
    EMPTY_INSTRUCTIONS,

    /** There is already a skill with the same name in the same scope. */
    NAME_CONFLICT,

    /** Failed to write to disk. */
    IO_FAILED
}
