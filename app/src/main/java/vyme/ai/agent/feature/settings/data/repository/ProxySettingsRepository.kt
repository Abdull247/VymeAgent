package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.core.content.edit
import vyme.ai.agent.feature.settings.domain.model.ProxyType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** List of hosts/network segments that do not use proxy by default (including intranet CIDR). Top-level constants: ProxyConfig primary constructor default value cannot reference companion members. */
const val DEFAULT_NO_PROXY = "localhost,127.0.0.1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,::1"

/** Global HTTP/SOCKS5 proxy configuration snapshot. */
data class ProxyConfig(
    val enabled: Boolean = false,
    val type: ProxyType = ProxyType.HTTP,
    val host: String = "",
    val port: Int = 0,
    val username: String = "",
    val password: String = "",
    /** List of hosts that do not use proxy (comma separated, exact match host). */
    val noProxy: String = DEFAULT_NO_PROXY
) {
    /** Whether the configuration is complete and available: the proxy will only be used when it is enabled, the host is not empty, and the port is legal. */
    val valid: Boolean
        get() = host.isNotBlank() && port in 1..65535
}

/**
 * Global proxy settings. Use SharedPreferences storage (not DataStore):
 * needs to support synchronous reading in the Application.attachBaseContext stage (see [AppProxy]),
 * There is no injection there, and it cannot wait for the asynchronous first frame.
 */
@Singleton
class ProxySettingsRepository @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(readConfig(prefs))
    val config: StateFlow<ProxyConfig> = _config.asStateFlow()

    fun setEnabled(enabled: Boolean) = update { it.copy(enabled = enabled) }
    fun setType(type: ProxyType) = update { it.copy(type = type) }
    fun setHost(host: String) = update { it.copy(host = host.trim()) }
    fun setPort(port: Int) = update { it.copy(port = port) }
    fun setUsername(username: String) = update { it.copy(username = username) }
    fun setPassword(password: String) = update { it.copy(password = password) }
    fun setNoProxy(noProxy: String) = update { it.copy(noProxy = noProxy) }

    private fun update(transform: (ProxyConfig) -> ProxyConfig) {
        val next = transform(_config.value)
        prefs.edit {
            putBoolean(KEY_ENABLED, next.enabled)
            putString(KEY_TYPE, next.type.name)
            putString(KEY_HOST, next.host)
            putInt(KEY_PORT, next.port)
            putString(KEY_USERNAME, next.username)
            putString(KEY_PASSWORD, next.password)
            putString(KEY_NO_PROXY, next.noProxy)
        }
        _config.value = next
    }

    companion object {
        const val PREFS_NAME = "proxy_settings"
        const val KEY_ENABLED = "enabled"
        const val KEY_TYPE = "type"
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
        const val KEY_USERNAME = "username"
        const val KEY_PASSWORD = "password"
        const val KEY_NO_PROXY = "no_proxy"

        /** Old version default bypass list (without CIDR network segment): Reading this value is regarded as not customized and migrated to the new default. */
        private const val LEGACY_DEFAULT_NO_PROXY = "localhost,127.0.0.1,::1"

        /** Read the current configuration synchronously for use in non-injection scenarios (such as Application.attachBaseContext). */
        fun readConfig(context: Context): ProxyConfig =
            readConfig(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        private fun readConfig(prefs: android.content.SharedPreferences): ProxyConfig = ProxyConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            type = runCatching { ProxyType.valueOf(prefs.getString(KEY_TYPE, ProxyType.HTTP.name)!!) }
                .getOrDefault(ProxyType.HTTP),
            host = prefs.getString(KEY_HOST, "") ?: "",
            port = prefs.getInt(KEY_PORT, 0),
            username = prefs.getString(KEY_USERNAME, "") ?: "",
            password = prefs.getString(KEY_PASSWORD, "") ?: "",
            // The old version default value (no intranet segment) is migrated to the new default list, allowing the input box to directly display the complete bypass address.
            noProxy = (prefs.getString(KEY_NO_PROXY, null) ?: "")
                .takeUnless { it.isBlank() || it == LEGACY_DEFAULT_NO_PROXY }
                ?: DEFAULT_NO_PROXY
        )
    }
}
