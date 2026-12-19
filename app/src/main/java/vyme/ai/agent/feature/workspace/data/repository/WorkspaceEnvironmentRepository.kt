package vyme.ai.agent.feature.workspace.data.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import vyme.ai.agent.feature.workspace.domain.model.WorkspaceEnvironment
import javax.inject.Inject
import javax.inject.Singleton

private val Context.workspaceEnvironmentDataStore by preferencesDataStore(
    name = "workspace_environment_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Per-workspace environment choice (Device / instaBox / E2B), persisted in DataStore.
 *
 * Workspaces are identified by their absolute [path], the same key the agent uses as project root.
 */
@Singleton
class WorkspaceEnvironmentRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private fun key(workspacePath: String) = stringPreferencesKey(PREFIX + workspacePath)

    /** Every stored choice, keyed by workspace path. */
    val selections: Flow<Map<String, WorkspaceEnvironment>> =
        context.workspaceEnvironmentDataStore.data.map { prefs ->
            prefs.asMap().entries
                .mapNotNull { (prefKey, value) ->
                    val name = prefKey.name
                    if (!name.startsWith(PREFIX) || value !is String) return@mapNotNull null
                    name.removePrefix(PREFIX) to WorkspaceEnvironment.fromStorage(value)
                }
                .toMap()
        }

    suspend fun get(workspacePath: String): WorkspaceEnvironment {
        val prefs = context.workspaceEnvironmentDataStore.data.first()
        return WorkspaceEnvironment.fromStorage(prefs[key(workspacePath)])
    }

    suspend fun set(workspacePath: String, environment: WorkspaceEnvironment) {
        context.workspaceEnvironmentDataStore.edit { prefs ->
            prefs[key(workspacePath)] = environment.storageValue
        }
    }

    private companion object {
        const val PREFIX = "ws_env__"
    }
}
