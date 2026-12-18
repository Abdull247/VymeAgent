package vyme.ai.agent.core.theme

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import vyme.ai.agent.R

/** A complete color matching of a theme in a certain light and dark mode. */
data class AppThemeColors(
    val colorScheme: ColorScheme,
    val semanticColors: AppSemanticColors
)

/**
 * Derive the minimum seed set required for the entire color palette.
 *
 * Only describes the 10 key colors of "What does this theme look like", and the remaining Material slots are the same as [AppSemanticColors] The 23 semantic colors of
 * are all derived by [deriveThemeColors], and new themes do not need to be manually adjusted one by one.
 */
data class AppThemeSeed(
    val primary: Color,
    val secondary: Color,
    val tertiary: Color,
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val outline: Color,
    val outlineVariant: Color
)

/**
 * App color themes.
 *
 * [DEFAULT] keeps the hand-tuned brand blue; the shipped default look is [COFFEE]. Both a
 * missing saved choice and an unrecognized id fall back to it.
 */
data class AppThemePreset(
    val id: String,
    @param:StringRes val nameRes: Int,
    val light: AppThemeColors,
    val dark: AppThemeColors
) {
    /** Selector color block preview: main color and page background color. */
    fun previewColors(dark: Boolean): Pair<Color, Color> {
        val colors = if (dark) this.dark else this.light
        return colors.colorScheme.primary to colors.semanticColors.pageBackground
    }

    companion object {
        /** Brand blue: the historical default, colors hand-tuned rather than derived. */
        val DEFAULT = AppThemePreset(
            id = "default",
            nameRes = R.string.theme_preset_default,
            light = AppThemeColors(LightColorScheme, LightSemanticColors),
            dark = AppThemeColors(DarkColorScheme, DarkSemanticColors)
        )

        /** Coffee: warm terracotta + paper-white surfaces (Anthropic brand hues). Shipped default. */
        val COFFEE = fromSeeds(
            id = "coffee",
            nameRes = R.string.theme_preset_coffee,
            lightSeed = AppThemeSeed(
                primary = Color(0xFFC15F3C),
                secondary = Color(0xFF6A9BCC),
                tertiary = Color(0xFF788C5D),
                background = Color(0xFFF5F3EC),
                surface = Color(0xFFFCFBF7),
                surfaceVariant = Color(0xFFEDEAE0),
                onSurface = Color(0xFF141413),
                onSurfaceVariant = Color(0xFF6B6761),
                outline = Color(0xFFB0AEA5),
                outlineVariant = Color(0xFFE4E0D4)
            ),
            darkSeed = AppThemeSeed(
                primary = Color(0xFFE08A6B),
                secondary = Color(0xFF8FB4DB),
                tertiary = Color(0xFF9AAF7C),
                background = Color(0xFF1A1917),
                surface = Color(0xFF232220),
                surfaceVariant = Color(0xFF2E2C29),
                onSurface = Color(0xFFFAF9F5),
                onSurfaceVariant = Color(0xFFB0AEA5),
                outline = Color(0xFF6B6862),
                outlineVariant = Color(0xFF373734)
            )
        )

        /** Graphite: Neutral cool gray, weakening color interference. */
        val GRAPHITE = fromSeeds(
            id = "graphite",
            nameRes = R.string.theme_preset_graphite,
            lightSeed = AppThemeSeed(
                primary = Color(0xFF3F4650),
                secondary = Color(0xFF6B7280),
                tertiary = Color(0xFF0E7490),
                background = Color(0xFFF2F3F5),
                surface = Color(0xFFFBFBFC),
                surfaceVariant = Color(0xFFE9EAED),
                onSurface = Color(0xFF17191C),
                onSurfaceVariant = Color(0xFF5C6169),
                outline = Color(0xFFA6ABB3),
                outlineVariant = Color(0xFFDFE1E5)
            ),
            darkSeed = AppThemeSeed(
                primary = Color(0xFFB9C0CC),
                secondary = Color(0xFF8B93A0),
                tertiary = Color(0xFF22D3EE),
                background = Color(0xFF101114),
                surface = Color(0xFF191B1F),
                surfaceVariant = Color(0xFF23262B),
                onSurface = Color(0xFFECEDEF),
                onSurfaceVariant = Color(0xFF9BA1AA),
                outline = Color(0xFF5E646D),
                outlineVariant = Color(0xFF2F333A)
            )
        )

        /** Forest: low saturation green, not dazzling when reading code for a long time. */
        val FOREST = fromSeeds(
            id = "forest",
            nameRes = R.string.theme_preset_forest,
            lightSeed = AppThemeSeed(
                primary = Color(0xFF15803D),
                secondary = Color(0xFF0F766E),
                tertiary = Color(0xFFB45309),
                background = Color(0xFFF1F7F2),
                surface = Color(0xFFFBFDFB),
                surfaceVariant = Color(0xFFE3EFE5),
                onSurface = Color(0xFF12211A),
                onSurfaceVariant = Color(0xFF4F6357),
                outline = Color(0xFF9CB4A3),
                outlineVariant = Color(0xFFD8E7DB)
            ),
            darkSeed = AppThemeSeed(
                primary = Color(0xFF4ADE80),
                secondary = Color(0xFF2DD4BF),
                tertiary = Color(0xFFFBBF24),
                background = Color(0xFF0A1410),
                surface = Color(0xFF12201A),
                surfaceVariant = Color(0xFF1B2E24),
                onSurface = Color(0xFFE6F2E9),
                onSurfaceVariant = Color(0xFF9CB8A6),
                outline = Color(0xFF567A63),
                outlineVariant = Color(0xFF263B2F)
            )
        )

        /** Charcoal: neutral warm grays with white accents. */
        val CHARCOAL = fromSeeds(
            id = "charcoal",
            nameRes = R.string.theme_preset_charcoal,
            lightSeed = AppThemeSeed(
                primary = Color(0xFF141413),
                secondary = Color(0xFF5E5D59),
                tertiary = Color(0xFF788C5D),
                background = Color(0xFFFAF9F5),
                surface = Color(0xFFFFFFFF),
                surfaceVariant = Color(0xFFF0EEE6),
                onSurface = Color(0xFF141413),
                onSurfaceVariant = Color(0xFF5E5D59),
                outline = Color(0xFFB0AEA5),
                outlineVariant = Color(0xFFE5E4DF)
            ),
            darkSeed = AppThemeSeed(
                primary = Color(0xFFFFFFFF),
                secondary = Color(0xFFC3C2B7),
                tertiary = Color(0xFF9AAF7C),
                background = Color(0xFF111111),
                surface = Color(0xFF1A1A1A),
                surfaceVariant = Color(0xFF262626),
                onSurface = Color(0xFFFFFFFF),
                onSurfaceVariant = Color(0xFFC3C2B7),
                outline = Color(0xFF6E6E6A),
                outlineVariant = Color(0xFF333333)
            )
        ).let { preset ->
            preset.copy(
                light = preset.light.withChatColors(
                    chrome = Color(0xFFFFFFFF),
                    buttonFill = Color(0xFFF0EEE6),
                    send = Color(0xFF141413)
                ),
                dark = preset.dark.withChatColors(
                    chrome = Color(0xFF1A1A1A),
                    buttonFill = Color(0xFF2F2F2F),
                    send = Color(0xFFFFFFFF)
                )
            )
        }

        val ALL_PRESETS = listOf(DEFAULT, COFFEE, GRAPHITE, FOREST, CHARCOAL)

        private fun AppThemeColors.withChatColors(chrome: Color, buttonFill: Color, send: Color) =
            copy(
                semanticColors = semanticColors.copy(
                    chatChrome = chrome,
                    chatButtonFill = buttonFill,
                    sendButton = send
                )
            )

        fun findById(id: String?): AppThemePreset =
            ALL_PRESETS.firstOrNull { it.id == id } ?: CHARCOAL

        private fun fromSeeds(
            id: String,
            @StringRes nameRes: Int,
            lightSeed: AppThemeSeed,
            darkSeed: AppThemeSeed
        ) = AppThemePreset(
            id = id,
            nameRes = nameRes,
            light = deriveThemeColors(lightSeed, dark = false),
            dark = deriveThemeColors(darkSeed, dark = true)
        )
    }
}

