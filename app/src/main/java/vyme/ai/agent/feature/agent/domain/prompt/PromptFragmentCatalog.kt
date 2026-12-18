package vyme.ai.agent.feature.agent.domain.prompt

import android.content.Context
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.workspace.domain.ProjectVymeRoot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Fragment source, priority from high to low: Project > Global > Local > Built-in. */
enum class PromptFragmentSource { PROJECT, GLOBAL, LOCAL, BUILTIN }

/** A segment whose number finally takes effect. */
data class PromptFragment(
    val number: Int,
    val title: String,
    val source: PromptFragmentSource,
    val content: String,
    /** Effective layer file; null when the source is built-in. */
    val file: File?,
    /** The `<!-- ... -->` comment at the beginning of the text serves as a summary of the list. */
    val description: String
) {
    val stableReorderKey: String
        get() = "$title:${content.hashCode()}"

    val body: String
        get() = content.replace(LEADING_COMMENT, "")

    companion object {
        private val LEADING_COMMENT = Regex("(?s)^\\s*<!--.*?-->\\s*")

        fun composeContent(description: String, body: String): String =
            if (description.isBlank()) body else "<!-- ${description.trim().replace("-->", "-- >")} -->\n$body"
    }

    /** Whether the effective layer is writable (project/global writable, local/built-in read-only). */
    val editable: Boolean
        get() = source == PromptFragmentSource.PROJECT || source == PromptFragmentSource.GLOBAL
}

/**
 * Four-level source analysis of prompt word fragments: only the highest priority level with the same number takes effect.
 *
 * - Project: Workspace `.vyme/prompts.custom/` (Remotely go to [ProjectVymeRoot] private directory)
 * - Global: `<vymeDir>/prompts.custom/`
 * - Local: `<vymeDir>/prompts/` (copy released from builtin on startup)
 * - Built-in: `assets/prompts/`
 *
 * The number is the identity (the first two digits of the file name), which determines the order of the fragments in the system prompt words.
 */
