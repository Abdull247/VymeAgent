package vyme.ai.agent.feature.git.domain

import vyme.ai.agent.feature.agent.domain.container.CommandEngine
import vyme.ai.agent.feature.agent.domain.container.CommandEvent
import vyme.ai.agent.feature.agent.domain.container.CommandResult
import vyme.ai.agent.feature.agent.domain.container.ContainerInitState
import vyme.ai.agent.feature.agent.domain.container.LinuxContainerEngine
import vyme.ai.agent.feature.agent.domain.device.DeviceRootEngine
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dedicated command engine for the Git module: Change the command to the local PRoot container under the "real machine ROOT" channel, and forward the remaining channels as they are.
 *
 * Background: There is no git binary in the root environment of real Android devices (the system does not include it, nor does Magisk), while Debian/Ubuntu
 * is pre-installed in the container image. Originally, the Git page went through the [CommandEngine] delegation layer like other tools, and then switched to the real machine channel.
 * Every `git` becomes `/system/bin/sh: git: inaccessible or not found`, which shows "failed to initialize the warehouse".
 *
 * The reason why only the “real machine” channel is rolled back:
 * - REMOTE_SSH: The workspace itself is on remote Linux, git must be executed remotely to see the warehouse, and it will be wrong to go back to the local one;
 * - LOCAL_PROOT: Originally a container, the behavior remains unchanged.
 *
 * If the container has not been installed yet, [LinuxContainerEngine.notReadyHint] will return the boot text and display it to the user on the Git page.
 */
@Singleton
class GitCommandEngine @Inject constructor(
    private val modeHolder: ExecutionModeHolder,
    private val localEngine: LinuxContainerEngine,
    private val remoteEngine: vyme.ai.agent.feature.agent.domain.container.RemoteSshEngine
) : CommandEngine {

    /** Real machine channel → container; the rest are forwarded according to each channel (the user abandons the real machine to execute git). */
    private fun delegate(): CommandEngine = when (modeHolder.currentMode()) {
        ExecutionMode.REMOTE_SSH -> remoteEngine
        ExecutionMode.DEVICE_ROOT -> localEngine
        ExecutionMode.LOCAL_PROOT -> localEngine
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

    override suspend fun ensureInstalled() {
        // The container is initialized under the real machine channel (root does not need to be installed), ensuring that the Git page can also pull up the container.
        localEngine.ensureInstalled()
    }
}
