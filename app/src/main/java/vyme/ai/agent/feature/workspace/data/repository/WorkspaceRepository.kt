package vyme.ai.agent.feature.workspace.data.repository

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import vyme.ai.agent.R
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.ConnectionState
import vyme.ai.agent.feature.agent.domain.container.RemoteSshConnection
import vyme.ai.agent.feature.agent.domain.session.SessionUseCase
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import vyme.ai.agent.feature.settings.data.repository.GeneralSettingsRepository
import vyme.ai.agent.feature.workspace.domain.PathHomeResolver
import vyme.ai.agent.feature.workspace.domain.UriPathResolver
import vyme.ai.agent.feature.workspace.domain.model.Workspace
import vyme.ai.agent.feature.workspace.domain.model.WorkspaceType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private val Context.workspaceDataStore by preferencesDataStore(
    name = "workspace_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Manage "workspace/project" within the App.
 *
 * **Local mode**: All projects are placed in the internal private directory `filesDir/projects/<name>` - ext4 real path,
 * [java.io.File] tools and PRoot container mounts can be used directly without runtime storage permissions and support symlink.
 *
 * **Remote Mode**: Workspace = subfolder under `remoteWorkspacePath` on the remote SSH server.
 * List/create/delete remote directories through SFTP operations, [Workspace.path] is the remote absolute path.
 *
 * The currently selected workspace name is persisted in the DataStore and is retained after restarting (local/remote share the same name).
 */
@Singleton
class WorkspaceRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val executionModeHolder: ExecutionModeHolder,
    private val remoteSshConnection: RemoteSshConnection,
    private val pathHomeResolver: PathHomeResolver,
    private val sessionUseCase: SessionUseCase,
    private val generalSettingsRepository: GeneralSettingsRepository
) {
    /** Prompt text given to the UI when verification fails (such as the directory is not writable/cannot be parsed), and null is set after consumption. */
    private val _addError = MutableStateFlow<String?>(null)
    val addError: StateFlow<String?> = _addError.asStateFlow()

    /** Called after adding a failure prompt for UI consumption to clear the copy to be displayed. */
    fun consumeAddError() {
        _addError.value = null
    }

    companion object {
        private const val TAG = "WorkspaceRepository"
        private const val DEFAULT_WORKSPACE = "default"
        private val json = Json { ignoreUnknownKeys = true }

        /** External workspace record → workspace list; [isDir] determines whether the directory currently exists and determines available. */
        internal fun mapExternalWorkspaces(
            records: List<ExternalWorkspaceRecord>,
            isDir: (String) -> Boolean
        ): List<Workspace> = records.map { rec ->
            Workspace(
                name = rec.name,
                path = rec.path,
                type = WorkspaceType.EXTERNAL_LOCAL,
                available = isDir(rec.path)
            )
        }

        /** Generate a directory name that does not have the same name as the existing workspace, and append the "(n)" suffix if there is a conflict. */
        internal fun uniqueName(base: String, existing: Set<String>): String {
            if (base !in existing) return base
            var i = 2
            while ("$base ($i)" in existing) i++
            return "$base ($i)"
        }
    }

    private val currentNameKey = stringPreferencesKey("current_workspace_name")
    private val externalWarningDismissedKey = booleanPreferencesKey("external_workspace_warning_dismissed")
    val externalWarningDismissed = context.workspaceDataStore.data
        .map { it[externalWarningDismissedKey] ?: false }

    suspend fun setExternalWarningDismissed(dismissed: Boolean) {
        context.workspaceDataStore.edit { it[externalWarningDismissedKey] = dismissed }
    }

    /** External local workspace list (user-selected device directory), JSON serialized persistence, retained across restarts. */
    private val externalWorkspacesKey = stringPreferencesKey("external_workspaces")

    /**
     * The parent directory of all projects is fixed with internal filesDir (app private ext4).
     *
     * Must be ext4: external private directory (getExternalFilesDir) falls on emulated/FUSE storage, kernel rejects
     * symlink(), npm/pnpm/yarn/git will fail with `EACCES symlink` when building a soft link. filesDir is ext4,
     * Symlink is natively available, and all tool chains can be run with zero configuration. External visibility is exposed by DocumentsProvider and does not depend on physical location.
     */
    private val projectsRoot: File by lazy {
        File(context.filesDir, "projects").apply { mkdirs() }
    }

    private val _workspaces = MutableStateFlow<List<Workspace>>(emptyList())
    val workspaces: StateFlow<List<Workspace>> = _workspaces.asStateFlow()

    /** Whether to delete the chat history of the external local workspace when removing it (for the judgment of the deletion confirmation copywriter). */
    val deleteExternalWorkspaceSessionsFlow: Flow<Boolean> =
        generalSettingsRepository.deleteExternalWorkspaceSessionsFlow

    private val _current = MutableStateFlow<Workspace?>(null)
    val current: StateFlow<Workspace?> = _current.asStateFlow()

    /** Prompt text for remote workspace initialization failure (root path/default workspace creation failure); UI consumption is followed by null. */
    private val _initError = MutableStateFlow<String?>(null)
    val initError: StateFlow<String?> = _initError.asStateFlow()

    /** Called after UI consumption error prompt, clear the copy to be displayed. */
    fun consumeInitError() {
        _initError.value = null
    }

    /** Scans and restores the last selected workspace; starting local mode for the first time creates a default workspace. Should be called once when the App/ViewModel is started. */
    suspend fun initialize() = withContext(Dispatchers.IO) {
        // Remote mode: Wait for the SSH connection to be ready before listing the workspace to avoid startup timing competition.
        if (!isLocal()) {
            waitForConnection()
            ensureRemoteWorkspaceRoot()
        }
        refreshWorkspaces()

        // Create a default workspace (local/remote consistent) when there is no available workspace to ensure that AI always has an available directory;
        // If all workspaces are lost (such as the only external directory being deleted), this is also used to prevent currentPath from falling back to the parent directory.
        if (_workspaces.value.none { it.available }) {
            val created = if (isLocal()) createLocalFallbackWorkspace() else {
                val fallbackName = uniqueName(DEFAULT_WORKSPACE, _workspaces.value.map { it.name }.toSet())
                createWorkspace(fallbackName)
            }
            refreshWorkspaces()
            if (!isLocal() && created == null && remoteSshConnection.isConnected()) {
                _initError.value = context.getString(R.string.workspace_remote_default_create_failed)
            }
        }

        val savedName = context.workspaceDataStore.data.first()[currentNameKey]
        val saved = savedName?.let { name -> _workspaces.value.firstOrNull { it.name == name } }
        val target = saved?.takeIf { it.available }
            ?: _workspaces.value.firstOrNull { it.available }
        if (saved != null && !saved.available) {
            _initError.value = target?.let {
                context.getString(R.string.workspace_unavailable_fallback, saved.name, it.name)
            } ?: context.getString(R.string.workspace_unavailable_current, saved.name)
            FileLogger.w(TAG, "The last workspace was unavailable, fallback: ${saved.name} -> ${target?.name}")
        }
        _current.value = target
        val location = if (isLocal()) projectsRoot.absolutePath else remoteSshConnection.config?.remoteWorkspacePath ?: ""
        FileLogger.i(TAG, "Workspace initialization completed, current: ${target?.name}, root directory: $location")
        // Remote mode: After selecting the workspace, update the symbolic link so that Bash's ~/workspace points to the current workspace
        if (!isLocal() && target != null) {
            remoteSshConnection.updateWorkspaceSymlink(target.path)
        }
    }

    private fun isLocal(): Boolean =
        executionModeHolder.currentMode() != ExecutionMode.REMOTE_SSH

    /** Wait for SSH connection to be ready in remote mode (up to 5 seconds) to avoid boot timing contention. */
    /** In remote mode, wait for the SSH connection to be ready (CONNECTED); if the connection fails (FAILED), it will return early and keep the empty workspace. */
    private suspend fun waitForConnection() {
        val state = remoteSshConnection.connectionState.first {
            it == ConnectionState.CONNECTED || it == ConnectionState.FAILED
        }
        if (state == ConnectionState.FAILED) {
            FileLogger.w(TAG, "SSH connection fails, workspace remains empty")
        }
    }

    /** Remote mode: Make sure remoteWorkspacePath exists (the path filled in by the user may not exist yet), if it does not exist, use mkdir -p to create it.
     *  @return Whether it is successful; when the connection is unavailable, it will return false without prompting. * /
    private suspend fun ensureRemoteWorkspaceRoot(): Boolean {
        val cfg = remoteSshConnection.config ?: return false
        if (!remoteSshConnection.isConnected()) return false
        val wsRoot = pathHomeResolver.expandHome(cfg.remoteWorkspacePath.trimEnd('/'))
        if (wsRoot.isEmpty()) return false
        val exit = execRemoteExit("mkdir -p ${shellQuote(wsRoot)}")
        if (exit != 0) {
            FileLogger.w(TAG, "Failed to create remote workspace root directory: $wsRoot (exit=$exit)")
            _initError.value = context.getString(R.string.workspace_remote_root_create_failed)
            return false
        }
        return true
    }

    /** Rescan the workspace availability (call it after opening the panel, unplugging and plugging in the storage), graying out the lost items and returning to the current workspace if necessary. */
    suspend fun refreshAvailability() = withContext(Dispatchers.IO) {
        refreshWorkspaces()
    }

    /** Reread the workspace directory list. Local scan projectsRoot + external local workspace, remote exec ls remoteWorkspacePath. */
    private suspend fun refreshWorkspaces() {
        _workspaces.value = if (isLocal()) refreshLocalWorkspaces() else refreshRemoteWorkspaces()
        ensureCurrentReachable()
    }

    /**
     * Verify the current workspace after refreshing: fall back to the first available workspace when it has been removed or unavailable (directory is moved/deleted),
     * and prompt the user with [_initError] when the switch actually occurs.
     */
    private suspend fun ensureCurrentReachable() {
        val current = _current.value ?: return
        val matched = _workspaces.value.firstOrNull { it.name == current.name }
        if (matched != null && matched.available) return
        var fallback = _workspaces.value.firstOrNull { it.available }
        if (fallback == null && isLocal()) {
            fallback = createLocalFallbackWorkspace()
        }
        _current.value = fallback
        context.workspaceDataStore.edit { prefs ->
            if (fallback != null) prefs[currentNameKey] = fallback.name else prefs.remove(currentNameKey)
        }
        if (fallback != null && fallback.name != current.name) {
            _initError.value = context.getString(R.string.workspace_unavailable_fallback, current.name, fallback.name)
        }
        FileLogger.w(TAG, "The current workspace is unavailable, fallback: ${current.name} -> ${fallback?.name}")
    }

    private suspend fun createLocalFallbackWorkspace(): Workspace? {
        val fallbackName = uniqueName(DEFAULT_WORKSPACE, _workspaces.value.map { it.name }.toSet())
        val fallbackDir = File(projectsRoot, fallbackName)
        if (!fallbackDir.isDirectory && !fallbackDir.mkdirs()) return null
        _workspaces.value = refreshLocalWorkspaces()
        return _workspaces.value.firstOrNull { it.name == fallbackName && it.available }
    }

    private suspend fun refreshLocalWorkspaces(): List<Workspace> {
        val internal = projectsRoot.listFiles { f -> f.isDirectory }
            ?.sortedBy { it.name.lowercase() }
            ?.map { Workspace(name = it.name, path = it.absolutePath) }
            ?: emptyList()
        // External local workspace: When the connection is lost (the directory is moved/deleted), the record is retained and marked as unavailable, and the directory is automatically re-available after restoration.
        val external = mapExternalWorkspaces(readExternalWorkspaces()) { File(it).isDirectory }
        return internal + external
    }

    /** exec lists the subdirectories under remoteWorkspacePath as workspaces (without SFTP to avoid sshj Buffer bug). */
    private suspend fun refreshRemoteWorkspaces(): List<Workspace> {
        val cfg = remoteSshConnection.config ?: run {
            FileLogger.w(TAG, "Remote workspace list failed: SSH not configured")
            return emptyList()
        }
        val wsRoot = pathHomeResolver.expandHome(cfg.remoteWorkspacePath.trimEnd('/'))
        return runCatching {
            // ls -d * / List subdirectories and take the base name
            val output = execRemote("ls -d ${wsRoot}/*/ 2>/dev/null | xargs -n1 basename 2>/dev/null")
            if (output.isBlank()) emptyList()
            else output.lines().filter { it.isNotBlank() }
                .sortedBy { it.lowercase() }
                .map { Workspace(name = it.trim(), path = "$wsRoot/${it.trim()}", type = WorkspaceType.REMOTE) }
        }.getOrElse {
            FileLogger.w(TAG, "Remote workspace list failed: $wsRoot", it)
            emptyList()
        }
    }

    /** Execute remote commands synchronously and return stdout (for workspace list/new/delete). */
    private suspend fun execRemote(command: String): String =
        withContext(Dispatchers.IO) {
            val session = remoteSshConnection.startExecSession(command)
            try {
                val output = java.io.BufferedReader(java.io.InputStreamReader(session.inputStream)).readText()
                runCatching { session.close() }
                output
            } catch (e: Exception) {
                runCatching { session.close() }
                throw e
            }
        }

    /** Execute the remote command synchronously and return the exit code. */
    private suspend fun execRemoteExit(command: String): Int =
        withContext(Dispatchers.IO) {
            val session = remoteSshConnection.startExecSession(command)
            try {
                java.io.BufferedReader(java.io.InputStreamReader(session.inputStream)).readText()
                runCatching { session.close() }
                session.exitStatus ?: -1
            } catch (e: Exception) {
                runCatching { session.close() }
                -1
            }
        }

    /** Switch the current workspace and persist it. */
    suspend fun selectWorkspace(name: String) = withContext(Dispatchers.IO) {
        val target = _workspaces.value.firstOrNull { it.name == name && it.available } ?: return@withContext
        _current.value = target
        context.workspaceDataStore.edit { it[currentNameKey] = name }
        FileLogger.i(TAG, "Switch workspace: $name")
        // Remote mode: Update symlinks to point to new workspace after switching
        if (!isLocal()) {
            remoteSshConnection.updateWorkspaceSymlink(target.path)
        }
    }

    /**
     * Create a new workspace directory. The name will be sanitized to a safe folder name.
     * Local mode mkdirs projectsRoot/name; remote mode SFTP mkdirs remoteWorkspacePath/name.
     * @return The successfully created [Workspace]; if the name is illegal or already exists, null is returned.
     */
    suspend fun createWorkspace(rawName: String): Workspace? = withContext(Dispatchers.IO) {
        val name = sanitize(rawName)
        if (name.isEmpty()) {
            FileLogger.w(TAG, "Failed to create new workspace: Illegal name '$rawName'")
            return@withContext null
        }
        if (isLocal()) {
            val dir = File(projectsRoot, name)
            if (dir.exists() || _workspaces.value.any { it.name == name }) {
                FileLogger.w(TAG, "Failed to create new workspace: '$name' already exists")
                return@withContext null
            }
            if (!dir.mkdirs()) {
                FileLogger.e(TAG, "Failed to create new workspace: Unable to create directory ${dir.absolutePath}")
                return@withContext null
            }
            refreshWorkspaces()
            FileLogger.i(TAG, "New workspace: $name")
            Workspace(name = name, path = dir.absolutePath)
        } else {
            val cfg = remoteSshConnection.config ?: return@withContext null
            val wsRoot = pathHomeResolver.expandHome(cfg.remoteWorkspacePath.trimEnd('/'))
            val remotePath = "$wsRoot/$name"
            runCatching {
                if (execRemoteExit("test -d ${shellQuote(remotePath)}") == 0) {
                    FileLogger.w(TAG, "Failed to create new workspace: '$name' already exists")
                    return@withContext null
                }
                execRemoteExit("mkdir -p ${shellQuote(remotePath)}")
            }.getOrElse {
                FileLogger.e(TAG, "Failed to create a new workspace remotely: $remotePath", it)
                return@withContext null
            }
            refreshWorkspaces()
            FileLogger.i(TAG, "New workspace (remote): $name")
            Workspace(name = name, path = remotePath, type = WorkspaceType.REMOTE)
        }
    }

    /**
     * The device directory selected by the registered user is an external local workspace (the directory is read directly in both directions without copying).
     * Verification: It can be resolved to a real path, is a directory, and is writable. If it has the same name as an existing workspace, a suffix will be added automatically.
     * @return The successfully registered [Workspace]; if the verification fails, null is returned (at the same time, the prompt copy is given through [addError]).
     */
    suspend fun addExternalWorkspace(uri: Uri): Workspace? = withContext(Dispatchers.IO) {
        val uriFlags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val path = UriPathResolver.toFilePath(context, uri)
        if (path == null) {
            _addError.value = context.getString(R.string.workspace_external_unresolvable)
            FileLogger.w(TAG, "Failed to add local workspace: Unable to resolve uri")
            releaseUriGrant(uri, uriFlags)
            return@withContext null
        }
        // The actual reading and writing goes through the legacy storage + java.io.File of targetSdk 28; SAF grant only records directory selection authorization, not the file backend.
        if (path.contains(':')) {
            _addError.value = context.getString(R.string.workspace_external_unsupported_path)
            FileLogger.w(TAG, "Failed to add local workspace: path contains unsupported colon $path")
            releaseUriGrant(uri, uriFlags)
            return@withContext null
        }
        val dir = File(path)
        val existing = readExternalWorkspaces()
        if (existing.any { it.path == path }) {
            _addError.value = context.getString(R.string.workspace_external_exists)
            FileLogger.w(TAG, "Failed to add local workspace: Directory is already a workspace $path")
            return@withContext null
        }
        if (!dir.isDirectory) {
            _addError.value = context.getString(R.string.workspace_external_invalid)
            FileLogger.w(TAG, "Failed to add local workspace: not a directory $path")
            releaseUriGrant(uri, uriFlags)
            return@withContext null
        }
        val writable = runCatching {
            val probe = File.createTempFile(".vyme_write_probe_", ".tmp", dir)
            try {
                probe.writeText("ok")
                if (!probe.delete()) error("probe delete failed")
                true
            } catch (e: Exception) {
                runCatching { probe.delete() }
                throw e
            }
        }.getOrDefault(false)
        if (!writable) {
            _addError.value = context.getString(R.string.workspace_external_unwritable)
            FileLogger.w(TAG, "Failed to add local workspace: Directory is not writable $path")
            releaseUriGrant(uri, uriFlags)
            return@withContext null
        }
        val allNames = (_workspaces.value.map { it.name } + existing.map { it.name }).toSet()
        val baseName = sanitize(dir.name).ifBlank { DEFAULT_WORKSPACE }
        val name = uniqueName(baseName, allNames)
        writeExternalWorkspaces(existing + ExternalWorkspaceRecord(name, path, uri.toString()))
        refreshWorkspaces()
        val created = _workspaces.value.firstOrNull { it.path == path }
        FileLogger.i(TAG, "Add local workspace: $name ($path)")
        created
    }

    private fun releaseUriGrant(uri: Uri, flags: Int) {
        runCatching { context.contentResolver.releasePersistableUriPermission(uri, flags) }
    }

    /** Delete the workspace. The internal/remote workspace is deleted together with files and session records; the external local workspace is only disassociated and the physical directory is not deleted.
     *  Whether its session records are also deleted is determined by the switch in "Preferences".
     *  If the current workspace is deleted, it will automatically switch to the first remaining one. * /
    suspend fun deleteWorkspace(name: String) = withContext(Dispatchers.IO) {
        val target = _workspaces.value.firstOrNull { it.name == name }
        if (isLocal() && target?.type == WorkspaceType.EXTERNAL_LOCAL) {
            val records = readExternalWorkspaces()
            val removed = records.firstOrNull { it.name == name }
            writeExternalWorkspaces(records.filterNot { it.name == name })
            removed?.let { record ->
                runCatching {
                    context.contentResolver.releasePersistableUriPermission(
                        Uri.parse(record.uri),
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                }
            }
            if (generalSettingsRepository.deleteExternalWorkspaceSessions()) {
                sessionUseCase.deleteSessionsByWorkspace(target.path)
            }
            FileLogger.i(TAG, "Remove external workspace association: $name")
        } else if (isLocal()) {
            File(projectsRoot, name).deleteRecursively()
            target?.let { sessionUseCase.deleteSessionsByWorkspace(it.path) }
        } else {
            val cfg = remoteSshConnection.config
            if (cfg != null) {
                val remotePath = "${pathHomeResolver.expandHome(cfg.remoteWorkspacePath).trimEnd('/')}/$name"
                runCatching { execRemoteExit("rm -rf ${shellQuote(remotePath)}") }
                    .onFailure { FileLogger.e(TAG, "Remote deletion of workspace failed: $remotePath", it) }
            }
            target?.let { sessionUseCase.deleteSessionsByWorkspace(it.path) }
        }
        refreshWorkspaces()
        FileLogger.i(TAG, "Delete workspace: $name")
    }

    /** External local workspace persistence records. */
    @Serializable
    internal data class ExternalWorkspaceRecord(
        val name: String,
        val path: String,
        val uri: String
    )

    private suspend fun readExternalWorkspaces(): List<ExternalWorkspaceRecord> {
        val raw = context.workspaceDataStore.data.first()[externalWorkspacesKey] ?: return emptyList()
        return runCatching { json.decodeFromString<List<ExternalWorkspaceRecord>>(raw) }
            .getOrElse {
                FileLogger.w(TAG, "External workspace record parsing failed and ignored", it)
                emptyList()
            }
    }

    private suspend fun writeExternalWorkspaces(list: List<ExternalWorkspaceRecord>) {
        context.workspaceDataStore.edit { it[externalWorkspacesKey] = json.encodeToString(list) }
    }

    /** Escape single quotes to ensure shell command safety. */
    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** The path of the current workspace, used by the projectRoot/command execution directory.
     * Local mode returns the absolute path of the host workspace; remote mode returns the remote absolute path of the selected workspace (command cd here).
     * If unchecked, it will fall back to the project root directory locally and remotely to the configured remoteWorkspacePath. * /
    fun currentPath(): String {
        if (!isLocal()) {
            return _current.value?.path
                ?: remoteSshConnection.config?.remoteWorkspacePath
                    ?.let { pathHomeResolver.expandHome(it) }
                    ?.takeIf { it.isNotBlank() }
                ?: "/"
        }
        return _current.value?.path ?: projectsRoot.absolutePath
    }

    /** Keep only alphanumeric characters, underscores, hyphens, dots and spaces, and remove dangerous characters such as path separators. */
    private fun sanitize(raw: String): String =
        raw.trim()
            .replace(Regex("[^A-Za-z0-9 ._\\u4e00-\\u9fa5-]"), "")
            .trim()
            .take(64)
}
