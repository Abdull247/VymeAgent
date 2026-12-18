package vyme.ai.agent.feature.agent.domain.skill

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Reason for failure to import a single skill. */
enum class SkillImportError {
    /** The name is empty, too long, or contains characters that cannot be used as directory names. */
    INVALID_NAME,

    /** There is already a skill with the same name in the same scope. */
    NAME_CONFLICT,

    /** The command text is empty. */
    EMPTY_CONTENT,

    /** No skills were found in the compressed package (SKILL.md / CLAUDE.md is missing). */
    NO_SKILL_FOUND,

    /** The compressed package cannot be read (not a legal zip, the entry is out of bounds or the volume limit is exceeded). */
    INVALID_ARCHIVE,

    /** The selected file type is not supported (such as importing non-zip as a compressed package). */
    UNSUPPORTED_FILE,

    /** Failed to write to disk. */
    IO_FAILED
}

/** Failure record of a certain skill in batch import. */
data class SkillImportFailure(val name: String, val error: SkillImportError)

/**
 * The result of an import: [imported] is the skill name successfully written; [failures] is the skill that was skipped and the reason;
 * [fatal] Non-empty means overall failure (not a single skill was imported, such as the compressed package is illegal or there are no skills in the package).
 */
data class SkillImportReport(
    val imported: List<String>,
    val failures: List<SkillImportFailure> = emptyList(),
    val fatal: SkillImportError? = null
)

/** A single skill parsed from the compressed package: name + file in the skill directory (relative to the skill root, separated by `/`). */
internal data class ArchivedSkill(val name: String, val files: Map<String, ByteArray>)

/**
 * The core logic of skill import: write a Markdown text or a zip compressed package into the skill root directory of the specified scope.
 *
 * Only relies on [FileAccessProvider] + skill root path + existing name collection, local and remote (SSH) have the same set of logic, which is convenient for single testing.
 * Name verification and same-name conflict determination are consistent with those created in the App; conflicts are not overwritten, skipped directly, and recorded in the failure list.
 */
internal object SkillImporter {
    private const val TAG = "SkillImporter"
    private const val SKILL_FILE = "SKILL.md"
    private const val CLAUDE_FILE = "CLAUDE.md"

    /** The total amount of decompression and the upper limit of the number of entries are set to prevent abnormal compression packages from running out of memory. */
    private const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
    private const val MAX_ENTRIES = 2000

    /**
     * Import a single skill from Markdown text: parse the frontmatter to get the name/description/tool, then normalize it to SKILL.md and put it on the disk.
     * [fallbackName] is used to fallback when the name is missing in the text (such as the source file name).
     */
    fun importMarkdown(
        provider: FileAccessProvider,
        skillsRoot: String,
        existingNames: Set<String>,
        text: String,
        fallbackName: String
    ): SkillImportReport {
        val parsed = SkillParser.parseText(text, fallbackName)
        val name = parsed.name.trim()
        validate(name, existingNames)?.let { return SkillImportReport(emptyList(), fatal = it) }
        if (parsed.instructions.isBlank()) {
            return SkillImportReport(emptyList(), fatal = SkillImportError.EMPTY_CONTENT)
        }
        val content = SkillParser.serialize(name, parsed.description, parsed.requiredTools, parsed.instructions)
        return try {
            provider.writeFile("${rootFor(skillsRoot, name)}/$SKILL_FILE", content, overwrite = true)
            SkillImportReport(imported = listOf(name))
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to import skills: $name", e)
            SkillImportReport(emptyList(), fatal = SkillImportError.IO_FAILED)
        }
    }

    /** Import skills from zip input stream (one package can contain multiple skill directories). */
    fun importArchive(
        provider: FileAccessProvider,
        skillsRoot: String,
        existingNames: Set<String>,
        input: InputStream,
        fallbackName: String
    ): SkillImportReport {
        val skills = when (val read = readArchive(input, fallbackName)) {
            is ArchiveRead.Failed -> return SkillImportReport(emptyList(), fatal = read.error)
            is ArchiveRead.Ok -> read.skills
        }

        val imported = mutableListOf<String>()
        val failures = mutableListOf<SkillImportFailure>()
        // The names already occupied in the same batch of imports prevent two skills with the same name in a package from overwriting each other.
        val used = existingNames.toMutableSet()

        for (skill in skills) {
            val name = skill.name.trim()
            val error = validate(name, used) ?: if (skill.files.isEmpty()) SkillImportError.EMPTY_CONTENT else null
            if (error != null) {
                failures += SkillImportFailure(name, error)
                continue
            }
            try {
                skill.files.forEach { (relative, bytes) ->
                    provider.writeBytes("${rootFor(skillsRoot, name)}/$relative", bytes, overwrite = true)
                }
                used += name.lowercase()
                imported += name
            } catch (e: Exception) {
                FileLogger.e(TAG, "Failed to import skills: $name", e)
                failures += SkillImportFailure(name, SkillImportError.IO_FAILED)
            }
        }
        return SkillImportReport(imported = imported, failures = failures)
    }

