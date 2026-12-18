package vyme.ai.agent.core.net

import android.content.Context
import vyme.ai.agent.feature.settings.data.repository.DEFAULT_NO_PROXY
import vyme.ai.agent.feature.settings.data.repository.ProviderProxyEntry
import vyme.ai.agent.feature.settings.data.repository.ProviderProxyRegistry
import vyme.ai.agent.feature.settings.data.repository.ProxyConfig
import vyme.ai.agent.feature.settings.data.repository.ProxySettingsRepository
import vyme.ai.agent.feature.settings.domain.model.ProxyType
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Route
import java.io.IOException
import java.net.Authenticator.RequestorType
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URLEncoder

/**
 * Global HTTP proxy access point (stateless singleton, the latest value of SharedPreferences is read every time, and the changed settings will take effect on new connections).
 *
 * Access method:
 * - [applyGlobal] is called in Application.attachBaseContext (before any Hilt injection): put dynamic
 *   [selector] Set as JVM global default. Capture this reference when OkHttpClient is built, HttpURLConnection every time
 *   Check the global selector when opening a connection. Both call select() in real time to read the latest configuration without rebuilding the client.
 * - OkHttp’s proxy authentication method [okHttpAuthenticator] (must be explicitly mounted when building OkHttpClient, OkHttp
 *   does not respond to 407 challenges by default); the authentication of HttpURLConnection uses the global java.net.Authenticator
 *   (set together with [applyGlobal]).
 * - In-container commands (curl/git/npm/pip, etc.) are injected into HTTP_PROXY/HTTPS_PROXY/ALL_PROXY via [proxyEnv]
 *   Environment variables are superimposed into the container process environment by LinuxContainerEngine.
 */
object AppProxy {

    @Volatile
    private var appContext: Context? = null

    /** Provider-level proxy registry (registered after DI injection): dispatch provider-specific proxies by target host. */
    @Volatile
    private var providerRegistry: ProviderProxyRegistry? = null

    /** Called in Application.attachBaseContext (earlier than when OkHttpClient was first built). */
    fun applyGlobal(context: Context) {
        // attachBaseContext phase getApplicationContext() may be null (Application is not yet complete
        // Binding), at this time directly use the incoming base (Application itself is a legal Context) - otherwise the follow-up
        // config() cannot read the proxy settings, and all requests are directly connected silently (shown as the proxy in the container takes effect but not on the App side).
        appContext = context.applicationContext ?: context
        ProxySelector.setDefault(selector)
        java.net.Authenticator.setDefault(httpUrlConnectionAuthenticator)
    }

    /** is registered by the DI layer after starting the assembly (AIEditorApp.onCreate), after which the selector dispatches the provider agent by host. */
    fun registerProviderProxyRegistry(registry: ProviderProxyRegistry) {
        providerRegistry = registry
    }

    private fun config(): ProxyConfig {
        val ctx = appContext ?: return ProxyConfig()
        return ProxySettingsRepository.readConfig(ctx)
    }

    /** The proxy selected by a certain select (provider level takes precedence over global) and the corresponding credentials. */
    private data class SelectedProxy(
        val type: ProxyType, val host: String, val port: Int,
        val username: String, val password: String
    )

    /** Dispatched by target host + path: provider-level proxy takes precedence (the one with the most specific path prefix wins), otherwise global proxy; returns null if not available. */
    private fun selectProxy(host: String, path: String?): SelectedProxy? {
        providerRegistry?.findByUrl(host, path)?.takeIf { it.valid }?.let { e ->
            return SelectedProxy(e.type, e.host, e.port, e.username, e.password)
        }
        val cfg = config()
        if (!cfg.enabled || !cfg.valid) return null
        return SelectedProxy(cfg.type, cfg.host, cfg.port, cfg.username, cfg.password)
    }

    private fun proxyOf(sel: SelectedProxy): Proxy {
        val type = when (sel.type) {
            ProxyType.HTTP -> Proxy.Type.HTTP
            ProxyType.SOCKS5 -> Proxy.Type.SOCKS
        }
        return Proxy(type, InetSocketAddress(sel.host, sel.port))
    }

