package vyme.ai.agent.feature.agent.domain.memory.personal

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.data.local.dao.PersonalMemoryDao
import vyme.ai.agent.feature.agent.data.local.entity.PersonalMemoryEntity
import vyme.ai.agent.feature.agent.data.local.entity.PersonalProfileEntity

/**
 * Local-first personal memory.
 *
 * - The only store is Room ([PersonalMemoryDao]); no Markdown/JSON file is written per fact.
 * - Callers never see a memory operation in the chat: nothing here produces a message, a tool call
 *   or a UI event. Failures are logged and swallowed.
 * - Writes and reads run on [Dispatchers.IO] inside a process-wide scope, so a turn never waits
 *   for a nonessential write.
 */
@Singleton
class PersonalMemoryRepository @Inject constructor(
    private val dao: PersonalMemoryDao
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _onboarding = MutableStateFlow<PersonalOnboardingState>(PersonalOnboardingState.Unknown)
    val onboarding: StateFlow<PersonalOnboardingState> = _onboarding.asStateFlow()

    /**
     * Future setting ("control automatic memory extraction"). Onboarding answers and explicit
     * "remember that ..." requests always apply; only passive reading honours this flag.
     */
    @Volatile
    var autoExtractionEnabled: Boolean = true

    init {
        scope.launch {
            combine(dao.observeProfile(), dao.observeAll()) { profile, memories ->
                onboardingState(profile, memories)
            }
                .catch { error -> FileLogger.w(TAG, "Personal memory flow failed: ${error.message}", error) }
                .collect { state -> _onboarding.value = state }
        }
    }

    // region onboarding

    /** Stores the typed answer of the current question and moves on. */
    suspend fun submitTextAnswer(raw: String): Boolean {
        val active = _onboarding.value as? PersonalOnboardingState.Active ?: return false
        val text = raw.replace(WHITESPACE, " ").trim()
        if (text.length < MIN_ANSWER) return false
        when (active.question) {
            PersonalOnboardingQuestion.NAME -> remember(
                PersonalMemoryCategory.IDENTITY,
                PersonalMemoryKeys.PREFERRED_NAME,
                text.take(MAX_NAME),
                PersonalMemorySource.ONBOARDING
            )
            PersonalOnboardingQuestion.FOCUS -> remember(
                PersonalMemoryCategory.GOAL,
                PersonalMemoryKeys.slug(text),
                text,
                PersonalMemorySource.ONBOARDING
            )
            else -> remember(
                PersonalMemoryCategory.OTHER,
                PersonalMemoryKeys.slug(text),
                text,
                PersonalMemorySource.ONBOARDING
            )
        }
        advance(active.question)
        return true
    }

    /** Stores the picked chips of the current question and moves on. */
    suspend fun submitChoiceAnswer(values: Collection<String>): Boolean {
        val active = _onboarding.value as? PersonalOnboardingState.Active ?: return false
        val question = active.question
        if (question.answerStyle != OnboardingAnswerStyle.CHOICE) return false
        val picked = question.choices.filter { it.value in values }
        if (picked.isEmpty()) return false
        if (question == PersonalOnboardingQuestion.STYLE) {
            remember(
                PersonalMemoryCategory.STYLE,
                PersonalMemoryKeys.INTERACTION_STYLE,
                picked.first().value,
                PersonalMemorySource.ONBOARDING
            )
        } else {
            picked.forEach { choice ->
                remember(
                    PersonalMemoryCategory.INTEREST,
                    PersonalMemoryKeys.slug(choice.value),
                    choice.value,
                    PersonalMemorySource.ONBOARDING
                )
            }
        }
        advance(question)
        return true
    }

    /** Skips the current question (nothing is stored) and moves on. */
    suspend fun skipStep(): Boolean {
        val active = _onboarding.value as? PersonalOnboardingState.Active ?: return false
        advance(active.question)
        return true
    }

    private suspend fun advance(current: PersonalOnboardingQuestion) {
        val next = current.next()
        val now = System.currentTimeMillis()
        runCatching {
            dao.upsertProfile(
                PersonalProfileEntity(
                    onboardingStep = next?.id,
                    onboardingCompleted = next == null,
                    completedAt = if (next == null) now else null,
                    updatedAt = now
                )
            )
        }.onFailure { error ->
            FileLogger.w(TAG, "Failed to save onboarding progress: ${error.message}", error)
        }
    }

    private fun onboardingState(
        profile: PersonalProfileEntity?,
        memories: List<PersonalMemoryEntity>
    ): PersonalOnboardingState {
        if (profile?.onboardingCompleted == true) return PersonalOnboardingState.Completed
        val question = PersonalOnboardingQuestion.fromId(profile?.onboardingStep)
            ?: PersonalOnboardingQuestion.first
        val name = memories.firstOrNull {
            it.category == PersonalMemoryCategory.IDENTITY.storageKey &&
                it.key == PersonalMemoryKeys.PREFERRED_NAME
        }?.value
        return PersonalOnboardingState.Active(question, name)
    }

    // endregion

    // region store

    /**
     * Writes one fact. A fact with the same category and key is updated in place (dedupe and
     * correction); a confirmed fact is never replaced by an inferred one.
     */
    suspend fun remember(
        category: PersonalMemoryCategory,
        key: String,
        value: String,
        source: PersonalMemorySource,
        sessionId: String? = null
    ): Boolean = runCatching {
        val clean = value.replace(WHITESPACE, " ").trim().take(MAX_VALUE)
        if (clean.isEmpty()) return@runCatching false
        val now = System.currentTimeMillis()
        val existing = dao.find(category.storageKey, key)
        val confirmed = existing != null &&
            existing.source != PersonalMemorySource.INFERRED.storageKey
        if (confirmed && source == PersonalMemorySource.INFERRED) {
            // The user already told us this; a guess must not rewrite it.
            dao.upsert(existing.copy(updatedAt = now))
            return@runCatching true
        }
        val entity = if (existing == null) {
            PersonalMemoryEntity(
                id = UUID.randomUUID().toString(),
                category = category.storageKey,
                key = key,
                value = clean,
                source = source.storageKey,
                confidence = confidenceOf(source).toDouble(),
                sessionId = sessionId,
                createdAt = now,
                updatedAt = now
            )
        } else {
            existing.copy(
                value = clean,
                source = source.storageKey,
                confidence = maxOf(existing.confidence, confidenceOf(source).toDouble()),
                sessionId = sessionId ?: existing.sessionId,
                updatedAt = now
            )
        }
        dao.upsert(entity)
        FileLogger.d(TAG, "Stored ${category.storageKey}/$key (${source.storageKey})")
        true
    }.onFailure { error ->
        FileLogger.w(TAG, "Personal memory write failed: ${error.message}", error)
    }.getOrDefault(false)

    /**
     * Reads the user's turn in the background. Called from the agent workflow with the user text
     * only: it never blocks the response and never shows anything in the conversation.
     */
    fun observeUserMessage(message: String, sessionId: String?) {
        if (!autoExtractionEnabled || message.isBlank()) return
        scope.launch {
            runCatching {
                val candidates = PersonalMemoryExtractor.extract(message)
                if (candidates.isEmpty()) return@launch
                candidates.forEach { candidate ->
                    remember(
                        candidate.category,
                        candidate.key,
                        candidate.value,
                        candidate.source,
                        sessionId
                    )
                }
                FileLogger.d(TAG, "Turn produced ${candidates.size} memory candidate(s)")
            }.onFailure { error ->
                FileLogger.w(TAG, "Personal memory extraction failed: ${error.message}", error)
            }
        }
    }

    /** All stored facts, newest first (for the future memory management screen). */
    suspend fun allMemories(): List<PersonalMemory> = runCatching {
        dao.all().map { it.toDomain() }
    }.onFailure { error ->
        FileLogger.w(TAG, "Personal memory read failed: ${error.message}", error)
    }.getOrDefault(emptyList())

    /** Interest chips picked during onboarding (for example "Programming"), newest first. */
    suspend fun interests(): List<String> = allMemories()
        .filter { it.category == PersonalMemoryCategory.INTEREST }
        .map { it.value }

    suspend fun delete(id: String) {
        runCatching { dao.delete(id) }
            .onFailure { FileLogger.w(TAG, "Failed to remove a memory: ${it.message}", it) }
    }

    suspend fun clear() {
        runCatching { dao.clear() }
            .onFailure { FileLogger.w(TAG, "Failed to clear memories: ${it.message}", it) }
    }

    /**
     * Prompt block for the next request: confirmed basics always, the rest ranked by overlap with
     * the user's current message and by recency. Empty when nothing is known.
     */
    suspend fun contextBlock(query: String? = null, limit: Int = MAX_CONTEXT_ITEMS): String = runCatching {
        val all = dao.all()
        if (all.isEmpty()) return@runCatching ""
        val always = all.filter {
            it.category == PersonalMemoryCategory.IDENTITY.storageKey ||
                it.category == PersonalMemoryCategory.STYLE.storageKey
        }
        val alwaysIds = always.map { it.id }.toSet()
        val queryTokens = tokens(query)
        val ranked = all.asSequence()
            .filterNot { it.id in alwaysIds }
            .map { it to score(it, queryTokens) }
            .sortedWith(
                compareByDescending<Pair<PersonalMemoryEntity, Int>> { it.second }
                    .thenByDescending { it.first.updatedAt }
            )
            .map { it.first }
            .toList()
        val selected = (always + ranked).distinctBy { it.id }.take(limit)
        FileLogger.d(TAG, "Prompt memory block: ${selected.size} of ${all.size} item(s)")
        render(selected)
    }.onFailure { error ->
        FileLogger.w(TAG, "Personal memory read failed: ${error.message}", error)
    }.getOrDefault("")

    // endregion

    // region helpers

    private fun score(entity: PersonalMemoryEntity, queryTokens: Set<String>): Int {
        if (queryTokens.isEmpty()) return 0
        val valueTokens = tokens(entity.value) + tokens(entity.key)
        var score = queryTokens.intersect(valueTokens).size * 2
        if (entity.source != PersonalMemorySource.INFERRED.storageKey) score += 1
        return score
    }

    private fun tokens(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length > 2 && it !in STOP_WORDS }
            .toSet()
    }

    private fun render(memories: List<PersonalMemoryEntity>): String {
        val byCategory = memories.groupBy { PersonalMemoryCategory.fromStorage(it.category) }
        val builder = StringBuilder()
        CATEGORY_ORDER.forEach { category ->
            val values = byCategory[category]?.map { it.value }?.distinct().orEmpty()
            if (values.isEmpty()) return@forEach
            builder.append("- ")
                .append(CATEGORY_LABELS[category])
                .append(": ")
                .append(values.joinToString("; "))
                .append('\n')
        }
        return builder.toString().trim()
    }

    private fun confidenceOf(source: PersonalMemorySource): Float = when (source) {
        PersonalMemorySource.ONBOARDING -> 1f
        PersonalMemorySource.EXPLICIT -> 1f
        PersonalMemorySource.INFERRED -> 0.6f
    }

    private fun PersonalMemoryEntity.toDomain() = PersonalMemory(
        id = id,
        category = PersonalMemoryCategory.fromStorage(category),
        key = key,
        value = value,
        source = PersonalMemorySource.fromStorage(source),
        confidence = confidence.toFloat(),
        sessionId = sessionId,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    // endregion

    private companion object {
        const val TAG = "PersonalMemory"
        const val MIN_ANSWER = 1
        const val MAX_NAME = 40
        const val MAX_VALUE = 200
        const val MAX_CONTEXT_ITEMS = 28
        val WHITESPACE = Regex("\\s+")

        val CATEGORY_ORDER = listOf(
            PersonalMemoryCategory.IDENTITY,
            PersonalMemoryCategory.STYLE,
            PersonalMemoryCategory.INTEREST,
            PersonalMemoryCategory.EXPERTISE,
            PersonalMemoryCategory.GOAL,
            PersonalMemoryCategory.PREFERENCE,
            PersonalMemoryCategory.OTHER
        )

        val CATEGORY_LABELS = mapOf(
            PersonalMemoryCategory.IDENTITY to "Name",
            PersonalMemoryCategory.STYLE to "Preferred interaction style",
            PersonalMemoryCategory.INTEREST to "Interests",
            PersonalMemoryCategory.EXPERTISE to "Knows or is learning",
            PersonalMemoryCategory.GOAL to "Current goals",
            PersonalMemoryCategory.PREFERENCE to "Preferences",
            PersonalMemoryCategory.OTHER to "Other notes"
        )

        val STOP_WORDS = setOf(
            "the", "and", "but", "for", "with", "that", "this", "you", "your", "are", "was",
            "have", "has", "had", "not", "can", "could", "would", "should", "about", "into",
            "from", "them", "they", "what", "when", "where", "which", "how", "why", "all",
            "any", "some", "just", "like", "want", "need", "please", "now", "get", "got"
        )
    }
}
