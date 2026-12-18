package vyme.ai.agent.feature.settings.domain.model

import androidx.annotation.StringRes
import vyme.ai.agent.R

/**
 * Storage occupation classification. **Each category is mutually exclusive**, the total is the total occupation of the App; the enumeration order is the interface display order.
 *
 * Classification boundaries are delineated according to physical directories: the directories where logs and caches are located are not included in [OtherData] repeatedly.
 * Chat attachments in the workspace are counted in [Workspaces] (only as a subtitle prompt, not classified in a separate column).
 */
enum class StorageCategory(@param:StringRes val labelRes: Int) {
    Chat(R.string.storage_category_chat),
    Container(R.string.storage_category_container),
    ContainerImages(R.string.storage_category_container_images),
    Workspaces(R.string.storage_category_workspaces),
    AiConfig(R.string.storage_category_ai_config),
    Checkpoints(R.string.storage_category_checkpoints),
    Logs(R.string.storage_category_logs),
    Caches(R.string.storage_category_caches),
    OtherData(R.string.storage_category_other),
    Apk(R.string.storage_category_apk)
}

/**
 * A detail under the category (container name, project name, session title, subdirectory name, etc.).
 *
 * @param key Stable identifier, used for interface to obtain value by item (for example, press `tool-output` to find the size to clear); pure display items are null.
 * @param indent Whether to display indented items as drill-down items of the previous level of details.
 */
data class StorageDetail(
    val label: String,
    val bytes: Long,
    val note: String? = null,
    val key: String? = null,
    val indent: Boolean = false
)

data class StorageEntry(
    val category: StorageCategory,
    val bytes: Long,
    val details: List<StorageDetail> = emptyList()
)

/** The value of [StorageDetail.key]: Decouple "which details can be cleaned" from their directory names. */
object StorageDetailKey {
    const val TOOL_OUTPUT = "toolOutput"
    const val VISION_SESSIONS = "visionSessions"
    const val NETWORK_HISTORY = "networkHistory"
}

/** Cleanable items: These are temporary data that can be automatically reconstructed or only affect historical review, and do not include user content. Capacity information of the storage volume where */
enum class CleanupKind(
    @param:StringRes val labelRes: Int,
    @param:StringRes val descRes: Int
) {
    Caches(R.string.storage_clean_caches, R.string.storage_clean_caches_desc),
    Logs(R.string.storage_clean_logs, R.string.storage_clean_logs_desc),
    ToolOutput(R.string.storage_clean_tool_output, R.string.storage_clean_tool_output_desc),
    VisionSessions(R.string.storage_clean_vision, R.string.storage_clean_vision_desc),
    NetworkHistory(R.string.storage_clean_network_history, R.string.storage_clean_network_history_desc)
}

/** is located (the volume where the App private directory is located). */
data class DeviceSpace(
    val totalBytes: Long,
    val availableBytes: Long
)

/** Convert bytes to readable text. Fixed the decimal point of [java.util.Locale.US] to avoid following the system area into a comma. */
internal fun formatStorageSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    bytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
