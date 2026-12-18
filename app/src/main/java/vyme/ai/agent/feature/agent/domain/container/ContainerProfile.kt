package vyme.ai.agent.feature.agent.domain.container

import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import kotlinx.serialization.Serializable

/**
 * A switchable container configuration: image source + shell path + additional proot bindings/parameters.
 *
 * built-in [BUILTIN_ALPINE] describes existing Alpine rootfs (from assets). User-defined profile by importing
 * tar.gz provides rootfs. When all containers enter the terminal for the first time, the initialization menu pops up (see assets/vyme/provision.sh).
 * Users can choose to automatically install basic tools or install them manually. Failure to install packages will not block entry to the shell, and the processing methods are the same.
 *
 * Remote SSH profile ([mode] == [ExecutionMode.REMOTE_SSH]) does not import the local rootfs, but binds one
 * The SSH channel ([RootfsSource.RemoteSsh]) has been configured in the workspace, and the command execution goes to [RemoteSshEngine].
 */
@Serializable
data class ContainerProfile(
    val id: String,
    val name: String,
    val rootfsSource: RootfsSource,
    /** Custom image shell (such as /bin/sh or /bin/bash); automatically selected according to provision status if not specified. */
    val shellPath: String?,
    /** Additional -b bindings, such as ["/sdcard:/mnt/sdcard"], are typed into the proot argv as `-b <binding>`. * /
    val extraBindings: List<String> = emptyList(),
    /** Additional proot arguments, appended unchanged to the base argv (e.g. ["-k","..."]). */
    val extraArgs: List<String> = emptyList(),
    /** Customize environment variables and inject them into the process in the container (overwriting the default value of the same name). */
    val env: Map<String, String> = emptyMap(),
    val isBuiltin: Boolean,
    /** The execution mode of this profile: local PRoot container or remote SSH. Sets the global [ExecutionMode] accordingly when selected. */
    val mode: ExecutionMode = ExecutionMode.LOCAL_PROOT,
    /** Add time (millisecond timestamp), the container list is sorted in descending order; old data/built-in default 0 is ranked last. */
    val createdAt: Long = 0
) {
    companion object {
        const val BUILTIN_ID = "builtin-alpine"

        /**
         * The proot parameter injected by default in new containers. Deliberately follow the same path as the user manually added ([extraArgs], appended to proot argv
         * end) instead of hard-coding argv in the engine - the hard-coding position is different from adding it manually, which will cause --link2symlink to behave abnormally.
         * and cannot be undone on the edit page.
         *  - --link2symlink: Android SELinux prohibits the app domain from creating hard links, and dpkg uses link() to back up files without permission.
         *    denied, proroot uses symbolic links to simulate hard links to bypass;
         *  - --kill-on-exit: When proot exits, it cascades to kill the child processes in the container to avoid resetting the remaining orphan processes in the container while the terminal is still running, causing it to freeze.
         */
        val DEFAULT_PROOT_ARGS = listOf("--link2symlink", "--kill-on-exit")

        /** Built-in Alpine profile: the image comes from assets, reusing the entire existing installation/provision process. */
        val BUILTIN_ALPINE = ContainerProfile(
            id = BUILTIN_ID,
            name = "Built-in Alpine",
            rootfsSource = RootfsSource.Asset("alpine-rootfs.bin"),
            shellPath = null,
            extraArgs = DEFAULT_PROOT_ARGS,
            isBuiltin = true
        )
    }
}

@Serializable
sealed interface RootfsSource {
    /** Built-in: rootfs file in assets (used by [ContainerProfile.BUILTIN_ALPINE]). The tar.gz imported by */
    @Serializable
    data class Asset(val path: String) : RootfsSource

    /** user is referenced by content uri and decompressed to filesDir/rootfs_<id>. */
    @Serializable
    data class LocalFile(val uri: String) : RootfsSource

    /** Remote SSH: Bind the configured SSH channel (connectionId) of the workspace + the remote workspace path, and do not import the local rootfs. */
    @Serializable
    data class RemoteSsh(
        val connectionId: String,
        val remoteWorkspacePath: String
    ) : RootfsSource
}
