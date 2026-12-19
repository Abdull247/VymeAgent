package vyme.ai.agent.feature.agent.domain.memory.personal

/**
 * Category of one personal memory.
 *
 * [storageKey] is written to the database, so the enum can grow with new categories without a
 * schema migration: a row that carries an unknown key falls back to [OTHER].
 */
enum class PersonalMemoryCategory(val storageKey: String) {
    IDENTITY("identity"),
    INTEREST("interest"),
    EXPERTISE("expertise"),
    PREFERENCE("preference"),
    GOAL("goal"),
    STYLE("style"),
    OTHER("other");

    companion object {
        fun fromStorage(raw: String?): PersonalMemoryCategory =
            entries.firstOrNull { it.storageKey == raw } ?: OTHER
    }
}

/**
 * Where a fact came from. Only [ONBOARDING] and [EXPLICIT] count as user-confirmed;
 * [INFERRED] facts are kept but must never be presented as certain.
 */
enum class PersonalMemorySource(val storageKey: String) {
    ONBOARDING("onboarding"),
    EXPLICIT("explicit"),
    INFERRED("inferred");

    companion object {
        fun fromStorage(raw: String?): PersonalMemorySource =
            entries.firstOrNull { it.storageKey == raw } ?: INFERRED
    }
}

/** One stored fact about the user. */
data class PersonalMemory(
    val id: String,
    val category: PersonalMemoryCategory,
    val key: String,
    val value: String,
    val source: PersonalMemorySource,
    val confidence: Float,
    val sessionId: String?,
    val createdAt: Long,
    val updatedAt: Long
)

/** A fact a [PersonalMemoryRepository] may store; [key] identifies it inside [category]. */
data class PersonalMemoryCandidate(
    val category: PersonalMemoryCategory,
    val key: String,
    val value: String,
    val source: PersonalMemorySource
)

/** Stable keys shared by onboarding, extraction and the prompt renderer. */
object PersonalMemoryKeys {
    const val PREFERRED_NAME = "preferred_name"
    const val INTERACTION_STYLE = "interaction_style"

    /** Lowercase attribute slug: letters and digits only, single underscores between words. */
    fun slug(raw: String): String {
        val text = raw.lowercase()
            .map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("")
        return text.split(' ')
            .filter { it.isNotBlank() }
            .joinToString("_")
            .take(48)
            .ifBlank { "note" }
    }
}
