package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.agentSoundDataStore by preferencesDataStore(
    name = "agent_sound_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Persistent "agent completion sound" switch. Off by default - users need to manually turn it on on the software permissions page.
 * After it is turned on, the agent will play the system notification ringtone when each round of dialogue is completed and the app is not in the foreground. DataStore usage and
 * [KeepaliveSettingsRepository] consistent.
 */
@Singleton
class AgentSoundSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val ENABLED_KEY = booleanPreferencesKey("agent_sound_enabled")
    }

    /** Current persistent switch flow; falls back to false (default off) when not set. */
    val enabledFlow: Flow<Boolean> = context.agentSoundDataStore.data.map { it[ENABLED_KEY] ?: false }

    /** Write switch. */
    suspend fun setEnabled(enabled: Boolean) {
        context.agentSoundDataStore.edit { it[ENABLED_KEY] = enabled }
    }

    /** Read the current value once (used to determine whether to ring when the agent is completed). */
    suspend fun isEnabled(): Boolean = enabledFlow.first()

    /** Backup snapshot: Whether the current prompt tone switch is turned on. */
    suspend fun snapshot(): Boolean = enabledFlow.first()

    /** Restore the beep switch from backup. */
    suspend fun restore(enabled: Boolean) = setEnabled(enabled)
}