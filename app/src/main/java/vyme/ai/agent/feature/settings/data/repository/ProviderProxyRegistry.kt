package vyme.ai.agent.feature.settings.data.repository

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.settings.domain.model.AIProviderConfig
import vyme.ai.agent.feature.settings.domain.model.ProxyType
import vyme.ai.agent.feature.settings.domain.repository.AIProviderRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Provider-level proxy entry: obtained by [ProviderProxyRegistry] by looking up the table according to the target URL. */
data class ProviderProxyEntry(
    val providerId: String,
    val type: ProxyType,
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    /** The path prefix of baseUrl (normalized: trailing slash is removed; the root path is an empty string, matching all requests from the host). */
    val basePath: String = ""
) {
    val valid: Boolean get() = host.isNotBlank() && port in 1..65535
}

/**
 * Provider-level proxy registry: Index "provider equipped with an independent proxy" according to the host + path prefix of baseUrl.
 *
 * AppProxy’s global dynamic ProxySelector first checks this table according to the target host+path every time it selects (uri)—— If
 * is hit, use the provider's proxy, otherwise fall back to the global proxy. Different paths (different URLs) on the same host
 * Providers can allocate accurately to each other; only entries with the same host+path cannot be distinguished (the one configured first will be retained and a warning log will be recorded).
 */
@Singleton
class ProviderProxyRegistry @Inject constructor(
    aiProviderRepository: AIProviderRepository
) {
    // Application-level scope: The singleton life cycle is consistent with the App process (it dies when the process exits), without external cancellation.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** host(lowercase) → The list of proxy entries under this host; if there is no configuration, it will be an empty map. */
    @Volatile
    private var byHost: Map<String, List<ProviderProxyEntry>> = emptyMap()

    init {
        scope.launch {
            aiProviderRepository.getAllProviders().collectLatest { providers ->
                val entries = providers
                    .filter { it.proxyEnabled && it.proxyHost.isNotBlank() && it.proxyPort in 1..65535 }
                    .mapNotNull { entry ->
                        providerHostAndPath(entry.baseUrl)?.let { (host, path) -> host to entry.toEntry(path) }
                    }
                // Multiple providers with the same host+path are indistinguishable at the proxy layer: the one configured first is retained and logged.
                entries.groupBy { it.first }.filter { it.value.size > 1 }.forEach { (key, pairs) ->
                    FileLogger.w(
                        TAG,
                        "Multiple providers share $key, proxy configuration conflicts, only the first configuration takes effect: \${pairs.joinToString { p -> p.second.providerId }}"
                    )
                }
                byHost = entries.groupBy({ it.first }, { it.second })
                FileLogger.d(TAG, "Provider proxy table refreshed: ${byHost.size} hosts ${entries.size} items")
            }
        }
    }

    /**
     * Search by host + path prefix of the target URL. Path matching rules: Entry basePath is empty (root path,
     * matches all requests from this host), the request path is equal to basePath, or the request path starts with basePath + "/".
     * For multiple hits, the one with the longest basePath will be selected (the most specific one will be given priority); for duplicate entries with the same length, the one with the earliest configuration will be selected.
     */
    fun findByUrl(host: String, path: String?): ProviderProxyEntry? {
        val candidates = byHost[host.lowercase()] ?: return null
        val reqPath = path?.takeIf { it.isNotBlank() } ?: "/"
        val matched = candidates.filter { e ->
            val base = e.basePath
            base.isEmpty() || reqPath == base || reqPath.startsWith("$base/")
        }
        if (matched.size <= 1) return matched.firstOrNull()
        return matched.maxByOrNull { it.basePath.length }
    }

    /** Lookup by proxy server address (not target host): SOCKS5 handshake authentication matches credentials by proxy used for the connection. */
    fun findByProxyHost(proxyHost: String): ProviderProxyEntry? =
        byHost.values.flatten().firstOrNull { it.host.equals(proxyHost, ignoreCase = true) && it.username.isNotBlank() }

    private fun AIProviderConfig.toEntry(basePath: String) = ProviderProxyEntry(
        providerId = id,
        type = proxyType,
        host = proxyHost,
        port = proxyPort,
        username = proxyUsername,
        password = proxyPassword,
        basePath = basePath
    )

    private fun providerHostAndPath(baseUrl: String): Pair<String, String>? =
        runCatching {
            val uri = java.net.URI(baseUrl.trim())
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val path = uri.path?.trimEnd('/') ?: ""
            host to path
        }.getOrNull()

    private companion object {
        const val TAG = "ProviderProxyRegistry"
    }
}