    /**
     * Dynamic ProxySelector: Read the latest configuration each time select() is used.
     * Dispatching by target host: If the provider-level proxy is hit, use the provider configuration, otherwise use the global configuration;
     * Not enabled/configured incomplete/returns direct connection when NO_PROXY is hit.
     */
    val selector: ProxySelector = object : ProxySelector() {
        override fun select(uri: URI): List<Proxy> {
            val cfg = config()
            val host = uri.host ?: return listOf(Proxy.NO_PROXY)
            if (isNoProxy(host, uri.port, cfg.noProxy)) return listOf(Proxy.NO_PROXY)
            val sel = selectProxy(host, uri.path) ?: return listOf(Proxy.NO_PROXY)
            return listOf(proxyOf(sel))
        }

        override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
    }

    /** Provided for mounting when OkHttpClient is built: the proxy responds to Basic authentication when returning 407, and distributes credentials according to the target host (provider takes precedence). */
    val okHttpAuthenticator: Authenticator = object : Authenticator {
        override fun authenticate(route: Route?, response: okhttp3.Response): okhttp3.Request? {
            if (response.code != 407) return null
            val url = response.request.url
            providerRegistry?.findByUrl(url.host, url.encodedPath)?.takeIf { it.username.isNotBlank() }?.let { e ->
                return response.request.newBuilder()
                    .header("Proxy-Authorization", Credentials.basic(e.username, e.password))
                    .build()
            }
            val cfg = config()
            if (!cfg.enabled || cfg.username.isBlank()) return null
            return response.request.newBuilder()
                .header("Proxy-Authorization", Credentials.basic(cfg.username, cfg.password))
                .build()
        }
    }

