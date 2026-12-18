package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import vyme.ai.agent.core.util.LogLevel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.logDataStore by preferencesDataStore(
    name = "log_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Persistence "minimum log recording level". Levels are accessed as enumeration names (strings).
 *
 * The default level is distinguished by build type: debug build (FLAG_DEBUGGABLE) is [LogLevel.VERBOSE] (full record during development period),
 * release is built as [LogLevel.INFO] (the official version filters debugging noise). After the user manually sets it, the user setting will always prevail.
 *
 * The value is from `AIEditorApp` Collect [levelFlow] is synchronized to [vyme.ai.agent.core.util.FileLogger] when starting and setting changes.
 * DataStore usage is consistent with `WorkspaceRepository` (constructor injection is sufficient, no DI module is required).
 */
@Singleton
class LogSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val LEVEL_KEY = stringPreferencesKey("log_min_level")

    /** Default level: debug records all data, release filters debugging noise. */
    private val defaultLevel: LogLevel =
        if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            LogLevel.VERBOSE
        } else {
            LogLevel.INFO
        }

    /** Current persistent log level stream; falls back to the default level when parsing fails/is not set. */
    val levelFlow: Flow<LogLevel> = context.logDataStore.data.map { prefs ->
        prefs[LEVEL_KEY]?.let { runCatching { LogLevel.valueOf(it) }.getOrNull() } ?: defaultLevel
    }

    /** Write new log level. */
    suspend fun setLevel(level: LogLevel) {
        context.logDataStore.edit { it[LEVEL_KEY] = level.name }
    }

    /** Backup snapshot: current log level name. */
    suspend fun snapshot(): String = levelFlow.first().name

    /** Restore log levels from backup; ignore if parsing fails. */
    suspend fun restore(value: String?) {
        val level = value?.let { runCatching { LogLevel.valueOf(it) }.getOrNull() } ?: return
        setLevel(level)
    }
}
