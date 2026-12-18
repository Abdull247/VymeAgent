package vyme.ai.agent.feature.settings.domain.model

data class AIProviderConfig(
    val id: String,
    val name: String,
    val type: ProviderType,
    val apiKey: String,
    /** Multi-Key mode switch: When turned on, it is used in rotation from [apiKeys], and when turned off, only [apiKey] is used. */
    val multiKeyEnabled: Boolean = false,
    /** Candidate Keys in multi-key mode (prioritized in list order, each with its own scheduling weight). */
    val apiKeys: List<ProviderKey> = emptyList(),
    /** Multiple Key retrieval strategy: sequential (cut before failure) or polling (new sessions start in turn). */
    val keyRotationStrategy: KeyRotationStrategy = KeyRotationStrategy.SEQUENTIAL,
    /** Deprecated: The early threshold of "cutting only after continuous failures reach the threshold". Hitting [keySwitchStatusCodes] now switches immediately, retaining legacy database columns only for compatibility. */
    val keyFailoverThreshold: Int = 2,
    /** How many minutes will it take for the removed Key to cool down before being re-incorporated into the candidate; 0 means no cooling. */
    val keyCooldownMinutes: Int = 5,
    /** The HTTP status code that triggers automatic multi-key switching when hit; falls back to [DEFAULT_KEY_SWITCH_STATUS_CODES] when left blank. */
    val keySwitchStatusCodes: List<Int> = emptyList(),
    val baseUrl: String,
    val defaultModel: String,
    /** List of available models that this provider has added (pulled or added manually). */
    val models: List<String> = emptyList(),
    /** The currently selected model; when empty, it will fall back to defaultModel. */
    val selectedModel: String = defaultModel,
    val isEnabled: Boolean = true,
    val useFullUrl: Boolean = false,
    val useResponseApi: Boolean = false,
    /** Anthropic explicit cache breakpoint (cache_control). Only the ANTHROPIC type takes effect and is enabled by default. */
    val anthropicCacheBreakpoints: Boolean = true,
    /** Chat Completion path sends prompt_cache_key (shard routing). Only the OPENAI type takes effect and is turned off by default. */
    val openaiChatCacheKey: Boolean = false,
    /** Custom panel script path (located at ~/.vyme/scripts/, or absolute path/custom command). */
    val dashboardScriptPath: String = "",
    /** Customize the panel automatic refresh interval (minutes), 0 means only entering/manual refresh, supports 1, 3, 5, 10, etc. Default is 5 minutes. */
    val dashboardRefreshInterval: Int = 5,
    /**
     * Custom request header (Header name -> value), completely overriding the default header with the same name for all requests from this provider.
     * value supports placeholders `{{SESSION_ID}}` (session id) and `{{API_KEY}}` (the actual Key used this time).
     * is replaced by the provider adapter and written out before sending the request.
     */
    val customHeaders: Map<String, String> = emptyMap(),
    /** Provider list sorting number, the smaller it is, the higher it is; -1 means it is not allocated (max+1 is used to sort to the end when saving). */
    val sortOrder: Int = -1,
    /** Configure proxy for this provider individually (follow global proxy settings when turned off). */
    val proxyEnabled: Boolean = false,
    val proxyType: ProxyType = ProxyType.HTTP,
    val proxyHost: String = "",
    val proxyPort: Int = 0,
    val proxyUsername: String = "",
    val proxyPassword: String = "",
    /**
     * Custom panel (DIY) script parameters (Key-Value).
     * Injected as additional environment variable `VYME_KEY_<KEY>` when executing panel script,
     * values support reference provider configuration placeholders, such as `{{PROVIDER_API_KEY}}`, `{{BASE_URL}}`.
     */
    val scriptParams: Map<String, String> = emptyMap()
) {
    /** Actual effective model: selectedModel first, followed by defaultModel. */
    val effectiveModel: String
        get() = selectedModel.ifBlank { defaultModel }

    /**
     * Actual available Key list. Use [apiKeys] when the multi-Key mode is enabled and the list is not empty, otherwise the single [apiKey] will be returned.
     * Make "switch off" and "open but not filled in" fall into the existing single Key behavior.
     */
    val effectiveApiKeys: List<ProviderKey>
        get() = if (multiKeyEnabled && apiKeys.any { it.value.isNotBlank() }) {
            apiKeys.filter { it.value.isNotBlank() }
        } else {
            listOf(ProviderKey(apiKey)).filter { it.value.isNotBlank() }
        }

    /** Whether at least one available Key has been configured. */
    val hasUsableApiKey: Boolean get() = effectiveApiKeys.isNotEmpty()

    /** Actual switching status code: Leave blank to fall back to the default set. */
    val effectiveKeySwitchStatusCodes: Set<Int>
        get() = keySwitchStatusCodes.filter { it in 100..599 }.toSet()
            .ifEmpty { DEFAULT_KEY_SWITCH_STATUS_CODES }

    /** Use the first available Key for requests without session context such as pulling model lists/connectivity tests. */
    val firstUsableApiKey: String get() = effectiveApiKeys.firstOrNull()?.value ?: ""
}

