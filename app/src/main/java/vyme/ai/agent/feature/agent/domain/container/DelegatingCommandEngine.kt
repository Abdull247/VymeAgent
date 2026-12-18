package vyme.ai.agent.feature.agent.domain.container

import vyme.ai.agent.feature.agent.domain.device.DeviceRootEngine
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [CommandEngine]’s delegation layer: holds three sets of implementations: local container, remote SSH and real machine ROOT at the same time. Press each time a method is called.
 * [ExecutionModeHolder.currentMode] forwarded to the corresponding implementation.
 *
 * In this way, the timing of Hilt injection no longer affects the final behavior - no matter when [CommandEngine] is first injected,
 * The current mode is read only when the command is actually executed.
 *
 * In addition to global mode, it also supports the caller to explicitly specify the execution environment ([engineFor]): global mode is the "preference",
 * AI can explicitly select another channel for execution when appropriate (such as when a complete Linux toolchain is required within the container).
 */
@Singleton
class DelegatingCommandEngine @Inject constructor(
    private val modeHolder: ExecutionModeHolder,
    private val localEngine: LinuxContainerEngine,
    private val remoteEngine: RemoteSshEngine,
    private val deviceRootEngine: DeviceRootEngine
) : CommandEngine {

    /** Explicit execution environment. [AUTO] Follow global mode preferences. */
    enum class TargetEnv { AUTO, CONTAINER, DEVICE, REMOTE }

    private fun delegate(): CommandEngine = when (modeHolder.currentMode()) {
        ExecutionMode.REMOTE_SSH -> remoteEngine
        ExecutionMode.DEVICE_ROOT -> deviceRootEngine
        ExecutionMode.LOCAL_PROOT -> localEngine
    }

    /**
     * Get the engine according to the specified execution environment. [TargetEnv.AUTO] is equivalent to the current global mode (preferences);
     * The remaining values bypass the global mode and connect directly to the corresponding engine for the AI to explicitly switch channels according to the situation.
     */
    fun engineFor(env: TargetEnv): CommandEngine = when (env) {
        TargetEnv.AUTO -> delegate()
        TargetEnv.CONTAINER -> localEngine
        TargetEnv.DEVICE -> deviceRootEngine
        TargetEnv.REMOTE -> remoteEngine
    }

    override val initProgress: StateFlow<ContainerInitState>
        get() = delegate().initProgress

    override fun runCommandStream(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): Flow<CommandEvent> = delegate().runCommandStream(command, projectPath, timeoutMs)

    override suspend fun runCommandSync(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): String = delegate().runCommandSync(command, projectPath, timeoutMs)

    override suspend fun runCommandSyncWithExit(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult = delegate().runCommandSyncWithExit(command, projectPath, timeoutMs)

    override suspend fun runCommandSyncUnbounded(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult = delegate().runCommandSyncUnbounded(command, projectPath, timeoutMs)

    override suspend fun runCommandSyncIfReady(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult? = delegate().runCommandSyncIfReady(command, projectPath, timeoutMs)

    override fun isContainerInstalled(): Boolean = delegate().isContainerInstalled()

    override fun isProvisioned(): Boolean = delegate().isProvisioned()

    override fun defaultShell(): String = delegate().defaultShell()

    override fun notReadyHint(): String? = delegate().notReadyHint()

    override suspend fun ensureInstalled() = delegate().ensureInstalled()
}
