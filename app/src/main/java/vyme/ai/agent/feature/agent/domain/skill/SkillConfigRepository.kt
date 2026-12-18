package vyme.ai.agent.feature.agent.domain.skill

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
 * Skill start and stop configuration persistence, supporting global + project level:
 * - Global: `~/.vyme/skills.json` of the current execution environment (retained across projects);
 * - Project level: `workspacePath/.vyme/skills.json` (follow the workspace and can be tracked by git).
 *
 * Format: `{"disabled": ["skill-a", "skill-b"]}`, only the fact of "banned list" exists;
 * Valid disabled set = global + project union. Each read is loaded from disk, and external manual editing takes effect immediately;
 * Skill names that do not exist in the list are naturally ignored during filtering and do not need to be cleaned.
 */
@Singleton
class SkillConfigRepository @Inject constructor(
    private val containerInstaller: ContainerInstaller,
    private val projectVymeRoot: ProjectVymeRoot,
    private val fileChangeHub: FileChangeHub,
    private val fileAccess: FileAccessProvider
) {
    /** Local global configuration file, only used for host file change monitoring. */
    private fun globalFile(): File = File(containerInstaller.vymeDir, CONFIG_FILE)

    /** Project-level configuration file for the current workspace: `workspacePath/.vyme/skills.json`. */
    private fun projectFile(): File = File(projectVymeRoot.current(), CONFIG_FILE)

    /** The currently effective set of disabled skill names (global + project union, normalized to lowercase). */
    fun disabledNames(): Set<String> {
        val global = readGlobalDisabled()
        val project = readDisabled(projectFile())
        return (global + project).map { it.lowercase() }.toSet()
    }

    /** Enable/disable a skill in the configuration of the specified scope. */
    fun setDisabled(name: String, disabled: Boolean, scope: SkillScope) {
        val names = (if (scope == SkillScope.GLOBAL) readGlobalDisabled() else readDisabled(projectFile()))
            .toMutableSet()
        if (disabled) names.add(name) else names.remove(name)
        if (scope == SkillScope.GLOBAL) {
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

    // ── External change monitoring: After directly adding, deleting or modifying skills directory or skills.json in the container/manually, the UI refresh notification will be notified within a few seconds──

    private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Broadcast once when the skill directory or configuration file is modified externally. Subscription-driven: only driven by when there are subscribers (settings page)
     * [FileChangeHub] Monitors the skills directory and two skills.json, with zero overhead when no one subscribes.
     */
    val changes: SharedFlow<Unit> = merge(
        fileChangeHub.watchVyme(SKILLS_DIR, recursive = true),
        fileChangeHub.watchVyme(),
        fileChangeHub.watchWorkspace("${FileChangeHub.CONTAINER_ROOT}/$VYME_DIR/$SKILLS_DIR", recursive = true),
        fileChangeHub.watchWorkspace("${FileChangeHub.CONTAINER_ROOT}/$VYME_DIR")
    ).mapNotNull { batch ->
        if (!batch.changes.any(::isSkillChange)) return@mapNotNull null
        FileLogger.i(TAG, "Detected changes in skill catalog or configuration, and has been notified to refresh")
        Unit
    }.shareIn(watchScope, SharingStarted.WhileSubscribed(), replay = 0)

    /** Skills-related changes: two skills.json, or the global/project skills directory itself and any files under it. */
    private fun isSkillChange(change: FileChange): Boolean {
        val path = change.hostPath
        if (path == globalFile().absolutePath) return true
        if (path == projectFile().absolutePath) return true
        val globalSkills = File(containerInstaller.vymeDir, SKILLS_DIR).absolutePath
        if (path == globalSkills || path.startsWith("$globalSkills/")) return true
        val projectSkills = File(projectVymeRoot.current(), SKILLS_DIR).absolutePath
        return path == projectSkills || path.startsWith("$projectSkills/")
    }

    companion object {
        private const val TAG = "SkillConfigRepository"
        private const val CONFIG_FILE = "skills.json"
        private const val GLOBAL_CONFIG_PATH = "~/.vyme/$CONFIG_FILE"
        private const val VYME_DIR = ".vyme"
        private const val SKILLS_DIR = "skills"
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
        private val PRETTY_JSON = Json { prettyPrint = true }

        fun parseDisabled(raw: String): Set<String> {
            val root = runCatching { JSON.parseToJsonElement(raw).jsonObject }.getOrElse {
                FileLogger.w(TAG, "Skill configuration JSON parsing failed: ${it.message}")
                return emptySet()
            }
            return (root["disabled"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.toSet()
                ?: emptySet()
        }

        fun serializeDisabled(names: Set<String>): String {
            val root = buildJsonObject {
                putJsonArray("disabled") { names.sorted().forEach { add(it) } }
            }
            return PRETTY_JSON.encodeToString(JsonObject.serializer(), root)
        }

        fun readDisabled(file: File): Set<String> {
            if (!file.isFile) return emptySet()
            return runCatching { parseDisabled(file.readText()) }.getOrElse {
                FileLogger.w(TAG, "Read ${file.name} Failed: ${it.message}")
                emptySet()
            }
        }

        fun writeDisabled(file: File, names: Set<String>) {
            file.parentFile?.mkdirs()
            val json = serializeDisabled(names)
            // Temporary file + rename atomic disk to avoid crashing and damaging the configuration after half-write
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(file)) {
                // rename fails (rare), fall back and write directly to avoid losing configuration
                file.writeText(json)
            }
        }
    }
}
