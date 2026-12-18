package vyme.ai.agent.feature.agent.domain.skill

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import org.yaml.snakeyaml.Yaml

object SkillParser {
    private const val TAG = "SkillParser"

    /**
     * The upper limit of a single description. Comparing with the 250 characters of Claude Code: the description is only responsible for "when to use me" in the system prompt list
     * Indexing responsibilities, writing too long will only dilute the list (118 skill time descriptions may occupy tens of thousands of characters), the complete execution steps belong to
     * `loadSkill` The text should appear after loading. No error is reported when the user writes a longer description on the settings page, it is just truncated when reading.
     */
    private const val MAX_DESC_CHARS = 250
    private const val SKILL_FILE = "SKILL.md"
    private const val CLAUDE_FILE = "CLAUDE.md"

    /**
     * Parse a skill directory; if there is no SKILL.md / CLAUDE.md or no name, it is considered illegal and null is returned.
     * The directory is read by [provider] with the container path, local/remote unified.
     */
    fun parse(provider: FileAccessProvider, dirPath: String): Skill? {
        val dir = dirPath.trimEnd('/')
        // Prioritize SKILL.md, followed by CLAUDE.md (compatible with skills that only use CLAUDE.md); name matching ignores case
        val fileName = runCatching {
            provider.listFiles(dir).map { it.name }
        }.getOrElse {
            FileLogger.w(TAG, "Failed to list skill directory: $dir", it)
            return null
        }.let { names ->
            names.firstOrNull { it.equals(SKILL_FILE, ignoreCase = true) }
                ?: names.firstOrNull { it.equals(CLAUDE_FILE, ignoreCase = true) }
        } ?: return null

        val text = runCatching { provider.readFile("$dir/$fileName") }.getOrElse {
            FileLogger.w(TAG, "Failed to read Skill file: $dir/$fileName", it)
            return null
        }

        return parseText(text, dir.substringAfterLast('/').ifBlank { dir }).copy(dirPath = dir)
    }

    /**
     * Parsing skills from original Markdown text (not relying on disk) for file/compressed package import.
     * [fallbackName] is the fallback when frontmatter lacks name (usually the source file name or directory name is passed).
     */
    fun parseText(text: String, fallbackName: String): Skill {
        val (frontmatter, body) = splitAndParseFrontmatter(text)

        // Name takes priority to frontmatter, and falls back to the alias name by default.
        val name = frontmatter["name"]?.toString()?.takeIf { it.isNotBlank() } ?: fallbackName
        val description = (frontmatter["description"]?.toString() ?: "").take(MAX_DESC_CHARS)

        val requiredTools = try {
            val toolsRaw = frontmatter["required_tools"]
            if (toolsRaw is List<*>) toolsRaw.filterIsInstance<String>() else emptyList()
        } catch (e: Exception) {
            FileLogger.w(TAG, "Failed to parse required_tools", e)
            emptyList()
        }

        return Skill(
            name = name,
            description = description,
            requiredTools = requiredTools,
            dirPath = null,
            instructions = body.trim()
        )
    }

    /**
     * Use SnakeYAML to split and parse YAML frontmatter.
     * @return (frontmatter key-value pair, text)
     */
    private fun splitAndParseFrontmatter(text: String): Pair<Map<String, Any>, String> {
        val normalized = text.replace("\r\n", "\n")
        if (!normalized.startsWith("---\n")) return emptyMap<String, Any>() to normalized

        val end = normalized.indexOf("\n---", startIndex = 3)
        if (end < 0) return emptyMap<String, Any>() to normalized

        val block = normalized.substring(4, end)
        val rest = normalized.substring(end + 4).removePrefix("\n")
        
        val map = try {
            val yaml = Yaml()
            val loaded = yaml.load<Map<String, Any>>(block)
            loaded ?: emptyMap()
        } catch (e: Exception) {
            FileLogger.w(TAG, "Failed to parse YAML", e)
            emptyMap()
        }
        
        return map to rest
    }

    /**
     * Write the settings page form back to `SKILL.md` text (frontmatter + body), paired with [parse].
     *
     * `name` Always write it out: the skill name is given priority to frontmatter. When changing the name, you only need to change it here without changing the directory name (skill directory Scripts in
     * are often referenced by the original path in the text, and subsequent renaming will interrupt the reference).
     * The tool name is an identifier and must be entered directly into the square bracket list; all other text fields must be quoted to prevent colons or # in the description from damaging the YAML.
     */
    fun serialize(
        name: String,
        description: String,
        requiredTools: List<String>,
        instructions: String
    ): String = buildString {
        appendLine("---")
        appendLine("name: ${quote(name)}")
        appendLine("description: ${quote(description)}")
        if (requiredTools.isNotEmpty()) appendLine("required_tools: [${requiredTools.joinToString(", ")}]")
        appendLine("---")
        appendLine(instructions.trim())
    }

    /** frontmatter string value: wrapped in double quotes, escaping backslashes and quotes, and wrapping into spaces to ensure a single line. */
    private fun quote(value: String): String {
        val escaped = value.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace(Regex("\\s*\\n\\s*"), " ")
            .trim()
        return "\"$escaped\""
    }
}
