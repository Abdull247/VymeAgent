package vyme.ai.agent.feature.agent.domain.container

import android.content.Context
import vyme.ai.agent.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Cache of container system type detection results (profile id → os id, such as `alpine`/`centos`).
 *
 * Detection is performed by [LinuxContainerEngine] after the container is first run (reads the ID field of /etc/os-release) and writes;
 * [ContainerInstaller] Clear the corresponding cache when rootfs is overwritten (reset/reinstall/delete/change mirror), and re-detect it next time.
 * cache files are stored in the app cache directory `cacheDir/container_os/`. The system automatically re-detects them after clearing the cache, and no dirty data remains.
 */
@Singleton
class ContainerOsDetector @Inject constructor(
    @ApplicationContext context: Context
) {
    private val cacheDir = File(context.cacheDir, "container_os")

    /** Recognized system type: profile id → os id. The UI displays the system icon for the container list accordingly. */
    private val _osMap = MutableStateFlow(loadAll())
    val osMap: StateFlow<Map<String, String>> = _osMap.asStateFlow()

    private fun fileFor(profileId: String): File = File(cacheDir, profileId)

    /** Read the cached system type of a profile, or null if not. */
    fun cachedOs(profileId: String): String? = _osMap.value[profileId]

    /** Write the detection results (the caller should be in the IO context; writing failure only gives an alarm and does not affect use). */
    fun cacheOs(profileId: String, osId: String) {
        runCatching {
            cacheDir.mkdirs()
            fileFor(profileId).writeText(osId)
        }.onFailure { FileLogger.w(TAG, "Failed to write to container system cache: $profileId -> $osId", it) }
        _osMap.value = _osMap.value + (profileId to osId)
    }

    /** Clear the cache of a certain profile (called after rootfs is overwritten, and re-detected next time). */
    fun clear(profileId: String) {
        runCatching { fileFor(profileId).delete() }
        _osMap.value = _osMap.value - profileId
    }

    private fun loadAll(): Map<String, String> {
        val files = runCatching { cacheDir.listFiles()?.toList() ?: emptyList() }
            .getOrDefault(emptyList())
        return files.filter { it.isFile }
            .mapNotNull { file ->
                val osId = runCatching { file.readText().trim().ifBlank { null } }.getOrNull()
                if (osId != null) file.name to osId else null
            }
            .toMap()
    }

    private companion object {
        const val TAG = "ContainerOsDetector"
    }
}
