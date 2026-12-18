package vyme.ai.agent.feature.backup.domain

import java.io.InputStream
import java.io.OutputStream

/**
 * Backup orchestrator: Collect snapshots from various data sources and package them, or reversely unpack and restore them.
 *
 * Export: Press [BackupOptions] to collect → streaming serialization (metadata.json + each *.jsonl) → tar.gz compression → block AES-GCM encryption if the password is not empty.
 * Import: If the password is not empty, stream decrypt first → decode tar.gz → verify schemaVersion → merge and write to each data source in batches.
 * Full-process streaming, decoupling the peak memory and the total amount of data (only holds the current paging batch).
 */
interface BackupManager {
    /**
     * Streaming generation backup write [output] (the caller is responsible for opening and closing the output stream).
     * If password is null or empty, encryption will not be performed and plain text tar.gz will be output.
     */
    suspend fun export(password: CharArray?, options: BackupOptions, output: OutputStream)

    /**
     * Export a single session (without password tar.gz): only contains the session + associated messages + todo, which can be restored directly by [import].
     * @param output The caller is responsible for opening and closing the output stream
     */
    suspend fun exportSession(sessionId: String, output: OutputStream)

    /**
     * Streaming unpack and restore backup files.
     * @param input The caller is responsible for opening and closing the input stream
     * @param password Pass null or empty when the backup is not encrypted; the correct password must be provided for encrypted files.
     * @param selectedWorkspaces When non-null, only files in these workspaces will be restored (checked by [previewImport] before importing);
     *   null means full recovery (backup without workspace data or old calls).
     * @return Restoration statistics (number of entries in each data segment); failure to return when password is incorrect/format does not match/version is too high.
     */
    suspend fun import(
        input: InputStream,
        password: CharArray?,
        selectedWorkspaces: Set<String>? = null
    ): Result<RestoreStats>

    /**
     * Preview before import: Verify password/format/version and read out the list of workspaces contained in the backup (name + number of files).
     * When there is data in the workspace, the UI should pop up a check box to confirm (direct overwrite warning); when there is no data, no pop-up window is required for importing.
     * @param input The caller is responsible for opening and closing the input stream
     */
    suspend fun previewImport(input: InputStream, password: CharArray?): Result<ImportPreview>
}

/** Import preview results: list of workspaces in backup (for selection). */
data class ImportPreview(
    val workspaces: List<WorkspaceBackupMeta>
) {
    val hasWorkspaceData: Boolean get() = workspaces.isNotEmpty()
}

/** Export data range option; unchecked segments remain empty in the snapshot and are skipped during import. */
data class BackupOptions(
    val providers: Boolean = true,
    val remoteConnections: Boolean = true,
    val chatHistory: Boolean = true,
    val mcpServers: Boolean = true,
    val permissionRules: Boolean = true,
    val appSettings: Boolean = true,
    val workspaceFiles: Boolean = false
)

data class RestoreStats(
    val providers: Int = 0,
    val remoteConnections: Int = 0,
    val remoteMounts: Int = 0,
    val chatSessions: Int = 0,
    val agentMessages: Int = 0,
    val todoItems: Int = 0,
    val mcpServers: Int = 0,
    val globalPermissionRules: Int = 0,
    val workspaceFiles: Int = 0
) {
    operator fun plus(other: RestoreStats) = RestoreStats(
        providers = providers + other.providers,
        remoteConnections = remoteConnections + other.remoteConnections,
        remoteMounts = remoteMounts + other.remoteMounts,
        chatSessions = chatSessions + other.chatSessions,
        agentMessages = agentMessages + other.agentMessages,
        todoItems = todoItems + other.todoItems,
        mcpServers = mcpServers + other.mcpServers,
        globalPermissionRules = globalPermissionRules + other.globalPermissionRules,
        workspaceFiles = workspaceFiles + other.workspaceFiles
    )
}
