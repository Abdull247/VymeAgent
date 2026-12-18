package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private val Context.reviewerModelDataStore by preferencesDataStore(
    name = "reviewer_model_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Persistent "AI command inspector special model" selection (providerId + model two strings).
 *
 * In the "autonomous execution" gear, each command to be authorized is first submitted to the reviewer model for independent review; no dedicated model is configured (providerId is empty)
 * follows the current chat model. DataStore usage is consistent with TitleModelSettingsRepository.
 */
@Singleton
class ReviewerModelSettingsRepository @Inject constructor(
    @ApplicationContext context: Context
) : ModelSelectionSettingsRepository(
    context.reviewerModelDataStore, "reviewer_provider_id", "reviewer_model"
) {

    /** Write censor-specific model (an empty string is equivalent to [clear]). */
    suspend fun setReviewerModel(providerId: String, model: String) = setSelection(providerId, model)

    /** Clear configuration - fall back to "Follow current chat model". */
    suspend fun clear() = clearSelection()

    /** Read the current reviewer-specific providerId (for cold reading). */
    suspend fun getReviewerProviderId(): String = readProviderId()

    /** Read the current inspector-specific model (for cold reading). */
    suspend fun getReviewerModel(): String = readModel()
}
