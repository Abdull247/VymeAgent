package vyme.ai.agent.feature.agent.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One persistent fact about the user (preferred name, interest, goal, style...).
 *
 * The table is intentionally generic: [category] + [key] are the identity of a fact, so a new
 * memory category only needs a new [vyme.ai.agent.feature.agent.domain.memory.personal.PersonalMemoryCategory]
 * value, no schema change. [category] + [key] is unique: a repeated fact updates the row instead of
 * creating a duplicate, and a correction replaces the old value.
 */
@Entity(
    tableName = "personal_memories",
    indices = [
        Index(value = ["category", "key"], unique = true),
        Index(value = ["updatedAt"])
    ]
)
data class PersonalMemoryEntity(
    @PrimaryKey val id: String,
    /** Storage key of [vyme.ai.agent.feature.agent.domain.memory.personal.PersonalMemoryCategory]. */
    val category: String,
    /** Stable, normalised attribute name inside the category (for example `preferred_name`). */
    val key: String,
    /** Human readable fact text, short enough for the prompt. */
    val value: String,
    /** Storage key of [vyme.ai.agent.feature.agent.domain.memory.personal.PersonalMemorySource]. */
    val source: String,
    /** 1.0 = user stated it, lower values are inferences. */
    val confidence: Double,
    /** Session the fact was learned in, null when unknown (onboarding runs before any session). */
    val sessionId: String?,
    val createdAt: Long,
    val updatedAt: Long
)
