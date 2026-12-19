package vyme.ai.agent.feature.agent.domain.memory.personal

/**
 * Local, rule-based reading of a user message.
 *
 * Deliberately conservative: it only recognises stable, first-person statements and explicit
 * "remember that ..." requests. It never reads assistant text, never invents a fact and never
 * touches sensitive information unless the user explicitly asks to remember it.
 */
object PersonalMemoryExtractor {

    /** Longest stored value; the prompt does not need a paragraph per fact. */
    private const val MAX_VALUE = 160

    /** A single message should not produce an essay worth of memories. */
    private const val MAX_CANDIDATES = 4

    private val WHITESPACE = Regex("\\s+")

    private val EXPLICIT = Regex(
        "(?i)\\b(?:please\\s+)?(?:remember|note down|keep in mind|don'?t forget)\\s+(?:that\\s+)?(.+)"
    )

    private val NAME = Regex(
        "(?i)\\b(?:my name is|i'?m called|call me|you can call me)\\s+(\\p{L}[\\p{L}'\\- ]{0,30})"
    )

    private val LEARNING = Regex("(?i)\\bi(?:'?m| am)\\s+(?:currently\\s+)?learning\\s+([^.,;!?\\n]{2,80})")

    private val GOOD_AT = Regex(
        "(?i)\\bi(?:'?m| am)\\s+(?:good at|experienced (?:in|with)|comfortable with)\\s+([^.,;!?\\n]{2,80})"
    )

    private val PREFER = Regex("(?i)\\bi\\s+(?:really\\s+|usually\\s+)?prefer\\s+([^.,;!?\\n]{2,80})")

    private val LIKE = Regex("(?i)\\bi\\s+(?:really\\s+|also\\s+)?(?:like|love|enjoy)\\s+([^.,;!?\\n]{2,80})")

    private val DISLIKE = Regex(
        "(?i)\\bi\\s+(?:really\\s+)?(?:hate|dislike|don'?t like|do not like|avoid)\\s+([^.,;!?\\n]{2,80})"
    )

    private val WORKING_ON = Regex(
        "(?i)\\bi(?:'?m| am)\\s+(?:currently\\s+)?(?:working on|building|trying to build|making)\\s+([^.,;!?\\n]{2,80})"
    )

    private val WANT_TO = Regex(
        "(?i)\\bi\\s+(?:want|would like|hope|need)\\s+to\\s+([^.,;!?\\n]{2,80})"
    )

    private val STYLE = Regex(
        "(?i)\\b(?:be|keep (?:it|answers?|replies?)|reply|answer|explain)\\s+(?:more\\s+)?(concise|brief|short|direct|detailed|thorough|simple|slowly|in depth)\\b"
    )

    /** Health, money, credentials, location and other material better left unremembered by default. */
    private val SENSITIVE = Regex(
        "(?i)\\b(password|passcode|pin code|credit card|debit card|bank account|social security|" +
            "passport number|home address|my address|phone number|diagnos|illness|depress|therapy|" +
            "religion|religious|political|salary|income|debt|sexual|disability)\\b"
    )

