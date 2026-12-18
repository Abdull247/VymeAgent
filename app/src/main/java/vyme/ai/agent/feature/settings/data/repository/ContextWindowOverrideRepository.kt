package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import vyme.ai.agent.core.datastore.preferencesCorruptionHandler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.contextWindowOverrideDataStore by preferencesDataStore(
    name = "context_window_override_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * Persistence of the global "Context Window Unified Value".
 *
 * After opening, the context window of the model itself (models.dev/built-in/custom) is ignored, and all models use the settings configured here.
 * The value determines the "available input budget" and "output reservation", and then determines the triggering time of automatic compression; turning it off will return to each model's own value.
 *
 * Required convention: The total context window and output window are required (guaranteed by the business side) - missing any item will be regarded as incomplete configuration.
 * The upper layer will automatically turn off the switch accordingly to avoid leaving the ambiguous state of "the switch is on but has no effective value". The input window is optional,
 * Leave blank to indicate input cap = total window - output reservation (calculated by [vyme.ai.agent.feature.settings.domain.model.ModelContextPolicy]).
 */
@Singleton
class ContextWindowOverrideRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val ENABLED = booleanPreferencesKey("override_enabled")
        val CONTEXT_TOKENS = intPreferencesKey("context_tokens")
        val INPUT_TOKENS = intPreferencesKey("input_tokens")
        val OUTPUT_TOKENS = intPreferencesKey("output_tokens")
    }

    /**
     * Current snapshot stream. Unify exports for UI and policy layers:
     * When the switch is turned off, [ContextWindowOverride.enabled] is false (the value is still retained to facilitate backfilling when it is turned on again).
     */
    val overrideFlow: Flow<ContextWindowOverride> =
        context.contextWindowOverrideDataStore.data.map { prefs -> prefs.toOverride() }

    /** Read the current snapshot at once (for policy layer cold reading). */
    suspend fun getOverride(): ContextWindowOverride =
        context.contextWindowOverrideDataStore.data.first().toOverride()

    /**
     * Write the configuration and decide whether it is really enabled.
     *
     * @return Actual enablement status after being dropped: If any of the required fields (total context, output) is missing/non-positive, it will be forcibly closed.
     *   In this way, the caller (UI) can directly use the return value to refresh the switch status without having to judge it again.
     */
    suspend fun save(contextTokens: Int, inputTokens: Int?, outputTokens: Int?): Boolean {
        val valid = contextTokens > 0 && (outputTokens ?: 0) > 0
        context.contextWindowOverrideDataStore.edit { prefs ->
            prefs[Keys.CONTEXT_TOKENS] = contextTokens.coerceAtLeast(0)
            if (inputTokens != null && inputTokens > 0) {
                prefs[Keys.INPUT_TOKENS] = inputTokens
            } else {
                prefs.remove(Keys.INPUT_TOKENS)
            }
            if (outputTokens != null && outputTokens > 0) {
                prefs[Keys.OUTPUT_TOKENS] = outputTokens
            } else {
                prefs.remove(Keys.OUTPUT_TOKENS)
            }
            prefs[Keys.ENABLED] = valid
        }
        return valid
    }

    /** Close the switch and return to the context window of each model; the filled-in values ​​are retained for reopening. */
    suspend fun setEnabled(enabled: Boolean) {
        if (enabled) {
            // Self-check before reopening: all required fields are complete before opening is allowed.
            val current = getOverride()
            if (current.contextTokens <= 0 || (current.outputTokens ?: 0) <= 0) return
        }
        context.contextWindowOverrideDataStore.edit { prefs ->
            prefs[Keys.ENABLED] = enabled
        }
    }

    private fun Preferences.toOverride(): ContextWindowOverride {
        val enabled = this[Keys.ENABLED] ?: false
        val contextTokens = this[Keys.CONTEXT_TOKENS] ?: 0
        val inputTokens = this[Keys.INPUT_TOKENS]?.takeIf { it > 0 }
        val outputTokens = this[Keys.OUTPUT_TOKENS]?.takeIf { it > 0 }
        // Storage layer cover: When the required fields are incomplete, even if ENABLED is written as true, it will not take effect to avoid the "open but useless" state.
        val effective = enabled && contextTokens > 0 && (outputTokens ?: 0) > 0
        return ContextWindowOverride(effective, contextTokens, inputTokens, outputTokens)
    }
}

/**
 * Snapshot of context window uniform values.
 *
 * @param enabled Whether it is effective (it is true only when the required fields are met).
 * @param contextTokens Total context window.
 * @param inputTokens Input upper limit, null means it is derived by the strategy layer according to "Total Window - Output Reservation".
 * @param outputTokens Output upper limit.
 */
data class ContextWindowOverride(
    val enabled: Boolean,
    val contextTokens: Int,
    val inputTokens: Int?,
    val outputTokens: Int?
)
