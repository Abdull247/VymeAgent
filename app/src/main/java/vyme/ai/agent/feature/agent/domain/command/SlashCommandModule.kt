package vyme.ai.agent.feature.agent.domain.command

import dagger.Module
import dagger.Binds
import dagger.multibindings.IntoSet
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Slash command multibinding: aggregating each built-in [ActionCommandHandler] implementation into a Set,
 * Provided for [SlashCommandRegistry] construct injection (skills are read separately from SkillRepository by the registry).
 *
 * When adding a new built-in command, add a line `@Binds @IntoSet` here to bind it.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SlashCommandModule {

    @Binds
    @IntoSet
    abstract fun bindCompressCommandHandler(handler: CompressCommandHandler): ActionCommandHandler

    @Binds
    @IntoSet
    abstract fun bindInitCommandHandler(handler: InitCommandHandler): ActionCommandHandler

    @Binds
    @IntoSet
    abstract fun bindUsageCommandHandler(handler: UsageCommandHandler): ActionCommandHandler
}
