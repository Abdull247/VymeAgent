package vyme.ai.agent.feature.agent.domain.tool.file

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.agent.domain.model.AgentMessage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Storage of image recognition sessions: one JSON file for each session, the content is the complete message history sent to the image recognition model (including image base64),
 * Directory `~/.vyme/vision-sessions/`, the style is the same as ToolOutputStore. When the number of sessions exceeds the upper limit, the session that has not been used for the longest time will be eliminated based on the last modification time.
 */
@Singleton
class VisionSessionStore @Inject constructor(
    private val containerInstaller: ContainerInstaller
) {
    private companion object {
        const val TAG = "VisionSessionStore"
        const val SESSION_DIR = "vision-sessions"
        const val MAX_SESSIONS = 100
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()

    /** Session file directory (host path). Externally it is only used for occupancy statistics and cleaning. */
    val sessionDir: File get() = File(containerInstaller.vymeDir, SESSION_DIR)

    private fun fileFor(id: String): File = File(sessionDir, "vision-$id.json")

    /** Read session history; returns null if the session does not exist or the file is damaged. */
    suspend fun load(id: String): List<AgentMessage>? = mutex.withLock {
        val file = fileFor(id)
        if (!file.isFile) return null
        runCatching { json.decodeFromString<List<AgentMessage>>(file.readText()) }
            .onFailure { FileLogger.w(TAG, "Read image recognition session $id Failed: ${it.message}") }
            .getOrNull()
    }

    /** Overwrites write session history and triggers elimination checks. */
    suspend fun save(id: String, messages: List<AgentMessage>) = mutex.withLock {
        val file = fileFor(id)
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(messages))
        evictIfNeeded()
    }

    /** Delete session (clean up when image recognition fails for the first time to avoid leaving orphan files). */
    suspend fun delete(id: String) = mutex.withLock {
        fileFor(id).delete()
    }

    private fun evictIfNeeded() {
        val dir = sessionDir
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("vision-") && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        if (files.size <= MAX_SESSIONS) return
        files.drop(MAX_SESSIONS).forEach { old ->
            FileLogger.i(TAG, "Eliminate expired image recognition sessions: ${old.name}")
            old.delete()
        }
    }
}
