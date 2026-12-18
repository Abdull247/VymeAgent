package vyme.ai.agent.feature.settings.data.local

import android.content.Context

/**
 * The expanded state of the model selection pop-up window "Collapse by Provider" is persisted: remember which providers the user has collapsed, and keep it after reopening the pop-up window and restarting.
 *
 * stores a collapsed collection (default empty = all expanded); the remaining ids after the provider deletes them have no side effects. Forced expansion during search does not write this state.
 */
class ModelSheetCollapseStore(context: Context) {

    private val prefs = context.getSharedPreferences("model_sheet_collapse", Context.MODE_PRIVATE)

    fun collapsedProviderIds(): Set<String> =
        prefs.getStringSet(KEY, null)?.toSet() ?: emptySet()

    /** Transferring a new collection copy to write: SharedPreferences prohibits reusing existing instances. */
    fun save(collapsedProviderIds: Set<String>) {
        prefs.edit().putStringSet(KEY, HashSet(collapsedProviderIds)).apply()
    }

    private companion object {
        const val KEY = "collapsed_provider_ids"
    }
}