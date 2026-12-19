package vyme.ai.agent.core.ui.mascot

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import vyme.ai.agent.R

/**
 * Renders the animated Vyme mascot. Drop it into any screen; it owns its timing.
 *
 * ```
 * VymeMascot(modifier = Modifier.size(160.dp))
 * ```
 *
 * The animator can be shared or inspected: pass [animator] to call [MascotAnimator.greet]
 * or [MascotAnimator.shake] from outside, for example from a composer's send button.
 */
@Composable
fun VymeMascot(
    modifier: Modifier = Modifier,
    animator: MascotAnimator = rememberMascotAnimator(),
    onClick: (() -> Unit)? = { animator.greet() },
    showHalo: Boolean = true,
) {
    val accent = MaterialTheme.colorScheme.primary
    val breath = rememberInfiniteTransition(label = "mascot-breath")
    val floatOffset by breath.animateFloat(
        initialValue = 0f,
        targetValue = if (animator.reducedMotion) 0f else -10f,
        animationSpec = infiniteRepeatable(
            animation = tween(7400, easing = FastOutSlowInEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
        ),
        label = "mascot-float",
    )
    val breatheScaleX by breath.animateFloat(
        initialValue = 1f,
        targetValue = if (animator.reducedMotion) 1f else 1.012f,
        animationSpec = infiniteRepeatable(
            animation = tween(5800, easing = FastOutSlowInEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
        ),
        label = "mascot-breathe-x",
    )
    val breatheScaleY by breath.animateFloat(
        initialValue = 1f,
        targetValue = if (animator.reducedMotion) 1f else 0.988f,
        animationSpec = infiniteRepeatable(
            animation = tween(5800, easing = FastOutSlowInEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
        ),
        label = "mascot-breathe-y",
    )

    var shakeX by remember { mutableFloatStateOf(0f) }
    var shakeY by remember { mutableFloatStateOf(0f) }
    var shakeRotation by remember { mutableFloatStateOf(0f) }
    var shakeScale by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(animator.shakeEvent) {
        val event = animator.shakeEvent ?: return@LaunchedEffect
        val curve = shakeCurve(event.kind)
        animate(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = tween(event.kind.durationMs, easing = LinearEasing),
        ) { progress, _ ->
            shakeX = curve.sampleX(progress)
            shakeY = curve.sampleY(progress)
            shakeRotation = curve.sampleRotation(progress)
            shakeScale = curve.sampleScale(progress)
        }
        shakeX = 0f
        shakeY = 0f
        shakeRotation = 0f
        shakeScale = 1f
    }

    LaunchedEffect(animator) { animator.start() }

    val accessible = onClick != null
    val description = stringResource(R.string.chat_mascot_description)
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .then(
                if (accessible) {
                    Modifier
                        .clip(CircleShape)
                        // Tap still greets the user, but without the click ripple: the empty chat page keeps the
                        // mascot purely animated, so no grey circle flashes over the artwork.
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onClick!!
                        )
                        .semantics { contentDescription = description }
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (showHalo) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.11f),
                                accent.copy(alpha = 0.035f),
                                androidx.compose.ui.graphics.Color.Transparent,
                            ),
                            center = Offset.Unspecified,
                        )
                    )
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = floatOffset.dp.toPx()
                }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0.5f, 0.92f)
                        scaleX = breatheScaleX
                        scaleY = breatheScaleY
                    },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0.5f, 0.84f)
                            rotationZ = shakeRotation
                            translationX = shakeX.dp.toPx()
                            translationY = shakeY.dp.toPx()
                            scaleX = shakeScale
                            scaleY = shakeScale
                        },
                ) {
                    MascotFrames.all.forEach { frame ->
                        Image(
                            painter = painterResource(frame.drawableRes),
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            alpha = animator.layers[frame.id - 1].value,
                            modifier = Modifier
                                .fillMaxSize()
                                // The incoming frame is painted above the outgoing one, so a
                                // crossfade never shows two half-transparent bodies.
                                .zIndex(if (frame.id == animator.currentFrame) 1f else 0f)
                                .graphicsLayer {
                                    transformOrigin = TransformOrigin(0f, 0f)
                                    scaleX = frame.scaleX
                                    scaleY = frame.scaleY
                                    translationX = frame.translateXPercent / 100f * size.width
                                    translationY = frame.translateYPercent / 100f * size.height
                                },
                        )
                    }
                }
            }
        }
    }
}

/** Remembers an animator that follows the screen lifecycle and the system reduced-motion setting. */
@Composable
fun rememberMascotAnimator(): MascotAnimator {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val animator = remember(scope) { MascotAnimator(scope) }
    val systemReducedMotion = remember(context) { isSystemReducedMotion(context) }
    LaunchedEffect(systemReducedMotion) { animator.applyReducedMotion(systemReducedMotion) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, animator) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> animator.onVisible()
                Lifecycle.Event.ON_STOP -> animator.onHidden()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            animator.release()
        }
    }
    return animator
}

/** True when the user turned animations off in the system accessibility settings. */
fun isSystemReducedMotion(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}.getOrDefault(false)
