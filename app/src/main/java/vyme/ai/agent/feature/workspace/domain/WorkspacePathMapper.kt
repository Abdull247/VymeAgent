package vyme.ai.agent.feature.workspace.domain

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.agent.domain.container.ContainerProfile
import vyme.ai.agent.feature.settings.data.repository.ContainerSettingsRepository
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Convert between the "path in the container" and the "real path of the host" so that the AI ​​only sees/only uses the container path.
 *
 * Background: The container is run by PRoot with the rootfs directory of the current profile as the root (`-r rootfs`).
 * The current workspace directory is bound to [CONTAINER_ROOT] in the container (`~/workspace`, expanded to `$HOME/workspace`). Therefore, there are two definite mappings from "path in container" to "real host file":
 * - `~/workspace[/…]` → Host workspace directory (writing to it means writing to the host, and it is visible in the container - bind mount);
 * - Other container absolute paths `/etc/…`, `/root/…` → corresponding files in the current profile rootfs directory (the same batch of files that the terminal sees in the container).
 *
 * In this way, file tools (read/write/edit) can read and write the entire container file system without entering PRoot, which is consistent with what `execute_command` saw.
 *
 * **profile awareness**: The rootfs directory changes with the currently selected profile (built-in Alpine uses filesDir/rootfs, custom uses filesDir/rootfs_<id>).
 * [currentProfile] is cached from [ContainerSettingsRepository] to avoid synchronous reading of DataStore; the first frame at startup is the built-in Alpine, which is the same as before the change.
 *
 * Use this mapper to unify:
 * - The tool input parameter (the path given by AI) falls to the real host file through [toHostFile];
 * - The path echoed/returned by the tool is restored to the container perspective (`~/workspace/…` or `/etc/…`) via [toContainerPath], and only the container path is exposed to AI.
 */
