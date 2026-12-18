package vyme.ai.agent.feature.agent.domain.command

import vyme.ai.agent.R
import javax.inject.Inject

/**
 * /compress - Manually trigger context compression for the current session,
 * Reuse the compression logic of ContextCompactor.
 */
class CompressCommandHandler @Inject constructor() : ActionCommandHandler {
    override val name = "compress"
    override val descriptionRes = R.string.slash_command_compress_desc

    override fun execute(context: SlashCommandContext, args: String) {
        context.compactCurrentSession()
    }
}
