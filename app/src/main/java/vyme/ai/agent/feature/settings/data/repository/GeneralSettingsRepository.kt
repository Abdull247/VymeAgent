package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.generalDataStore by preferencesDataStore(name = "general_prefs")

/**
 * The display position of the "Task To-Do" area on the chat page.
 *
 * To-do is maintained by AI through TodoTool, and the UI is a foldable lightweight bar: only displayed by default
 * "x/y Completed" and tasks currently in progress, click to expand the complete list. This enumeration determines where on the chat page it will hang.
 */
enum class TodoDisplayPosition {
    /** Below the title bar: Just below the floating title bar at the top, occupying one line of height before entering the message flow. */
    BELOW_TITLE_BAR,

    /** Above the message bar: just above the bottom input area (the existing behavior before the transformation is maintained by default). */
    ABOVE_INPUT_BAR,

    /** Off: Do not render the to-do area on the chat page (can still be maintained by AI within the session, just not displayed). */
    OFF
}

/** Which session is entered when the App starts (including switching workspaces). */
enum class StartupSessionMode {
    /** Open a new session: Reuse an empty session that has not sent messages in the current workspace, otherwise create a new one. */
    NEW_SESSION,

    /** Open the latest session: Directly enter the recently updated session. Create a new session when there is no session in the workspace. */
    RECENT_SESSION
}

/**
 * User preferences in "Preferences".
 *
 * Currently eight items: whether to automatically remove local models that no longer exist on the remote end after successfully pulling the model (enabled by default),
 * Whether to enter a new session or the latest session when starting (default new session), first word/data block interval timeout (seconds),
 * Maximum number of retries for network requests (default 6), carriage return sending, automatic compression threshold,
 * sendFile single file size limit (default 100MB),
 * and whether to delete the chat history of the external local workspace when it is removed (off by default).
 * DataStore usage is consistent with [KeepaliveSettingsRepository].
 */