@Singleton
class WorkspacePathMapper @Inject constructor(
    private val workspaceRepository: WorkspaceRepository,
    private val containerInstaller: ContainerInstaller,
    private val containerSettingsRepository: ContainerSettingsRepository,
    private val pathHomeResolver: PathHomeResolver
) {
    companion object {
        /** The root path of the workspace as seen by the AI. Use the `~` form to make the prompt word/tool ​​description more natural, and use [resolvedContainerRoot] internally to expand and match. */
        const val CONTAINER_ROOT = "~/workspace"
        /** The path of the AI ​​configuration directory within the container, bound to the host [ContainerInstaller.vymeDir] (independent of rootfs). */
        const val VYME_ROOT = "/root/.vyme"
        private const val TAG = "WorkspacePathMapper"
    }

    /**
     * The currently selected profile (cached to avoid synchronous reading of DataStore). The first frame of startup is the built-in Alpine, which is the same as before the change.
     * profile is updated by the flow collector after switching; the moment of switching and the engine cache may be temporarily inconsistent, but ensureInstalled and the file tool
     * There is a natural order between calls, which does not actually affect it.
     */
    @Volatile
    private var currentProfile: ContainerProfile = ContainerProfile.BUILTIN_ALPINE

    init {
        CoroutineScope(Dispatchers.IO).launch {
            containerSettingsRepository.activeProfileIdFlow.collect { id ->
                currentProfile = resolveProfile(id)
            }
        }
    }

    private suspend fun resolveProfile(id: String): ContainerProfile {
        val profiles = containerSettingsRepository.customProfilesFlow.first()
        return profiles.firstOrNull { it.id == id }
            ?: profiles.firstOrNull()
            ?: ContainerProfile.BUILTIN_ALPINE
    }

    /** The root directory of the current workspace on the host. */
    private fun hostRoot(): File = File(workspaceRepository.currentPath())

    /** [CONTAINER_ROOT] Expanded absolute path (`$HOME/workspace`) for path matching. Fallback to `/root` when home is not ready. * /
    private fun resolvedContainerRoot(): String =
        pathHomeResolver.home().trimEnd('/') + "/workspace"

    /** The root directory of the container rootfs on the host (`/` in the container is this directory, which changes with the current profile). The root of the */
    private fun rootfsRoot(): File = containerInstaller.rootfsDirFor(currentProfile)

    /** AI configuration directory on the host (`/root/.vyme` in the container is this directory, independent of rootfs). */
    private fun vymeRoot(): File = containerInstaller.vymeDir

    /**
     * Parse the path provided by AI into the real file of the host. Compatible with the following writing methods:
     * - Container absolute path `~/workspace[/…]` (or expanded `$HOME/workspace[/…]`) → mapped to the host workspace;
     * - Container absolute path `/root/.vyme[/…]` → mapped to host AI configuration directory (skill/mcp.json, independent of rootfs);
     * - Other container absolute paths `/etc/…`, `/root/…` → mapped to corresponding files in rootfs (container system files);
     * - relative path `src/Main.kt` → hung to the root of the host workspace;
     *
     * `/root/.vyme` must match the general `/`→rootfs rule first, otherwise it will fall into the temporary copy in rootfs (discarded after upgrade).
     */
    fun toHostFile(path: String): File {
        val root = hostRoot()
        val wsRoot = resolvedContainerRoot()
        val p = pathHomeResolver.expandHome(path.trim())
        val file = when {
            p == wsRoot || p == "$wsRoot/" || p == CONTAINER_ROOT || p == "$CONTAINER_ROOT/" -> root
            p.startsWith("$wsRoot/") -> File(root, p.removePrefix("$wsRoot/"))
            p == VYME_ROOT || p == "$VYME_ROOT/" -> vymeRoot()
            p.startsWith("$VYME_ROOT/") -> File(vymeRoot(), p.removePrefix("$VYME_ROOT/"))
            else -> mountedHostFile(p)
                ?: if (p.startsWith("/")) File(rootfsRoot(), p.removePrefix("/")) else File(root, p)
        }
        FileLogger.v(TAG, "toHostFile '$path' -> ${file.absolutePath}")
        return file
    }

    /**
     * Restore the host path to the container path:
     * - located in the workspace → `~/workspace/…`;
     * - located in the AI configuration directory → `/root/.vyme/…`;
     * - located in rootfs → the absolute path of the container without the rootfs prefix (such as `/etc/apk/repositories`);
     * - The rest is returned as is (rarely seen). The
     *
     * workspace is in `filesDir/projects`, the AI configuration is in `filesDir/vyme`, and rootfs is in `filesDir/rootfs`. The three do not overlap with each other.
     * There is no ambiguity in the order of judgment.
     */
    fun toContainerPath(hostPath: String): String {
        val rootPath = hostRoot().absolutePath.replace('\\', '/')
        val vymePath = vymeRoot().absolutePath.replace('\\', '/')
        val rootfsPath = rootfsRoot().absolutePath.replace('\\', '/')
        val abs = File(hostPath).absolutePath.replace('\\', '/')
        val raw = hostPath.trim().replace('\\', '/')
        val resolvedWs = resolvedContainerRoot().replace('\\', '/')
        return when {
            abs == rootPath -> CONTAINER_ROOT
            abs.startsWith("$rootPath/") -> CONTAINER_ROOT + "/" + abs.removePrefix("$rootPath/")
            // The expanded $HOME/workspace form is also restored to ~/workspace (the bind mount path may appear in absolute form)
            raw == resolvedWs || abs == resolvedWs -> CONTAINER_ROOT
            raw.startsWith("$resolvedWs/") -> CONTAINER_ROOT + "/" + raw.removePrefix("$resolvedWs/")
            abs.startsWith("$resolvedWs/") -> CONTAINER_ROOT + "/" + abs.removePrefix("$resolvedWs/")
            abs == vymePath -> VYME_ROOT
            abs.startsWith("$vymePath/") -> VYME_ROOT + "/" + abs.removePrefix("$vymePath/")
            abs == rootfsPath -> "/"
            abs.startsWith("$rootfsPath/") -> "/" + abs.removePrefix("$rootfsPath/")
            else -> mountedContainerPath(abs) ?: hostPath
        }
    }

    /**
     * The additional mounting of the current profile ([ContainerProfile.extraBindings], format `local source:container target`) is resolved as
     * (Host source, container target expanded and stripped of trailing slashes), in descending order of container target length (longest prefix first, to avoid nested mount ambiguities).
     * The file tool does not enter PRoot. If it is not mapped here, the mounting path will be hidden inside rootfs.
     * is inconsistent with what is seen by the in-container shell (proot `-b` bind mount).
     */
    private fun extraMounts(): List<Pair<String, String>> =
        currentProfile.extraBindings.mapNotNull { binding ->
            val idx = binding.indexOf(':')
            val src = (if (idx >= 0) binding.substring(0, idx) else binding).trim()
            val dstRaw = if (idx >= 0) binding.substring(idx + 1) else binding
            val dst = pathHomeResolver.expandHome(dstRaw.trim()).trimEnd('/')
            if (src.isEmpty() || dst.isEmpty()) null else src to dst
        }.sortedByDescending { it.second.length }

    /** [p] (expanded container path) falls under an additional mount target, it is mapped to the real file of the host source; otherwise, it is null. */
    private fun mountedHostFile(p: String): File? {
        for ((src, dst) in extraMounts()) {
            when {
                p == dst || p == "$dst/" -> return File(src)
                p.startsWith("$dst/") -> return File(src, p.removePrefix("$dst/"))
            }
        }
        return null
    }

    /** When the host [abs] falls under an additional mount source, it is restored to the container target path; otherwise, it is null. */
    private fun mountedContainerPath(abs: String): String? {
        for ((src, dst) in extraMounts()) {
            val srcAbs = File(src).absolutePath
            when {
                abs == srcAbs -> return dst
                abs.startsWith("$srcAbs/") -> return "$dst/" + abs.removePrefix("$srcAbs/")
            }
        }
        return null
    }
}
