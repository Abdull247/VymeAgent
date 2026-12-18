package vyme.ai.agent.feature.agent.domain.subagent

import vyme.ai.agent.feature.agent.domain.model.AgentMode

/** The source scope of the subagent definition: global (shared across projects) or project level (valid only in the current workspace and can be tracked by git). */
enum class AgentDefinitionScope { GLOBAL, PROJECT }

/**
 * An injectable fragment of the subagent system prompt word. [AgentDefinition.DEFAULT_INJECT] is used when `inject` is omitted.
 *
 * The mutually exclusive semantics of BASE and MAIN_RULES are not mandatory. If written at the same time, both will be injected (MAIN_RULES first).
 */
enum class InjectPart(val token: String) {
    /** Subagent-specific thin baseline (`agent/subagent-base.md`): tool usage, path conventions, security boundaries. */
    BASE("base"),

    /** The complete static rule baseline of the main agent (all fragments from `00`~`70`), used when the behavior of the sub-agent and the main agent are required to be completely consistent. */
    MAIN_RULES("mainRules"),

    /** List of available skills (subagent can loadSkill). */
    SKILLS("skills"),

    /** Summary list of global + project memories. */
    MEMORY("memory"),

    /** Project Rules (AGENTS.md / CLAUDE.md). */
    PROJECT_RULES("projectRules");

    companion object {
        /** Relaxed writing mapping in frontmatter: ignore case, hyphen and underscore differences. */
        fun fromToken(token: String): InjectPart? {
            val normalized = token.trim().lowercase().replace("-", "").replace("_", "")
            return when (normalized) {
                "base" -> BASE
                "mainrules" -> MAIN_RULES
                "skills", "skill" -> SKILLS
                "memory", "memories" -> MEMORY
                "projectrules", "projectrule" -> PROJECT_RULES
                else -> null
            }
        }
    }
}

/**
 * A custom subagent definition, frontmatter + body from `agents/<name>.md`.
 *
 * @param name unique identifier, `task(agent="<name>")` is distributed with it
 * @param description When should this sub-agent be dispatched, inject the main agent prompt word for it to choose.
 * @param providerId The bound provider id; null means inheriting the parent session
 * @param model The bound model name; null means inheriting the parent session
 * @param reasoningEffort thinking intensity (low/medium/high); null means inheriting the parent session
 * @param mode running mode (build/plan/auto); null means inheriting the parent session
 * @param allowedTools tool whitelist; empty means inheriting all tools
 * @param disallowedTools tool blacklist, takes effect before the whitelist
 * @param inject Prompt word fragment to be injected
 * @param prompt agent’s own system prompt word (text)
 * @param filePath defines the container path of the file for display and deletion on the settings page
 */
data class AgentDefinition(
    val name: String,
    val description: String,
    val providerId: String? = null,
    val model: String? = null,
    val reasoningEffort: String? = null,
    val mode: AgentMode? = null,
    val allowedTools: List<String> = emptyList(),
    val disallowedTools: List<String> = emptyList(),
    val inject: Set<InjectPart> = DEFAULT_INJECT,
    val prompt: String,
    val filePath: String? = null
) {
    /**
     * Clip tool name collection by whitelist/blacklist. `task` Forever evicted - subagents cannot nest dispatch subagents.
     *
     * The blacklist takes effect first and then intersects with the whitelist; supports wildcarding in the form of `mcp__server__*`.
     * to disable all tools of an MCP server at once.
     */
    fun filterToolNames(all: List<String>): List<String> {
        val afterDeny = all.filterNot { name -> disallowedTools.any { matches(it, name) } }
        val afterAllow = if (allowedTools.isEmpty()) {
            afterDeny
        } else {
            afterDeny.filter { name -> allowedTools.any { matches(it, name) } }
        }
        return afterAllow.filterNot { it == NESTED_TOOL }
    }

    private fun matches(pattern: String, toolName: String): Boolean {
        val p = pattern.trim()
        if (p.isEmpty()) return false
        if (p.endsWith("*")) return toolName.startsWith(p.dropLast(1), ignoreCase = true)
        return toolName.equals(p, ignoreCase = true)
    }

    companion object {
        /** Default injections when `inject` is omitted: Streamlined Baseline + Skills + Memory + Project Rules. */
        val DEFAULT_INJECT: Set<InjectPart> = setOf(
            InjectPart.BASE,
            InjectPart.SKILLS,
            InjectPart.MEMORY,
            InjectPart.PROJECT_RULES
        )

        /** Subagents cannot be nested and dispatched, and their tool set will always exclude this tool. */
        const val NESTED_TOOL = "task"

        /** Tool available only to subagents (Sub→Master Message); main session toolset excludes it. */
        const val PARENT_MESSAGE_TOOL = "messageParent"
    }
}

/** An effective subagent definition entry: definition ontology + its source scope, for UI to mark "global/project". */
data class AgentDefinitionEntry(
    val definition: AgentDefinition,
    val scope: AgentDefinitionScope
)

/** Snapshot of the form submitted when creating/editing a subagent on the settings page. */
data class AgentDefinitionForm(
    val name: String,
    val description: String,
    val providerId: String? = null,
    val model: String? = null,
    val reasoningEffort: String? = null,
    val mode: AgentMode? = null,
    val allowedTools: List<String> = emptyList(),
    val disallowedTools: List<String> = emptyList(),
    val inject: Set<InjectPart> = AgentDefinition.DEFAULT_INJECT,
    val prompt: String = ""
)

/** Reason for failure to save subagent definition. */
enum class AgentSaveError {
    /** The name is empty, too long, or contains characters that cannot be used as file names. */
    INVALID_NAME,

    /** The text of the prompt word is empty: the parser will directly throw away this definition, and it cannot be used even if it is saved. */
    EMPTY_PROMPT,

    /** There is already a subagent with the same name in the same scope. */
    NAME_CONFLICT,

    /** Failed to write to disk. */
    IO_FAILED
}
