package vyme.ai.agent.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.styropyr0.prismal.PrismalBackdrop
import com.styropyr0.prismal.PrismalGlassSurface
import com.styropyr0.prismal.shapes.PrismalRoundedRectangle
import com.styropyr0.prismal.sources.PrismalGlassLayer
import com.styropyr0.prismal.sources.prismalGlassLayer
import com.styropyr0.prismal.sources.rememberPrismalGlassLayer

/**
 * Liquid Glass Scaffold (based on PrismalAGSL).
 *
 * Three usage rules, please keep them when changing:
 *
 * 1. **Only one backdrop**: Only one layer of [rememberChatGlassLayer] is allowed to be created in an interface, and use
 *    [Modifier.glassBackdrop] is hung on "Content behind the glass" (the chat page is a message list).
 *    Multiple full-screen backdrop captures will significantly increase GPU and memory overhead - which is exactly what is mentioned in the requirements to avoid.
 *    All glass elements (title bar/input area/to-do floating layer) share this layer instead of sampling individually.
 *
 * 2. **Only partial surface**: The glass only appears on the above-mentioned floating layers, and the main body of the page is still ordinary content.
 *
 * 3. **Don’t judge the API level yourself**: PrismalAGSL comes with three levels of downgrade
 *    (API 25-30 Matte → 31-32 RenderEffect Blur → 33+ Full AGSL Refraction/Dispersion),
 *    We do not call RuntimeShader in the business code, nor do we write the Build.VERSION branch.
 *    Otherwise it will break the compatibility range of Android 8.0 (minSdk 26).
 *    The refraction/dispersion parameters will be ignored internally in the library on lower versions, and only highlight overlays (self-painted gradients) will always take effect.
 */

/** The only background sampling layer of the interface; after creation, you need to use [Modifier.glassBackdrop] to hang it on the background content. */
@Composable
fun rememberChatGlassLayer(): PrismalGlassLayer = rememberPrismalGlassLayer()

/** Register a certain subtree as the background source of the glass (each interface should only be hung in one place). */
fun Modifier.glassBackdrop(layer: PrismalGlassLayer): Modifier = this.prismalGlassLayer(layer)

/** Glass brightness status: [luminance] is left to the glass for adaptive tuning, and [contentColor] is used as the foreground color of the text on the glass. */
@androidx.compose.runtime.Stable
class GlassLuminanceState(
    val luminance: Float,
    val contentColor: Color
)

/**
 * Glass brightness and foreground color (topic derivation, zero sampling).
 *
 * History: Originally used PrismalAGSL's rememberPrismalAdaptiveLuminance - it pairs every 600~1500ms
 * Do a toImageBitmap + readPixels GPU→CPU readback on the background layer (sampling is denser when scrolling),
 * Forces the rendering pipeline to flush every time it is read back, which is the source of periodic small freezes during scrolling/streaming.
 * The background of the chat page is inherently dark/bright under the dark/light theme. The theme-derived value is almost consistent with the measured brightness.
 * Therefore, it is changed to a zero-cost static value; the adaptiveTuning inside PrismalGlassSurface will still work based on this value.
 * [source] / [enabled] is only reserved to maintain signature compatibility and will no longer participate in sampling.
 */
@Composable
fun rememberGlassLuminance(
    source: PrismalGlassLayer,
    enabled: Boolean = true
): GlassLuminanceState {
    val surface = MaterialTheme.colorScheme.surface
    val contentColor = MaterialTheme.colorScheme.onSurface
    return remember(surface, contentColor) {
        val dark = surface.luminance() <= 0.5f
        GlassLuminanceState(
            luminance = if (dark) 0.12f else 0.92f,
            contentColor = contentColor
        )
    }
}

/**
 * Unified liquid glass container.
 *
 * The light sensing source is divided into three layers, each of which is indispensable:
 * 1. **AGSL refraction band** ([refractionHeight] / [refractionAmount] / [chromaticAberration] /
 *    [depthEffect]): Edge arc bulge + RGB dispersion, the content is truly "bent" when it slides to the edge of the glass,
 *    This is the core of the "liquid" feeling - no refraction parameters were transmitted before, and the glass was just a frosted plate;
 * 2. **vibrancy** ([saturation] / [contrast]): Improve the saturation and micro-contrast of the sampling background,
 *    Let the color on the back "see through" instead of turning into gray;
 * 3. **Self-painted highlight** ([specularHighlight]): oblique gradient sheen + top specular bright band +
 *    A rim light stroke that is bright at the top and dark at the bottom, simulating polished reflection; all APIs are in effect and does not depend on AGSL.
 *
 * - [cornerRadius]: Large rounded corner, the basic form of liquid glass;
 * - [tintAlpha]: extremely low, only very light surface tint is used to avoid becoming a "large area of translucent white block";
 * - [adaptiveLuminance] + [luminance]: Let the blur and color adapt to the brightness of the background while maintaining the lower limit of contrast.
 */
