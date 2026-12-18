package vyme.ai.agent.core.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.unit.IntOffset

/**
 * Transition specification for full page switching (Material "shared axis
 * When returning, move back to the right together with staggered fade out/fade in. The top-level routing (NavHost) and the internal partition of the settings page share the same copy.
 * To avoid writing a set of parameters and animation rhythm in two places.
 *
 * Why is it a small displacement in the same direction instead of iOS's "new page covering the old page/old page being pulled away to reveal the lower layer": In
 * `AnimatedContent`, the entry content is always placed on the top level (the same as zIndex, the target is placed last), and The NavHost of
 * navigation-compose does not expose `targetContentZIndex`, and the popped-up page cannot be covered on it when returning.
 * The same direction translation does not depend on the z order, and "the exposed page is blocked" will not appear in any direction.
 *
 * The fade-out is faster than the fade-in and the fade-in is delayed a little. The two pages are almost not visible at the same time, which avoids the overlapping period of the two layers of content being mixed and blurry.
 */
const val PAGE_MOTION_MS = 260

private const val PAGE_FADE_IN_MS = 200
private const val PAGE_FADE_IN_DELAY_MS = 60
private const val PAGE_FADE_OUT_MS = 90

/** The ratio of the traverse amplitude to the width of the container. The entire screen displacement is like "throwing" a page on a large screen, and a quarter of it is enough to express the direction. */
private const val PAGE_SLIDE_FRACTION = 0.25f

private val PageSlideSpec = tween<IntOffset>(
    durationMillis = PAGE_MOTION_MS,
    easing = FastOutSlowInEasing
)

/**
 * Entry page transition: [forward] slides in from the right when it is true (enters the next level), and slides in from the left when it is false (returns to the previous level).
 */
fun pageEnter(forward: Boolean): EnterTransition =
    slideInHorizontally(PageSlideSpec) { width ->
        val offset = (width * PAGE_SLIDE_FRACTION).toInt()
        if (forward) offset else -offset
    } + fadeIn(tween(PAGE_FADE_IN_MS, delayMillis = PAGE_FADE_IN_DELAY_MS))

/** Exit page transition: Same direction as [pageEnter], exit to the left when going forward, and exit to the right when returning. */
fun pageExit(forward: Boolean): ExitTransition =
    slideOutHorizontally(PageSlideSpec) { width ->
        val offset = (width * PAGE_SLIDE_FRACTION).toInt()
        if (forward) -offset else offset
    } + fadeOut(tween(PAGE_FADE_OUT_MS))
