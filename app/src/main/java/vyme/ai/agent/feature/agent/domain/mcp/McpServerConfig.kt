package vyme.ai.agent.feature.agent.domain.mcp

import kotlinx.serialization.Serializable

// Remote HTTP (including url) or local stdio (including command), inferred by isStdio.
@Serializable
data class McpServerConfig(
    val name: String,
    val url: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val command: String? = null,
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val disabledTools: Set<String> = emptySet()
) {
    val isStdio: Boolean get() = !command.isNullOrBlank()

    companion object {
        /**
         * The name will be spelled into the function-calling tool name (`mcp__{name}__{Tool name}`), and only ASCII letters, numbers, underscores and hyphens are allowed;
         * Chinese and other Unicode characters do not comply with the provider’s tool naming convention.
         */
        private val NAME_REGEX = Regex("[a-zA-Z0-9_-]+")

        fun isValidName(name: String): Boolean = NAME_REGEX.matches(name)
    }
}
