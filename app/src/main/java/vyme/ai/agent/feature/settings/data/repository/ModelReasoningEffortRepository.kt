package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Model default thinking intensity" memory: key = "providerId:model", value = ReasoningEffort.name.
 * Written when the user switches the thinking intensity under a certain model; use it to initialize the session gear when a new session is bound to the model.
 * Implements model-level gear memory (similar to opencode's variants, which are stored according to the model when selected).
 */
@Singleton
class ModelReasoningEffortRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Read the default gear name of a model; return null if it has not been memorized. */
    fun get(providerId: String, model: String): String? =
        prefs.getString(key(providerId, model), null)

    /** Remember the default gear name of a certain model. */
    fun set(providerId: String, model: String, effortName: String) {
        prefs.edit().putString(key(providerId, model), effortName).apply()
    }

    private fun key(providerId: String, model: String) = "$providerId:$model"

    private companion object {
        const val PREFS_NAME = "model_reasoning_effort_prefs"
    }
}