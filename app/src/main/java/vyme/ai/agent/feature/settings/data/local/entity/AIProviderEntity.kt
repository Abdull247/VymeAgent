package vyme.ai.agent.feature.settings.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "ai_providers")
data class AIProviderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val type: String,
    /** Plain text Room, the same caliber as git token; will be processed together in subsequent unified encryption. */
    val apiKey: String,
    /** Multi-Key mode switch; only use [apiKey] when turned off. */
    val multiKeyEnabled: Boolean = false,
    /** Multiple Key candidate list, separated by newlines for persistence (same as [models]). */
    val apiKeys: String = "",
    /** Multi-Key acquisition strategy: SEQUENTIAL / ROUND_ROBIN. */
    val keyRotationStrategy: String = "SEQUENTIAL",
    /** Deprecated: The old threshold value of "cut when consecutive failures reach the threshold", retain the column to be compatible with the old database (SQLite 3.18 does not have DROP COLUMN). */
    val keyFailoverThreshold: Int = 2,
    /** The number of minutes for the key to be cooled down; 0 means no cooling. */
    val keyCooldownMinutes: Int = 5,
    /** The HTTP status code that triggers automatic switching of multiple keys when hit is separated by commas for persistence; an empty string means the default value is used. */
    val keySwitchStatusCodes: String = "",
    val baseUrl: String,
    val defaultModel: String,
    /** List of available models, separated by newlines for persistence. */
    val models: String = "",
    /** The currently selected model; when empty, it will fall back to defaultModel. */
    val selectedModel: String = "",
    val isEnabled: Boolean = true,
    val useFullUrl: Boolean = false,
    val useResponseApi: Boolean = false,
    /** Anthropic explicit cache breakpoint (cache_control). Only used by ANTHROPIC type, enabled by default. */
    val anthropicCacheBreakpoints: Boolean = true,
    /** Chat Completion path sends prompt_cache_key (shard routing). Only used by OPENAI type, turned off by default (the official API does not accept this field). */
    val openaiChatCacheKey: Boolean = false,
    /** Customize the panel script path. Column names follow historical naming to be compatible with published databases. */
    @ColumnInfo(name = "balanceScriptPath")
    val dashboardScriptPath: String = "",
    /** Customize the panel automatic refresh interval (minutes). Default is 5 minutes. Column names follow historical naming to be compatible with published databases. */
    @ColumnInfo(name = "balanceRefreshInterval")
    val dashboardRefreshInterval: Int = 5,
    /**
     * DEPRECATED: UA override columns replaced by [customHeaders]. Fields retained for compatibility with older databases -
     * The physical columns added by migration 40 cannot be deleted (SQLite 3.18 does not have DROP COLUMN), and the missing column of the entity will cause Room
     * The migrated schema verification failed (column sets are compared exactly, and if there is one more column, it will collapse).
     */
    val userAgent: String = "",
    /** Custom request header (JSON-encoded Map<Header name, value>, empty is ""), completely overriding the default header with the same name. * /
    val customHeaders: String = "",
    /** Provider list sorting number, the smaller it is, the higher it is; max+1 is assigned when creating a new one. */
    val sortOrder: Int = 0,
    /** Configure proxy for this provider individually (follow global proxy settings when turned off). */
    val proxyEnabled: Boolean = false,
    val proxyType: String = "HTTP",
    val proxyHost: String = "",
    val proxyPort: Int = 0,
    val proxyUsername: String = "",
    val proxyPassword: String = "",
    /** Custom panel (DIY) script parameters (JSON-encoded Map<String, String>, empty is ""). */
    val scriptParams: String = ""
)
