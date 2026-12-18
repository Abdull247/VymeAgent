package vyme.ai.agent.feature.agent.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Single LLM call record: the data source of the Token statistics page.
 * is written by the workflow main loop (chat) and the context compression link (compaction).
 * Covers channels, models, input/output/cache tokens, first word delay, time consumption and success or failure.
 */
@Entity(
    tableName = "llm_call_records",
    indices = [
        Index(value = ["createdAt"]),
        Index(name = "index_llm_call_records_provider_model", value = ["providerId", "model"])
    ]
)
data class LlmCallRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String? = null,
    /** Channel (ai_providers.id), use LEFT JOIN to get the channel name when displaying. */
    val providerId: String? = null,
    /** Actual calling model (including compressed fallback model). */
    val model: String? = null,
    /** The thinking intensity of this call (ReasoningEffort.apiValue, such as "medium"); unset/no gear model is null. */
    val reasoningEffort: String? = null,
    /** Call type: chat (normal conversation) / compaction (context compression). Historical data includes the obsolete vision wheel. */
    val kind: String = "chat",
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    /** The part of this round of input that hits the server cache (OpenAI cached_tokens / Anthropic cache_read_input_tokens / Gemini cachedContentTokenCount). */
    val cachedInputTokens: Int = 0,
    /** The number of tokens written to the server cache in this round (Anthropic cache_creation_input_tokens) will be charged based on the unit price higher than the input price. */
    val cacheCreationTokens: Int = 0,
    /** First word delay (milliseconds): First text block arrives for streaming calls - request made; null for non-streaming or failure. */
    val ttfbMillis: Int? = null,
    /** Total time taken (milliseconds): End - request issued. */
    val durationMillis: Int? = null,
    /** Call result: success/error. */
    val status: String = "success",
    val errorMessage: String? = null,
    /** Reason for model end: end_turn/tool_use/max_tokens/stop/length. */
    val stopReason: String? = null,
    /** The number of network retries at the bottom of this interaction (0 indicates a successful first attempt or a non-retry failure). */
    val retryCount: Int = 0,
    /** Request issuance time (epoch milliseconds). */
    val createdAt: Long
)
