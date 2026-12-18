package vyme.ai.agent.feature.settings.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class ModelMetadata(
    val id: String,
    val providerId: String? = null,
    val displayName: String = id,
    val contextTokens: Int,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val supportsTools: Boolean = false,
    val supportsVision: Boolean = false,
    val supportsReasoning: Boolean = false,
    /**
     * models.dev `temperature`: Whether this model accepts custom temperature.
     * false (including missing metadata) means that the server has fixed the sampling temperature, and this field must not be included in the request——
     * kimi-k3 / gpt-5 series and other models will be directly 400.
     */
    val supportsCustomTemperature: Boolean = false,
    val modelType: ModelType = ModelType.CHAT,
    val supportsImageOutput: Boolean = false,
    val source: Source = Source.INFERRED,
    /** models.dev Thinking intensity gear (effort type values ​​in reasoning_options, such as ["low", "medium", "high"]); null/empty = no gear (thinking intensity selection is not displayed). */
    val reasoningEffortOptions: List<String>? = null,
    /** models.dev cost: Enter the unit price (USD/1M tokens). */
    val inputCostUsdPerM: Double? = null,
    /** models.dev cost: Output unit price (USD/1M tokens). */
    val outputCostUsdPerM: Double? = null,
    /** models.dev cost: Cache read unit price (USD/1M tokens). */
    val cacheReadCostUsdPerM: Double? = null,
    /** models.dev cost: cache write unit price (USD/1M tokens), which is usually higher than the ordinary input price. */
    val cacheWriteCostUsdPerM: Double? = null
) {
    enum class ModelType { CHAT, EMBEDDING }

    enum class Source {
        MODELS_DEV,
        INFERRED
    }
}

/**
 * Key to the model metadata cache.
 * Metadata cannot be indexed only by model name: the custom unit price is stored according to "provider ID: model name", and different types of channels have the same model name.
 * The automatic matching results are also different. Just press the model name to get the unit price/capacity of other channels.
 */
fun modelMetadataKey(providerId: String, model: String): String = "$providerId:$model"

/**
 * Merge custom metadata and automatically parsed (pull/built-in) metadata, customization takes precedence; automatic values ​​are retained when the window is not filled.
 * Construct bottom metadata when [base] is empty (window 0, capabilities all false).
 */
fun mergeModelMetadata(
    model: String,
    base: ModelMetadata?,
    custom: ModelMetadata?
): ModelMetadata {
    val a = base ?: ModelMetadata(
        id = model,
        displayName = model,
        contextTokens = 0,
        inputTokens = null,
        outputTokens = null
    )
    val c = custom ?: return a
    return a.copy(
        modelType = c.modelType,
        supportsVision = c.supportsVision,
        supportsImageOutput = c.supportsImageOutput,
        supportsTools = c.supportsTools,
        supportsReasoning = c.supportsReasoning,
        contextTokens = c.contextTokens.takeIf { it > 0 } ?: a.contextTokens,
        inputTokens = c.inputTokens ?: a.inputTokens,
        outputTokens = c.outputTokens ?: a.outputTokens,
        inputCostUsdPerM = c.inputCostUsdPerM ?: a.inputCostUsdPerM,
        outputCostUsdPerM = c.outputCostUsdPerM ?: a.outputCostUsdPerM,
        cacheReadCostUsdPerM = c.cacheReadCostUsdPerM ?: a.cacheReadCostUsdPerM,
        cacheWriteCostUsdPerM = c.cacheWriteCostUsdPerM ?: a.cacheWriteCostUsdPerM
    )
}

