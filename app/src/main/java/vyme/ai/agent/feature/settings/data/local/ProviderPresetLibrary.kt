package vyme.ai.agent.feature.settings.data.local

import android.content.Context
import vyme.ai.agent.core.net.RepoDataFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Display default for built-in/dynamic providers: including name/type/baseUrl and recommendation and promotion extended attributes. */
@Serializable
data class ProviderPreset(
    val id: String,
    val name: String,
    /** Protocol type: OPENAI / ANTHROPIC / GEMINI. */
    val type: String,
    /** Base URL, automatically filled in after selection, can be modified on the edit page. */
    val baseUrl: String,
    /** List of associated model ids (optional, selected to be imported as available model). */
    val models: List<String> = emptyList(),
    /** Do you recommend/pin it to the top? */
    val isRecommended: Boolean = false,
    /** Logo/label copy (such as "Recommended", "Sponsored") */
    val badge: String? = null,
    /** Supplier’s official website or promotional registration link */
    val websiteUrl: String? = null,
    /** Feature/Benefit tag list (such as ["Register to get 10 yuan"]) */
    val tags: List<String> = emptyList()
)

/**
 * Official and custom provider default libraries:
 * adopts dual-track mechanism:
 * 1. When starting, the background asynchronous preheating pull ([refreshFromNetworkIfStale]), writing to the disk and updating the memory [cached];
 * 2. Any UI reading ([loadOfficial]) is synchronously read from "Memory -> Disk downloaded files -> Built-in assets".
 *    Never initiate a network request and return directly in milliseconds.
 */
object ProviderPresetLibrary {
    const val PROVIDERS_ASSET_FILE_NAME = "providers.json"
    const val REMOTE_PROVIDERS_PATH = "data/providers.json"

    private val json = Json { ignoreUnknownKeys = true }

    /** Built-in default pinned at the top of the add-provider menu (no logo yet). Fill baseUrl in. */
    val ERROR404_APIS = ProviderPreset(
        id = "error404apis",
        name = "Error404Apis",
        type = "OPENAI",
        baseUrl = "https://error404apis.pages.dev/api/v1",
        isRecommended = true
    )

    @Volatile
    private var cached: List<ProviderPreset>? = null

    @Volatile
    private var refreshAttemptedThisProcess = false

    /**
     * Can only be called asynchronously in the background coroutine during the App startup phase (AIEditorApp):
     * Use RepoDataFetcher to test and pull the latest configuration and persist it. Failure is completely silent.
     */
    suspend fun refreshFromNetworkIfStale(context: Context) = withContext(Dispatchers.IO) {
        if (refreshAttemptedThisProcess) return@withContext
        refreshAttemptedThisProcess = true

        val fetcher = RepoDataFetcher(context)
        val remoteResult = runCatching { fetcher.fetch(REMOTE_PROVIDERS_PATH) }.getOrNull()
        val remoteContent = when (remoteResult) {
            is RepoDataFetcher.FetchResult.Success -> remoteResult.content
            is RepoDataFetcher.FetchResult.FallbackDiskCache -> remoteResult.content
            else -> null
        }

        if (!remoteContent.isNullOrBlank()) {
            val parsedRemote = runCatching {
                json.decodeFromString<List<ProviderPreset>>(remoteContent)
            }.getOrNull()
            if (!parsedRemote.isNullOrEmpty()) {
                val sorted = parsedRemote.sortedWith(
                    compareByDescending<ProviderPreset> { it.isRecommended }
                        .thenBy { it.name.lowercase() }
                )
                cached = sorted
            }
        }
    }

    /**
     * UI dedicated fast sync reading:
     * Sequence: memory cache -> disk download file -> assets built-in file.
     * Pure local IO, absolutely no network requests are sent, and the response is within seconds.
     */
    fun loadOfficial(context: Context): List<ProviderPreset> {
        cached?.let { return it }

        // 1. Try to read the local disk cache file directly (written by RepoDataFetcher)
        val diskContent = RepoDataFetcher(context).readLocalCache(REMOTE_PROVIDERS_PATH)
        if (!diskContent.isNullOrBlank()) {
            val parsed = runCatching {
                json.decodeFromString<List<ProviderPreset>>(diskContent)
            }.getOrNull()
            if (!parsed.isNullOrEmpty()) {
                val sorted = parsed.sortedWith(
                    compareByDescending<ProviderPreset> { it.isRecommended }
                        .thenBy { it.name.lowercase() }
                )
                cached = sorted
                return sorted
            }
        }

        // 2. Fully read the built-in assets (must exist and must be returned instantly)
        val fallback = loadFromAssets(context)
        cached = fallback
        return fallback
    }

    private fun loadFromAssets(context: Context): List<ProviderPreset> = runCatching {
        val text = context.assets.open(PROVIDERS_ASSET_FILE_NAME).bufferedReader().use { it.readText() }
        val list = json.decodeFromString<List<ProviderPreset>>(text)
        list.sortedWith(
            compareByDescending<ProviderPreset> { it.isRecommended }
                .thenBy { it.name.lowercase() }
        )
    }.getOrDefault(emptyList())
}
