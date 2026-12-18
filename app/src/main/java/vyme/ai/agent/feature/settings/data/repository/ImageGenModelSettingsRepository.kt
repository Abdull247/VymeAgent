package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private val Context.imageGenModelDataStore by preferencesDataStore(name = "image_gen_model_prefs")

/**
 * Persistent "graph model" selection (providerId + model two strings).
 *
 * GenerateImage must use a model that supports image output capabilities (such as OpenAI’s gpt-image-1/
 * dall-e-3), does not follow the current chat model - chat models usually do not have image output capabilities. Time graph tool is not configured
 * Returns an error message with setting guidelines.
 * DataStore usage is consistent with [VisionModelSettingsRepository].
 */
@Singleton
class ImageGenModelSettingsRepository @Inject constructor(
    @ApplicationContext context: Context
) : ModelSelectionSettingsRepository(
    context.imageGenModelDataStore, "image_gen_provider_id", "image_gen_model"
) {

    /** Write a special model for raw graphs (an empty string is equivalent to [clear]). */
    suspend fun setImageGenModel(providerId: String, model: String) = setSelection(providerId, model)

    /** Clear configuration - the raw graph model returns to the unconfigured state. */
    suspend fun clear() = clearSelection()

    /** Read the current image-specific providerId (for cold reading). */
    suspend fun getImageGenProviderId(): String = readProviderId()

    /** Read the current graph-specific model (for cold reading). */
    suspend fun getImageGenModel(): String = readModel()
}