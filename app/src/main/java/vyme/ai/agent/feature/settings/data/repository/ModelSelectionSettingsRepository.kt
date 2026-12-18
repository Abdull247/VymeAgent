package vyme.ai.agent.feature.settings.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Public persistence implementation of "Special Model Selection": providerId + model two strings are stored in independent DataStore.
 *
 * The structures of the three purposes (image recognition/compression/title summary) are exactly the same. Only the DataStore file and key are different, so the basic class is extracted;
 * Each subclass declares `preferencesDataStore(name=...)` to delegate and pass in the key name, and the method semantics are unified:
 * If providerId is empty (not configured), it is regarded as "following the current chat model".
 */
abstract class ModelSelectionSettingsRepository(
    private val dataStore: DataStore<Preferences>,
    providerIdKeyName: String,
    modelKeyName: String
) {
    private val providerIdKey = stringPreferencesKey(providerIdKeyName)
    private val modelKey = stringPreferencesKey(modelKeyName)

    /** The current persisted private providerId stream; empty string when not set (= follows chat model). */
    val providerIdFlow: Flow<String> = dataStore.data.map { it[providerIdKey] ?: "" }

    /** The currently persisted private model stream; empty string if not set. */
    val modelFlow: Flow<String> = dataStore.data.map { it[modelKey] ?: "" }

    /** Write a special model (assuming an empty string is equivalent to [clearSelection]). */
    protected suspend fun setSelection(providerId: String, model: String) {
        dataStore.edit {
            it[providerIdKey] = providerId
            it[modelKey] = model
        }
    }

    /** Clear configuration - fall back to "Follow current chat model". */
    protected suspend fun clearSelection() {
        dataStore.edit {
            it.remove(providerIdKey)
            it.remove(modelKey)
        }
    }

    /** Read the current dedicated providerId (for cold reading). */
    protected suspend fun readProviderId(): String = providerIdFlow.first()

    /** Read the current dedicated model once (for cold reading). */
    protected suspend fun readModel(): String = modelFlow.first()
}
