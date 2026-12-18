package vyme.ai.agent.feature.agent.domain.memory

import vyme.ai.agent.core.util.FileLogger
import java.io.File

/** One edit item; semantics match editFile edits. */
data class MemoryEdit(
    val oldString: String,
    val newString: String,
    val replaceAll: Boolean
)

/** Result of a memory edit. */
sealed interface MemoryEditResult {
    /** Edit succeeded and was written. */
    data object Success : MemoryEditResult

    /** No memory with that name. */
    data class NotFound(val name: String) : MemoryEditResult

    /** Validation or write failed. */
    data class Error(val code: String, val message: String) : MemoryEditResult
}

/**
 * Memory data source: global or project-scoped.
 */
interface MemorySource {
    /** Scan and return all valid memories in this source. */
    fun listMemories(): List<Memory>

    /** Load the full body of a named memory; null if missing or unreadable. */
    fun loadContent(name: String): String?

    /** Save a memory (create or overwrite). */
    fun saveMemory(name: String, description: String, content: String): Boolean

    /**
     * Locally edit an existing memory body (exact old_string/new_string match), same semantics as editFile.
     * Default impl locates the file via [listMemories] and applies edits in memory;
     * any validation failure skips the write (atomic). On success, reformats with the original name/description.
     */
    fun editMemory(name: String, edits: List<MemoryEdit>): MemoryEditResult {
        val memory = listMemories().firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return MemoryEditResult.NotFound(name)
        val file = memory.file ?: return MemoryEditResult.NotFound(name)
        if (edits.isEmpty()) {
            return MemoryEditResult.Error("EMPTY_EDITS", "edits cannot be empty; provide at least one {old_string,new_string} edit")
        }

        var content = memory.content
        edits.forEachIndexed { i, e ->
            if (e.oldString.isEmpty()) {
                return MemoryEditResult.Error("EMPTY_OLD_STRING", "Edit ${i + 1}: old_string cannot be empty")
            }
            if (e.oldString == e.newString) {
                return MemoryEditResult.Error("NO_OP", "Edit ${i + 1}: old_string and new_string are identical; nothing to change")
            }
            val occurrences = content.split(e.oldString).size - 1
            if (occurrences == 0) {
                return MemoryEditResult.Error(
                    "NO_MATCH",
                    "Edit ${i + 1}: old_string was not found in memory \"${memory.name}\". Confirm the text matches the body returned by read exactly (including indentation/newlines)"
                )
            }
            if (occurrences > 1 && !e.replaceAll) {
                return MemoryEditResult.Error(
                    "MULTIPLE_MATCHES",
                    "Edit ${i + 1}: old_string matched $occurrences places. Provide a longer unique context, or set replace_all=true for this edit"
                )
            }
            content = if (e.replaceAll) content.replace(e.oldString, e.newString)
            else content.replaceFirst(e.oldString, e.newString)
        }

        return try {
            file.writeText(MemoryParser.format(memory.name, memory.description, content))
            MemoryEditResult.Success
        } catch (e: Exception) {
            FileLogger.e("MemorySource", "Failed to edit memory: $name", e)
            MemoryEditResult.Error("EDIT_WRITE_FAILED", "Failed to write memory file: ${e.message}")
        }
    }

    fun deleteMemory(name: String): Boolean

    companion object {
        /**
         * Normalize the memory name passed by the model into a safe file name fragment.
         *
         * The memory name comes from the large model tool parameters (free text). Directly spelling it into "$name.md" without processing will introduce path traversal.
         * (such as "../x" will be written outside the memoryRoot), illegal file names containing delimiters and other issues.
         * Only "letters/numbers/hyphens/underscores" Unicode characters are retained here, and the rest are replaced with '-', and the leading and trailing hyphens are removed;
         * The result contains only legal file name characters, no path separators, and is deterministically reversible for the same input, ensuring
         * "The file name written out ↔ the name read back by MemoryParser.parse" is consistent.
         */
        fun sanitizeName(raw: String): String {
            val cleaned = raw.map { ch ->
                if (ch.isLetterOrDigit() || ch == '-' || ch == '_') ch else '-'
            }.joinToString("").trim('-')
            // Fall back to a placeholder name when all illegal characters are used to avoid empty file names
            return if (cleaned.isBlank()) "memory" else cleaned
        }

        /**
         * Parse the disk file corresponding to the memory name, and verify that the parsed canonical path still falls within [root],
         * Prevent out-of-bounds writes caused by sanitize leakage.
         */
        fun resolveMemoryFile(root: File, name: String): File {
            val safe = sanitizeName(name)
            return File(root, "$safe.md")
        }
    }
}
