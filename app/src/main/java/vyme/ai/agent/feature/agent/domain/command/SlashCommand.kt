package vyme.ai.agent.feature.agent.domain.command

import androidx.annotation.StringRes
import vyme.ai.agent.feature.agent.domain.skill.Skill

/** Parameter placeholders in the text of prompt commands. */
internal const val ARGUMENTS_PLACEHOLDER = "\$ARGUMENTS"

/**
 * Replace `$ARGUMENTS` in the template with [args]; when the template has no placeholder and [args] is not empty,
 * Append a line to avoid user input being lost.
 */
internal fun substituteArguments(template: String, args: String): String = when {
    template.contains(ARGUMENTS_PLACEHOLDER) -> template.replace(ARGUMENTS_PLACEHOLDER, args)
    args.isBlank() -> template
    else -> "$template\n\nAdditional user input: $args"
}

/** Slash command source: built-in command (local action) or skill (inject SKILL.md text into this round). */
enum class SlashCommandKind { ACTION, SKILL }

/**
 * Input box `/` Menu display model, with built-in commands and skills unified representation.
 *
 * @param name Command name, without leading `/` (such as `status`, `pdf-report`).
 * @param description Parsed menu description (built-in commands take string resources, skills take `description`).
 * @param kind source type for differentiated display in the menu.
 * @param acceptsArgs Whether to accept parameters; when true, clicking the menu will fill a space to facilitate continued input of parameters.
 */
data class SlashCommand(
    val name: String,
    val description: String,
    val kind: SlashCommandKind,
    val acceptsArgs: Boolean = false
)

/**
 * Built-in slash command processor (local action type). Each command implements one class,
 * Aggregated into [SlashCommandRegistry] via Hilt `@Binds @IntoSet`.
 *
 * To add a new command, you only need to: create a new implementation class + fill in the corresponding method in [SlashCommandContext] + ViewModel implementation +
 * Add a binding line to [SlashCommandModule].
 */
interface ActionCommandHandler {

    /** Command name, without leading `/`. */
    val name: String

    /** Menu description, from bilingual string resource. */
    @get:StringRes
    val descriptionRes: Int

    /** Whether to accept parameters. Not accepted by default: no hit when extra parameters are included (falls back to normal message, user input is not swallowed). */
    val acceptsArgs: Boolean get() = false

    /** Execute after hit. [args] is the original text (trimmed) after the command name. */
    fun execute(context: SlashCommandContext, args: String)
}

/**
 * Command execution context: Only expose the minimum capabilities required by the command to prevent the command from directly holding the ViewModel.
 * is implemented by AIAgentViewModel. When adding a new command, add methods to this interface and implement them in ViewModel.
 */
interface SlashCommandContext {
    fun compactCurrentSession()

    /** /usage - Output today's and cumulative number of calls, token usage and estimated costs in a Markdown table. */
    fun showUsage()

    /** /init - triggers an agent round, analyzes the code base and generates/improves the project rules file; [prompt] is the command text. */
    fun initProject(prompt: String)

    /** Skill trigger: execute the text of [skill] as the command of this round, and [args] as additional parameters. */
    fun runSkill(skill: Skill, args: String)
}