/**
 * A candidate Key in multi-Key mode: value + scheduling weight.
 *
 * [weight] Participate in polling scheduling: the larger the weight, the more new sessions will be assigned; ≤ 0 means that the Key will not participate in scheduling (reserved but not selected).
 */
data class ProviderKey(
    val value: String,
    val weight: Int = DEFAULT_KEY_WEIGHT
)

/** Default value and upper limit of scheduling weight. */
const val DEFAULT_KEY_WEIGHT: Int = 1
const val MAX_KEY_WEIGHT: Int = 1_000_000

/** Fields that never contain blanks (API Key / URL / Proxy Host): remove all the blanks in between. */
private fun String.stripAllWhitespace(): String = filterNot { it.isWhitespace() }

/** Fields that allow internal spaces (name/model name/UA/path/agent account): remove newlines and tabs, and then trim the beginning and end. */
private fun String.stripLineBreaks(): String =
    filterNot { it == '\n' || it == '\r' || it == '\t' }.trim()

/**
 * Clean hand-filled/pasted provider configuration. When pasting the API Key, always include line breaks or leading and trailing spaces, and directly spell it into Authorization. The
 * header will be rejected by OkHttp (Unexpected char 0x0a in Authorization value); if baseUrl/proxy host is blank,
 * Spell out illegal URL. The writing and reading sides are cleaned once each, and the existing dirty data can be restored and available without migration.
 */
fun AIProviderConfig.sanitized(): AIProviderConfig = copy(
    name = name.stripLineBreaks(),
    apiKey = apiKey.stripAllWhitespace(),
    apiKeys = apiKeys
        .map { it.copy(value = it.value.stripAllWhitespace(), weight = it.weight.coerceIn(0, MAX_KEY_WEIGHT)) }
        .filter { it.value.isNotEmpty() }
        .distinctBy { it.value },
    keySwitchStatusCodes = keySwitchStatusCodes.filter { it in 100..599 }.distinct(),
    baseUrl = baseUrl.stripAllWhitespace(),
    defaultModel = defaultModel.stripLineBreaks(),
    models = models.map { it.stripLineBreaks() }.filter { it.isNotEmpty() }.distinct(),
    selectedModel = selectedModel.stripLineBreaks(),
    dashboardScriptPath = dashboardScriptPath.stripLineBreaks(),
    customHeaders = customHeaders
        .mapKeys { (k, _) -> k.trim() }
        .mapValues { (_, v) -> v.stripLineBreaks() }
        .filterKeys { it.isNotEmpty() },
    proxyHost = proxyHost.stripAllWhitespace(),
    proxyUsername = proxyUsername.stripLineBreaks(),
    proxyPassword = proxyPassword.stripLineBreaks(),
    scriptParams = scriptParams
        .mapKeys { (k, _) -> k.trim() }
        .mapValues { (_, v) -> v.stripLineBreaks() }
        .filterKeys { it.isNotEmpty() }
)

enum class ProviderType {
    OPENAI, ANTHROPIC, GEMINI
}

/** Default HTTP status codes that trigger automatic switching of multiple keys: authentication (401), billing/limit (402), permissions (403), and current limiting (429). */
val DEFAULT_KEY_SWITCH_STATUS_CODES: Set<Int> = setOf(401, 402, 403, 429)

enum class KeyRotationStrategy {
    /** Sequence: Always use the first uncooled Key, and only move forward if consecutive failures reach the threshold. */
    SEQUENTIAL,

    /** Polling: New sessions are assigned a starting Key in turn; the same Key is still stuck within the same session to keep the server prompt cache. */
    ROUND_ROBIN
}

fun defaultProviderApiPath(type: ProviderType): String = when (type) {
    ProviderType.ANTHROPIC -> "v1/messages"
    ProviderType.GEMINI -> "v1beta"
    else -> "v1/chat/completions"
}
