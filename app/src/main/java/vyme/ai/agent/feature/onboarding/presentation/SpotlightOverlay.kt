package vyme.ai.agent.feature.onboarding.presentation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.theme.semanticColors
import vyme.ai.agent.feature.onboarding.domain.OnboardingStep
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Beginner’s guide to full-screen spotlight mask layer (Spotlight Overlay).
 *
 * 1. Transparent mask (light color 40% / dark color 52%) that fits the system style and does not create a sense of oppression;
 * 2. Hardware accelerated rounded hole digging (BlendMode.Clear) + smooth fade in place (never slide from the center of the screen to the target);
 * 3. The edge of the focus target has an extremely delicate breathing shimmer border;
 * 4. The simulation panel uses native [ModelLogoIcon] and application-level card hierarchy to remove the cartoon toy feel;
 * 5. Suspended exquisite Material 3 specification card, removes thick black shadows, and smoothes the breath fade transition.
 */
@Composable
fun SpotlightOverlay(
    currentStep: OnboardingStep,
    targetRect: Rect?,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    onTargetClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val cardMarginPx = with(density) { 16.dp.toPx() }
    val cardGapPx = with(density) { 12.dp.toPx() }

    // Breathing Light Animation: Generates a soft shimmer pulse around highlight strokes
    val infiniteTransition = rememberInfiniteTransition(label = "SpotlightPulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.50f,
        targetValue = 0.90f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "PulseAlpha"
    )

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenWidthPx = constraints.maxWidth.toFloat()
        val screenHeightPx = constraints.maxHeight.toFloat()

        val isSheetStep = currentStep == OnboardingStep.SIMULATE_FETCH_DIALOG ||
            currentStep == OnboardingStep.SIMULATE_CHOOSE_MODEL

        // Adaptively calculates the optimal focus size and safe margin according to the target shape (icon small button vs wide component) to prevent out-of-boundary edge trimming
        val (optimalTargetRect, holeRadiusPx) = remember(targetRect, screenWidthPx, screenHeightPx, density, isSheetStep) {
            if (targetRect != null && !isSheetStep) {
                calculateOptimalHoleBounds(targetRect, screenWidthPx, screenHeightPx, density)
            } else {
                Rect.Zero to with(density) { 12.dp.toPx() }
            }
        }

        // Spotlight position and transparency state machine
        val holeLeft = remember { Animatable(0f) }
        val holeTop = remember { Animatable(0f) }
        val holeRight = remember { Animatable(0f) }
        val holeBottom = remember { Animatable(0f) }
        val spotlightAlpha = remember { Animatable(0f) }
        var isFirstTarget by remember { mutableStateOf(true) }
        var lastTargetRect by remember { mutableStateOf<Rect?>(null) }

        LaunchedEffect(optimalTargetRect, targetRect, isSheetStep) {
            if (isSheetStep || targetRect == null) {
                spotlightAlpha.animateTo(0f, animationSpec = tween(200))
            } else {
                val last = lastTargetRect
                val isBigJump = last == null ||
                    hypot(
                        (optimalTargetRect.center.x - last.center.x).toDouble(),
                        (optimalTargetRect.center.y - last.center.y).toDouble()
                    ) > with(density) { 240.dp.toPx() }

                if (isFirstTarget || isBigJump) {
                    // First appearance or large jump across pages:
                    // Immediately aim at the new target position and fade in and expand at the target (eliminating the strange animation of full-screen diagonal dragging)
                    holeLeft.snapTo(optimalTargetRect.left)
                    holeTop.snapTo(optimalTargetRect.top)
                    holeRight.snapTo(optimalTargetRect.right)
                    holeBottom.snapTo(optimalTargetRect.bottom)
                    isFirstTarget = false
                    spotlightAlpha.animateTo(1f, animationSpec = tween(260, easing = FastOutSlowInEasing))
                } else {
                    // Close switching within the same area: smooth transition in place
                    launch { holeLeft.animateTo(optimalTargetRect.left, tween(300, easing = FastOutSlowInEasing)) }
                    launch { holeTop.animateTo(optimalTargetRect.top, tween(300, easing = FastOutSlowInEasing)) }
                    launch { holeRight.animateTo(optimalTargetRect.right, tween(300, easing = FastOutSlowInEasing)) }
                    launch { holeBottom.animateTo(optimalTargetRect.bottom, tween(300, easing = FastOutSlowInEasing)) }
                    if (spotlightAlpha.value < 1f) {
                        launch { spotlightAlpha.animateTo(1f, tween(200)) }
                    }
                }
                lastTargetRect = optimalTargetRect
            }
        }

        val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
        val scrimColor = if (isLight) {
            Color.Black.copy(alpha = 0.40f)
        } else {
            Color.Black.copy(alpha = 0.52f)
        }

        val primaryColor = MaterialTheme.colorScheme.primary

        // 1. Full-screen Canvas: Soft translucent mask + Hole clearing + Highlight shimmer border
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .pointerInput(targetRect, optimalTargetRect, onTargetClick) {
                    detectTapGestures { offset ->
                        // If the click falls within the current highlighted area, priority will be given to responding to the highlighted target behavior
                        if (targetRect != null && spotlightAlpha.value > 0.3f) {
                            val inHole = offset.x in optimalTargetRect.left..optimalTargetRect.right &&
                                offset.y in optimalTargetRect.top..optimalTargetRect.bottom
                            if (inHole) {
                                onTargetClick?.invoke() ?: onNext()
                                return@detectTapGestures
                            }
                        }
                        // Mask external clicks to intercept consumption to prevent accidental touching of elements behind them
                    }
                }
        ) {
            // Semi-transparent mask
            drawRect(color = scrimColor)

            if (spotlightAlpha.value > 0f) {
                val currentAlpha = spotlightAlpha.value
                val activeHoleLeft = holeLeft.value
                val activeHoleTop = holeTop.value
                val activeHoleWidth = holeRight.value - holeLeft.value
                val activeHoleHeight = holeBottom.value - holeTop.value

                if (activeHoleWidth > 0f && activeHoleHeight > 0f) {
                    // Digging holes
                    drawRoundRect(
                        color = Color.Transparent,
                        topLeft = Offset(activeHoleLeft, activeHoleTop),
                        size = Size(activeHoleWidth, activeHoleHeight),
                        cornerRadius = CornerRadius(holeRadiusPx, holeRadiusPx),
                        blendMode = BlendMode.Clear
                    )
                    // Highlight focus on outer border (solid line shimmer)
                    drawRoundRect(
                        color = primaryColor.copy(alpha = pulseAlpha * currentAlpha),
                        topLeft = Offset(activeHoleLeft, activeHoleTop),
                        size = Size(activeHoleWidth, activeHoleHeight),
                        cornerRadius = CornerRadius(holeRadiusPx, holeRadiusPx),
                        style = Stroke(width = 1.5.dp.toPx())
                    )
                    // Outer halo gloss (twice the luminous radius)
                    val glowPadding = 2.dp.toPx()
                    drawRoundRect(
                        color = primaryColor.copy(alpha = 0.20f * pulseAlpha * currentAlpha),
                        topLeft = Offset(activeHoleLeft - glowPadding, activeHoleTop - glowPadding),
                        size = Size(activeHoleWidth + glowPadding * 2, activeHoleHeight + glowPadding * 2),
                        cornerRadius = CornerRadius(holeRadiusPx + glowPadding, holeRadiusPx + glowPadding),
                        style = Stroke(width = 1.5.dp.toPx())
                    )
                }
            }
        }

        // 2. Instruction card: accurately anchor according to the measured height to avoid overlapping with the spotlight
        val cardWidthDp = 310.dp
        val cardWidthPx = with(density) { cardWidthDp.toPx() }
        var actualCardHeightPx by remember { mutableFloatStateOf(with(density) { 210.dp.toPx() }) }

        val targetCenterX = if (targetRect != null && spotlightAlpha.value > 0.1f) {
            (holeLeft.value + holeRight.value) / 2f
        } else {
            screenWidthPx * 0.5f
        }

        val cardLeftPx = if (isSheetStep) {
            (screenWidthPx - cardWidthPx) / 2f
        } else {
            (targetCenterX - cardWidthPx / 2f).coerceIn(
                cardMarginPx,
                (screenWidthPx - cardWidthPx - cardMarginPx).coerceAtLeast(cardMarginPx)
            )
        }

        val isBottomHalf = targetRect != null && ((holeTop.value + holeBottom.value) / 2f > screenHeightPx * 0.52f)
        val cardTopPx = if (isSheetStep) {
            // Bottom pop-up window steps: The pop-up window occupies the lower half of the screen, and the card is firmly centered and suspended in the safe area of the upper half of the screen, never blocked by the pop-up window
            (screenHeightPx * 0.10f).coerceIn(
                cardMarginPx + with(density) { 36.dp.toPx() },
                (screenHeightPx * 0.38f - actualCardHeightPx).coerceAtLeast(cardMarginPx + with(density) { 36.dp.toPx() })
            )
        } else if (targetRect == null || spotlightAlpha.value < 0.1f) {
            screenHeightPx * 0.38f
        } else if (isBottomHalf) {
            // The target is in the lower half of the screen: the card is above the target, and the distance between the bottom edge of the card and the highlighted top edge is strictly kept cardGapPx
            (holeTop.value - cardGapPx - actualCardHeightPx).coerceAtLeast(cardMarginPx)
        } else {
            // The target is in the upper half of the screen: the card is below the target, and the distance between the top edge of the card and the highlighted bottom edge is strictly kept cardGapPx
            (holeBottom.value + cardGapPx).coerceAtMost(screenHeightPx - actualCardHeightPx - cardMarginPx)
        }

        val animCardX by animateFloatAsState(
            targetValue = cardLeftPx,
            animationSpec = tween(280, easing = FastOutSlowInEasing),
            label = "CardX"
        )
        val animCardY by animateFloatAsState(
            targetValue = cardTopPx,
            animationSpec = tween(280, easing = FastOutSlowInEasing),
            label = "CardY"
        )

        Box(
            modifier = Modifier
                .offset { IntOffset(animCardX.roundToInt(), animCardY.roundToInt()) }
                .onSizeChanged { size ->
                    if (size.height > 0) {
                        actualCardHeightPx = size.height.toFloat()
                    }
                }
        ) {
            AnimatedContent(
                targetState = currentStep,
                transitionSpec = {
                    (fadeIn(tween(200, delayMillis = 40)) + slideInVertically(tween(200)) { it / 8 })
                        .togetherWith(fadeOut(tween(130)))
                },
                label = "CardContentTransition"
            ) { step ->
                SpotlightCard(
                    step = step,
                    onNext = onNext,
                    onSkip = onSkip,
                    modifier = Modifier.widthIn(max = cardWidthDp)
                )
            }
        }
    }
}