/** System-level dynamic color picking (Monet) is available since Android 12, and lower version devices cannot read the wallpaper palette. */
val isDynamicColorSupported: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Functional color benchmark: The hues of success / warning / info are fixed across themes, and only switch with light and dark to prevent "success" from changing to another color in a certain theme. */
private object FunctionalHues {
    val LightSuccess = Color(0xFF22C55E)
    val LightWarning = Color(0xFFF59E0B)
    val LightInfo = Color(0xFF0284C7)
    val LightError = Color(0xFFDC2626)

    val DarkSuccess = Color(0xFF4ADE80)
    val DarkWarning = Color(0xFFFBBF24)
    val DarkInfo = Color(0xFF38BDF8)
    val DarkError = Color(0xFFF87171)
}

/** Derive complete Material slots and semantic colors from seeds. */
fun deriveThemeColors(seed: AppThemeSeed, dark: Boolean): AppThemeColors =
    AppThemeColors(
        colorScheme = deriveColorScheme(seed, dark),
        semanticColors = deriveSemanticColors(seed, dark)
    )

/**
 * Monet color selection: The system only provides the Material slot, and the semantic color needs to be deduced from it, otherwise it will appear
 * The main color changes with the wallpaper, but the background color of the card and the status color still stay at the fragmented feeling of the old theme.
 */
