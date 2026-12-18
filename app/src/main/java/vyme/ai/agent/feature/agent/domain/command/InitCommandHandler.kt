package vyme.ai.agent.feature.agent.domain.command

import vyme.ai.agent.R
import vyme.ai.agent.feature.agent.domain.prompt.SystemPromptProvider
import javax.inject.Inject

/**
 * /init - trigger an agent round, analyze the current workspace code base and generate/improve the project rules file
 * (`AGENTS.md`, improve it when there is only `CLAUDE.md`).
 *
 * The command text is stored in `prompts/agent/init.md` and can be overwritten by `~/.vyme/prompts.custom/agent/init.md`.
 */
class InitCommandHandler @Inject constructor(
    private val systemPromptProvider: SystemPromptProvider
) : ActionCommandHandler {
    override val name = "init"
    override val descriptionRes = R.string.slash_command_init_desc
    override val acceptsArgs = true

    override fun execute(context: SlashCommandContext, args: String) {
        context.initProject(substituteArguments(systemPromptProvider.resolvePrompt(PROMPT_NAME), args))
    }

    companion object {
        /** The name of the command body fragment, consistent with the path under `prompts/`. */
        const val PROMPT_NAME = "agent/init.md"
    }
}
