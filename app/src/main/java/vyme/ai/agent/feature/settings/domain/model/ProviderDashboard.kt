package vyme.ai.agent.feature.settings.domain.model

/**
 * Customized panel query results.
 */
data class ProviderDashboardResult(
    val card: AdaptiveCardRoot = AdaptiveCardRoot(),
    val rawOutput: String = ""
)

/**
 * Customize panel status.
 */
sealed interface ProviderDashboardState {
    data object Idle : ProviderDashboardState
    data object Loading : ProviderDashboardState
    data class Success(val result: ProviderDashboardResult) : ProviderDashboardState
    data class Error(val message: String, val rawOutput: String = "") : ProviderDashboardState
}
