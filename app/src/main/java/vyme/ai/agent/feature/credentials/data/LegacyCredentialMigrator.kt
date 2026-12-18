package vyme.ai.agent.feature.credentials.data

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.data.local.database.AgentDatabase
import vyme.ai.agent.feature.credentials.data.repository.FileCredentialRepository
import vyme.ai.agent.feature.credentials.domain.model.GitCredential
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Migrate the old Room `git_credentials` table to the credential file at one time, and then delete the table.
 *
 * Background: The true source of credentials is moved from Room to `git-credentials` files (one per host). After the Room entity is removed from [AgentDatabase]
 * The old table still remains in the database file (Room will not automatically delete unmanaged tables). This class reads → writes the file → DROP when the app starts. If the
 * table does not exist or has been migrated, it will be skipped directly (idempotent).
 */
@Singleton
class LegacyCredentialMigrator @Inject constructor(
    private val database: AgentDatabase,
    private val fileCredentialRepository: FileCredentialRepository
) {
    private companion object {
        const val TAG = "LegacyCredentialMigrator"
        const val TABLE = "git_credentials"
    }

    /** Read the old table (take the default/first entry for each host), write the credentials file and then delete the table. Can be called repeatedly, skipped idempotently if the table does not exist/has been deleted. */
    suspend fun migrateIfNeeded() = withContext(Dispatchers.IO) {
        try {
            val db = database.openHelper.writableDatabase
            // SupportSQLiteDatabase does not have rawQuery and uses query to execute native SQL; the returned Cursor is not AutoCloseable and must be closed manually.
            var hasTable = false
            val tableCursor = db.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name='$TABLE'", emptyArray()
            )
            try {
                hasTable = tableCursor.moveToFirst()
            } finally {
                tableCursor.close()
            }
            if (!hasTable) return@withContext
            val rowsCursor = db.query(
                "SELECT host, username, token, isDefault FROM $TABLE ORDER BY isDefault DESC", emptyArray()
            )
            val rows = mutableListOf<GitCredential>()
            try {
                while (rowsCursor.moveToNext()) {
                    val host = rowsCursor.getString(0)?.lowercase() ?: continue
                    val username = rowsCursor.getString(1) ?: continue
                    val token = rowsCursor.getString(2) ?: continue
                    if (host.isBlank() || username.isBlank()) continue
                    // Only take the first entry for each host (default priority, because ORDER BY isDefault DESC)
                    if (rows.any { it.host == host }) continue
                    rows.add(GitCredential(id = host, host = host, username = username, token = token))
                }
            } finally {
                rowsCursor.close()
            }
            if (rows.isNotEmpty()) {
                rows.forEach { fileCredentialRepository.save(it) }
                FileLogger.i(TAG, "Migrated ${rows.size} git credentials from old table to file")
            }
            db.execSQL("DROP TABLE IF EXISTS $TABLE")
            FileLogger.i(TAG, "The old table $TABLE has been deleted")
        } catch (e: Exception) {
            FileLogger.w(TAG, "Failed to migrate old git credentials (ignorable, user re-enters when the file is empty): ${e.message}")
        }
    }
}
