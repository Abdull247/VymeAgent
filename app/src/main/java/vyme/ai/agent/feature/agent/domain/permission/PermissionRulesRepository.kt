package vyme.ai.agent.feature.agent.domain.permission

import android.content.Context
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.core.watch.FileChangeBatch
import vyme.ai.agent.core.watch.FileChangeHub
import kotlinx.coroutines.ExperimentalCoroutinesApi
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import vyme.ai.agent.feature.workspace.domain.ProjectVymeRoot
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persistence of tool authorization rules. Global rules are stored in the app private directory (`filesDir/vyme/permissions.json`),
 * Project-level rules are stored in the workspace directory (`.vyme/permissions.json`) to facilitate team sharing through git.
 *
 * file format is compact `Tool(pattern)` style, example:
 * ```json
 * {
 *   "permissions": {
 *     "allow": ["Bash(git pull)", "writeFile"],
 *     "deny": ["Bash(rm -rf /)"]
 *   }
 * }
 * ```
 *
 * Security points: Global rules exist in the app private directory and cannot be tampered with by AI; project-level rules exist in the workspace.
 * can be modified by AI, but this is intentional as a project-level declarative configuration (with git traceability/rollback).
 *
 * Concurrency Mode Reference [McpConfigRepository]: Mutex protected file IO + MutableStateFlow cache.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class PermissionRulesRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val workspaceRepository: WorkspaceRepository,
    private val projectVymeRoot: ProjectVymeRoot,
    private val fileChangeHub: FileChangeHub
) {
    private companion object {
        const val TAG = "PermissionRules"
        const val PERMISSIONS_FILE = "permissions.json"
        /** Project-level configuration directory name, which is `~/workspace/.vyme` in the container. */
        const val VYME_DIR_NAME = ".vyme"
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    }

    /** Global permissions file: `filesDir/vyme/permissions.json`, same level as mcp.json. */
    private val globalFile: File
        get() = File(File(context.filesDir, "vyme"), PERMISSIONS_FILE)

    /** The project-level permission file of the current workspace: `workspacePath/.vyme/permissions.json`. */
    private fun projectFileForPath(workspacePath: String): File =
        File(projectVymeRoot.forPath(workspacePath), PERMISSIONS_FILE)

    // ── Memory caching and responsive streaming ─────────────────────────────────────

    private val globalState = MutableStateFlow<List<PermissionRule>?>(null)
    private val projectStates = ConcurrentHashMap<String, MutableStateFlow<List<PermissionRule>?>>()
    private val mutex = Mutex()

    // ── External modification monitoring: directly edit permissions.json in the container/manually and then refresh the cache, the UI and evaluation will take effect immediately──

    private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Start configuration file monitoring: refresh the cache according to the current status of the disk after external modification. Called once on App startup (idempotent).
     * Subscription driver: [FileChangeHub] monitors the directories where the two permission files are located and merges them into batches for reporting. No more self-built polling.
     * Maintain a permanent subscription because the AI ​​permission evaluation needs to read the latest rules at any time (unlike the pure UI list, which can be paused for refresh).
     */
    fun startWatching() {
        watchScope.launch {
            merge(
                fileChangeHub.watchVyme(),
                fileChangeHub.watchWorkspace("${FileChangeHub.CONTAINER_ROOT}/$VYME_DIR_NAME")
            ).collect { batch -> refreshFromDisk(batch) }
        }
    }

    /** Only processes hit files; the cache is updated only when the content has indeed changed (touch does not count). */
    private suspend fun refreshFromDisk(batch: FileChangeBatch) {
        val globalPath = globalFile.absolutePath
        if (batch.changes.any { it.hostPath == globalPath }) {
            val rules = loadFromFile(globalFile)
            if (rules != (globalState.value ?: emptyList<PermissionRule>())) {
                globalState.value = rules
                FileLogger.i(TAG, "Detected changes in global permission configuration and refreshed")
            }
        }
        val path = workspaceRepository.currentPath()
        if (batch.changes.any { it.hostPath == projectFileForPath(path).absolutePath }) {
            val state = getProjectState(path)
            // Not processed when the cache has not yet been loaded: the first load is completed by [ensureProjectLoaded], and workspace switching does not count as external changes.
            if (state.value != null) {
                val rules = loadFromFile(projectFileForPath(path))
                if (rules != state.value) {
                    state.value = rules
                    FileLogger.i(TAG, "Detected project permission configuration changes and refreshed")
                }
            }
        }
    }

    private fun getProjectState(workspacePath: String): MutableStateFlow<List<PermissionRule>?> =
        projectStates.getOrPut(workspacePath) { MutableStateFlow(null) }

    // ── Lazy loading ──────────────────────────────────────────────

    private suspend fun ensureGlobalLoaded() {
        if (globalState.value != null) return
        mutex.withLock {
            if (globalState.value != null) return
            globalState.value = loadFromFile(globalFile)
        }
    }

    private suspend fun ensureProjectLoaded(workspacePath: String) {
        val state = getProjectState(workspacePath)
        if (state.value != null) return
        mutex.withLock {
            if (state.value != null) return
            state.value = loadFromFile(projectFileForPath(workspacePath))
        }
    }

    private suspend fun loadFromFile(file: File): List<PermissionRule> =
        withContext(Dispatchers.IO) {
            if (!file.isFile) return@withContext emptyList()
            runCatching {
                JSON.decodeFromString<PermissionFile>(file.readText()).toRuleList()
            }.getOrElse {
                FileLogger.w(TAG, "Read ${file.path} Failed: ${it.message}")
                emptyList()
            }
        }

    private fun writeToFile(file: File, rules: List<PermissionRule>) {
        file.parentFile?.mkdirs()
        file.writeText(JSON.encodeToString(PermissionFile.serializer(), rules.toPermissionFile()))
    }

    // ── Public API ────────────────────────────────────────────

    /** The name of the currently selected project; null if none is selected (project-level rules are not available at this time and only take effect globally). */
    fun currentProjectName(): String? = workspaceRepository.current.value?.name

    /** Current project celebrities are automatically updated following workspace switching for UI subscription. */
    val currentProjectNameFlow: Flow<String?> = workspaceRepository.current.map { it?.name }

    /**
     * Current project rule flow: follow [workspaceRepository.current] to switch to automatically reloading the corresponding project rules;
     * Send an empty list when no workspace is selected. For UI subscription to prevent one-time snapshot from reading null when initialization is not completed.
     */
    val currentProjectRulesFlow: Flow<List<PermissionRule>> =
        workspaceRepository.current.flatMapLatest { ws ->
            if (ws == null) flowOf(emptyList()) else projectRulesFlow(ws.name)
        }

    /** Global rule flow for management interface observation. */
    val globalRulesFlow: Flow<List<PermissionRule>> = flow {
        ensureGlobalLoaded()
        emitAll(globalState.filterNotNull())
    }

    /** Read all global rules at once (for backup). */
    suspend fun getGlobalRulesOnce(): List<PermissionRule> {
        ensureGlobalLoaded()
        return globalState.value ?: emptyList()
    }

    /** Fully replace global rules (for backup and import), write files atomically and update the cache. */
    suspend fun setGlobalRules(rules: List<PermissionRule>) {
        mutex.withLock {
            withContext(Dispatchers.IO) { writeToFile(globalFile, rules) }
            globalState.value = rules
        }
    }

    /** Specify the rule flow of the project for observation by the management interface. */
    fun projectRulesFlow(projectName: String): Flow<List<PermissionRule>> {
        val workspacePath = workspaceRepository.currentPath()
        val state = getProjectState(workspacePath)
        return flow {
            ensureProjectLoaded(workspacePath)
            emitAll(state.filterNotNull())
        }
    }

    /**
     * For evaluation: current project rules + global rules merge (project first). Read the snapshot once.
     */
    suspend fun loadEffectiveForCurrentProject(): List<PermissionRule> {
        ensureGlobalLoaded()
        val global = globalState.value ?: emptyList()
        val workspacePath = workspaceRepository.currentPath()
        ensureProjectLoaded(workspacePath)
        val project = getProjectState(workspacePath).value ?: emptyList()
        return project + global
    }

    /** Add new rules by scope. PROJECT is written to the current project; if there is no current project, it will be ignored and an alarm will be issued. */
    suspend fun add(scope: PermissionScope, rule: PermissionRule) {
        when (scope) {
            PermissionScope.GLOBAL -> editGlobal { if (rule !in it) it.add(rule) }
            PermissionScope.PROJECT -> {
                val workspacePath = workspaceRepository.currentPath()
                editProject(workspacePath) { if (rule !in it) it.add(rule) }
            }
        }
        FileLogger.i(TAG, "Memory authorization rules [$scope]: ${rule.toolName} ${rule.pattern}")
    }

    suspend fun removeGlobalRule(rule: PermissionRule) = editGlobal { it.remove(rule) }

    suspend fun removeProjectRule(projectName: String, rule: PermissionRule) {
        val workspacePath = workspaceRepository.currentPath()
        editProject(workspacePath) { it.remove(rule) }
    }

    /** Promote a project rule to global: delete the project and add globally. */
    suspend fun promoteToGlobal(projectName: String, rule: PermissionRule) {
        val workspacePath = workspaceRepository.currentPath()
        editProject(workspacePath) { it.remove(rule) }
        editGlobal { if (rule !in it) it.add(rule) }
        FileLogger.i(TAG, "Promoted to global: ${rule.toolName} ${rule.pattern}")
    }

    // ── Internal writing ────────────────────────────────────────────

    private suspend fun editGlobal(mutate: (MutableList<PermissionRule>) -> Unit) {
        ensureGlobalLoaded()
        mutex.withLock {
            val list = (globalState.value ?: emptyList()).toMutableList()
            mutate(list)
            withContext(Dispatchers.IO) { writeToFile(globalFile, list) }
            globalState.value = list
        }
    }

    private suspend fun editProject(workspacePath: String, mutate: (MutableList<PermissionRule>) -> Unit) {
        ensureProjectLoaded(workspacePath)
        mutex.withLock {
            val state = getProjectState(workspacePath)
            val list = (state.value ?: emptyList()).toMutableList()
            mutate(list)
            withContext(Dispatchers.IO) { writeToFile(projectFileForPath(workspacePath), list) }
            state.value = list
        }
    }
}
