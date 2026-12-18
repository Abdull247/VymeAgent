package vyme.ai.agent.feature.agent.domain.permission

import kotlinx.serialization.Serializable

/**
 * Scope of tool authorization rules. Scope does not exist in the rule object, but is implied by "which file exists":
 * Project file (`.vyme/permissions.json`) or global file. Management interface "Promote to global" = delete from project file and add to global file.
 */
enum class PermissionScope { PROJECT, GLOBAL }

/**
 * Judgment direction of the rule. The "Always Allow" pop-up window will only generate [ALLOW]; [DENY] is only provided by the permission configuration file (deny list).
 * When evaluating, DENY takes precedence over ALLOW across scopes (security priority: globally prohibited and blockable items are allowed).
 */
enum class PermissionDecision { ALLOW, DENY }

/**
 * User selection in authorization pop-up window.
 * - [REJECT]: Reject this call and do not remember it.
 * - [ONCE]: Only release this time, not memorized.
 * - [ALWAYS]: Release and memorize it as a rule (the pop-up window path is fixed to the current project scope).
 */
enum class PermissionChoice { REJECT, ONCE, ALWAYS }

/**
 * A tool authorization rule.
 *
 * @param toolName Applicable tool name, such as `Bash`, `writeFile`.
 * @param pattern matching pattern. For shell commands, it is "command prefix", matched by token prefix: subcommand distributor record
 *   `git pull` (only hits `git pull ...`, misses `git clone`), ordinary program record `cat`/`ls` (hits all its calls);
 *   is a wildcard `*` for non-shell tools (matches the entire tool).
 * @param decision decision direction, default [PermissionDecision.ALLOW].
 */
@Serializable
data class PermissionRule(
    val toolName: String,
    val pattern: String,
    val decision: PermissionDecision = PermissionDecision.ALLOW
) {
    companion object {
        /** Whole tool matching pattern for non-shell tools. */
        const val WHOLE_TOOL = "*"

        /** Parses from compact format string to PermissionRule.
         *  Format example:
         *  - `"Bash"` → toolName=Bash, pattern=*, ALLOW
         *  - `"Bash(git pull)"` → toolName=Bash, pattern="git pull", ALLOW
         */
        fun fromCompact(compact: String, decision: PermissionDecision = PermissionDecision.ALLOW): PermissionRule {
            val parenIdx = compact.indexOf('(')
            return if (parenIdx >= 0 && compact.endsWith(')')) {
                val toolName = compact.substring(0, parenIdx)
                val pattern = compact.substring(parenIdx + 1, compact.length - 1)
                PermissionRule(toolName, pattern, decision)
            } else {
                PermissionRule(compact, WHOLE_TOOL, decision)
            }
        }
    }

    /** Convert to compact format string.
     *  Example:
     *  - toolName=Bash, pattern=* → `"Bash"`
     *  - toolName=Bash, pattern="git pull" → `"Bash(git pull)"`
     */
    fun toCompact(): String =
        if (pattern == WHOLE_TOOL) toolName else "$toolName($pattern)"
}

// ── Top-level structure of permission files ───────────────────────────────────────────

/**
 * Top-level structure of the permission rules JSON file.
 *
 * Example:
 * ```json
 * {
 *   "permissions": {
 *     "allow": ["Bash(git pull)", "writeFile"],
 *     "deny": ["Bash(rm -rf /)"]
 *   }
 * }
 * ```
 */
@Serializable
data class PermissionFile(
    val permissions: PermissionSection = PermissionSection()
) {
    @Serializable
    data class PermissionSection(
        val allow: List<String> = emptyList(),
        val deny: List<String> = emptyList()
    )

    companion object {
        val EMPTY = PermissionFile()
    }
}

// PermissionFile and List<PermissionRule> Conversion

/** Parses from [PermissionFile] to a list of rules. */
fun PermissionFile.toRuleList(): List<PermissionRule> =
    permissions.allow.map { PermissionRule.fromCompact(it, PermissionDecision.ALLOW) } +
            permissions.deny.map { PermissionRule.fromCompact(it, PermissionDecision.DENY) }

/** Build [PermissionFile] from a list of rules. */
fun List<PermissionRule>.toPermissionFile(): PermissionFile {
    val (allow, deny) = partition { it.decision == PermissionDecision.ALLOW }
    return PermissionFile(
        permissions = PermissionFile.PermissionSection(
            allow = allow.map { it.toCompact() },
            deny = deny.map { it.toCompact() }
        )
    )
}
