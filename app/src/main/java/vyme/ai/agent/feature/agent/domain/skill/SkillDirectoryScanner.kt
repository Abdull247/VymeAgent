package vyme.ai.agent.feature.agent.domain.skill

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider

/**
 * Shared scanning logic for directory-type skill sources: recursive search for SKILL.md / CLAUDE.md,
 * Each directory containing instruction files is resolved into a Skill.
 *
 * The directory is accessed via the container path via [FileAccessProvider], with the same set of logic for local and remote (SSH).
 */
object SkillDirectoryScanner {
    private const val TAG = "SkillDirectoryScanner"

    /** allows a certain nesting depth (e.g. repo/skills/my-skill/SKILL.md). */
    private const val MAX_DEPTH = 4
    private const val SKILL_FILE = "SKILL.md"
    private const val CLAUDE_FILE = "CLAUDE.md"

    /**
     * The number of characters read when matching the header: frontmatter has only a few lines (name/description/required_tools),
     * 8K is enough coverage; if the ultra-long frontmatter is truncated and cannot be matched, the full amount will be rolled back, and there will be no misjudgment.
     */
    private const val FRONTMATTER_HEAD_CHARS = 8 * 1024

    /** Whether to specify the file name (SKILL.md / CLAUDE.md, ignoring case). */
    private fun isInstructionFile(relative: String): Boolean {
        val name = relative.substringAfterLast('/')
        return name.equals(SKILL_FILE, ignoreCase = true) || name.equals(CLAUDE_FILE, ignoreCase = true)
    }

    /**
     * Scan all legal skills in the [root] directory, sorted by name.
     * Returns an empty list when the directory does not exist; when the scanning process is abnormal (IO failure, remote workspace is not connected, etc.), it is downgraded to an empty list and logged.
     * No up throw - skill scan failure should not crash the caller (workspace switch, AI request).
     */
    fun scan(provider: FileAccessProvider, root: String): List<Skill> = runCatching {
        val picked = instructionFiles(provider, root)
        if (picked.isEmpty()) return@runCatching emptyList()

        // A batch read (one su round trip on the ROOT channel to retrieve the entire batch), replacing hundreds of child processes that readFile one by one.
        val contents = provider.readFiles(picked.map { it.first })
        picked.mapNotNull { (filePath, dirPath) ->
            val text = contents[filePath] ?: return@mapNotNull null
            SkillParser.parseText(text, dirPath.substringAfterLast('/').ifBlank { dirPath })
                .copy(dirPath = dirPath)
        }.sortedBy { it.name.lowercase() }
    }.getOrElse { e ->
        FileLogger.w(TAG, "Failed to scan skill directory: $root", e)
        emptyList()
    }

    /**
     * Accurately locate and read the text of a single skill (loadSkill only): read only the **head** of each candidate file that matches the frontmatter
     * name, read the full text of the file after hitting it. Compared with [scan] "Read the full text of all skills", the cost is from
     * "Recursive enumeration + full text batch reading" is reduced to "recursive enumeration + batch header reading + one full text reading".
     *
     * The matching semantics are exactly the same as [scan]: when frontmatter is missing name, the directory name is returned; SKILL.md in the same directory takes precedence over CLAUDE.md.
     * Fall back to [scan] when all head matches fail - full match - when the frontmatter is truncated or the skill does not exist
     * still gives results consistent with full scan (when the skill does not exist, this overhead is an accurate "not found" criterion).
     */
    fun locateAndRead(provider: FileAccessProvider, root: String, name: String): String? = runCatching {
        val picked = instructionFiles(provider, root)
        if (picked.isEmpty()) return@runCatching null

        // Head batch reading: frontmatter is in the file header, 8K is enough; ROOT channel uses one su round-trip to retrieve the entire batch.
        val heads = provider.readFileHeads(picked.map { it.first }, FRONTMATTER_HEAD_CHARS)
        for ((filePath, dirPath) in picked) {
            val head = heads[filePath] ?: continue
            val meta = SkillParser.parseText(head, dirPath.substringAfterLast('/').ifBlank { dirPath })
            if (!meta.name.equals(name, ignoreCase = true)) continue
            // Hit: Read the full text and re-parse it with the real frontmatter (the header may have truncated the text and name fields)
            val text = provider.readFiles(listOf(filePath))[filePath] ?: provider.readFile(filePath)
            return@runCatching SkillParser.parseText(text, meta.name).instructions.trim()
        }
        // The head cannot be matched: fall back to full scan (including the accurate criterion of "skill does not exist")
        scan(provider, root).firstOrNull { it.name.equals(name, ignoreCase = true) }?.instructions
    }.getOrElse { e ->
        FileLogger.w(TAG, "Positioning skill failed: $root/$name", e)
        null
    }

    /**
     * Recursively enumerate the command files under [root] and return `(file container path, directory container path)`;
     * When SKILL.md / CLAUDE.md both exist in the same directory, only SKILL.md will be fetched, just like [scan].
     */
    private fun instructionFiles(provider: FileAccessProvider, root: String): List<Pair<String, String>> {
        val base = root.trimEnd('/')
        // The recursive result already contains the file name (in the form of "repo/skills/my-skill/SKILL.md"), and you can directly select the skill file accordingly.
        // No longer check listFiles for each directory - under the real machine ROOT channel, this is equivalent to forking one more su process for each skill.
        return provider.listFilesRecursive(root, MAX_DEPTH)
            .map { it.removePrefix("./") }
            .filter { isInstructionFile(it) }
            .groupBy { it.substringBeforeLast('/', "") }
            .values.mapNotNull { files ->
                val chosen = files.firstOrNull { it.substringAfterLast('/').equals(SKILL_FILE, ignoreCase = true) }
                    ?: files.firstOrNull { it.substringAfterLast('/').equals(CLAUDE_FILE, ignoreCase = true) }
                    ?: return@mapNotNull null
                val dirRel = chosen.substringBeforeLast('/', "")
                val dirPath = if (dirRel.isEmpty()) base else "$base/$dirRel"
                "$base/$chosen" to dirPath
            }
    }
}
