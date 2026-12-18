package vyme.ai.agent.feature.agent.domain.model

/**
 * Think about intensity levels. apiValue is consistent with the values of models.dev reasoning_options (effort type),
 * Directly and transparently transmitted to the provider that supports this parameter (OpenAI reasoning_effort / Gemini thinkingLevel);
 * Anthropic is mapped by adapter to adaptive effort or budget_tokens per model generation.
 */
enum class ReasoningEffort(val apiValue: String) {
    NONE("none"),
    MINIMAL("minimal"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high"),
    XHIGH("xhigh"),
    MAX("max");

    companion object {
        /** Parse the effort values ​​of models.dev into a recognized gear list (keeping the order of values). */
        fun fromValues(values: List<String>): List<ReasoningEffort> =
            values.mapNotNull { v -> entries.firstOrNull { it.apiValue == v } }
    }
}