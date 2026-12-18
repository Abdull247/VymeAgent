package vyme.ai.agent.feature.agent.domain.subagent

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The sub-agent defines a warehouse that aggregates global and project-level sources; the project-level priority is defined with the same name (consistent with the two-level configuration of skills and MCP).
 * The start and stop status is held by [AgentDefinitionConfigRepository]: the disabled definition still appears in the settings page list.
 * However, it does not enter the dispatchable list of the main agent and cannot be dispatched by [find].
 *
 * Global definition `~/.vyme/agents`, project-level definition `<workspace>/.vyme/agents`, both passed [FileAccessProvider]
 * reads and writes with the container path, following the current execution environment (local host directory or remote SSH workspace).
 */
@Singleton
class AgentDefinitionRepository @Inject constructor(
    private val globalSource: GlobalDirectoryAgentSource,
    private val projectSource: ProjectDirectoryAgentSource,
    private val configRepository: AgentDefinitionConfigRepository,
    private val fileAccess: FileAccessProvider
) {
    /** All definitions (including source scope), unfiltered and disabled, sorted by name. */
    fun listAll(): List<AgentDefinitionEntry> =
        mergeAll(globalSource.listDefinitions(), projectSource.listDefinitions())

    /** Enabled definitions (used for injecting into the master agent's dispatchable list). */
    fun listEnabled(): List<AgentDefinitionEntry> {
        val disabled = configRepository.disabledNames()
        return listAll().filterNot { it.definition.name.lowercase() in disabled }
    }

    /** Find a dispatchable definition by name (ignoring case); returns null if none exists or is disabled. */
    fun find(name: String): AgentDefinition? =
        listEnabled().firstOrNull { it.definition.name.equals(name, ignoreCase = true) }?.definition

    /**
     * Find definitions by name, including disabled ones. The sub-session that has been sent out needs to use it to restore its own prompt words and tool set——
     * Disabling should only block new distribution, and should not allow running subagents to change configurations midway.
     */
    fun findIncludingDisabled(name: String): AgentDefinition? =
        listAll().firstOrNull { it.definition.name.equals(name, ignoreCase = true) }?.definition

    /** Whether this subagent is disabled in any scope. */
    fun isDisabled(name: String): Boolean = name.lowercase() in configRepository.disabledNames()

    /** Enable/disable a subagent in the specified scope. */
    fun setDisabled(name: String, disabled: Boolean, scope: AgentDefinitionScope) =
        configRepository.setDisabled(name, disabled, scope)

    /**
     * Write definition file (new or edit). [originalName] is the name before editing, and null is passed when creating a new one;
     * After changing the name, just write a new file and then delete the old file, which is equivalent to renaming. Return null on success.
     */
    fun save(
        form: AgentDefinitionForm,
        scope: AgentDefinitionScope,
        originalName: String? = null
    ): AgentSaveError? {
        val name = form.name.trim()
        if (!isValidName(name)) return AgentSaveError.INVALID_NAME
        if (form.prompt.isBlank()) return AgentSaveError.EMPTY_PROMPT

        val overwritingSelf = originalName != null && originalName.equals(name, ignoreCase = true)
        if (!overwritingSelf) {
            val taken = listAll().any {
                it.scope == scope && it.definition.name.equals(name, ignoreCase = true)
            }
            if (taken) return AgentSaveError.NAME_CONFLICT
        }

        val existingFile = originalName?.let { old ->
            listAll().firstOrNull {
                it.scope == scope && it.definition.name.equals(old, ignoreCase = true)
            }?.definition?.filePath
        }

        val provider = fileAccess
        val root = agentsRoot(scope)
        val text = AgentDefinitionParser.serialize(
            name = name,
            description = form.description,
            providerId = form.providerId,
            model = form.model,
            reasoningEffort = form.reasoningEffort,
            mode = form.mode,
            allowedTools = form.allowedTools,
            disallowedTools = form.disallowedTools,
            inject = form.inject,
            prompt = form.prompt
        )

        return try {
            // Write back to the original file when the name has not been changed. You cannot re-spell the file name by name: the file with built-in Explore is called explore.md
            // The frontmatter says Explore. Re-spelling will create an extra copy of Explore.md on the case-sensitive file system.
            val target = existingFile?.takeIf { overwritingSelf && provider.isFile(it) }
                ?: "${root.trimEnd('/')}/$name.md"
            provider.writeFile(target, text, overwrite = true)
            // Clear the old files after changing the name, otherwise there will be an extra sub-agent with the same content under the old name.
            if (!overwritingSelf && existingFile != null && existingFile != target && provider.isFile(existingFile)) {
                runCatching { provider.delete(existingFile) }.onFailure {
                    FileLogger.w(TAG, "Failed to delete old definition after renaming: $existingFile")
                }
            }
            null
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to save subagent definition: $name", e)
            AgentSaveError.IO_FAILED
        }
    }

    /** The definition file of the specified scope is deleted and cannot be recovered. Return whether successful. */
    fun delete(name: String, scope: AgentDefinitionScope): Boolean {
        val entry = listAll().firstOrNull {
            it.definition.name.equals(name, ignoreCase = true) && it.scope == scope
        } ?: return false
        val filePath = entry.definition.filePath ?: return false
        val provider = fileAccess
        if (!provider.isFile(filePath)) return false
        return runCatching { provider.delete(filePath); true }.getOrDefault(false)
    }

    /** Specify the definition directory (container path) of the scope. */
    fun agentsRoot(scope: AgentDefinitionScope): String =
        if (scope == AgentDefinitionScope.GLOBAL) globalSource.agentsRoot else projectSource.agentsRoot

    companion object {
        private const val TAG = "AgentDefinitionRepository"

        /** The name is also used as a file name, and path separators and reserved characters are prohibited; the upper limit of length prevents extreme file names. */
        internal fun isValidName(name: String): Boolean {
            if (name.isBlank() || name.length > MAX_NAME_LENGTH) return false
            if (name == "." || name == "..") return false
            return name.none { it in ILLEGAL_NAME_CHARS || it.isISOControl() }
        }

        private const val MAX_NAME_LENGTH = 40
        private val ILLEGAL_NAME_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

        /** Merge two levels of sources: project level with the same name covers the whole world, sorted by name. */
        internal fun mergeAll(
            global: List<AgentDefinition>,
            project: List<AgentDefinition>
        ): List<AgentDefinitionEntry> {
            val byName = LinkedHashMap<String, AgentDefinitionEntry>()
            global.forEach { byName[it.name.lowercase()] = AgentDefinitionEntry(it, AgentDefinitionScope.GLOBAL) }
            project.forEach { byName[it.name.lowercase()] = AgentDefinitionEntry(it, AgentDefinitionScope.PROJECT) }
            return byName.values.sortedBy { it.definition.name.lowercase() }
        }
    }
}
