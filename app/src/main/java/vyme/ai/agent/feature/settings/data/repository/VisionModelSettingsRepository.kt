package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private val Context.visionModelDataStore by preferencesDataStore(
    name = "vision_model_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Persistent "graph recognition model" selection (providerId + model two strings).
 *
 * Image recognition (viewImage) follows the current chat model by default; after the user specifies a special model here, the image recognition session uses this model.
 * The visual capability of the model is not verified. When the call fails, the error message is returned as the tool result.
 * DataStore usage is consistent with [KeepaliveSettingsRepository] / [LogSettingsRepository].
 */
@Singleton
class VisionModelSettingsRepository @Inject constructor(
    @ApplicationContext context: Context
) : ModelSelectionSettingsRepository(
    context.visionModelDataStore, "vision_provider_id", "vision_model"
) {

    /** Write a special model for image recognition (an empty string is equivalent to [clear]). */
    suspend fun setVisionModel(providerId: String, model: String) = setSelection(providerId, model)

    /** Clear configuration - fall back to "Follow current chat model". */
    suspend fun clear() = clearSelection()

    /** Read the current providerId for image recognition (for cold reading). */
    suspend fun getVisionProviderId(): String = readProviderId()

    /** Read the current special model for image recognition (for cold reading). */
    suspend fun getVisionModel(): String = readModel()
}
