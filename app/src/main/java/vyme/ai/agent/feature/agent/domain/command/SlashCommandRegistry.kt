package vyme.ai.agent.feature.agent.domain.command

import android.content.Context
import vyme.ai.agent.feature.agent.domain.skill.Skill
import vyme.ai.agent.feature.agent.domain.skill.SkillRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Slash Command Registry: Aggregates built-in commands ([ActionCommandHandler]) with enabled skills,
 * Provides `/` menu display and parsing when sending in a unified manner.
 *
 * - Menu: [commands] is the merged [SlashCommand] list - built-in commands take priority, skills with the same name are skipped, sorted by name.
 * - Analysis: [resolve] Split `/name args` into command names and parameters, and hit built-in commands or skills; pure memory, no IO.
 * - Refresh: [refresh] Rescan skills (file IO), the caller is responsible for the triggering timing.
 */
@Singleton
class SlashCommandRegistry @Inject constructor(
    actionHandlers: Set<@JvmSuppressWildcards ActionCommandHandler>,
    private val skillRepository: SkillRepository,
    @param:ApplicationContext private val context: Context
) {
    private val actions: List<ActionCommandHandler> = actionHandlers.sortedBy { it.name.lowercase() }
    private val actionsByName: Map<String, ActionCommandHandler> =
        actions.associateBy { it.name.lowercase() }

    /** Skill snapshot: updated in IO thread by [refresh], read-only by [resolve]. */
    @Volatile
    private var skills: List<Skill> = emptyList()

    private val _commands = MutableStateFlow<List<SlashCommand>>(emptyList())

    /** `/` List of commands displayed in the menu. */
    val commands: StateFlow<List<SlashCommand>> = _commands.asStateFlow()

    /** Rescan skills and rebuild menus. When it comes to file IO, the caller should call in the IO context. */
    suspend fun refresh() = withContext(Dispatchers.IO) {
        skills = skillRepository.listSkills()
        _commands.value = buildCommands()
    }

    private fun buildCommands(): List<SlashCommand> = buildList {
        actions.forEach {
            add(
                SlashCommand(
                    name = it.name,
                    description = context.getString(it.descriptionRes),
                    kind = SlashCommandKind.ACTION,
                    acceptsArgs = it.acceptsArgs
                )
            )
        }
        skills.filterNot { it.name.lowercase() in actionsByName }
            .sortedBy { it.name.lowercase() }
            .forEach {
            add(
                SlashCommand(
                    name = it.name,
                    description = it.description,
                    kind = SlashCommandKind.SKILL,
                    acceptsArgs = true
                )
            )
        }
    }

    /**
     * Parse send text: Return non-null only if the input starts with `/` and hits a built-in command or skill.
     * When the built-in command does not accept parameters, the command with parameters is regarded as a miss (falls back to a normal message).
     */
    fun resolve(input: String): ResolvedCommand? {
        val trimmed = input.trim()
        if (!trimmed.startsWith('/')) return null
        val body = trimmed.substring(1)
        val name = body.substringBefore(' ').trim()
        if (name.isEmpty()) return null
        val args = body.substringAfter(' ', "").trim()

        actionsByName[name.lowercase()]?.let { handler ->
            if (!handler.acceptsArgs && args.isNotEmpty()) return null
            return ResolvedCommand.Action(handler, args)
        }
        val skill = skills.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
        return ResolvedCommand.SkillCommand(skill, args)
    }

    /** Analysis results: Built-in actions or skills. */
    sealed interface ResolvedCommand {
        val name: String
        val args: String

        data class Action(val handler: ActionCommandHandler, override val args: String) : ResolvedCommand {
            override val name: String get() = handler.name
        }

        data class SkillCommand(val skill: Skill, override val args: String) : ResolvedCommand {
            override val name: String get() = skill.name
        }
    }

    companion object {
        /**
         * Construct the command of this round of skill: replace `$ARGUMENTS` in the skill text with [args];
         * Append a line when there is no placeholder and [args] is not empty to ensure that user input is not lost.
         */
        fun buildSkillPrompt(skill: Skill, args: String): String =
            substituteArguments(skill.instructions, args)
    }
}
