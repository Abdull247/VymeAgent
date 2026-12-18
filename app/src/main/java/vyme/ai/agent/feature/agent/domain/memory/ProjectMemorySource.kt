package vyme.ai.agent.feature.agent.domain.memory

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import vyme.ai.agent.feature.workspace.domain.ProjectVymeRoot
import java.io.File

/**
 * Project-level memory data source. Created dynamically by the Repository (depending on the projectRoot of the current session).
 *
 * Local mode: save `<projectRoot>/.vyme/memory/` (follow the workspace directory);
 * Remote mode: projectRoot is the remote server path, java.io.File cannot create the directory locally (save must fail),
 * Therefore, it is saved in the global configuration directory `memory/projects/<Project name>-<Identity hash>/` (locally writable, stable across connections).
 * The identification hash is calculated based on "IP:port:path", and the paths with the same name on different servers (for example, both are called /home/u/workspace/default)
 * will also fall into different directories, so there will be no confusion.
 */
class ProjectMemorySource(
    private val projectRoot: String,
    private val executionModeHolder: ExecutionModeHolder,
    private val containerInstaller: ContainerInstaller,
    private val projectVymeRoot: ProjectVymeRoot
) : MemorySource {

    private val memoryRoot: File by lazy {
        if (executionModeHolder.currentMode() == ExecutionMode.REMOTE_SSH) {
            File(File(containerInstaller.vymeDir, "memory/projects"), projectVymeRoot.projectKey(projectRoot))
        } else {
            File(projectRoot, ".vyme/memory")
        }
    }

    override fun listMemories(): List<Memory> {
        if (projectRoot.isBlank() || !memoryRoot.exists()) return emptyList()
        val files = memoryRoot.listFiles { file -> file.isFile && file.extension == "md" } ?: return emptyList()
        
        return files.mapNotNull { file -> MemoryParser.parse(file, MemoryScope.PROJECT) }
            .sortedBy { it.name.lowercase() }
    }

    override fun loadContent(name: String): String? {
        if (projectRoot.isBlank()) return null
        return listMemories()
            .firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?.content
    }

    override fun saveMemory(name: String, description: String, content: String): Boolean {
        if (projectRoot.isBlank()) return false
        return try {
            if (!memoryRoot.exists()) memoryRoot.mkdirs()
            val file = MemorySource.resolveMemoryFile(memoryRoot, name)
            file.writeText(MemoryParser.format(MemorySource.sanitizeName(name), description, content))
            true
        } catch (e: Exception) {
            FileLogger.e("ProjectMemorySource", "Failed to save memory: $name", e)
            false
        }
    }

    override fun deleteMemory(name: String): Boolean {
        if (projectRoot.isBlank()) return false
        val file = MemorySource.resolveMemoryFile(memoryRoot, name)
        return if (file.exists()) file.delete() else false
    }
}
