package vyme.ai.agent.feature.onboarding.data

import android.content.Context
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.onboardingDataStore by preferencesDataStore(name = "onboarding_prefs")

/** The persistent state of the first boot. */
enum class OnboardingStatus(val persisted: String) {
    IN_PROGRESS("in_progress"),
    COMPLETED("completed"),
    SKIPPED("skipped");

    companion object {
        fun fromPersisted(value: String?): OnboardingStatus? =
            entries.firstOrNull { it.persisted == value }
    }
}

/**
 * Persistence of the progress of first boot boot: a key records three states.
 *
 * It is written every time a cell is advanced. The process is killed and restarted and returns to the current step; completion/skipping is only written once when the status transition occurs.
 * Style alignment [ThemeSettingsRepository] (same DataStore schema).
 */
@Singleton
class OnboardingRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val ONBOARDING_STATUS_KEY = stringPreferencesKey("onboarding_status")
    }

    /** Current boot state; null when first installed (never written), treated as IN_PROGRESS by the caller. */
    val statusFlow: Flow<OnboardingStatus?> =
        context.onboardingDataStore.data.map { OnboardingStatus.fromPersisted(it[ONBOARDING_STATUS_KEY]) }

    /** Current status snapshot, read once for startup determination. */
    suspend fun status(): OnboardingStatus? = statusFlow.first()

    suspend fun markStatus(status: OnboardingStatus) {
        context.onboardingDataStore.edit { it[ONBOARDING_STATUS_KEY] = status.persisted }
    }

    /** Complete booting; called after receiving the real completion event, and only written once when the status is not completed. */
    suspend fun complete() {
        val current = status()
        if (current != OnboardingStatus.COMPLETED) markStatus(OnboardingStatus.COMPLETED)
    }

    /** Skip boot; called when user clicks skip or forced reset. */
    suspend fun skip() {
        val current = status()
        if (current != OnboardingStatus.SKIPPED) markStatus(OnboardingStatus.SKIPPED)
    }

    /** Reset to in progress (for setting page "Rerun Boot"). */
    suspend fun resetToInProgress() {
        val current = status()
        if (current != OnboardingStatus.IN_PROGRESS) markStatus(OnboardingStatus.IN_PROGRESS)
    }
}