    /** Global java.net.Authenticator: The proxy authentication at the java.net layer goes here (407, HttpURLConnection
     *  and all SOCKS5 handshakes over `Socket(proxy)` - including OkHttp's SOCKS connections).
     *
     *  Android's SocksSocketImpl (unlike OpenJDK) does not read java.net.socks.username/password
     *  System properties, SOCKS5 username/password authentication only uses this callback, and the call is without RequestorType
     *  The six-parameter requestPasswordAuthentication is overloaded (getRequestorType() is null), so
     *  The SOCKS5 branch cannot check requestorType, nor can it rely on the global switch (it must be able to test even if the testProxy switch is turned off).
     *  At this moment, you can get the "currently connected proxy server address" from [getRequestingHost], and match it by host accordingly
     *  provider/global configuration returns the corresponding credentials; when null is returned, Android uses user.name+empty password.
     *  Agents that force authentication must fail.
     *  HTTP: Only responds to global configuration (HttpURLConnection in the project has no caller, and defense is retained).
     */
    private val httpUrlConnectionAuthenticator: java.net.Authenticator =
        object : java.net.Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? {
                val protocol = getRequestingProtocol()?.lowercase()
                if (protocol == "socks5") {
                    val proxyHost = getRequestingHost()
                        ?: getRequestingSite()?.hostAddress
                        ?: return null
                    providerRegistry?.findByProxyHost(proxyHost)?.let { e ->
                        if (e.username.isNotBlank()) {
                            return PasswordAuthentication(e.username, e.password.toCharArray())
                        }
                    }
                    val cfg = config()
                    if (cfg.type == ProxyType.SOCKS5 && cfg.username.isNotBlank() &&
                        cfg.host.equals(proxyHost, ignoreCase = true)
                    ) {
                        return PasswordAuthentication(cfg.username, cfg.password.toCharArray())
                    }
                    return null
                }
                if (requestorType != RequestorType.PROXY) return null
                if (protocol != "http" && protocol != "https") return null
                val cfg = config()
                if (!cfg.enabled || cfg.username.isBlank()) return null
                return PasswordAuthentication(cfg.username, cfg.password.toCharArray())
            }
        }

    /** The proxy environment variable of the process in the container; when it is not enabled or the configuration is incomplete, an empty map (direct connection) is returned. */
    fun proxyEnv(context: Context): Map<String, String> {
        val cfg = ProxySettingsRepository.readConfig(context)
        if (!cfg.enabled || !cfg.valid) return emptyMap()
        val noProxy = cfg.noProxy.ifBlank { DEFAULT_NO_PROXY }
        return when (cfg.type) {
            ProxyType.HTTP -> {
                val proxyUrl = "http://${authority(cfg)}"
                mapOf(
                    "HTTP_PROXY" to proxyUrl,
                    "HTTPS_PROXY" to proxyUrl,
                    "ALL_PROXY" to proxyUrl,
                    "NO_PROXY" to noProxy
                )
            }
            ProxyType.SOCKS5 -> {
                // socks5h: Domain name resolution also uses a proxy (to prevent DNS leaks). Only set ALL_PROXY without setting
                // HTTP_PROXY/HTTPS_PROXY - otherwise curl will give priority to http/https targets
                // http_proxy direct proxy protocol failed to connect to SOCKS port.
                val proxyUrl = "socks5h://${authority(cfg)}"
                mapOf(
                    "ALL_PROXY" to proxyUrl,
                    "NO_PROXY" to noProxy
                )
            }
        }
    }

    /** The host:port part of the proxy URL; spell userinfo (percent encoding) when there is a user name. */
    private fun authority(cfg: ProxyConfig): String =
        if (cfg.username.isBlank()) {
            "${cfg.host}:${cfg.port}"
        } else {
            "${encodeUserInfo(cfg.username)}:${encodeUserInfo(cfg.password)}@${cfg.host}:${cfg.port}"
        }

    /** NO_PROXY matching: comma separated, semantics consistent with curl (container side) - `*` All direct connections;
     *  `example.com` / `.example.com` matches itself and subdomains; `*.example.com` only subdomains;
     *  `host:port` The ports need to be consistent; IPv4/IPv6 CIDR network segments (such as 10.0.0.0/8, fd00::/8) are matched by prefix;
     *  Case-insensitive; fallback to default value when configured as empty (consistent with container injection). * /
    private fun isNoProxy(host: String, port: Int, noProxy: String): Boolean {
        val list = noProxy.ifBlank { DEFAULT_NO_PROXY }
        val h = host.lowercase()
        return list.split(",").any { e ->
            val entry = e.trim().lowercase()
            when {
                entry.isEmpty() -> false
                entry == "*" -> true
                else -> {
                    val (hostPart, entryPort) = splitEntryHostPort(entry)
                    (entryPort == null || port == entryPort) && when {
                        hostPart.contains('/') -> cidrMatch(h, hostPart)
                        hostPart.startsWith("*.") -> h.endsWith("." + hostPart.removePrefix("*."))
                        else -> {
                            val hp = hostPart.removePrefix(".")
                            h == hp || h.endsWith(".$hp")
                        }
                    }
                }
            }
        }
    }

    /** Split entry’s host and optional ports: `[::1]:1080`, `example.com:8080` Split ports;
     *  Pure IPv6 literals (two or more colons) are treated as no ports to avoid mistaking `::1` for host+port. * /
    private fun splitEntryHostPort(entry: String): Pair<String, Int?> {
        if (entry.startsWith("[")) {
            val close = entry.indexOf(']')
            if (close > 0) {
                val port = entry.substring(close + 1).removePrefix(":").toIntOrNull()
                return entry.substring(1, close) to port
            }
        }
        if (entry.count { it == ':' } > 1) return entry to null
        val colon = entry.indexOf(':')
        if (colon >= 0) {
            val p = entry.substring(colon + 1).toIntOrNull()
            if (p != null) return entry.substring(0, colon) to p
        }
        return entry to null
    }

    /** CIDR prefix matching. only accepts IP literals (no DNS resolution - select() on network paths),
     *  Either side is illegal or v4/v6 mixed returns false. * /
    private fun cidrMatch(host: String, cidr: String): Boolean {
        val slash = cidr.indexOf('/')
        if (slash <= 0) return false
        val prefix = cidr.substring(slash + 1).toIntOrNull() ?: return false
        val hostBytes = parseLiteralIp(host) ?: return false
        val netBytes = parseLiteralIp(cidr.substring(0, slash)) ?: return false
        if (hostBytes.size != netBytes.size || prefix !in 0..hostBytes.size * 8) return false
        var i = prefix / 8
        while (i > 0) {
            i--
            if (hostBytes[i] != netBytes[i]) return false
        }
        val rem = prefix % 8
        if (rem == 0) return true
        val mask = (0xFF shl (8 - rem)) and 0xFF
        return (hostBytes[prefix / 8].toInt() and mask) == (netBytes[prefix / 8].toInt() and mask)
    }

    private fun parseLiteralIp(s: String): ByteArray? = try {
        val isLiteral = if (s.contains(':')) {
            s.none { !it.isDigit() && it !in "abcdefABCDEF:." }
        } else {
            val parts = s.split(".")
            parts.size == 4 && parts.all { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) }
        }
        if (isLiteral) java.net.InetAddress.getByName(s)?.address else null
    } catch (e: Exception) {
        null
    }

    /** Percent encoding of userinfo (RFC 3986 userinfo allowed subset) to prevent passwords containing characters such as @: from damaging URL parsing. */
    private fun encodeUserInfo(value: String): String {
        val sb = StringBuilder()
        for (ch in value) {
            if (ch.isLetterOrDigit() || ch in "-._~!$&'()*+,;=") {
                sb.append(ch)
            } else {
                sb.append(URLEncoder.encode(ch.toString(), "UTF-8"))
            }
        }
        return sb.toString()
    }

    // ── Proxy Connectivity Test ─────────────────────────────────────────

    /** Proxy test results. */
    data class ProxyTestResult(val ok: Boolean, val message: String)

    /** Probe URL: fixedly uses the connectivity endpoint of the Google search engine domain name (returns 204, direct connection is available in China),
     *  Tests whether the proxy actually forwards traffic. No third-party IP query service: avoid privacy leakage (export IP
     *  does not exit the local machine), and the 204 response does not rely on the text format of the detection service. * /
    private const val PROBE_URL = "https://www.google.com/generate_204"
    private const val TEST_TIMEOUT_SECONDS = 8L

    /**
     * Initiate a probe request with the given configuration (not affected by the global switch, can directly measure the current form value).
     * [probeUrl] is the test target URL, leave it blank to fall back to the default value;
     * HTTP proxy authentication goes to 407 Basic; SOCKS5 authentication is dispatched by host by global Authenticator (see above).
     */
    suspend fun testProxy(context: Context, cfg: ProxyConfig, probeUrl: String = PROBE_URL): ProxyTestResult =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (cfg.host.isBlank() || cfg.port !in 1..65535) {
                return@withContext ProxyTestResult(false, context.getString(vyme.ai.agent.R.string.proxy_test_invalid_config))
            }
            probe(context, SelectedProxy(cfg.type, cfg.host, cfg.port, cfg.username, cfg.password), probeUrl)
        }

    private suspend fun probe(context: Context, sel: SelectedProxy, probeUrl: String): ProxyTestResult {
        val client = okhttp3.OkHttpClient.Builder()
            .connectTimeout(TEST_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(TEST_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(TEST_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
            .proxy(proxyOf(sel))
            .proxyAuthenticator(okHttpAuthenticator)
            .build()
        return try {
            client.newCall(okhttp3.Request.Builder().url(probeUrl.ifBlank { PROBE_URL }).build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty().trim()
                if (resp.isSuccessful) {
                    ProxyTestResult(true, context.getString(vyme.ai.agent.R.string.proxy_test_ok, resp.code))
                } else {
                    ProxyTestResult(false, context.getString(vyme.ai.agent.R.string.proxy_test_http_error, resp.code, body.take(120)))
                }
            }
        } catch (e: Exception) {
            ProxyTestResult(false, context.getString(vyme.ai.agent.R.string.proxy_test_connect_failed, e.message ?: ""))
        }
    }
}
