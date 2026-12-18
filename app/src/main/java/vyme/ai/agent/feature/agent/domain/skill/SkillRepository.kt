package vyme.ai.agent.feature.agent.domain.skill

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Skill warehouse, aggregating skills provided by each [SkillSource] (global directory + project directory),
 * and filter the injection manifest by the disabled list of [SkillConfigRepository].
 *
 * Global skill `~/.vyme/skills`, project-level skill `<workspace>/.vyme/skills`, both passed [FileAccessProvider]
 * reads and writes from the container path, following the current execution environment (local host directory or remote SSH workspace).
 */
@Singleton
class SkillRepository @Inject constructor(
    private val globalDirectorySkillSource: GlobalDirectorySkillSource,
    private val projectDirectorySkillSource: ProjectDirectorySkillSource,
    private val skillConfigRepository: SkillConfigRepository,
    private val fileAccess: FileAccessProvider
) {
    /** All skills (including source scope), unfiltered and disabled; skills with the same name have project-level priority (consistent with MCP two-level configuration). */
    fun listAllSkills(): List<SkillEntry> =
        mergeAll(globalDirectorySkillSource.listSkills(), projectDirectorySkillSource.listSkills())

    /** List of enabled skills (used to inject system prompt words), disabled skills are filtered. */
    fun listSkills(): List<Skill> =
        filterDisabled(listAllSkills(), skillConfigRepository.disabledNames()).map { it.skill }

    /** Read the complete command text of the specified skill; returns null if it does not exist/fails to parse/is disabled. */
    fun loadInstructions(name: String): String? {
        if (name.lowercase() in skillConfigRepository.disabledNames()) return null
        return projectDirectorySkillSource.loadInstructions(name)
            ?: globalDirectorySkillSource.loadInstructions(name)
    }

    /** Whether the skill is disabled in either scope. */
    fun isSkillDisabled(name: String): Boolean =
        name.lowercase() in skillConfigRepository.disabledNames()

    /** Enable/disable a skill in the specified scope. */
    fun setSkillDisabled(name: String, disabled: Boolean, scope: SkillScope) =
        skillConfigRepository.setDisabled(name, disabled, scope)

    /**
     * Write skill file (new or edit). [originalName] is the name before editing. Pass null when creating a new file; return null to indicate success.
     *
     * When editing, write back the original command file (maybe called CLAUDE.md) in the original directory. When changing the name, only the name of frontmatter will be changed, and the directory name will not change——
     * Press `~/.vyme/skills/<Table of contents>/run.py` in the skill text to quote scripts in the same directory. Changing the name will interrupt these references.
     */
    fun save(form: SkillForm, scope: SkillScope, originalName: String? = null): SkillSaveError? {
        val name = form.name.trim()
        if (!isValidName(name)) return SkillSaveError.INVALID_NAME
        if (form.instructions.isBlank()) return SkillSaveError.EMPTY_INSTRUCTIONS

        val entries = listAllSkills()
        val keepingName = originalName != null && originalName.equals(name, ignoreCase = true)
        if (!keepingName) {
            val taken = entries.any { it.scope == scope && it.skill.name.equals(name, ignoreCase = true) }
            if (taken) return SkillSaveError.NAME_CONFLICT
        }

        val existingDir = originalName?.let { old ->
            entries.firstOrNull {
                it.scope == scope && it.skill.name.equals(old, ignoreCase = true)
            }?.skill?.dirPath
        }

        val text = SkillParser.serialize(
            name = name,
            description = form.description,
            requiredTools = form.requiredTools,
            instructions = form.instructions
        )

        val provider = fileAccess
        return try {
            val dir = existingDir?.takeIf { provider.isDirectory(it) } ?: "${skillsRoot(scope)}/$name"
            provider.mkdirs(dir)
            val target = instructionFile(provider, dir) ?: "${dir.trimEnd('/')}/$INSTRUCTION_FILE"
            provider.writeFile(target, text, overwrite = true)
            null
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to save skills: $name", e)
            SkillSaveError.IO_FAILED
        }
    }

    /** Specify the skill root directory (container path) of the scope. */
    fun skillsRoot(scope: SkillScope): String =
        if (scope == SkillScope.GLOBAL) {
            globalDirectorySkillSource.skillsRoot
        } else {
            projectDirectorySkillSource.skillsRoot
        }

    /**
     * Import skills from Markdown text to the specified scope; [fallbackName] is the name when frontmatter lacks name.
     * The name is illegal/the same name conflicts/the whole process fails when the text is empty and the disk is not placed.
     */
    fun importMarkdown(text: String, fallbackName: String, scope: SkillScope): SkillImportReport =
        SkillImporter.importMarkdown(fileAccess, skillsRoot(scope), existingNamesIn(scope), text, fallbackName)

    /** Import skills (can contain multiple skill directories) from the zip input stream to the specified scope. */
    fun importZip(input: InputStream, fallbackName: String, scope: SkillScope): SkillImportReport =
        SkillImporter.importArchive(fileAccess, skillsRoot(scope), existingNamesIn(scope), input, fallbackName)

    /** There is already a skill name (lowercase) in the specified scope for import and duplication checking. */
    private fun existingNamesIn(scope: SkillScope): Set<String> =
        listAllSkills().filter { it.scope == scope }.map { it.skill.name.lowercase() }.toSet()

    /** Delete the skills in the specified scope (the directory is deleted and cannot be recovered). Return whether successful. */
    fun deleteSkill(name: String, scope: SkillScope): Boolean {
        val entry = listAllSkills().firstOrNull {
            it.skill.name.equals(name, ignoreCase = true) && it.scope == scope
        } ?: return false
        val dirPath = entry.skill.dirPath ?: return false
        return safeDeleteSkillDir(fileAccess, dirPath)
    }

    companion object {
        private const val TAG = "SkillRepository"

        /** The name of the command file written when creating a new skill. */
        private const val INSTRUCTION_FILE = "SKILL.md"

        /** The name is also used as a directory name, and path separators and reserved characters are prohibited; the upper limit of length prevents extreme directory names. */
        internal fun isValidName(name: String): Boolean {
            if (name.isBlank() || name.length > MAX_NAME_LENGTH) return false
            if (name == "." || name == "..") return false
            return name.none { it in ILLEGAL_NAME_CHARS || it.isISOControl() }
        }

        private const val MAX_NAME_LENGTH = 64
        private val ILLEGAL_NAME_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

        /** The full path of the command file already in the directory: SKILL.md takes priority, followed by CLAUDE.md (the same set of fallbacks as [SkillParser.parse]). */
        internal fun instructionFile(provider: FileAccessProvider, dirPath: String): String? {
            val files = runCatching { provider.listFiles(dirPath) }.getOrNull() ?: return null
            val name = files.firstOrNull { !it.isDirectory && it.name.equals("SKILL.md", ignoreCase = true) }?.name
                ?: files.firstOrNull { !it.isDirectory && it.name.equals("CLAUDE.md", ignoreCase = true) }?.name
                ?: return null
            return "${dirPath.trimEnd('/')}/$name"
        }

        /** Merge two levels of sources: project level with the same name covers the whole world, sorted by name. */
        internal fun mergeAll(global: List<Skill>, project: List<Skill>): List<SkillEntry> {
            val byName = LinkedHashMap<String, SkillEntry>()
            global.forEach { byName[it.name.lowercase()] = SkillEntry(it, SkillScope.GLOBAL) }
            project.forEach { byName[it.name.lowercase()] = SkillEntry(it, SkillScope.PROJECT) }
            return byName.values.sortedBy { it.skill.name.lowercase() }
        }

        /** Filter banned skills (banned list has been normalized to lowercase). */
        internal fun filterDisabled(entries: List<SkillEntry>, disabled: Set<String>): List<SkillEntry> =
            entries.filterNot { it.skill.name.lowercase() in disabled }

        /** Only delete the directory if it exists and contains the SKILL.md/CLAUDE.md instruction file to avoid accidentally deleting non-skill directories. */
        internal fun safeDeleteSkillDir(provider: FileAccessProvider, dirPath: String): Boolean {
            if (!provider.isDirectory(dirPath)) return false
            val hasInstruction = runCatching { provider.listFiles(dirPath) }.getOrNull()?.any {
                !it.isDirectory && (it.name.equals("SKILL.md", ignoreCase = true) || it.name.equals("CLAUDE.md", ignoreCase = true))
            } ?: false
            if (!hasInstruction) return false
            return runCatching { provider.deleteRecursively(dirPath); true }.getOrDefault(false)
        }
    }
}
