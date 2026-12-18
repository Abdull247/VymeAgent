package vyme.ai.agent.core.ui

import android.os.Build
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Bottom padding that moves frame by frame following the soft keyboard (used to place the bottom bar/action bar above the keyboard).
 * Take the larger value of ime and navigationBars: the keyboard will float on the keyboard when it pops up, and stop on the navigation bar when it is collapsed, without repeated padding.
 *
 * Why is it so laborious: This application is locked `targetSdk = 28` (PRoot needs to be executed from a writable directory, see build.gradle.kts).
 * Under targetSdk < 30, `windowSoftInputMode=adjustResize` takes the old compatible scaling path, and it will **swallow** The IME inset frame-by-frame animation of the
 * platform - `WindowInsets.ime` is only implemented in one step after the keyboard animation ends. The performance is "the keyboard pops up first,
 * The bottom bar will be a beat later to catch up."
 *
 * Solution: On API 30+, Activity.onCreate cuts the window to `ADJUST_NOTHING` (giving way to the old zoom path), instead
 * We use inset to push up the bottom bar; at the same time, this function hangs a [WindowInsetsAnimationCompat] callback, in onProgress In
 * , the keyboard **current frame** position is read to drive the padding, thereby moving synchronously with the keyboard lock frame.
 *
 * **Important**: softInputMode is set once by Activity, and this function onDispose will no longer restore it——
 * When multiple pages (Terminal/Chat) use this function at the same time, two composables coexist during the NavHost transition animation.
 * The dispose of the old page will clear the callback just set on the new page and switch the softInputMode back to adjustResize.
 * Trigger window re-layout resulting in white screen.
 *
 * API < 30 There is no IME inset animation API, and the old behavior of adjustResize of manifest is maintained (window scaling, normal function,
 * Just no smooth animation).
 */
@Composable
fun rememberImeBottomInset(): Dp {
    val view = LocalView.current
    val density = LocalDensity.current

    // Still/final state: The keyboard animation ends, rotates, and the first frame is given the exact value by Compose inset.
    val restingPx = maxOf(
        WindowInsets.ime.getBottom(density),
        WindowInsets.navigationBars.getBottom(density)
    )

    // The frame-by-frame value is provided by onProgress while the animation is in progress.
    var progressPx by remember { mutableIntStateOf(restingPx) }
    var animating by remember { mutableStateOf(false) }

    if (Build.VERSION.SDK_INT >= 30) {
        DisposableEffect(view) {
            val callback = object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                override fun onPrepare(animation: WindowInsetsAnimationCompat) {
                    if (animation.typeMask and WindowInsetsCompat.Type.ime() != 0) animating = true
                }

                override fun onProgress(
                    insets: WindowInsetsCompat,
                    runningAnimations: MutableList<WindowInsetsAnimationCompat>
                ): WindowInsetsCompat {
                    val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                    val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                    progressPx = maxOf(ime, nav)
                    return insets
                }

                override fun onEnd(animation: WindowInsetsAnimationCompat) {
                    if (animation.typeMask and WindowInsetsCompat.Type.ime() != 0) animating = false
                }
            }
            ViewCompat.setWindowInsetsAnimationCallback(view, callback)

            onDispose { }
        }
    }

    // Uncontrolled keyboard playing path (such as the terminal using InputMethodManager.showSoftInput to trigger the soft keyboard) cannot get frame-by-frame
    // onProgress callback, restingPx will wait for WindowInsets.ime to settle and then jump to the final value, which will appear as a "teleport" in the bottom bar.
    // Add a tweening to this static value on API 30+ to make the bottom bar slide smoothly; the controlled path (Compose TextField) has frame-by-frame
    // When calling back animating=true, proceed directly to progressPx without superimposing secondary animation.
    // API < 30 No additional adaptation: The adjustResize system default behavior of manifest will be used, and old devices will remain unchanged.
    val animatedRestingPx by animateIntAsState(
        targetValue = restingPx,
        animationSpec = tween(durationMillis = 220),
        label = "ime-resting"
    )
    val px = when {
        animating -> progressPx
        Build.VERSION.SDK_INT >= 30 -> animatedRestingPx
        else -> restingPx
    }
    return with(density) { px.toDp() }
}