@Composable
fun GlassSurface(
    /**
     * Background sampling layer; when null, it is downgraded to a normal container of "translucent surface + very light stroke".
     * In this way, the caller does not have to write two sets of layouts, and the glass switch only needs to pass null / non-null.
     */
    backdrop: PrismalBackdrop?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    blurRadius: Dp = 12.dp,
    tintAlpha: Float = 0.10f,
    adaptiveLuminance: Boolean = true,
    luminance: () -> Float = { 0.5f },
    /** Refraction band thickness (width of arc-shaped ridge inward from edge); 0.dp turns off refraction. */
    refractionHeight: Dp = 14.dp,
    /** Refraction bending strength (pixel-level displacement); the larger the value, the more obvious the edge distortion. */
    refractionAmount: Dp = 30.dp,
    /** RGB dispersion strength [0,1], iridescent edges at refractive band edges; 0 off. */
    chromaticAberration: Float = 0.16f,
    /** Sampling background saturation improvement (iOS vibrancy); 1f = no improvement. */
    saturation: Float = 1.35f,
    /** Top specular highlight and rim light stroke (self-drawn, fully API effective). */
    specularHighlight: Boolean = true,
    content: @Composable BoxScope.() -> Unit
) {
    if (backdrop == null) {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(cornerRadius))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.98f))
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    RoundedCornerShape(cornerRadius)
                ),
            content = content
        )
        return
    }
    val density = LocalDensity.current
    PrismalGlassSurface(
        backdrop = backdrop,
        modifier = modifier,
        shape = { PrismalRoundedRectangle(cornerRadius) },
        adaptiveLuminance = adaptiveLuminance,
        luminance = luminance,
        blurRadius = blurRadius,
        tint = MaterialTheme.colorScheme.surface,
        tintAlpha = tintAlpha,
        saturation = saturation,
        contrast = 1.04f,
        refractionHeightPx = with(density) { refractionHeight.toPx() },
        refractionAmountPx = with(density) { refractionAmount.toPx() },
        depthEffect = true,
        chromaticAberration = chromaticAberration
    ) {
        if (specularHighlight) {
            GlassSheenOverlay(cornerRadius = cornerRadius)
        }
        content()
        if (specularHighlight) {
            GlassRimOverlay(cornerRadius = cornerRadius)
        }
    }
}

/**
 * Glass volume light: oblique sheen (upper left slightly bright, bottom extremely light reflective) + top specular highlight strip.
 * Drawn under the content, it only provides the sense of volume of "light passing through the glass" and does not interfere with reading.
 *
 * Brush remember: 3 new Brush objects are no longer allocated every frame when GlassSurface is reorganized.
 * Reduce GC pressure during scrolling/streaming output with GPU shader pipeline rebuilds.
 */
@Composable
private fun BoxScope.GlassSheenOverlay(cornerRadius: Dp) {
    val shape = RoundedCornerShape(cornerRadius)
    // Under the light theme, the background itself is bright, and the highlights should be more restrained to avoid being completely white.
    val scale = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) 0.55f else 1f
    val sheenBrush = remember(scale) {
        Brush.linearGradient(
            0.0f to Color.White.copy(alpha = 0.10f * scale),
            0.22f to Color.White.copy(alpha = 0.03f * scale),
            0.5f to Color.Transparent,
            1.0f to Color.White.copy(alpha = 0.05f * scale),
            start = Offset.Zero,
            end = Offset.Infinite
        )
    }
    val specularBrush = remember(scale) {
        Brush.verticalGradient(
            0.0f to Color.White.copy(alpha = 0.22f * scale),
            1.0f to Color.Transparent
        )
    }
    Box(
        modifier = Modifier
            .matchParentSize()
            .clip(shape)
            .background(sheenBrush)
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(16.dp)
            .align(Alignment.TopCenter)
            .clip(shape)
            .background(specularBrush)
    )
}

/**
 * Rim light stroke: the upper edge is bright, the side edge is weak, and the lower edge bounces back a little reflection - the edge reflection of polished glass.
 * is drawn on top of the content (only 1dp, does not cover the content), allowing the glass outline to remain clear on complex backgrounds.
 */
@Composable
private fun BoxScope.GlassRimOverlay(cornerRadius: Dp) {
    val scale = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) 0.5f else 1f
    val rimBrush = remember(scale) {
        Brush.verticalGradient(
            0.0f to Color.White.copy(alpha = 0.55f * scale),
            0.12f to Color.White.copy(alpha = 0.20f * scale),
            0.5f to Color.White.copy(alpha = 0.07f * scale),
            1.0f to Color.White.copy(alpha = 0.30f * scale)
        )
    }
    Box(
        modifier = Modifier
            .matchParentSize()
            .border(
                width = 1.dp,
                brush = rimBrush,
                shape = RoundedCornerShape(cornerRadius)
            )
    )
}
