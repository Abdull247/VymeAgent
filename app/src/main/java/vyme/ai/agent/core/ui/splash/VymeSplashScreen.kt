package vyme.ai.agent.core.ui.splash

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.AppFonts

/** How long the splash stays fully visible before it starts to fade. */
private const val SPLASH_HOLD_MS = 3000L

/** Length of the fade into the first screen. */
private const val SPLASH_EXIT_MS = 420L

/**
 * Themed cold-start splash: logo in the middle, product name near the bottom.
 *
 * It reads only [MaterialTheme] colours, so it follows the selected theme and the system
 * light/dark setting. [onFinished] fires once the fade-out is complete.
 */
@Composable
fun VymeSplashScreen(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
    holdMs: Long = SPLASH_HOLD_MS,
) {
    var visible by remember { mutableStateOf(false) }
    var labelVisible by remember { mutableStateOf(false) }
    var exiting by remember { mutableStateOf(false) }

    val logoAlpha by animateFloatAsState(
        targetValue = if (visible && !exiting) 1f else 0f,
        animationSpec = tween(if (exiting) SPLASH_EXIT_MS.toInt() else 520, easing = FastOutSlowInEasing),
        label = "splash-logo-alpha",
    )
    val logoScale by animateFloatAsState(
        targetValue = if (visible) 1f else 0.92f,
        animationSpec = tween(700, easing = FastOutSlowInEasing),
        label = "splash-logo-scale",
    )
    val labelAlpha by animateFloatAsState(
        targetValue = if (labelVisible && !exiting) 1f else 0f,
        animationSpec = tween(if (exiting) SPLASH_EXIT_MS.toInt() else 480, easing = FastOutSlowInEasing),
        label = "splash-label-alpha",
    )

    LaunchedEffect(Unit) {
        visible = true
        delay(240)
        labelVisible = true
        delay(holdMs)
        exiting = true
        delay(SPLASH_EXIT_MS)
        onFinished()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(240.dp)
                .graphicsLayer {
                    alpha = logoAlpha
                    scaleX = logoScale
                    scaleY = logoScale
                }
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.04f),
                            Color.Transparent,
                        ),
                    )
                ),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.mipmap.ic_launcher_foreground),
                contentDescription = null,
                modifier = Modifier.size(132.dp),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 64.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.app_name),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.72f),
                fontFamily = AppFonts.Interface,
                fontWeight = FontWeight.Normal,
                fontSize = 15.sp,
                letterSpacing = 0.6.sp,
                modifier = Modifier.alpha(labelAlpha),
            )
        }
    }
}
