package vyme.ai.agent.core.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import vyme.ai.agent.R

/**
 * App font families built from the fonts in `Fonts/`.
 *
 * - [Sans] / [SansItalic]: Anthropic Sans Text — chat input, user messages, secondary prose.
 * - [Serif] / [SerifItalic]: Anthropic Serif Text — assistant prose, chat titles, section titles.
 * - [Interface] / [InterfaceLarge]: Anthropic Interface — sidebar, buttons, labels.
 * - [Display]: Aaargh — brand wordmark and welcome heading.
 * - [Rounded]: ABeeZee — meta labels and section captions.
 * - [Mono] / [MonoCode]: JetBrains Mono — code, stats, keyboard hints.
 * - [Numeric]: Nunito Medium — counts and numeric badges.
 */
object AppFonts {
    val Sans = FontFamily(
        Font(R.font.anthropic_sans, FontWeight.Light),
        Font(R.font.anthropic_sans, FontWeight.Normal),
        Font(R.font.anthropic_sans, FontWeight.Medium),
        Font(R.font.anthropic_sans, FontWeight.SemiBold),
        Font(R.font.anthropic_sans, FontWeight.Bold)
    )
    val SansItalic = FontFamily(
        Font(R.font.anthropic_sans_italic, FontWeight.Normal, FontStyle.Italic)
    )
    val Serif = FontFamily(
        Font(R.font.anthropic_serif, FontWeight.Normal),
        Font(R.font.anthropic_serif, FontWeight.Medium),
        Font(R.font.anthropic_serif, FontWeight.SemiBold),
        Font(R.font.anthropic_serif, FontWeight.Bold)
    )
    val SerifItalic = FontFamily(
        Font(R.font.anthropic_serif_italic, FontWeight.Normal, FontStyle.Italic)
    )
    val Interface = FontFamily(
        Font(R.font.anthropic_interface, FontWeight.Normal),
        Font(R.font.anthropic_interface_large, FontWeight.Medium),
        Font(R.font.anthropic_interface_large, FontWeight.SemiBold),
        Font(R.font.anthropic_interface_large, FontWeight.Bold)
    )
    val Display = FontFamily(Font(R.font.aaargh, FontWeight.Normal))
    val Rounded = FontFamily(Font(R.font.abeezee, FontWeight.Normal))
    val Numeric = FontFamily(Font(R.font.nunito_medium, FontWeight.Normal))
    val Mono = FontFamily(Font(R.font.jetbrains_mono_regular, FontWeight.Normal))
    /** JetBrains Mono NL: keeps the system fallback for sub/superscript code glyphs. */
    val MonoCode = FontFamily(Font(R.font.jetbrains_mono_nl, FontWeight.Normal))
}
