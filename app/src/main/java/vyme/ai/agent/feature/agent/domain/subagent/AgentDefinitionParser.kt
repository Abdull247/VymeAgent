package vyme.ai.agent.feature.agent.domain.subagent

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.model.AgentMode
import vyme.ai.agent.feature.agent.domain.model.ReasoningEffort
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import org.yaml.snakeyaml.Yaml

/**
 * Parse a single subagent definition file (`agents/<name>.md`): YAML frontmatter is the configuration, and the body is the agent prompt word.
 * The same set of frontmatter conventions as [vyme.ai.agent.feature.agent.domain.skill.SkillParser].
 */
object AgentDefinitionParser {
    private const val TAG = "AgentDefinitionParser"
    private const val MAX_DESC_CHARS = 500

    /** If the text is empty, it is considered an illegal definition (the agent must have a prompt word), and null is returned. Definition files are read via [provider] at the container path. */
    fun parse(provider: FileAccessProvider, filePath: String): AgentDefinition? {
        val text = runCatching { provider.readFile(filePath) }.getOrElse {
            FileLogger.w(TAG, "Failed to read subagent definition: $filePath", it)
            return null
        }
        return parseText(text, filePath)
    }

    /**
     * Parse definitions from raw Markdown text (not disk dependent) for [vyme.ai.agent.feature.workspace.domain.FileAccessProvider.readFiles]
     * Unified parsing after batch reading - [parse] one by one under the real machine ROOT channel is equivalent to one `su` child process for each definition file.
     */
    fun parseText(text: String, filePath: String): AgentDefinition? {
        val (frontmatter, body) = splitAndParseFrontmatter(text)
        val prompt = body.trim()
        if (prompt.isEmpty()) return null

        val fileName = filePath.substringAfterLast('/')
        val name = frontmatter["name"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: fileName.substringBeforeLast('.')
        val description = (frontmatter["description"]?.toString() ?: "").take(MAX_DESC_CHARS)

        return AgentDefinition(
            name = name,
            description = description,
            providerId = frontmatter["provider"]?.toString()?.trim()?.takeIf { it.isNotBlank() },
            model = frontmatter["model"]?.toString()?.trim()?.takeIf { it.isNotBlank() },
            reasoningEffort = frontmatter["reasoningEffort"]?.toString()?.trim()?.lowercase()
                ?.takeIf { it in VALID_EFFORTS },
            mode = parseMode(frontmatter["mode"]),
            allowedTools = stringList(frontmatter["tools"]),
            disallowedTools = stringList(frontmatter["disallowedTools"]),
            inject = parseInject(frontmatter["inject"]),
            prompt = prompt,
            filePath = filePath
        )
    }

    /** accepts both YAML lists and comma-separated strings. */
    internal fun stringList(raw: Any?): List<String> = when (raw) {
        null -> emptyList()
        is List<*> -> raw.mapNotNull { it?.toString()?.trim() }.filter { it.isNotEmpty() }
        is String -> raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        else -> emptyList()
    }

    /** Mode value: Ignore differences in case and hyphens/underscores, and return null for illegal values ​​(inherited from parent session). */
    internal fun parseMode(raw: Any?): AgentMode? {
        val token = raw?.toString()?.trim()?.uppercase()
            ?.replace("-", "")?.replace("_", "")
            ?.takeIf { it.isNotEmpty() } ?: return null
        return AgentMode.entries.firstOrNull { it.name == token }
    }

    /** Fall back to the default injection item when the default or all values ​​are illegal, to avoid losing the entire context if the definition is written incorrectly. */
    internal fun parseInject(raw: Any?): Set<InjectPart> {
        val tokens = stringList(raw)
        if (tokens.isEmpty()) return AgentDefinition.DEFAULT_INJECT
        if (tokens.size == 1 && tokens.first().equals("none", ignoreCase = true)) return emptySet()
        val parsed = tokens.mapNotNull { InjectPart.fromToken(it) }.toSet()
        return parsed.ifEmpty { AgentDefinition.DEFAULT_INJECT }
    }

    private fun splitAndParseFrontmatter(text: String): Pair<Map<String, Any>, String> {
        val normalized = text.replace("\r\n", "\n")
        if (!normalized.startsWith("---\n")) return emptyMap<String, Any>() to normalized

        val end = normalized.indexOf("\n---", startIndex = 3)
        if (end < 0) return emptyMap<String, Any>() to normalized

        val block = normalized.substring(4, end)
        val rest = normalized.substring(end + 4).removePrefix("\n")

        val map = try {
            Yaml().load<Map<String, Any>>(block) ?: emptyMap()
        } catch (e: Exception) {
            FileLogger.w(TAG, "Failed to parse subagent definition YAML", e)
            emptyMap()
        }
        return map to rest
    }

    private val VALID_EFFORTS = ReasoningEffort.entries.map { it.apiValue }.toSet()

    /**
     * Write the settings page form back to the definition file text (frontmatter + body), paired with [parse].
     *
     * `name` Always write it out and keep it consistent with the file name to avoid "one name for the file and another name for the frontmatter".
     * The tool name is an identifier and must be entered directly into the square bracket list; all other text fields must be quoted to prevent colons or # in the description from damaging the YAML.
     */
    fun serialize(
        name: String,
        description: String,
        providerId: String?,
        model: String?,
        reasoningEffort: String?,
        mode: AgentMode? = null,
        allowedTools: List<String>,
        disallowedTools: List<String>,
        inject: Set<InjectPart>,
        prompt: String
    ): String = buildString {
        appendLine("---")
        appendLine("name: ${quote(name)}")
        appendLine("description: ${quote(description)}")
        providerId?.takeIf { it.isNotBlank() }?.let { appendLine("provider: ${quote(it)}") }
        model?.takeIf { it.isNotBlank() }?.let { appendLine("model: ${quote(it)}") }
        reasoningEffort?.takeIf { it in VALID_EFFORTS }?.let { appendLine("reasoningEffort: $it") }
        mode?.let { appendLine("mode: ${it.name.lowercase()}") }
        if (allowedTools.isNotEmpty()) appendLine("tools: [${allowedTools.joinToString(", ")}]")
        if (disallowedTools.isNotEmpty()) appendLine("disallowedTools: [${disallowedTools.joinToString(", ")}]")
        // The empty set must be explicitly written as [none]: omission will be interpreted as the default injection item, which is exactly the opposite of the user's choice of "inject nothing".
        val injectTokens = if (inject.isEmpty()) {
            "none"
        } else {
            InjectPart.entries.filter { it in inject }.joinToString(", ") { it.token }
        }
        appendLine("inject: [$injectTokens]")
        appendLine("---")
        appendLine(prompt.trim())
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
