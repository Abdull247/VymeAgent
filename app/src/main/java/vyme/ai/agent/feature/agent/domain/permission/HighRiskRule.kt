package vyme.ai.agent.feature.agent.domain.permission

import kotlinx.serialization.Serializable

/**
 * High-risk interception rules: In the "Rule Interception" mode, any shell command that enables a rule must be converted to manual confirmation (ASK). The difference between
 *
 * and authorization rules ([PermissionRule]): Authorization rules are generated from the memory of "always allow/deny", and the judgment direction is release/forbidden;
 * High-risk rules are preset by the system and can be changed by the user. The determination direction is "manual inspection is required" and no release semantics are generated.
 *
 * Matching method:
 * - [HighRiskMatchType.PREFIX]: After the command is split by top-level segments, any segment hits the token prefix (reuse [ShellCommandParser.matches],
 *   such as `rm -rf` hits `rm -rf /data` but misses `rm -rfd`);
 * - [HighRiskMatchType.REGEX]: The regular expression is applied to the entire line of commands, and each top-level segment (joined back to the original) is also tried once.
 *   Makes `^`/`$` anchors also available at the segment level (e.g. `curl … | sh` pipes, write block devices).
 */
@Serializable
data class HighRiskRule(
    /** Stable id: The default rules start with `preset.`, and user-created rules are generated with timestamps. */
    val id: String,
    val pattern: String,
    val matchType: HighRiskMatchType = HighRiskMatchType.PREFIX,
    /** Category name (UI group logo), such as "Delete and Erase". */
    val category: String,
    /** Human-readable hit descriptions, displayed in pop-up windows and lists. */
    val description: String = "",
    val enabled: Boolean = true,
    /** Whether the system is defaulted: The default can be retrieved by "Restore Default"; after the user deletes the default and then restores it, it will return to the enabled state. */
    val builtin: Boolean = true
)

enum class HighRiskMatchType { PREFIX, REGEX }

/** High-risk rule matching: Returns the first hit enabled rule, and returns null if there is no hit. */
object HighRiskRuleMatcher {

    fun matchAny(rules: List<HighRiskRule>, command: String): HighRiskRule? {
        val analysis = ShellCommandParser.analyze(command)
        for (rule in rules) {
            if (!rule.enabled) continue
            when (rule.matchType) {
                HighRiskMatchType.PREFIX -> {
                    if (analysis.segments.any { ShellCommandParser.matches(rule.pattern, it) }) return rule
                }
                HighRiskMatchType.REGEX -> {
                    val regex = runCatching { Regex(rule.pattern) }.getOrNull() ?: continue
                    if (regex.containsMatchIn(command)) return rule
                    if (analysis.segments.any { regex.containsMatchIn(it.joinToString(" ")) }) return rule
                }
            }
        }
        return null
    }
}
