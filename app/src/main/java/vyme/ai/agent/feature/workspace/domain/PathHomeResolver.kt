package vyme.ai.agent.feature.workspace.domain

import android.content.Context
import vyme.ai.agent.feature.agent.domain.container.RemoteSshConnection
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The unified source of the home directory of the current execution environment (local PRoot container/remote SSH server/real machine ROOT) for each tool to expand `~`.
 *
 * The real home is obtained in different ways in each environment: after the local container is ready, check the `$HOME` cache ([containerHome], by
 * [vyme.ai.agent.feature.agent.domain.container.LinuxContainerEngine] write); check after successful remote connection
 * Remote `$HOME` cache ([RemoteSshConnection.remoteHome]); real machine ROOT fixed App private filesDir
 * (Both app and root shell channels can read and write, and can create `workspace` / `.vyme` symbolic links in it,
 * Make `~/workspace` and `~/.vyme` in the shell consistent with the path alias of the file tool). This category shields differences,
 * provides [home] and [expandHome] in a unified manner to avoid each tool having its own hard coding (such as `/root`) or repeatedly judging the execution mode.
 */
@Singleton
class PathHomeResolver @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val executionModeHolder: ExecutionModeHolder,
    private val remoteSshConnection: RemoteSshConnection
) {
    /** The real home in the local container (check the $HOME cache after the container is ready), if not ready, it is null. */
    @Volatile
    var containerHome: String? = null

    /**
     * The home of the current environment: Get the remote user’s home remotely (cache after connection), get the App private filesDir from the real machine ROOT,
     * The local container takes the container home; if it is unknown, fall back to /root.
     */
    fun home(): String = when (executionModeHolder.currentMode()) {
        ExecutionMode.REMOTE_SSH -> remoteSshConnection.remoteHome ?: "/root"
        ExecutionMode.DEVICE_ROOT -> context.filesDir.absolutePath
        ExecutionMode.LOCAL_PROOT -> containerHome ?: "/root"
    }

    /**
     * The AI ​​configuration root directory (`<home>/.vyme`) in the current execution environment: the local container is `/root/.vyme`,
     * The remote is `.vyme` under the server user’s home. For code that needs to execute/echo the files in the directory to be uniformly accessed.
     * Avoid hardcoding `/root` (remote non-root users will point the error).
     */
    fun vymeRoot(): String = home().trimEnd('/') + "/.vyme"

    /** Expand `~` or `~/` prefixed with the home path of the current environment; other paths are returned unchanged. */
    fun expandHome(path: String): String {
        val h = home()
        return when {
            path == "~" -> h
            path.startsWith("~/") -> h.trimEnd('/') + path.removePrefix("~")
            else -> path
        }
    }
}
