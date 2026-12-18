package vyme.ai.agent.feature.agent.domain.memory

import java.io.File

/**
 * The parsed single Memory model.
 *
 * @param name Memory name (unique identifier for large model calls, usually corresponding to the file name without extension)
 * @param description memory description (one sentence summary, injected into the system prompt word)
 * @param scope memory scope (GLOBAL or PROJECT)
 * @param file Memory corresponding local file
 * @param content Memory text (detailed content after stripping off Frontmatter)
 */
data class Memory(
    val name: String,
    val description: String,
    val scope: MemoryScope,
    val file: File? = null,
    val content: String
)

enum class MemoryScope {
    GLOBAL, PROJECT
}
