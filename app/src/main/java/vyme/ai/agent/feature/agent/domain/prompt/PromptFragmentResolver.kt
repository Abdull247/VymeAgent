package vyme.ai.agent.feature.agent.domain.prompt

import java.io.File

/**
 * `prompts.custom/` (pure file system logic, convenient for single testing).
 *
 * There are two types of clips in the directory:
 * - Top level `<two digits>-<name>.md`: Numbers are identities. If the number hits the built-in static segment, it is overwritten. Otherwise, it is merged into the static baseline as a new segment and sorted by number.
 * - Other files (including `agent/` subdirectory): overwritten by exact names, no numerical identity.
 */
internal object PromptFragmentResolver {

    /** The existence of this file completely disables the built-in prompt word (only the main agent takes effect). */
    const val DISABLE_BUILTIN_FILE = ".no-builtin"

    private val NUMBERED = Regex("""^(\d{2})-(.+)\.md$""")

    /** The numeric value of the top-level numeric fragment; returns null for non-two-digit prefixes. */
    fun parseNumber(fileName: String): Int? =
        NUMBERED.matchEntire(fileName)?.groupValues?.get(1)?.toInt()

    /**
     * Directory top level `<two digits>-<name>.md` files, in ascending numerical order.
     * When there are multiple files with the same number, only the first one in dictionary order is retained to avoid unstable sorting.
     */
    fun numberedFragments(dir: File): List<Pair<Int, File>> {
        val files = dir.listFiles() ?: return emptyList()
        val byNumber = LinkedHashMap<Int, File>()
        files.filter { it.isFile }
            .sortedBy { it.name }
            .forEach { file ->
                val number = parseNumber(file.name) ?: return@forEach
                byNumber.putIfAbsent(number, file)
            }
        return byNumber.entries.sortedBy { it.key }.map { it.key to it.value }
    }

    /** `.no-builtin` exists. */
    fun isBuiltinDisabled(dir: File): Boolean = File(dir, DISABLE_BUILTIN_FILE).isFile
}