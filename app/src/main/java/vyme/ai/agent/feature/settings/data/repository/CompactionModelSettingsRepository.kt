package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private val Context.compactionModelDataStore by preferencesDataStore(
    name = "compaction_model_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Persistent "compression-specific model" selection (providerId + model two strings).
 *
 * Context compression follows the current chat model by default; when the user specifies a dedicated model here,
 * The compression wheel will temporarily switch to this special model to send summary requests, and the chat model will be restored after sending.
 * If providerId is empty (not configured), it is regarded as "following the current chat model".
 */
@Singleton
class CompactionModelSettingsRepository @Inject constructor(
    @ApplicationContext context: Context
) : ModelSelectionSettingsRepository(
    context.compactionModelDataStore, "compaction_provider_id", "compaction_model"
) {

    /** Write compression-specific model (assuming an empty string is equivalent to [clear]). */
    suspend fun setCompactionModel(providerId: String, model: String) = setSelection(providerId, model)

    /** Clear configuration - fall back to "Follow current chat model". */
    suspend fun clear() = clearSelection()

    /** Read the current compression-specific providerId (for cold reading). */
    suspend fun getCompactionProviderId(): String = readProviderId()

    /** Read the current compression-specific model (for cold reading). */
    suspend fun getCompactionModel(): String = readModel()
}
