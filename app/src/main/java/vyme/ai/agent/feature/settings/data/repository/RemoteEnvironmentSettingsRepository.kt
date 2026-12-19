package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import vyme.ai.agent.core.security.KeystoreCipher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.remoteEnvironmentDataStore by preferencesDataStore(
    name = "remote_environment_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

data class InstaboxConfig(
    val enabled: Boolean = false,
    val apiKey: String = "",
    val apiUrl: String = InstaboxConfig.DEFAULT_API_URL,
    val template: String = InstaboxConfig.DEFAULT_TEMPLATE,
    val machineId: String = ""
) {
    companion object {
        const val DEFAULT_API_URL = "https://api.instabox.sh"
        const val DEFAULT_TEMPLATE = "agent-browser"
        const val DEFAULT_HOME = "/data/home"
    }

    val isReady: Boolean get() = enabled && apiKey.isNotBlank()
}

/** E2B cloud sandbox: sandbox management on [apiUrl] plus command execution through envd. */
data class E2bConfig(
    val enabled: Boolean = false,
    val apiKey: String = "",
    val apiUrl: String = E2bConfig.DEFAULT_API_URL,
    val template: String = E2bConfig.DEFAULT_TEMPLATE,
    val timeoutSec: Int = E2bConfig.DEFAULT_TIMEOUT_SEC,
    /** Sandbox created by the agent for this session group; empty means none yet. */
    val sandboxId: String = ""
) {
    companion object {
        const val DEFAULT_API_URL = "https://api.e2b.app"
        const val DEFAULT_TEMPLATE = "base"
        const val DEFAULT_TIMEOUT_SEC = 300
    }

    val isReady: Boolean get() = enabled && apiKey.isNotBlank()
}

@Singleton
class RemoteEnvironmentSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val INSTABOX_ENABLED = booleanPreferencesKey("instabox_enabled")
        val INSTABOX_API_KEY = stringPreferencesKey("instabox_api_key")
        val INSTABOX_API_URL = stringPreferencesKey("instabox_api_url")
        val INSTABOX_TEMPLATE = stringPreferencesKey("instabox_template")
        val INSTABOX_MACHINE_ID = stringPreferencesKey("instabox_machine_id")
        val E2B_ENABLED = booleanPreferencesKey("e2b_enabled")
        val E2B_API_KEY = stringPreferencesKey("e2b_api_key")
        val E2B_API_URL = stringPreferencesKey("e2b_api_url")
        val E2B_TEMPLATE = stringPreferencesKey("e2b_template")
        val E2B_TIMEOUT = intPreferencesKey("e2b_timeout")
        val E2B_SANDBOX_ID = stringPreferencesKey("e2b_sandbox_id")
    }

    val instaboxConfigFlow: Flow<InstaboxConfig> = context.remoteEnvironmentDataStore.data.map { prefs ->
        InstaboxConfig(
            enabled = prefs[INSTABOX_ENABLED] == true,
            apiKey = prefs[INSTABOX_API_KEY]?.let { KeystoreCipher.decryptString(it) }.orEmpty(),
            apiUrl = prefs[INSTABOX_API_URL]?.takeIf { it.isNotBlank() } ?: InstaboxConfig.DEFAULT_API_URL,
            template = prefs[INSTABOX_TEMPLATE]?.takeIf { it.isNotBlank() } ?: InstaboxConfig.DEFAULT_TEMPLATE,
            machineId = prefs[INSTABOX_MACHINE_ID].orEmpty()
        )
    }

    suspend fun getInstaboxConfig(): InstaboxConfig = instaboxConfigFlow.first()

    suspend fun saveInstaboxConfig(config: InstaboxConfig) {
        context.remoteEnvironmentDataStore.edit { prefs ->
            prefs[INSTABOX_ENABLED] = config.enabled
            prefs[INSTABOX_API_KEY] = KeystoreCipher.encryptString(config.apiKey.trim())
            prefs[INSTABOX_API_URL] = config.apiUrl.trim().ifBlank { InstaboxConfig.DEFAULT_API_URL }
            prefs[INSTABOX_TEMPLATE] = config.template.trim().ifBlank { InstaboxConfig.DEFAULT_TEMPLATE }
            prefs[INSTABOX_MACHINE_ID] = config.machineId.trim()
        }
    }

    suspend fun setPinnedMachineId(machineId: String) {
        context.remoteEnvironmentDataStore.edit { it[INSTABOX_MACHINE_ID] = machineId.trim() }
    }

    val e2bConfigFlow: Flow<E2bConfig> = context.remoteEnvironmentDataStore.data.map { prefs ->
        E2bConfig(
            enabled = prefs[E2B_ENABLED] == true,
            apiKey = prefs[E2B_API_KEY]?.let { KeystoreCipher.decryptString(it) }.orEmpty(),
            apiUrl = prefs[E2B_API_URL]?.takeIf { it.isNotBlank() } ?: E2bConfig.DEFAULT_API_URL,
            template = prefs[E2B_TEMPLATE]?.takeIf { it.isNotBlank() } ?: E2bConfig.DEFAULT_TEMPLATE,
            timeoutSec = prefs[E2B_TIMEOUT]?.takeIf { it > 0 } ?: E2bConfig.DEFAULT_TIMEOUT_SEC,
            sandboxId = prefs[E2B_SANDBOX_ID].orEmpty()
        )
    }

    suspend fun getE2bConfig(): E2bConfig = e2bConfigFlow.first()

    suspend fun saveE2bConfig(config: E2bConfig) {
        context.remoteEnvironmentDataStore.edit { prefs ->
            prefs[E2B_ENABLED] = config.enabled
            prefs[E2B_API_KEY] = KeystoreCipher.encryptString(config.apiKey.trim())
            prefs[E2B_API_URL] = config.apiUrl.trim().ifBlank { E2bConfig.DEFAULT_API_URL }
            prefs[E2B_TEMPLATE] = config.template.trim().ifBlank { E2bConfig.DEFAULT_TEMPLATE }
            prefs[E2B_TIMEOUT] = config.timeoutSec.coerceIn(30, 3600)
        }
    }

    suspend fun setE2bSandboxId(sandboxId: String) {
        context.remoteEnvironmentDataStore.edit { it[E2B_SANDBOX_ID] = sandboxId.trim() }
    }
}
