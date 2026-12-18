package vyme.ai.agent.feature.settings.presentation

/**
 * UI snapshot of the "Context Window Unified Advanced Settings" page.
 *
 * [enabled] is the actual effective state—it is always false when the required items (total context window, output window) are not consistent,
 * The storage layer and business layer each have their own layers, and the UI does not need to make its own decisions.
 */
data class ContextWindowOverrideUiState(
    val enabled: Boolean = false,
    val contextTokens: Int = 0,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null
)
