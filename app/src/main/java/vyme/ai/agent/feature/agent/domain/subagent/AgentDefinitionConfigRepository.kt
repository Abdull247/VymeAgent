package vyme.ai.agent.feature.agent.domain.subagent

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.core.watch.FileChange
import vyme.ai.agent.core.watch.FileChangeHub
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import vyme.ai.agent.feature.workspace.domain.ProjectVymeRoot
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.shareIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.putJsonArray

/**
 * The sub-agent start-stop configuration is persisted. It has the same set of conventions as the skill `skills.json` and supports global + project level two levels:
 * - Global: `~/.vyme/agents.json` of the current execution environment (retained across projects);
 * - Project level: `workspacePath/.vyme/agents.json` (follow the workspace and can be tracked by git).
 *
 * Format `{"disabled": ["name-a"]}`, only the banned list is saved; the effective banned set = global + project union.
 * Each read is loaded from disk, and external manual editing takes effect immediately; subagent names that no longer exist in the list are naturally ignored during filtering.
 */
@Singleton
class AgentDefinitionConfigRepository @Inject constructor(
    private val containerInstaller: ContainerInstaller,
    private val projectVymeRoot: ProjectVymeRoot,
    private val fileChangeHub: FileChangeHub,
    private val fileAccess: FileAccessProvider
) {
    /** Local global configuration file, only used for host file change monitoring. */
    private fun globalFile(): File = File(containerInstaller.vymeDir, CONFIG_FILE)

    private fun projectFile(): File = File(projectVymeRoot.current(), CONFIG_FILE)

    // ── External change monitoring: After directly adding, deleting or modifying the subagent directory or agents.json in the container/manually, the UI refresh notification will be notified within a few seconds──

    private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Broadcast once when the subagent directory or configuration file is modified externally. Subscription-driven: only driven by when there are subscribers (settings page)
     * [FileChangeHub] Listens to the subagent directory and two agents.json, with zero overhead when no one subscribes.
     */
    val changes: SharedFlow<Unit> = merge(
        fileChangeHub.watchVyme(AGENTS_DIR, recursive = true),
        fileChangeHub.watchVyme(),
        fileChangeHub.watchWorkspace("${FileChangeHub.CONTAINER_ROOT}/$VYME_DIR/$AGENTS_DIR", recursive = true),
        fileChangeHub.watchWorkspace("${FileChangeHub.CONTAINER_ROOT}/$VYME_DIR")
    ).mapNotNull { batch ->
        if (!batch.changes.any(::isAgentChange)) return@mapNotNull null
        FileLogger.i(TAG, "Detected changes in the subagent directory or configuration, and has been notified to refresh")
        Unit
    }.shareIn(watchScope, SharingStarted.WhileSubscribed(), replay = 0)

    /** Subagent related changes: two agents.json, or the global/project subagent directory itself and any files under it. */
    private fun isAgentChange(change: FileChange): Boolean {
        val path = change.hostPath
        if (path == globalFile().absolutePath) return true
        if (path == projectFile().absolutePath) return true
        val globalAgents = File(containerInstaller.vymeDir, AGENTS_DIR).absolutePath
        if (path == globalAgents || path.startsWith("$globalAgents/")) return true
        val projectAgents = File(projectVymeRoot.current(), AGENTS_DIR).absolutePath
        return path == projectAgents || path.startsWith("$projectAgents/")
    }

    /** The set of currently effective disabled subagent names (global + project union, normalized to lowercase). */
    fun disabledNames(): Set<String> =
        (readGlobalDisabled() + readDisabled(projectFile())).map { it.lowercase() }.toSet()

    /** Enable/disable a subagent in the configuration of a specified scope. */
    fun setDisabled(name: String, disabled: Boolean, scope: AgentDefinitionScope) {
        val names = (if (scope == AgentDefinitionScope.GLOBAL) readGlobalDisabled() else readDisabled(projectFile()))
            .toMutableSet()
        if (disabled) names.add(name) else names.removeAll { it.equals(name, ignoreCase = true) }
        if (scope == AgentDefinitionScope.GLOBAL) {
            fileAccess.writeFile(GLOBAL_CONFIG_PATH, serializeDisabled(names))
        } else {
            writeDisabled(projectFile(), names)
        }
    }

    private fun readGlobalDisabled(): Set<String> = runCatching {
        if (fileAccess.isFile(GLOBAL_CONFIG_PATH)) parseDisabled(fileAccess.readFile(GLOBAL_CONFIG_PATH))
        else emptySet()
    }.getOrElse {
        FileLogger.w(TAG, "Reading $CONFIG_FILE failed: ${it.message}")
        emptySet()
    }

    companion object {
        private const val TAG = "AgentDefinitionConfigRepository"
        private const val CONFIG_FILE = "agents.json"
        private const val GLOBAL_CONFIG_PATH = "~/.vyme/$CONFIG_FILE"
        private const val VYME_DIR = ".vyme"
        private const val AGENTS_DIR = "agents"
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
        private val PRETTY_JSON = Json { prettyPrint = true }

        internal fun parseDisabled(raw: String): Set<String> {
            val root = runCatching { JSON.parseToJsonElement(raw).jsonObject }.getOrElse {
                FileLogger.w(TAG, "Subagent configuration JSON parsing failed: ${it.message}")
                return emptySet()
            }
            return (root["disabled"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.toSet()
                ?: emptySet()
        }

        internal fun serializeDisabled(names: Set<String>): String {
            val root = buildJsonObject {
                putJsonArray("disabled") { names.sorted().forEach { add(it) } }
            }
            return PRETTY_JSON.encodeToString(JsonObject.serializer(), root)
        }

        private fun readDisabled(file: File): Set<String> {
            if (!file.isFile) return emptySet()
            return runCatching { parseDisabled(file.readText()) }.getOrElse {
                FileLogger.w(TAG, "Read ${file.name} Failed: ${it.message}")
                emptySet()
            }
        }

        private fun writeDisabled(file: File, names: Set<String>) {
            file.parentFile?.mkdirs()
            val json = serializeDisabled(names)
            // Temporary file + rename atomic disk to avoid crashing and damaging the configuration after half-write
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(file)) file.writeText(json)
        }
    }
}