@Singleton
class GeneralSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val AUTO_REMOVE_STALE_MODELS_KEY = booleanPreferencesKey("auto_remove_stale_models")
        val STARTUP_SESSION_MODE_KEY = stringPreferencesKey("startup_session_mode")
        val FIRST_BYTE_TIMEOUT_SEC_KEY = intPreferencesKey("first_byte_timeout_sec")
        val STREAM_IDLE_TIMEOUT_SEC_KEY = intPreferencesKey("stream_idle_timeout_sec")
        val MAX_NETWORK_RETRIES_KEY = intPreferencesKey("max_network_retries")
        val ENTER_TO_SEND_KEY = booleanPreferencesKey("enter_to_send")
        val COMPACTION_THRESHOLD_PERCENT_KEY = intPreferencesKey("compaction_threshold_percent")
        val SENDFILE_MAX_SIZE_MB_KEY = intPreferencesKey("sendfile_max_size_mb")
        val DELETE_EXTERNAL_WORKSPACE_SESSIONS_KEY = booleanPreferencesKey("delete_external_workspace_sessions")
        val TODO_DISPLAY_POSITION_KEY = stringPreferencesKey("todo_display_position")
        /** Instructions for use of the "Prompt Word" page announce the hash of the displayed content; it will pop up again if it has no value or is inconsistent with the current content hash. */
        val PROMPTS_ANNOUNCEMENT_SHOWN_HASH_KEY = stringPreferencesKey("prompts_announcement_shown_hash")

        /** The first word timeout defaults to 5 minutes, which is consistent with the original hard-coded value. */
        const val DEFAULT_FIRST_BYTE_TIMEOUT_SEC = 300

        /** The default number of network retries is 6, which is consistent with the original hard-coded value. */
        const val DEFAULT_MAX_NETWORK_RETRIES = 6

        /** The automatic compression threshold defaults to 90%, which is consistent with the original hard-coded value. */
        const val DEFAULT_COMPACTION_THRESHOLD_PERCENT = 90

        /** The upper limit of sendFile single file size defaults to 100MB, which is consistent with the original hard-coded value. */
        const val DEFAULT_SENDFILE_MAX_SIZE_MB = 100
    }

    /** Automatically align the switch flow of the local list after pulling the model; fall back to true (enabled by default) when not set. */
    val autoRemoveStaleModelsFlow: Flow<Boolean> =
        context.generalDataStore.data.map { it[AUTO_REMOVE_STALE_MODELS_KEY] ?: true }

    suspend fun setAutoRemoveStaleModels(enabled: Boolean) {
        context.generalDataStore.edit { it[AUTO_REMOVE_STALE_MODELS_KEY] = enabled }
    }

    /** Session preference flow on startup; falls back to [StartupSessionMode.NEW_SESSION] when not set or when value is unrecognized. */
    val startupSessionModeFlow: Flow<StartupSessionMode> = context.generalDataStore.data.map { prefs ->
        when (prefs[STARTUP_SESSION_MODE_KEY]) {
            StartupSessionMode.RECENT_SESSION.name -> StartupSessionMode.RECENT_SESSION
            else -> StartupSessionMode.NEW_SESSION
        }
    }

    suspend fun setStartupSessionMode(mode: StartupSessionMode) {
        context.generalDataStore.edit { it[STARTUP_SESSION_MODE_KEY] = mode.name }
    }

    /** Read the preferences once before switching to the workspace to avoid opening an extra collection stream on the session initialization path. */
    suspend fun startupSessionMode(): StartupSessionMode = startupSessionModeFlow.first()

    /** Backup snapshot: current automatic alignment switch. */
    suspend fun autoRemoveStaleModelsSnapshot(): Boolean = autoRemoveStaleModelsFlow.first()

    /** Backup snapshot: Current startup session preference name. */
    suspend fun startupSessionModeSnapshot(): String = startupSessionModeFlow.first().name

    /** Restore automatic alignment switch from backup. */
    suspend fun restoreAutoRemoveStaleModels(enabled: Boolean) = setAutoRemoveStaleModels(enabled)

    /** Restore startup session preferences from backup; fall back to a new session when the old backup does not have this field (null) or the value cannot be recognized. */
    suspend fun restoreStartupSessionMode(mode: String?) {
        setStartupSessionMode(
            StartupSessionMode.entries.firstOrNull { it.name == mode } ?: StartupSessionMode.NEW_SESSION
        )
    }

    /** First word timeout (seconds); 0 means no limit. If not set, it will fall back to 300 seconds. */
    val firstByteTimeoutSecFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[FIRST_BYTE_TIMEOUT_SEC_KEY] ?: DEFAULT_FIRST_BYTE_TIMEOUT_SEC).coerceAtLeast(0)
    }

    /** Streaming response timeout between adjacent data blocks (seconds); 0 (default) means no limit. */
    val streamIdleTimeoutSecFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[STREAM_IDLE_TIMEOUT_SEC_KEY] ?: 0).coerceAtLeast(0)
    }

    suspend fun setFirstByteTimeoutSec(sec: Int) {
        context.generalDataStore.edit { it[FIRST_BYTE_TIMEOUT_SEC_KEY] = sec.coerceAtLeast(0) }
    }

    suspend fun setStreamIdleTimeoutSec(sec: Int) {
        context.generalDataStore.edit { it[STREAM_IDLE_TIMEOUT_SEC_KEY] = sec.coerceAtLeast(0) }
    }

    /** Read the first word timeout (milliseconds) before assembling the provider; 0 means no limit. */
    suspend fun firstByteTimeoutMs(): Long = firstByteTimeoutSecFlow.first() * 1000L

    /** The interval timeout (milliseconds) for reading a data block before assembling the provider; 0 means no limit. */
    suspend fun streamIdleTimeoutMs(): Long = streamIdleTimeoutSecFlow.first() * 1000L

    /** Backup Snapshot: Two timeout settings (seconds). */
    suspend fun firstByteTimeoutSecSnapshot(): Int = firstByteTimeoutSecFlow.first()

    suspend fun streamIdleTimeoutSecSnapshot(): Int = streamIdleTimeoutSecFlow.first()

    suspend fun restoreFirstByteTimeoutSec(sec: Int) = setFirstByteTimeoutSec(sec)

    suspend fun restoreStreamIdleTimeoutSec(sec: Int) = setStreamIdleTimeoutSec(sec)

    /** The maximum number of retries for network requests (excluding the first request); 0 means no retries, and falls back to 6 if not set. */
    val maxNetworkRetriesFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[MAX_NETWORK_RETRIES_KEY] ?: DEFAULT_MAX_NETWORK_RETRIES).coerceAtLeast(0)
    }

    suspend fun setMaxNetworkRetries(count: Int) {
        context.generalDataStore.edit { it[MAX_NETWORK_RETRIES_KEY] = count.coerceAtLeast(0) }
    }

    /** Read the maximum number of retries before assembling the provider. */
    suspend fun maxNetworkRetries(): Int = maxNetworkRetriesFlow.first()

    /** Backup snapshot: Maximum number of retries. */
    suspend fun maxNetworkRetriesSnapshot(): Int = maxNetworkRetriesFlow.first()

    suspend fun restoreMaxNetworkRetries(count: Int) = setMaxNetworkRetries(count)

    /** Whether the Enter key sends a message directly; the default is off (Enter and line feed, sent by the Send button). */
    val enterToSendFlow: Flow<Boolean> =
        context.generalDataStore.data.map { it[ENTER_TO_SEND_KEY] ?: false }

    suspend fun setEnterToSend(enabled: Boolean) {
        context.generalDataStore.edit { it[ENTER_TO_SEND_KEY] = enabled }
    }

    /** Automatic compression trigger threshold (percentage of context window); default 90, limit 1..100. */
    val compactionThresholdPercentFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[COMPACTION_THRESHOLD_PERCENT_KEY] ?: DEFAULT_COMPACTION_THRESHOLD_PERCENT).coerceIn(1, 100)
    }

    suspend fun setCompactionThresholdPercent(percent: Int) {
        context.generalDataStore.edit { it[COMPACTION_THRESHOLD_PERCENT_KEY] = percent.coerceIn(1, 100) }
    }

    /** Read the trigger threshold percentage before compression. */
    suspend fun compactionThresholdPercent(): Int = compactionThresholdPercentFlow.first()

    /** Backup snapshot: carriage return sending switch and compression threshold. */
    suspend fun enterToSendSnapshot(): Boolean = enterToSendFlow.first()

    suspend fun compactionThresholdPercentSnapshot(): Int = compactionThresholdPercentFlow.first()

    suspend fun restoreEnterToSend(enabled: Boolean) = setEnterToSend(enabled)

    suspend fun restoreCompactionThresholdPercent(percent: Int) = setCompactionThresholdPercent(percent)

    /** sendFile The upper limit of single file size (MB); default 100, lower limit 1, no upper limit. */
    val sendFileMaxSizeMbFlow: Flow<Int> = context.generalDataStore.data.map {
        (it[SENDFILE_MAX_SIZE_MB_KEY] ?: DEFAULT_SENDFILE_MAX_SIZE_MB).coerceAtLeast(1)
    }

    suspend fun setSendFileMaxSizeMb(mb: Int) {
        context.generalDataStore.edit { it[SENDFILE_MAX_SIZE_MB_KEY] = mb.coerceAtLeast(1) }
    }

    /** Read the upper limit of a single file size (MB) before executing sendFile. */
    suspend fun sendFileMaxSizeMb(): Int = sendFileMaxSizeMbFlow.first()

    /** Backup snapshot: sendFile single file size limit. */
    suspend fun sendFileMaxSizeMbSnapshot(): Int = sendFileMaxSizeMbFlow.first()

    suspend fun restoreSendFileMaxSizeMb(mb: Int) = setSendFileMaxSizeMb(mb)

    /** Whether to delete the chat history of the external local workspace when removing it; closed by default (only disassociate and retain chat history). */
    val deleteExternalWorkspaceSessionsFlow: Flow<Boolean> =
        context.generalDataStore.data.map { it[DELETE_EXTERNAL_WORKSPACE_SESSIONS_KEY] ?: false }

    suspend fun setDeleteExternalWorkspaceSessions(enabled: Boolean) {
        context.generalDataStore.edit { it[DELETE_EXTERNAL_WORKSPACE_SESSIONS_KEY] = enabled }
    }

    /** Read this preference once before removing the external workspace. */
    suspend fun deleteExternalWorkspaceSessions(): Boolean = deleteExternalWorkspaceSessionsFlow.first()

    /**
     * Task to-do display position; fallback to [TodoDisplayPosition.ABOVE_INPUT_BAR] when not set or the value cannot be recognized,
     * is the existing position (above the input field) before the transformation, ensuring that the behavior of old users remains unchanged after upgrading.
     */
    val todoDisplayPositionFlow: Flow<TodoDisplayPosition> = context.generalDataStore.data.map { prefs ->
        TodoDisplayPosition.entries.firstOrNull { it.name == prefs[TODO_DISPLAY_POSITION_KEY] }
            ?: TodoDisplayPosition.ABOVE_INPUT_BAR
    }

    suspend fun setTodoDisplayPosition(position: TodoDisplayPosition) {
        context.generalDataStore.edit { it[TODO_DISPLAY_POSITION_KEY] = position.name }
    }

    /** Backup snapshot: Task to-do display location name. */
    suspend fun todoDisplayPositionSnapshot(): String = todoDisplayPositionFlow.first().name

    /** Restore task to-do display position from backup; the old backup does not have this field (null) or the value cannot be recognized and returns to the top of the input field. */
    suspend fun restoreTodoDisplayPosition(position: String?) {
        setTodoDisplayPosition(
            TodoDisplayPosition.entries.firstOrNull { it.name == position }
                ?: TodoDisplayPosition.ABOVE_INPUT_BAR
        )
    }

    /** The "Prompt Word" page announces the hash of the displayed content; no value means it has never been displayed. */
    val promptsAnnouncementShownHashFlow: Flow<String?> = context.generalDataStore.data.map { prefs ->
        prefs[PROMPTS_ANNOUNCEMENT_SHOWN_HASH_KEY]
    }

    suspend fun markPromptsAnnouncementShown(hash: String) {
        context.generalDataStore.edit { it[PROMPTS_ANNOUNCEMENT_SHOWN_HASH_KEY] = hash }
    }

    /** Backup Snapshot: External workspace chat history handling preferences. */
    suspend fun deleteExternalWorkspaceSessionsSnapshot(): Boolean = deleteExternalWorkspaceSessionsFlow.first()

    suspend fun restoreDeleteExternalWorkspaceSessions(enabled: Boolean) = setDeleteExternalWorkspaceSessions(enabled)
}