    private fun validate(name: String, existingNames: Set<String>): SkillImportError? = when {
        !SkillRepository.isValidName(name) -> SkillImportError.INVALID_NAME
        name.lowercase() in existingNames -> SkillImportError.NAME_CONFLICT
        else -> null
    }

    private fun rootFor(skillsRoot: String, name: String) = "${skillsRoot.trimEnd('/')}/$name"

    private sealed interface ArchiveRead {
        data class Ok(val skills: List<ArchivedSkill>) : ArchiveRead
        data class Failed(val error: SkillImportError) : ArchiveRead
    }

    /**
     * Read the zip into memory and assign each file to a skill according to the "deepest skill directory, which is its ancestor directory" to avoid duplication of father and son in nested skills.
     * Anti-zip-slip, limit the number of entries and the total amount; illegal packages or no skills in the package return [ArchiveRead.Failed].
     */
    private fun readArchive(input: InputStream, fallbackName: String): ArchiveRead {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(input).use { zip ->
                var count = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) {
                        zip.closeEntry()
                        continue
                    }
                    if (++count > MAX_ENTRIES) return ArchiveRead.Failed(SkillImportError.INVALID_ARCHIVE)
                    val path = normalize(entry.name)
                    if (path != null) {
                        val bytes = zip.readBytes()
                        total += bytes.size
                        if (total > MAX_TOTAL_BYTES) return ArchiveRead.Failed(SkillImportError.INVALID_ARCHIVE)
                        entries[path] = bytes
                    }
                    zip.closeEntry()
                }
            }
        } catch (e: Exception) {
            FileLogger.w(TAG, "Failed to read compressed package", e)
            return ArchiveRead.Failed(SkillImportError.INVALID_ARCHIVE)
        }
        if (entries.isEmpty()) return ArchiveRead.Failed(SkillImportError.INVALID_ARCHIVE)

        // Skill directory: The directory where the entry containing the instruction file is located (relative path, the root directory is "").
        val skillDirs = entries.keys
            .filter { isInstructionFile(it.substringAfterLast('/')) }
            .map { it.substringBeforeLast('/', "") }
            .distinct()
        if (skillDirs.isEmpty()) return ArchiveRead.Failed(SkillImportError.NO_SKILL_FOUND)

        // Attribution: Each file is assigned to the deepest ancestor skill directory (the root directory skills match all).
        val grouped = skillDirs.associateWith { mutableMapOf<String, ByteArray>() }
        entries.forEach { (key, bytes) ->
            val owner = skillDirs
                .filter { it.isEmpty() || key.startsWith("$it/") }
                .maxByOrNull { it.length } ?: return@forEach
            val relative = if (owner.isEmpty()) key else key.substring(owner.length + 1)
            grouped.getValue(owner)[relative] = bytes
        }

        val skills = skillDirs.map { dir ->
            val files = grouped.getValue(dir)
            val instructionText = files.entries
                .firstOrNull { isInstructionFile(it.key.substringAfterLast('/')) }
                ?.value?.toString(Charsets.UTF_8).orEmpty()
            val dirFallback = dir.substringAfterLast('/').ifBlank { fallbackName }
            ArchivedSkill(name = SkillParser.parseText(instructionText, dirFallback).name, files = files)
        }
        return ArchiveRead.Ok(skills)
    }

    /** Normalize zip entry paths: convert backslashes to forward slashes, remove leading `./`; reject absolute paths and out-of-bounds entries containing `..`. */
    private fun normalize(raw: String): String? {
        val path = raw.replace('\\', '/').trimStart('/').removePrefix("./")
        val segments = path.split('/')
        if (segments.any { it == ".." }) return null
        val cleaned = segments.filter { it.isNotEmpty() && it != "." }
        return if (cleaned.isEmpty()) null else cleaned.joinToString("/")
    }

    private fun isInstructionFile(name: String): Boolean =
        name.equals(SKILL_FILE, ignoreCase = true) || name.equals(CLAUDE_FILE, ignoreCase = true)
}
