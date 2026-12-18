package vyme.ai.agent.feature.onboarding.presentation

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import vyme.ai.agent.feature.onboarding.domain.OnboardingStep

/**
 * Boot target component registry: Centrally record the bounding rectangle of the highlighted component in each step in the Root coordinate system.
 */
class OnboardingTargetRegistry {
    private val _targets = mutableStateMapOf<OnboardingStep, Rect>()
    val targets: Map<OnboardingStep, Rect> get() = _targets

    fun register(step: OnboardingStep, rect: Rect) {
        _targets[step] = rect
    }

    fun unregister(step: OnboardingStep) {
        _targets.remove(step)
    }

    fun targetFor(step: OnboardingStep): Rect? = _targets[step]
}

/**
 * Global CompositionLocal, which facilitates deep-seated components to report the highlight position without being aware of it.
 */
val LocalOnboardingTargetRegistry = compositionLocalOf<OnboardingTargetRegistry?> { null }

/**
 * Quick Modifier: Mark the target component and automatically report the coordinate boundaries after the layout is completed.
 */
fun Modifier.onboardingTarget(step: OnboardingStep): Modifier = composed {
    val registry = LocalOnboardingTargetRegistry.current
    if (registry == null) {
        this
    } else {
        DisposableEffect(step) {
            onDispose {
                registry.unregister(step)
            }
        }
        this.onGloballyPositioned { coordinates ->
            if (coordinates.isAttached) {
                registry.register(step, coordinates.boundsInRoot())
            }
        }
    }
}
