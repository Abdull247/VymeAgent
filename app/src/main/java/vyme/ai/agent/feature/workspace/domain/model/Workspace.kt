package vyme.ai.agent.feature.workspace.domain.model

/** Workspace type: Internal (App private projects root) / External local directory (user-selected device directory) / Remote. */
enum class WorkspaceType {
    INTERNAL,
    EXTERNAL_LOCAL,
    REMOTE
}

/**
 * A workspace = the operational root directory of the AI.
 *
 * - [INTERNAL]: A subfolder under the App private project root directory (filesDir/projects), physically in private ext4.
 * - [EXTERNAL_LOCAL]: The device local directory selected by the user through the system directory selector (such as /storage/emulated/0/xxx),
 *   Read and write the directory directly in both directions without copying. Deleting a workspace only disassociates it and does not delete the physical files.
 * - [REMOTE]: A subfolder under remoteWorkspacePath on the remote SSH server.
 *
 * AI's file tools and command execution are all based on [path]. Switching the workspace switches the AI's operating scope.
 */
data class Workspace(
    /** Folder name as a unique identifier. */
    val name: String,
    /** Absolute path, can be directly used for java.io.File and container mounting. */
    val path: String,
    /** Workspace type, default internal workspace, maintains compatibility with old constructs. */
    val type: WorkspaceType = WorkspaceType.INTERNAL,
    /** Whether the workspace is currently available (false when the external local directory is moved/deleted), available by default. */
    val available: Boolean = true
)
