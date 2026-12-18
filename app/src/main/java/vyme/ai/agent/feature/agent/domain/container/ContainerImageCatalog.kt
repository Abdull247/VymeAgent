package vyme.ai.agent.feature.agent.domain.container

import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** A downloadable image entry: [path] is a relative path, {abi} placeholders are replaced by [ContainerImageCatalog.urlFor] schema-wise. The release version to which */
@Serializable
data class ContainerImageEntry(
    val id: String,
    val name: String,
    val version: String,
    val description: String = "",
    val sizeBytes: Long = 0,
    /** belongs (corresponding to the key of the global sources table, such as alpine/ubuntu). */
    val distro: String = "",
    val path: String,
    /** Standard architecture key (arm64/x86_64) → actual directory name for the distribution (e.g. aarch64/amd64). */
    val abiNames: Map<String, String> = emptyMap()
)

/** A download source: Chinese and English display name + prefix of each release (missing/empty means the source does not provide this release). */
@Serializable
data class ContainerImageSource(
    val name: Map<String, String> = emptyMap(),
    val distros: Map<String, String> = emptyMap()
)

/** Global image directory: sources (source id → definition) + image list. */
@Serializable
data class ContainerImageCatalogData(
    val sources: Map<String, ContainerImageSource> = emptyMap(),
    val images: List<ContainerImageEntry> = emptyList()
)

/**
 * Load the downloadable image directory from the built-in assets/container-images.json.
 * Separate storage of sources and images: URL = sources[source][release] prefix + entry path ({abi} replaced by device architecture).
 */
@Singleton
class ContainerImageCatalog @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private var data = ContainerImageCatalogData()

    fun load(): List<ContainerImageEntry> {
        val raw = runCatching {
            context.assets.open(ASSET_FILE).bufferedReader().use { it.readText() }
        }.getOrNull() ?: return emptyList()
        val parsed = runCatching {
            json.decodeFromString<ContainerImageCatalogData>(raw)
        }.getOrNull()
        data = parsed ?: ContainerImageCatalogData()
        return data.images
    }

    /** Global source id list (maintaining JSON order) for source switching display in the upper right corner. */
    val sourceIds: List<String>
        get() = data.sources.keys.toList()

    /** Source display name (acquire by pressing the language key zh/en, default fallback to any available name); if the source does not exist, return null. */
    fun sourceName(sourceId: String, lang: String): String? {
        val names = data.sources[sourceId]?.name ?: return null
        return names[lang] ?: names.values.firstOrNull()
    }

    /** Under the current device architecture, [entry] specifies the complete download URL of the source; if the source/release/architecture is missing, null is returned. */
    fun urlFor(entry: ContainerImageEntry, sourceId: String, abi: String): String? {
        val prefix = data.sources[sourceId]?.distros?.get(entry.distro)
            ?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
        val abiName = entry.abiNames[abi] ?: return null
        return "$prefix/${entry.path}".replace("{abi}", abiName)
    }

    companion object {
        private const val ASSET_FILE = "container-images.json"
        private val json = Json { ignoreUnknownKeys = true }

        /** The architecture is consistent with [vyme.ai.agent.feature.agent.domain.container.ContainerInstaller]: x86 devices use x86_64, and the rest use arm64. */
        val CURRENT_ABI: String = if (Build.SUPPORTED_ABIS.any { it.contains("x86") }) "x86_64" else "arm64"
    }
}
