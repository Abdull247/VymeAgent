package vyme.ai.agent.feature.agent.domain.memory

import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import vyme.ai.agent.feature.workspace.domain.ProjectVymeRoot
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MemoryRepository @Inject constructor(
    private val globalMemorySource: GlobalMemorySource,
    private val executionModeHolder: ExecutionModeHolder,
    private val containerInstaller: ContainerInstaller,
    private val projectVymeRoot: ProjectVymeRoot
) {
    /** Create a project-level data source based on the current session projectRoot (the storage location is determined internally based on the execution mode). */
    private fun projectSource(projectRoot: String) =
        ProjectMemorySource(projectRoot, executionModeHolder, containerInstaller, projectVymeRoot)

    /** Scans and aggregates global and project-level memory. Memory projects with the same name take precedence. */
    fun listMemories(projectRoot: String?): List<Memory> {
        val allMemories = mutableListOf<Memory>()
        
        // 1. Load global memory
        allMemories.addAll(globalMemorySource.listMemories())
        
        // 2. Load project memory (if any)
        if (!projectRoot.isNullOrBlank()) {
            allMemories.addAll(projectSource(projectRoot).listMemories())
        }
        
        // Deduplication: Group by name in lower case, retain the last one added (i.e. project level takes priority over global level)
        return allMemories
            .groupBy { it.name.lowercase() }
            .map { it.value.last() }
    }

    /** Read the complete instruction text of the specified memory; it does not exist/returns null if parsing fails. */
    fun loadContent(name: String, projectRoot: String?): String? {
        // Prioritize reading from the project level
        if (!projectRoot.isNullOrBlank()) {
            val content = projectSource(projectRoot).loadContent(name)
            if (content != null) return content
        }
        // Fallback to global read
        return globalMemorySource.loadContent(name)
    }

    fun saveMemory(name: String, description: String, content: String, scope: MemoryScope, projectRoot: String?): Boolean {
        return when (scope) {
            MemoryScope.GLOBAL -> globalMemorySource.saveMemory(name, description, content)
            MemoryScope.PROJECT -> {
                if (projectRoot.isNullOrBlank()) false
                else projectSource(projectRoot).saveMemory(name, description, content)
            }
        }
    }

    fun editMemory(name: String, edits: List<MemoryEdit>, scope: MemoryScope, projectRoot: String?): MemoryEditResult {
        return when (scope) {
            MemoryScope.GLOBAL -> globalMemorySource.editMemory(name, edits)
            MemoryScope.PROJECT -> {
                if (projectRoot.isNullOrBlank()) MemoryEditResult.Error("NO_WORKSPACE", "No workspace selected; project memory cannot be edited")
                else projectSource(projectRoot).editMemory(name, edits)
            }
        }
    }

    fun deleteMemory(name: String, scope: MemoryScope, projectRoot: String?): Boolean {
        return when (scope) {
            MemoryScope.GLOBAL -> globalMemorySource.deleteMemory(name)
            MemoryScope.PROJECT -> {
                if (projectRoot.isNullOrBlank()) false
                else projectSource(projectRoot).deleteMemory(name)
            }
        }
    }
}