    fun extract(message: String): List<PersonalMemoryCandidate> {
        val text = message.trim()
        if (text.length < 4) return emptyList()
        // A question is a request for information, not a statement about the user.
        if (text.endsWith("?")) return emptyList()

        val explicitFact = EXPLICIT.find(text)?.groupValues?.getOrNull(1)?.trim()
        val sensitive = SENSITIVE.containsMatchIn(text)
        // Reading a sensitive topic out of a normal sentence is not consent; an explicit
        // "remember that ..." is.
        if (sensitive && explicitFact.isNullOrBlank()) return emptyList()

        val found = LinkedHashMap<String, PersonalMemoryCandidate>()
        fun put(candidate: PersonalMemoryCandidate) {
            if (found.size >= MAX_CANDIDATES) return
            val value = clean(candidate.value)
            if (value.length < 2) return
            val key = candidate.key
            found.putIfAbsent("${candidate.category.storageKey}/$key", candidate.copy(value = value))
        }

        explicitFact?.let { put(classifyExplicit(it)) }

        name(text)?.let {
            put(
                PersonalMemoryCandidate(
                    PersonalMemoryCategory.IDENTITY,
                    PersonalMemoryKeys.PREFERRED_NAME,
                    it,
                    PersonalMemorySource.EXPLICIT
                )
            )
        }

        STYLE.find(text)?.groupValues?.getOrNull(1)?.let { style ->
            put(
                PersonalMemoryCandidate(
                    PersonalMemoryCategory.STYLE,
                    PersonalMemoryKeys.INTERACTION_STYLE,
                    "prefers ${style.lowercase()} answers",
                    PersonalMemorySource.INFERRED
                )
            )
        }

        LEARNING.find(text)?.groupValues?.getOrNull(1)?.let { topic ->
            put(objectCandidate(PersonalMemoryCategory.EXPERTISE, "learning_${PersonalMemoryKeys.slug(topic)}", "learning $topic"))
        }
        GOOD_AT.find(text)?.groupValues?.getOrNull(1)?.let { topic ->
            put(objectCandidate(PersonalMemoryCategory.EXPERTISE, PersonalMemoryKeys.slug(topic), "knows $topic"))
        }
        WORKING_ON.find(text)?.groupValues?.getOrNull(1)?.let { project ->
            put(objectCandidate(PersonalMemoryCategory.GOAL, PersonalMemoryKeys.slug(project), "working on $project"))
        }
        WANT_TO.find(text)?.groupValues?.getOrNull(1)?.let { goal ->
            put(objectCandidate(PersonalMemoryCategory.GOAL, PersonalMemoryKeys.slug(goal), "wants to $goal"))
        }
        PREFER.find(text)?.groupValues?.getOrNull(1)?.let { preference ->
            val objectOfPreference = preference.substringBefore(" over ").trim()
            put(
                objectCandidate(
                    PersonalMemoryCategory.PREFERENCE,
                    "prefers_${PersonalMemoryKeys.slug(objectOfPreference)}",
                    "prefers $preference"
                )
            )
        }
        LIKE.find(text)?.groupValues?.getOrNull(1)?.let { interest ->
            put(objectCandidate(PersonalMemoryCategory.INTEREST, PersonalMemoryKeys.slug(interest), interest))
        }
        DISLIKE.find(text)?.groupValues?.getOrNull(1)?.let { dislike ->
            put(
                objectCandidate(
                    PersonalMemoryCategory.PREFERENCE,
                    "dislikes_${PersonalMemoryKeys.slug(dislike)}",
                    "dislikes $dislike"
                )
            )
        }

        return found.values.toList()
    }

    /**
     * Category of an explicit request. "Remember that I prefer Kotlin" is a preference, not an
     * anonymous note, so the personality layer can use it.
     */
    private fun classifyExplicit(fact: String): PersonalMemoryCandidate {
        val value = clean(fact)
        PREFER.find(value)?.let {
            return PersonalMemoryCandidate(
                PersonalMemoryCategory.PREFERENCE,
                "prefers_${PersonalMemoryKeys.slug(it.groupValues[1].substringBefore(" over "))}",
                value,
                PersonalMemorySource.EXPLICIT
            )
        }
        LEARNING.find(value)?.let {
            return PersonalMemoryCandidate(
                PersonalMemoryCategory.EXPERTISE,
                "learning_${PersonalMemoryKeys.slug(it.groupValues[1])}",
                value,
                PersonalMemorySource.EXPLICIT
            )
        }
        WORKING_ON.find(value)?.let {
            return PersonalMemoryCandidate(
                PersonalMemoryCategory.GOAL,
                PersonalMemoryKeys.slug(it.groupValues[1]),
                value,
                PersonalMemorySource.EXPLICIT
            )
        }
        LIKE.find(value)?.let {
            return PersonalMemoryCandidate(
                PersonalMemoryCategory.INTEREST,
                PersonalMemoryKeys.slug(it.groupValues[1]),
                value,
                PersonalMemorySource.EXPLICIT
            )
        }
        return PersonalMemoryCandidate(
            PersonalMemoryCategory.OTHER,
            PersonalMemoryKeys.slug(value),
            value,
            PersonalMemorySource.EXPLICIT
        )
    }

    private fun name(text: String): String? {
        val raw = NAME.find(text)?.groupValues?.getOrNull(1)?.trim() ?: return null
        val firstLine = raw.lineSequence().first().trim()
        // "call me later" / "call me when you are ready" are not names.
        val stopWords = setOf("later", "when", "if", "back", "again", "now", "tomorrow", "maybe")
        if (firstLine.lowercase() in stopWords) return null
        val cleaned = firstLine.trim().trimEnd('.', ',', '!', ';', ':').trim()
        if (cleaned.length !in 1..30) return null
        return cleaned
    }

    private fun objectCandidate(
        category: PersonalMemoryCategory,
        key: String,
        value: String
    ) = PersonalMemoryCandidate(category, key, value, PersonalMemorySource.INFERRED)

    private fun clean(raw: String): String {
        val text = raw
            .replace(WHITESPACE, " ")
            .trim()
            .trimEnd('.', ',', '!', ';', ':')
            .trim()
        return if (text.length <= MAX_VALUE) text else text.take(MAX_VALUE).trimEnd() + "…"
    }
}
