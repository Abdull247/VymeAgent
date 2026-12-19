package vyme.ai.agent.feature.agent.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import vyme.ai.agent.feature.agent.domain.memory.personal.PersonalMemoryRepository
import vyme.ai.agent.feature.agent.domain.memory.personal.PersonalOnboardingState

/**
 * Drives the first-launch conversation on the empty chat screen: which question is current, which
 * chips are picked, and handing answers to [PersonalMemoryRepository].
 *
 * The repository owns every write; this view model only mirrors its state for the composer.
 */
@HiltViewModel
class PersonalProfileViewModel @Inject constructor(
    private val repository: PersonalMemoryRepository
) : ViewModel() {

    val onboarding: StateFlow<PersonalOnboardingState> = repository.onboarding

    private val _selectedChoices = MutableStateFlow<Set<String>>(emptySet())
    val selectedChoices: StateFlow<Set<String>> = _selectedChoices.asStateFlow()

    private var currentQuestionId: String? = null

    init {
        viewModelScope.launch {
            repository.onboarding.collect { state ->
                val question = (state as? PersonalOnboardingState.Active)?.question
                if (question?.id != currentQuestionId) {
                    currentQuestionId = question?.id
                    _selectedChoices.value = emptySet()
                }
            }
        }
    }

    fun toggleChoice(value: String) {
        val question = (onboarding.value as? PersonalOnboardingState.Active)?.question ?: return
        val current = _selectedChoices.value
        _selectedChoices.value = when {
            !question.multiSelect -> setOf(value)
            value in current -> current - value
            else -> current + value
        }
    }

    /** Returns true when the answer was stored (or at least accepted) and the next question is next. */
    suspend fun submitText(text: String): Boolean = repository.submitTextAnswer(text)

    suspend fun submitChoices(): Boolean = repository.submitChoiceAnswer(_selectedChoices.value)

    suspend fun skip(): Boolean = repository.skipStep()
}
