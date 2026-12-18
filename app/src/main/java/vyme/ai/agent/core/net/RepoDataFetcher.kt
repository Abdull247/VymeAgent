package vyme.ai.agent.core.net

import android.content.Context
import vyme.ai.agent.core.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Warehouse remote data pulling common components:
 * Specifically pulls JSON/text static data (such as supplier presets, model lists, etc.) from this warehouse (or branch/Tag).
 *
 * Node scheduling and high availability strategy:
 * 1. Prioritize the use of public acceleration nodes such as Fastly CDN / jsDelivr (domestic direct access is fast and does not require circumvention);
 * 2. Downgrade to other CDN mirrors in sequence;
 * 3. Finally, the fallback is directly connected to the GitHub raw source station;
 * 4. Built-in local disk persistence cache (TTL) and lightweight ETag / If-None-Match conditional request (to prevent mindless repeated downloads);
 * 5. Gracefully roll back local disk cache or built-in assets when the network is completely down.
 */
class RepoDataFetcher(
    private val context: Context,
    private val owner: String = DEFAULT_OWNER,
    private val repo: String = DEFAULT_REPO,
    private val branch: String = DEFAULT_BRANCH,
    private val defaultMaxAgeMs: Long = DEFAULT_CACHE_MAX_AGE_MS,
    private val client: OkHttpClient = DEFAULT_CLIENT
) {

    /**
     * Pull results of a single data file
     */
    sealed class FetchResult {
        /** Successfully pulled from the network or 304 hit valid cache */
        data class Success(val content: String, val fromCache: Boolean) : FetchResult()
        /** The network request failed but the local disk cache was successfully read. */
        data class FallbackDiskCache(val content: String, val error: Throwable) : FetchResult()
        /** Complete failure (no local cache available) */
        data class Failure(val error: Throwable) : FetchResult()
    }

    /**
     * Obtain data: If the local cache has not expired, use it directly; if it has expired, test the activity and pull it according to the node priority, supporting 304 and disk dumping.
     *
     * @param pathInRepo relative path to the warehouse, such as "data/providers.json"
     * @param maxAgeMs cache validity period (milliseconds), if not passed, the [defaultMaxAgeMs] set by the construction method will be used; if 0L is passed, the local validity period check will be skipped and network reconciliation will be forced
     */
    suspend fun fetch(
        pathInRepo: String,
        maxAgeMs: Long = defaultMaxAgeMs
    ): FetchResult = withContext(Dispatchers.IO) {
        val cleanPath = pathInRepo.trim().removePrefix("/")
        val cacheFile = getCacheFile(cleanPath)
        val etagFile = getEtagFile(cleanPath)

        val now = System.currentTimeMillis()
        val cachedContent = if (cacheFile.isFile) runCatching { cacheFile.readText(Charsets.UTF_8) }.getOrNull() else null
        val isCacheFresh = cachedContent != null && (now - cacheFile.lastModified() < maxAgeMs)

        // 1. The local cache is still within the validity period, return directly
        if (isCacheFresh) {
            return@withContext FetchResult.Success(cachedContent!!, fromCache = true)
        }

        val cachedEtag = if (etagFile.isFile) runCatching { etagFile.readText(Charsets.UTF_8).trim() }.getOrNull() else null
        val candidateUrls = buildCandidateUrls(cleanPath)

        var lastError: Throwable? = null

        // 2. Traverse the candidate nodes in sequence
        for (url in candidateUrls) {
            try {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", "vyme-android")
                    .get()

                if (!cachedEtag.isNullOrBlank()) {
                    reqBuilder.header("If-None-Match", cachedEtag)
                }

                client.newCall(reqBuilder.build()).execute().use { response ->
                    when {
                        // 304 Unmodified: The original cache is still valid. Return directly after updating the file modification time.
                        response.code == 304 && cachedContent != null -> {
                            cacheFile.setLastModified(now)
                            return@withContext FetchResult.Success(cachedContent, fromCache = true)
                        }

                        response.isSuccessful -> {
                            val body = response.body?.string().orEmpty()
                            if (body.isNotBlank()) {
                                // Write to disk cache
                                runCatching {
                                    cacheFile.parentFile?.mkdirs()
                                    cacheFile.writeText(body, Charsets.UTF_8)
                                    val newEtag = response.header("ETag")
                                    if (!newEtag.isNullOrBlank()) {
                                        etagFile.writeText(newEtag.trim(), Charsets.UTF_8)
                                    } else {
                                        etagFile.delete()
                                    }
                                }
                                return@withContext FetchResult.Success(body, fromCache = false)
                            }
                        }

                        else -> {
                            val errCode = response.code
                            FileLogger.d(TAG, "Node request failed url=$url code=$errCode")
                        }
                    }
                }
            } catch (e: Throwable) {
                lastError = e
                FileLogger.d(TAG, "Node connection abnormality url=$url: ${e.message}")
            }
        }

        // 3. When all nodes are unavailable: If there is an old cache on the disk, downgrade to use the old cache
        if (cachedContent != null) {
            FileLogger.w(TAG, "Failed to pull all network nodes, downgraded to use the old disk cache: $cleanPath", lastError)
            return@withContext FetchResult.FallbackDiskCache(
                cachedContent,
                lastError ?: IllegalStateException("All remote endpoints failed")
            )
        }

        // 4. Complete failure
        FetchResult.Failure(lastError ?: IllegalStateException("Failed to fetch $cleanPath from all sources"))
    }

    /**
     * Generate candidate node URL list:
     * 1. jsDelivr (Fastly CDN acceleration)
     * 2. jsDelivr (Universal CDN)
     * 3. raw.githubusercontent.com (GitHub official direct link)
     */
    fun buildCandidateUrls(path: String): List<String> = listOf(
        // Fastly accelerated jsDelivr node
        "https://fastly.jsdelivr.net/gh/$owner/$repo@$branch/$path",
        // Universal CDN Mirror
        "https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$path",
        // jsDelivr GCore Node
        "https://gcore.jsdelivr.net/gh/$owner/$repo@$branch/$path",
        // GitHub origin site in full
        "https://raw.githubusercontent.com/$owner/$repo/$branch/$path"
    )

    /**
     * Read the disk cache synchronously (without sending to the network): return text if it exists, otherwise null.
     * Allows "pure read-only links" to reuse the unified cache directory to avoid the caller from hard-coding the cache path.
     */
    fun readLocalCache(pathInRepo: String): String? {
        val file = getCacheFile(pathInRepo.trim().removePrefix("/"))
        return if (file.isFile) runCatching { file.readText(Charsets.UTF_8) }.getOrNull() else null
    }

    fun clearCache(pathInRepo: String? = null) {
        val dir = File(context.filesDir, CACHE_DIR_NAME)
        if (!dir.exists()) return
        if (pathInRepo == null) {
            dir.deleteRecursively()
        } else {
            val cleanPath = pathInRepo.trim().removePrefix("/")
            getCacheFile(cleanPath).delete()
            getEtagFile(cleanPath).delete()
        }
    }

    private fun getCacheFile(path: String): File {
        val safeName = path.replace('/', '_')
        return File(File(context.filesDir, CACHE_DIR_NAME), safeName)
    }

    private fun getEtagFile(path: String): File {
        val safeName = path.replace('/', '_') + ".etag"
        return File(File(context.filesDir, CACHE_DIR_NAME), safeName)
    }

    companion object {
        private const val TAG = "RepoDataFetcher"
        private const val CACHE_DIR_NAME = "repo_data_cache"

        const val DEFAULT_OWNER = "Abdull247"
        const val DEFAULT_REPO = "VymeAgent"
        const val DEFAULT_BRANCH = "main"

        /** Default cache 12 hours */
        const val DEFAULT_CACHE_MAX_AGE_MS = 12 * 60 * 60 * 1000L

        val DEFAULT_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .proxyAuthenticator(AppProxy.okHttpAuthenticator)
                .build()
        }
    }
}
