package vyme.ai.agent.feature.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import vyme.ai.agent.feature.agent.data.local.entity.PersonalMemoryEntity
import vyme.ai.agent.feature.agent.data.local.entity.PersonalProfileEntity

/**
 * Local store of personal memories and of the profile onboarding progress.
 *
 * All calls are suspend or Flow based: the caller never touches SQLite on the main thread.
 */
@Dao
interface PersonalMemoryDao {

    @Query("SELECT * FROM personal_memories ORDER BY updatedAt DESC")
    suspend fun all(): List<PersonalMemoryEntity>

    @Query("SELECT * FROM personal_memories ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<PersonalMemoryEntity>>

    @Query("SELECT * FROM personal_memories WHERE category = :category AND key = :key LIMIT 1")
    suspend fun find(category: String, key: String): PersonalMemoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(memory: PersonalMemoryEntity)

    @Query("DELETE FROM personal_memories WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM personal_memories")
    suspend fun clear()

    @Query("SELECT * FROM personal_profile WHERE id = ${PersonalProfileEntity.SINGLE_ROW_ID}")
    suspend fun profile(): PersonalProfileEntity?

    @Query("SELECT * FROM personal_profile WHERE id = ${PersonalProfileEntity.SINGLE_ROW_ID}")
    fun observeProfile(): Flow<PersonalProfileEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfile(profile: PersonalProfileEntity)
}
