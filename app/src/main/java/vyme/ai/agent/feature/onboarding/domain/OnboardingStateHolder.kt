package vyme.ai.agent.feature.onboarding.domain

import vyme.ai.agent.feature.onboarding.data.OnboardingStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The UI running status of the novice focus guide.
 */
data class OnboardingUiState(
    val active: Boolean = false,
    val step: OnboardingStep = OnboardingStep.OPEN_SIDEBAR,
    val status: OnboardingStatus = OnboardingStatus.IN_PROGRESS
)

/**
 * State machine for novice boot (pure memory state, cross-process persistence guaranteed by OnboardingRepository).
 */
class OnboardingStateHolder {
    private val _state = MutableStateFlow(OnboardingUiState())
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    /** Start booting: Start from the first step [OnboardingStep.OPEN_SIDEBAR]. */
    fun start() {
        _state.value = OnboardingUiState(
            active = true,
            step = OnboardingStep.OPEN_SIDEBAR,
            status = OnboardingStatus.IN_PROGRESS
        )
    }

    /** Go to the next step; if it is the last step, the boot is completed. */
    fun nextStep() {
        if (!_state.value.active) return
        val current = _state.value.step
        val next = current.next()
        if (next == null) {
            completeNow()
        } else {
            _state.value = _state.value.copy(step = next)
        }
    }

    /** Go back or jump to the specified boot step. */
    fun goToStep(targetStep: OnboardingStep) {
        if (!_state.value.active) return
        _state.value = _state.value.copy(step = targetStep)
    }

    /** Skip booting. */
    fun skip() {
        _state.value = OnboardingUiState(
            active = false,
            step = _state.value.step,
            status = OnboardingStatus.SKIPPED
        )
    }

    /** Complete booting. */
    fun completeNow() {
        _state.value = OnboardingUiState(
            active = false,
            step = _state.value.step,
            status = OnboardingStatus.COMPLETED
        )
    }

    /** Whether it is currently booting. */
    val isActive: Boolean get() = _state.value.active
}

/** Returns the next step of the current step, or null if it is the last step. */
internal fun OnboardingStep.next(): OnboardingStep? {
    val nextIndex = ordinal + 1
    return if (nextIndex < OnboardingStep.all.size) OnboardingStep.all[nextIndex] else null
}