@Singleton
class PromptFragmentCatalog @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val containerInstaller: ContainerInstaller,
    private val projectVymeRoot: ProjectVymeRoot
) {

    private val globalDir: File get() = File(containerInstaller.vymeDir, CUSTOM_DIR)
    private val localDir: File get() = File(containerInstaller.vymeDir, LOCAL_DIR)

    /** The project level directory corresponding to a certain workspace; if there is no workspace, return null. */
    private fun projectDir(projectRoot: String?): File? =
        projectRoot?.takeIf { it.isNotBlank() }
            ?.let { File(projectVymeRoot.forPath(it), CUSTOM_DIR) }

    /** Edit/add new writing layer: if there is a workspace, write the project layer, otherwise write the global layer. */
    fun writableDir(projectRoot: String?): File = projectDir(projectRoot) ?: globalDir

    /** List all valid clips in ascending order of numbers. */
    fun list(projectRoot: String?): List<PromptFragment> {
        val builtin = builtinFiles()
        val project = numberedFragments(projectDir(projectRoot))
        val global = numberedFragments(globalDir)
        val numbers = LinkedHashSet<Int>().apply {
            addAll(builtin.keys)
            addAll(project.keys)
            addAll(global.keys)
        }
        val all = numbers.sorted().mapNotNull { resolve(it, builtin, project, global) }
        // When "completely disabling built-in prompt words", the list only retains custom sources, which is consistent with the injection result.
        return if (isBuiltinDisabled()) {
            all.filter {
                it.source == PromptFragmentSource.PROJECT || it.source == PromptFragmentSource.GLOBAL
            }
        } else {
            all
        }
    }

    fun fragment(number: Int, projectRoot: String?): PromptFragment? = resolve(
        number,
        builtinFiles(),
        numberedFragments(projectDir(projectRoot)),
        numberedFragments(globalDir)
    )

    /** Static baseline text: All effective clips are spliced ​​according to numbers after removing leading comments. */
    fun renderStatic(projectRoot: String?): String =
        list(projectRoot)
            .mapNotNull { it.content.replace(LEADING_COMMENT, "").trim().takeIf { text -> text.isNotEmpty() } }
            .joinToString("\n\n")

    /** "Custom fragment only" mode: only take the custom fragment text of the project layer and global layer. */
    fun renderCustomOnly(projectRoot: String?): String =
        list(projectRoot)
            .filter { it.source == PromptFragmentSource.PROJECT || it.source == PromptFragmentSource.GLOBAL }
            .mapNotNull { it.content.replace(LEADING_COMMENT, "").trim().takeIf { text -> text.isNotEmpty() } }
            .joinToString("\n\n")

    /** Whether there is a "completely disable built-in prompt words" flag (global layer). */
    fun isBuiltinDisabled(): Boolean = PromptFragmentResolver.isBuiltinDisabled(globalDir)

    /**
     * Save the coverage of a certain number.
     *
     * - [target] specifies the writing layer (project/global); null means writing to the currently effective layer of this number (the read-only layer will fall back to the writable layer).
     * - [previousNumber] If the number is changed during editing, the original number will be passed to clear the overwriting of the old number.
     * - Keep only one copy of the same number: clear the old files with the same number in each writable layer before writing.
     */
    fun saveOverride(
        number: Int,
        title: String,
        content: String,
        projectRoot: String?,
        target: PromptFragmentSource? = null,
        previousNumber: Int? = null
    ): Boolean {
        val project = projectDir(projectRoot)
        val dir = when (target) {
            PromptFragmentSource.PROJECT -> project ?: globalDir
            PromptFragmentSource.GLOBAL -> globalDir
            else -> fragment(number, projectRoot)?.takeIf { it.editable }?.file?.parentFile
                ?: writableDir(projectRoot)
        }
        return try {
            if (previousNumber != null && previousNumber != number) {
                deleteOverridesFor(previousNumber, project)
                deleteOverridesFor(previousNumber, globalDir)
            }
            if (!dir.exists()) dir.mkdirs()
            deleteOverridesFor(number, dir)
            if (project != null && project != dir) deleteOverridesFor(number, project)
            if (globalDir != dir) deleteOverridesFor(number, globalDir)
            File(dir, "%02d-%s.md".format(number, sanitizeTitle(title))).writeText(content)
            true
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to write prompt word coverage: $number", e)
            false
        }
    }

    /**
     * Renumber and place in the order after dragging: the number set remains unchanged, only the content of each fragment is mapped to these numbers in sequence.
     * Thus changing the order of injection (the smaller the number, the higher it is). Write to the writable layer.
     */
    fun reorder(reordered: List<PromptFragment>, projectRoot: String?): Boolean {
        if (reordered.isEmpty()) return false
        val project = projectDir(projectRoot)
        val dir = writableDir(projectRoot)
        val numbers = reordered.map { it.number }.sorted()
        return try {
            if (!dir.exists()) dir.mkdirs()
            numbers.forEach { number ->
                deleteOverridesFor(number, dir)
                if (project != null && project != dir) deleteOverridesFor(number, project)
                if (globalDir != dir) deleteOverridesFor(number, globalDir)
            }
            reordered.forEachIndexed { index, fragment ->
                File(dir, "%02d-%s.md".format(numbers[index], sanitizeTitle(fragment.title)))
                    .writeText(fragment.content)
            }
            true
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to rearrange prompt words", e)
            false
        }
    }

    /** Delete the coverage of a certain number (only when the effective layer is writable), and automatically fall back to the next layer after deletion. */
    fun deleteOverride(number: Int, projectRoot: String?): Boolean {
        val file = fragment(number, projectRoot)?.takeIf { it.editable }?.file ?: return false
        return file.delete()
    }

    /** Switch the "Completely disable built-in prompt words" flag (global layer). */
    fun setBuiltinDisabled(disabled: Boolean): Boolean {
        return try {
            val marker = File(globalDir, PromptFragmentResolver.DISABLE_BUILTIN_FILE)
            if (disabled) {
                if (!globalDir.exists()) globalDir.mkdirs()
                marker.writeText("")
            } else if (marker.isFile) {
                marker.delete()
            }
            true
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to switch to disable built-in prompt words", e)
            false
        }
    }

    private fun resolve(
        number: Int,
        builtin: Map<Int, String>,
        project: Map<Int, File>,
        global: Map<Int, File>
    ): PromptFragment? {
        project[number]?.let { return readFragment(it, number, PromptFragmentSource.PROJECT) }
        global[number]?.let { return readFragment(it, number, PromptFragmentSource.GLOBAL) }
        builtin[number]?.let { name ->
            File(localDir, name).takeIf { it.isFile }?.let {
                return readFragment(it, number, PromptFragmentSource.LOCAL)
            }
            readAsset(name)?.let { content ->
                return PromptFragment(
                    number,
                    titleOf(name),
                    PromptFragmentSource.BUILTIN,
                    content,
                    null,
                    extractDescription(content)
                )
            }
        }
        return null
    }

    private fun readFragment(file: File, number: Int, source: PromptFragmentSource): PromptFragment? =
        readText(file)?.let { content ->
            PromptFragment(number, titleOf(file.name), source, content, file, extractDescription(content))
        }

    /** Directory top level `<two digits>-<name>.md`, remove duplicates by number (with the same number, take the first one in dictionary order). * /
    private fun numberedFragments(dir: File?): Map<Int, File> {
        val files = dir?.listFiles() ?: return emptyMap()
        val byNumber = LinkedHashMap<Int, File>()
        files.filter { it.isFile }.sortedBy { it.name }.forEach { file ->
            PromptFragmentResolver.parseNumber(file.name)?.let { byNumber.putIfAbsent(it, file) }
        }
        return byNumber
    }

    /** `assets/prompts` Top-level numbered md: number → filename. */
    private fun builtinFiles(): Map<Int, String> {
        val names = runCatching { context.assets.list(ASSET_DIR)?.toList() }.getOrNull() ?: return emptyMap()
        val byNumber = LinkedHashMap<Int, String>()
        names.filter { it.endsWith(".md") }.sorted().forEach { name ->
            PromptFragmentResolver.parseNumber(name)?.let { byNumber.putIfAbsent(it, name) }
        }
        return byNumber
    }

    private fun readAsset(name: String): String? = runCatching {
        context.assets.open("$ASSET_DIR/$name").bufferedReader().use { it.readText() }
    }.getOrNull()

    private fun readText(file: File): String? = runCatching { file.readText() }.getOrNull()

    private fun deleteOverridesFor(number: Int, dir: File?): Boolean {
        val files = dir?.listFiles { file ->
            file.isFile && PromptFragmentResolver.parseNumber(file.name) == number
        } ?: return false
        var deleted = false
        files.forEach { deleted = it.delete() || deleted }
        return deleted
    }

    private fun titleOf(fileName: String): String {
        val base = fileName.removeSuffix(".md")
        return base.substringAfter('-', missingDelimiterValue = base)
    }

    /** The `<!-- ... -->` comment at the beginning of the text is the summary (the built-in fragments all have one line). */
    private fun extractDescription(content: String): String =
        DESCRIPTION.find(content)?.groupValues?.get(1)?.trim().orEmpty()

    private fun sanitizeTitle(title: String): String =
        title.trim().replace(Regex("[^A-Za-z0-9._\\u4e00-\\u9fa5-]"), "-").take(40).ifBlank { "fragment" }

    private companion object {
        const val TAG = "PromptFragmentCatalog"
        const val ASSET_DIR = "prompts"
        const val CUSTOM_DIR = "prompts.custom"
        const val LOCAL_DIR = "prompts"
        val LEADING_COMMENT = Regex("(?s)^\\s*<!--.*?-->\\s*")
        val DESCRIPTION = Regex("^\\s*<!--\\s*(.*?)\\s*-->", RegexOption.DOT_MATCHES_ALL)
    }
}
