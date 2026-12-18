package vyme.ai.agent.core.util

/**
 * App supported language list.
 *
 * When extending a new language, just add an item to this list and create the corresponding res/values-xx/strings.xml.
 * Just update res/xml/locales_config.xml synchronously without changing other codes.
 *
 * @property tag BCP-47 language tag。
 * @property displayName The readme name of the language (written in its own language), used for the display of the language selection list.
 */
data class SupportedLanguage(
    val tag: String,
    val displayName: String
)

object LanguageRegistry {

    /** Follows the placeholder value of the system, not a real language tag. */
    const val FOLLOW_SYSTEM = ""

    val languages: List<SupportedLanguage> = listOf(
        SupportedLanguage("en", "English")
    )

    /** Determine whether the tag is a supported real language (excluding [FOLLOW_SYSTEM]). */
    fun isSupported(tag: String): Boolean = languages.any { it.tag == tag }
}
