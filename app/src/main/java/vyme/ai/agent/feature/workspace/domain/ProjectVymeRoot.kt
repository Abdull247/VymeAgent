package vyme.ai.agent.feature.workspace.domain

import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.agent.domain.container.RemoteSshConnection
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import java.io.File
import java.math.BigInteger
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Project-level `.vyme` Configuration directory ownership resolution.
 *
 * - Local mode: The configuration follows the workspace (`<workspacePath>/.vyme`), can be directly edited by AI, and can be tracked by git;
 * - Remote mode: The workspace is on the SSH server, [java.io.File] cannot create the directory locally (write must fail),
 *   Therefore, save the App private directory `filesDir/vyme/projects/<Project name-Identity hash>/`. Identification based on
 *   "IP:Port:Remote Path", paths with the same name on different servers will not cover each other.
 *
 * uses the same set of identification algorithms as project-level memory [vyme.ai.agent.feature.agent.domain.memory.ProjectMemorySource].
 */
@Singleton
class ProjectVymeRoot @Inject constructor(
    private val workspaceRepository: WorkspaceRepository,
    private val executionModeHolder: ExecutionModeHolder,
    private val containerInstaller: ContainerInstaller,
    private val remoteSshConnection: RemoteSshConnection
) {
    /** The project-level configuration directory of the current workspace. */
    fun current(): File = forPath(workspaceRepository.currentPath())

    /** Specify the project-level configuration directory corresponding to the workspace path. */
    fun forPath(workspacePath: String): File =
        if (isRemote()) {
            File(File(containerInstaller.vymeDir, PROJECTS_DIR), projectKey(workspacePath))
        } else {
            File(workspacePath, VYME_DIR)
        }

    /** The identification of remote project-level resources in the private directory: project name + the first 8 digits of the "IP:port:path" hash. */
    fun projectKey(workspacePath: String): String {
        val name = workspacePath.trimEnd('/').substringAfterLast('/').ifBlank { "default" }
        val cfg = remoteSshConnection.config
        val identity = if (cfg != null) "${cfg.host}:${cfg.port}:$workspacePath" else workspacePath
        val digest = MessageDigest.getInstance("MD5").digest(identity.toByteArray(Charsets.UTF_8))
        val hash = BigInteger(1, digest).toString(16).padStart(32, '0').take(8)
        return "$name-$hash"
    }

    private fun isRemote(): Boolean =
        executionModeHolder.currentMode() == ExecutionMode.REMOTE_SSH

    private companion object {
        const val VYME_DIR = ".vyme"
        const val PROJECTS_DIR = "projects"
    }
}
