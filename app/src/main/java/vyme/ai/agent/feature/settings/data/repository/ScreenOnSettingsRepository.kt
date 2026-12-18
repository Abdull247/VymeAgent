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

private val Context.screenOnDataStore by preferencesDataStore(
    name = "screen_on_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Persistent "screen always on" switch. Off by default.
 *
 * After it is turned on, [vyme.ai.agent.MainActivity] monitors this switch and adds
 * [android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON]. This flag is only used when the app is in the foreground
 * constrains the screen and will be automatically disabled by the system when it retreats to the background, so there is no need to release it manually like wakeLock.
 * DataStore usage is consistent with [KeepaliveSettingsRepository].
 */
@Singleton
class ScreenOnSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val ENABLED_KEY = booleanPreferencesKey("screen_on_enabled")
    }

    /** Current persistent switch flow; falls back to false when not set (closed by default, needs to be turned on manually). */
    val enabledFlow: Flow<Boolean> = context.screenOnDataStore.data.map { it[ENABLED_KEY] ?: false }

    /** Write switch. The addition and deletion of window flags are completed uniformly by [vyme.ai.agent.MainActivity] monitoring this stream. */
    suspend fun setEnabled(enabled: Boolean) {
        context.screenOnDataStore.edit { it[ENABLED_KEY] = enabled }
    }

    /** Backup snapshot: Whether the current screen always-on switch is turned on. */
    suspend fun snapshot(): Boolean = enabledFlow.first()

    /** Restore from backup screen always on switch. */
    suspend fun restore(enabled: Boolean) = setEnabled(enabled)
}
