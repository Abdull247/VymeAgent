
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

private val Context.keepaliveDataStore by preferencesDataStore(
    name = "keepalive_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Persistent "Background Keep-Alive Permanent Notification" switch. Off by default - must be manually turned on by the user on the settings page and granted notification permissions.
 *
 * After it is turned on, [vyme.ai.agent.AIEditorApp] monitors this switch and starts it
 * [vyme.ai.agent.feature.terminal.domain.TerminalKeepaliveService] resident front desk notification,
 * Keeps the App process alive in the background. DataStore usage is consistent with [LogSettingsRepository].
 */
@Singleton
class KeepaliveSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val ENABLED_KEY = booleanPreferencesKey("keepalive_enabled")
    }

    /** Current persistent switch flow; falls back to false when not set (closed by default, needs to be turned on manually). */
    val enabledFlow: Flow<Boolean> = context.keepaliveDataStore.data.map { it[ENABLED_KEY] ?: false }

    /** Write switch. The actual starting and stopping of the Service is done uniformly by [vyme.ai.agent.AIEditorApp] monitoring this stream. */
    suspend fun setEnabled(enabled: Boolean) {
        context.keepaliveDataStore.edit { it[ENABLED_KEY] = enabled }
    }

    /** Read the current value once (for cold start recovery). */
    suspend fun isEnabled(): Boolean = enabledFlow.first()

    /** Backup snapshot: Whether the keep-alive switch is currently turned on. */
    suspend fun snapshot(): Boolean = enabledFlow.first()

    /** Restore keepalive switch from backup. */
    suspend fun restore(enabled: Boolean) = setEnabled(enabled)
}
