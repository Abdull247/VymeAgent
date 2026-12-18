package vyme.ai.agent.feature.settings.domain.service

import vyme.ai.agent.feature.settings.data.remote.ModelMetadataService
import vyme.ai.agent.feature.settings.domain.model.ProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LLM call fee estimate. The unit price is analyzed by [ModelMetadataService] according to the three-level fallback of "channel custom metadata → models.dev → built-in".
 * Therefore, you must bring the channel (providerId + type). If you only calculate based on the model, you will not be able to get the channel's custom unit price.
 */
@Singleton
class ModelCostCalculator @Inject constructor(
    private val modelMetadataService: ModelMetadataService
) {
    /**
     * The estimated cost (USD) of a set of token usage; if the model has no unit price, null will be returned.
     * If the cached read price is missing, it will be estimated as [CACHE_READ_DISCOUNT] times the input price. If the cached write price is missing, it will be estimated as [CACHE_WRITE_MARKUP] times the input price.
     */
    suspend fun costUsd(
        providerId: String,
        providerType: ProviderType,
        model: String,
        inputTokens: Long,
        cachedInputTokens: Long,
        outputTokens: Long,
        cacheCreationTokens: Long = 0
    ): Double? {
        val meta = modelMetadataService.resolve(providerId, providerType, model)
        val inputPrice = meta.inputCostUsdPerM ?: return null
        val outputPrice = meta.outputCostUsdPerM ?: 0.0
        val cachePrice = meta.cacheReadCostUsdPerM ?: inputPrice * CACHE_READ_DISCOUNT
        val cacheWritePrice = meta.cacheWriteCostUsdPerM ?: inputPrice * CACHE_WRITE_MARKUP
        val uncached = (inputTokens - cachedInputTokens - cacheCreationTokens).coerceAtLeast(0)
        return (uncached * inputPrice + cachedInputTokens * cachePrice +
            cacheCreationTokens * cacheWritePrice + outputTokens * outputPrice) / 1_000_000.0
    }

    companion object {
        /** When the cached read price is missing, it is estimated based on the discount of the input price. */
        const val CACHE_READ_DISCOUNT = 0.1

        /** The multiple of the input price when the cache write unit price is missing (Anthropic official is 1.25×). */
        const val CACHE_WRITE_MARKUP = 1.25
    }
}
