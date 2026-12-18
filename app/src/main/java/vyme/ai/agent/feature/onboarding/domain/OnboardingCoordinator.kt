package vyme.ai.agent.feature.onboarding.domain

import vyme.ai.agent.feature.onboarding.data.OnboardingStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Onboarding Coordinator: Connect UI state machine [OnboardingStateHolder] and persistence.
 */
class OnboardingCoordinator(
    private val stateHolder: OnboardingStateHolder,
    private val onPersist: suspend (OnboardingStatus) -> Unit,
    private val scope: CoroutineScope
) {
    /** Start boot judgment: only activated when not completed/in progress. */
    fun initialize(status: OnboardingStatus) {
        if (status == OnboardingStatus.IN_PROGRESS) {
            stateHolder.start()
        }
    }

    /** Advance to the next step (or completion). */
    fun nextStep() {
        stateHolder.nextStep()
        val current = stateHolder.state.value
        scope.launch { onPersist(current.status) }
    }

    /** Go back or jump to the specified step (such as going back to the trigger button when closing the pop-up window). */
    fun goToStep(targetStep: OnboardingStep) {
        stateHolder.goToStep(targetStep)
        val current = stateHolder.state.value
        scope.launch { onPersist(current.status) }
    }

    /** User actively skips booting. */
    fun skip() {
        stateHolder.skip()
        scope.launch { onPersist(OnboardingStatus.SKIPPED) }
    }

    /** User completes booting. */
    fun complete() {
        stateHolder.completeNow()
        scope.launch { onPersist(OnboardingStatus.COMPLETED) }
    }

    /** Reset and restart boot (setup page trigger). */
    fun resetAndStart() {
        stateHolder.start()
        scope.launch { onPersist(OnboardingStatus.IN_PROGRESS) }
    }
}
