package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.executionModeDataStore by preferencesDataStore(
    name = "execution_mode_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/** Execution environment mode. */
enum class ExecutionMode {
    /** Local PRoot container (old behavior). */
    LOCAL_PROOT,
    /** Remote SSH server. */
    REMOTE_SSH,
    /** Real machine ROOT: The command is executed directly on the local machine as root via `su` (the device needs to be ROOT). */
    DEVICE_ROOT
}

/**
 * Persistence of current execution mode (local PRoot / remote SSH).
 *
 * Remote connection parameters are no longer persisted here, instead
 * [vyme.ai.agent.feature.agent.domain.container.ActiveRemoteConnectionResolver] Resolve in real time according to the currently active container profile.
 * When switching modes, the DI layer injects the corresponding [vyme.ai.agent.feature.agent.domain.container.CommandEngine] accordingly.
 * Implemented with [vyme.ai.agent.feature.workspace.domain.FileAccessProvider].
 */
@Singleton
class ExecutionModeRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val MODE_KEY = stringPreferencesKey("execution_mode")
    }

    /** Current execution mode; defaults to local PRoot if no value. */
    val executionModeFlow: Flow<ExecutionMode> = context.executionModeDataStore.data.map { prefs ->
        prefs[MODE_KEY]?.let {
            runCatching { ExecutionMode.valueOf(it) }.getOrNull()
        } ?: ExecutionMode.LOCAL_PROOT
    }

    suspend fun setExecutionMode(mode: ExecutionMode) {
        context.executionModeDataStore.edit { it[MODE_KEY] = mode.name }
    }
}

/**
 * Normalize remote workspace root path. The old version hard-coded the default value to `/home/<username>/workspace` (not for home
 * `/home/<username>` users, such as root’s `/root`, are wrong); `~/workspace` is the path occupied by the symbolic link,
 * cannot be used as the workspace root (it will collide with the link and form a self-reference). These two types of residual values ​​and null values ​​will be changed back to their default values.
 */
internal fun normalizeRemoteWorkspacePath(stored: String?, username: String): String {
    val v = stored?.trim().orEmpty()
    return if (v.isEmpty() || v == "/home/$username/workspace" || v == "~/workspace") {
        DEFAULT_REMOTE_WORKSPACE_ROOT
    } else {
        v
    }
}

/**
 * Default value for remote workspace root directory. **Cannot use `~/workspace`** - that is the path occupied by the "current workspace" symbolic link,
 * The same name will cause the root directory to collide with the link.
 */
internal const val DEFAULT_REMOTE_WORKSPACE_ROOT = "~/.vyme/workspaces"
