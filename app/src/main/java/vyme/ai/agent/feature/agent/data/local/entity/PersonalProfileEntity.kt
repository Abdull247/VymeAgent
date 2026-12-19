package vyme.ai.agent.feature.agent.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Single row (id = [SINGLE_ROW_ID]) that tracks how far the conversational profile onboarding got.
 *
 * Keeping the progress in the database (instead of memory) means closing the app halfway through
 * resumes on the same question, and a completed profile never shows the onboarding again.
 */
@Entity(tableName = "personal_profile")
data class PersonalProfileEntity(
    @PrimaryKey val id: Int = SINGLE_ROW_ID,
    /** Id of the onboarding question the user is on, null before the first question. */
    val onboardingStep: String?,
    val onboardingCompleted: Boolean,
    /** Moment the last question was answered, null while onboarding is open. */
    val completedAt: Long?,
    val updatedAt: Long
) {
    companion object {
        const val SINGLE_ROW_ID = 1
    }
}
