package vyme.ai.agent.feature.agent.domain.memory.personal

import androidx.annotation.StringRes
import vyme.ai.agent.R

/** How the composer answers a question. */
enum class OnboardingAnswerStyle { TEXT, CHOICE }

/** One selectable answer. [value] is the stored fact, [labelRes] the visible chip. */
data class OnboardingChoice(
    val value: String,
    @param:StringRes val labelRes: Int
)

/**
 * The first-launch conversation. Order is the sequence; ids are persisted, so adding a question in
 * the middle of the list is safe for users who are halfway through an older sequence.
 */
enum class PersonalOnboardingQuestion(
    val id: String,
    @param:StringRes val promptRes: Int,
    val answerStyle: OnboardingAnswerStyle,
    @param:StringRes val placeholderRes: Int = 0,
    val choices: List<OnboardingChoice> = emptyList(),
    val multiSelect: Boolean = false,
    /** The prompt has a `%1$s` slot filled with the name (or a neutral fallback). */
    val usesName: Boolean = false,
    val skippable: Boolean = false
) {
    NAME(
        id = "name",
        promptRes = R.string.memory_onboarding_q_name,
        answerStyle = OnboardingAnswerStyle.TEXT,
        placeholderRes = R.string.memory_onboarding_q_name_hint,
        skippable = true
    ),
    INTERESTS(
        id = "interests",
        promptRes = R.string.memory_onboarding_q_interests,
        answerStyle = OnboardingAnswerStyle.CHOICE,
        choices = INTEREST_CHOICES,
        multiSelect = true,
        usesName = true
    ),
    FOCUS(
        id = "focus",
        promptRes = R.string.memory_onboarding_q_focus,
        answerStyle = OnboardingAnswerStyle.TEXT,
        placeholderRes = R.string.memory_onboarding_q_focus_hint,
        skippable = true
    ),
    STYLE(
        id = "style",
        promptRes = R.string.memory_onboarding_q_style,
        answerStyle = OnboardingAnswerStyle.CHOICE,
        choices = STYLE_CHOICES
    ),
    EXTRAS(
        id = "extras",
        promptRes = R.string.memory_onboarding_q_extras,
        answerStyle = OnboardingAnswerStyle.TEXT,
        placeholderRes = R.string.memory_onboarding_q_extras_hint,
        skippable = true
    );

    fun next(): PersonalOnboardingQuestion? = entries.getOrNull(ordinal + 1)

    companion object {
        fun fromId(raw: String?): PersonalOnboardingQuestion? =
            raw?.let { id -> entries.firstOrNull { it.id == id } }

        val first: PersonalOnboardingQuestion get() = entries.first()

        private val INTEREST_CHOICES = listOf(
            OnboardingChoice("Technology", R.string.memory_onboarding_choice_technology),
            OnboardingChoice("Programming", R.string.memory_onboarding_choice_programming),
            OnboardingChoice("Music", R.string.memory_onboarding_choice_music),
            OnboardingChoice("Movies & TV", R.string.memory_onboarding_choice_movies),
            OnboardingChoice("Gaming", R.string.memory_onboarding_choice_gaming),
            OnboardingChoice("Science", R.string.memory_onboarding_choice_science),
            OnboardingChoice("Design", R.string.memory_onboarding_choice_design),
            OnboardingChoice("Reading", R.string.memory_onboarding_choice_reading),
            OnboardingChoice("Sports", R.string.memory_onboarding_choice_sports),
            OnboardingChoice("Business", R.string.memory_onboarding_choice_business),
            OnboardingChoice("Creativity", R.string.memory_onboarding_choice_creativity)
        )

        private val STYLE_CHOICES = listOf(
            OnboardingChoice("short, direct answers", R.string.memory_onboarding_choice_concise),
            OnboardingChoice("balanced answers", R.string.memory_onboarding_choice_balanced),
            OnboardingChoice("long, detailed answers", R.string.memory_onboarding_choice_detailed)
        )
    }
}

/** State of the conversational onboarding, observed by the empty chat screen. */
sealed interface PersonalOnboardingState {
    /** The store has not answered yet: show neither the onboarding nor the normal welcome. */
    data object Unknown : PersonalOnboardingState

    /** Profile is complete: the normal empty chat is shown and never asks again. */
    data object Completed : PersonalOnboardingState

    data class Active(
        val question: PersonalOnboardingQuestion,
        val displayName: String?
    ) : PersonalOnboardingState
}
