package vyme.ai.agent.feature.agent.domain.command

import vyme.ai.agent.R
import javax.inject.Inject

/**
 * /usage - View today's and cumulative number of calls, token usage and estimated costs (global statistics, cross-session).
 * The results are output as AI bubbles in Markdown tables.
 */
class UsageCommandHandler @Inject constructor() : ActionCommandHandler {
    override val name = "usage"
    override val descriptionRes = R.string.slash_command_usage_desc

    override fun execute(context: SlashCommandContext, args: String) {
        context.showUsage()
    }
}