fun deriveDynamicThemeColors(scheme: ColorScheme, dark: Boolean): AppThemeColors {
    val seed = AppThemeSeed(
        primary = scheme.primary,
        secondary = scheme.secondary,
        tertiary = scheme.tertiary,
        background = scheme.background,
        surface = scheme.surface,
        surfaceVariant = scheme.surfaceVariant,
        onSurface = scheme.onSurface,
        onSurfaceVariant = scheme.onSurfaceVariant,
        outline = scheme.outline,
        outlineVariant = scheme.outlineVariant
    )
    return AppThemeColors(
        // surfaceTint remains consistent with its own theme to avoid overlapping dyeing of M3 components by height.
        colorScheme = scheme.copy(surfaceTint = if (dark) Color.Transparent else scheme.surface),
        semanticColors = deriveSemanticColors(seed, dark)
    )
}

private fun deriveColorScheme(seed: AppThemeSeed, dark: Boolean): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val error = if (dark) FunctionalHues.DarkError else FunctionalHues.LightError
    return base.copy(
        primary = seed.primary,
        onPrimary = seed.primary.contentColor(seed, dark),
        primaryContainer = seed.primary.container(seed, dark),
        onPrimaryContainer = seed.primary.onContainer(dark),
        secondary = seed.secondary,
        onSecondary = seed.secondary.contentColor(seed, dark),
        secondaryContainer = seed.secondary.container(seed, dark),
        onSecondaryContainer = seed.secondary.onContainer(dark),
        tertiary = seed.tertiary,
        onTertiary = seed.tertiary.contentColor(seed, dark),
        tertiaryContainer = seed.tertiary.container(seed, dark),
        onTertiaryContainer = seed.tertiary.onContainer(dark),
        background = seed.background,
        onBackground = seed.onSurface,
        surface = seed.surface,
        onSurface = seed.onSurface,
        surfaceVariant = seed.surfaceVariant,
        onSurfaceVariant = seed.onSurfaceVariant,
        surfaceTint = if (dark) Color.Transparent else seed.surface,
        // M3 components (BottomSheet / Dialog / DropdownMenu) default to surfaceContainer* instead of surface.
        // Not covering will expose the pure white and lavender of the Material baseline.
        surfaceContainerLowest = if (dark) lerp(seed.background, Color.Black, 0.25f) else seed.surface,
        surfaceContainerLow = if (dark) seed.background else lerp(seed.surface, seed.background, 0.45f),
        surfaceContainer = if (dark) seed.surface else seed.background,
        surfaceContainerHigh = seed.surfaceVariant,
        surfaceContainerHighest = lerp(seed.surfaceVariant, seed.onSurface, if (dark) 0.08f else 0.05f),
        surfaceBright = if (dark) lerp(seed.surface, seed.onSurface, 0.12f) else seed.surface,
        surfaceDim = if (dark) seed.background else lerp(seed.background, seed.onSurface, 0.10f),
        inverseSurface = seed.onSurface,
        inverseOnSurface = seed.surface,
        outline = seed.outline,
        outlineVariant = seed.outlineVariant,
        error = error,
        onError = error.contentColor(seed, dark),
        errorContainer = error.container(seed, dark),
        onErrorContainer = error.onContainer(dark),
        scrim = Color.Black
    )
}