/**
 * High-quality instruction cards that fit the style of application development tools.
 */
@Composable
private fun SpotlightCard(
    step: OnboardingStep,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.semanticColors.cardSurface,
        tonalElevation = 1.dp,
        shadowElevation = 2.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.lg)
        ) {
            // Step Badge: Minimalist Pill Capsule
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(Radius.pill),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                ) {
                    Text(
                        text = stringResource(
                            R.string.onboarding_step_badge,
                            step.stepIndex,
                            OnboardingStep.totalSteps
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = Spacing.sm, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(Spacing.sm))

            // Step title
            Text(
                text = stringResource(step.titleRes),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Spacer(modifier = Modifier.height(Spacing.xs))

            // Step description
            Text(
                text = stringResource(step.descRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 20.sp
            )

            Spacer(modifier = Modifier.height(Spacing.lg))

            // Bottom operation area: Skip + Next/Finish
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onSkip,
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = 0.dp)
                ) {
                    Text(
                        text = stringResource(R.string.onboarding_skip),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                Button(
                    onClick = onNext,
                    shape = RoundedCornerShape(Radius.md),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.height(38.dp),
                    contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = 0.dp)
                ) {
                    Text(
                        text = stringResource(if (step.isLastStep) R.string.onboarding_done else R.string.onboarding_next),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

/**
 * Calculate the best focus drilling area based on the boundary of the target element in the root view, combined with the screen boundary and component features.
 *
 * 1. Compact small targets (such as IconButton top bar button, model switching key): focus symmetrically on its geometric visual center,
 *    Avoid the 48dp interactive hot zone superimposed padding causing large blocks to hit the wall and be cut off;
 * 2. Wide and large targets (input boxes, setting rows): maintain peripheral padding and perform screen edge anti-overflow clamping;
 * 3. Leave a safe distance [minEdgeMarginPx] at the edge of the screen to ensure that the rounded corners and breathing strokes are 100% fully visible and will never be cut off.
 */
private fun calculateOptimalHoleBounds(
    target: Rect,
    screenWidth: Float,
    screenHeight: Float,
    density: androidx.compose.ui.unit.Density
): Pair<Rect, Float> {
    val smallTargetThresholdPx = with(density) { 56.dp.toPx() }
    val minEdgeMarginPx = with(density) { 6.dp.toPx() }

    val isSmallTarget = target.width <= smallTargetThresholdPx && target.height <= smallTargetThresholdPx

    return if (isSmallTarget) {
        val targetSizePx = with(density) { 42.dp.toPx() }
        val halfSize = targetSizePx / 2f
        val centerX = target.center.x
        val centerY = target.center.y

        // Make sure it does not exceed the edge of the screen and keep minEdgeMarginPx
        val left = (centerX - halfSize).coerceIn(minEdgeMarginPx, (screenWidth - minEdgeMarginPx - targetSizePx).coerceAtLeast(minEdgeMarginPx))
        val top = (centerY - halfSize).coerceIn(minEdgeMarginPx, (screenHeight - minEdgeMarginPx - targetSizePx).coerceAtLeast(minEdgeMarginPx))
        val rect = Rect(left, top, left + targetSizePx, top + targetSizePx)
        val cornerRadiusPx = with(density) { 10.dp.toPx() }
        rect to cornerRadiusPx
    } else {
        val paddingPx = with(density) { 4.dp.toPx() }
        val left = (target.left - paddingPx).coerceAtLeast(minEdgeMarginPx)
        val top = (target.top - paddingPx).coerceAtLeast(minEdgeMarginPx)
        val right = (target.right + paddingPx).coerceAtMost(screenWidth - minEdgeMarginPx).coerceAtLeast(left)
        val bottom = (target.bottom + paddingPx).coerceAtMost(screenHeight - minEdgeMarginPx).coerceAtLeast(top)
        val rect = Rect(left, top, right, bottom)
        val cornerRadiusPx = with(density) { 12.dp.toPx() }
        rect to cornerRadiusPx
    }
}
