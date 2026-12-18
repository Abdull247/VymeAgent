package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.defaultModelDataStore by preferencesDataStore(
    name = "default_model_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Persistence "new session default model" (providerId + model two strings).
 *
 * When the user switches models in an empty session, in addition to binding the current session, it will also be written here; then create a new session
 * Binds this model by default (see AIAgentViewModel.createSession). If not set, the new session will not be bound.
 * Fall back the global active provider. DataStore usage is consistent with VisionModelSettingsRepository.
 */
@Singleton
class DefaultModelSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val PROVIDER_ID_KEY = stringPreferencesKey("default_provider_id")
        val MODEL_KEY = stringPreferencesKey("default_model")
    }

    /** The default providerId stream for new sessions currently persisted; an empty string if not set. */
    val providerIdFlow: Flow<String> = context.defaultModelDataStore.data.map { it[PROVIDER_ID_KEY] ?: "" }

    /** The default model stream for new sessions that is currently persisted; if not set, it is an empty string. */
    val modelFlow: Flow<String> = context.defaultModelDataStore.data.map { it[MODEL_KEY] ?: "" }

    /** Write the new session default model (assuming an empty string is equivalent to [clear]). */
    suspend fun setDefaultModel(providerId: String, model: String) {
        context.defaultModelDataStore.edit {
            it[PROVIDER_ID_KEY] = providerId
            it[MODEL_KEY] = model
        }
    }

    /** Clear configuration—new session falls back to global active provider. */
    suspend fun clear() {
        context.defaultModelDataStore.edit {
            it.remove(PROVIDER_ID_KEY)
            it.remove(MODEL_KEY)
        }
    }

    /** Read the default providerId of the current new session (for cold reading). */
    suspend fun getDefaultProviderId(): String = providerIdFlow.first()

    /** Read the current new session default model (for cold reading). */
    suspend fun getDefaultModel(): String = modelFlow.first()
}