private fun deriveSemanticColors(seed: AppThemeSeed, dark: Boolean): AppSemanticColors {
    val success = if (dark) FunctionalHues.DarkSuccess else FunctionalHues.LightSuccess
    val warning = if (dark) FunctionalHues.DarkWarning else FunctionalHues.LightWarning
    val info = if (dark) FunctionalHues.DarkInfo else FunctionalHues.LightInfo
    val error = if (dark) FunctionalHues.DarkError else FunctionalHues.LightError
    val overlayAlpha = if (dark) 0.20f else 0.15f

    return AppSemanticColors(
        success = success,
        onSuccess = success.contentColor(seed, dark),
        successContainer = success.container(seed, dark),
        onSuccessContainer = success.onContainer(dark),
        warning = warning,
        onWarning = warning.contentColor(seed, dark),
        warningContainer = warning.container(seed, dark),
        onWarningContainer = warning.onContainer(dark),
        info = info,
        onInfo = info.contentColor(seed, dark),
        infoContainer = info.container(seed, dark),
        onInfoContainer = info.onContainer(dark),
        diffAdd = success,
        diffAddBg = success.copy(alpha = overlayAlpha),
        diffRemove = error,
        diffRemoveBg = error.copy(alpha = overlayAlpha),
        subtleText = lerp(seed.onSurfaceVariant, seed.surface, 0.25f),
        subtleBorder = seed.outlineVariant,
        cardSurface = seed.surface,
        pageBackground = seed.background,
        mutedSurface = seed.surfaceVariant,
        capsuleSurface = lerp(seed.surfaceVariant, seed.onSurface, 0.07f),
        buttonMutedBg = lerp(seed.surfaceVariant, seed.onSurface, 0.03f)
    )
}

/** When this color is used as the background, whether the text on it is near white or near black is judged according to its own brightness, and mixed into the theme color temperature to avoid pure black and white. */
private fun Color.contentColor(seed: AppThemeSeed, dark: Boolean): Color {
    val light = if (dark) seed.onSurface else seed.surface
    val deep = if (dark) seed.background else seed.onSurface
    return if (luminance() > 0.45f) lerp(deep, this, 0.12f) else lerp(light, this, 0.08f)
}

/** The bottom of the container of this color: move closer to the theme surface color, so that the status color blends into the current theme instead of being an abrupt independent color block. */
private fun Color.container(seed: AppThemeSeed, dark: Boolean): Color =
    lerp(this, seed.surface, if (dark) 0.78f else 0.86f)

/** Text on the bottom of the container: darken in light mode and brighten in dark mode to ensure contrast with [container]. */
private fun Color.onContainer(dark: Boolean): Color =
    if (dark) lerp(this, Color.White, 0.30f) else lerp(this, Color.Black, 0.45f)
