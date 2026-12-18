package vyme.ai.agent.feature.agent.domain.checkpoint

import android.content.Context
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.data.local.dao.CheckpointDao
import vyme.ai.agent.feature.agent.data.local.entity.CheckpointEntity
import vyme.ai.agent.feature.agent.data.local.entity.CheckpointFileSnapshotEntity
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CheckpointManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val checkpointDao: CheckpointDao,
    private val fileAccess: FileAccessProvider
) {
    // Checkpoint backup root path: <filesDir>/checkpoints/<sessionId>/<checkpointId>/
    private val baseCheckpointDir: File
        get() = File(context.filesDir, "checkpoints")

    // Activity checkpoints must be isolated by session: multiple sessions (including parent sessions and their subagents) will run the workflow in parallel.
    // Using a single field will be overwritten by a session created later, causing the file snapshot to be hung under the name of another session.
    // Once the session is revoked, the files just written in this session will be restored/delete.
    private val activeCheckpointIds = ConcurrentHashMap<String, String>()

    /**
     * Called when the user sends a new message, creating a new Checkpoint node
     */
    suspend fun createCheckpoint(
        sessionId: String,
        userMessageId: String,
        prompt: String
    ): CheckpointEntity = withContext(Dispatchers.IO) {
        val checkpointId = UUID.randomUUID().toString()
        val snippet = if (prompt.length > 60) prompt.take(60) + "..." else prompt
        val entity = CheckpointEntity(
            id = checkpointId,
            sessionId = sessionId,
            userMessageId = userMessageId,
            promptSnippet = snippet,
            createdAt = System.currentTimeMillis()
        )
        checkpointDao.insertCheckpoint(entity)
        activeCheckpointIds[sessionId] = checkpointId
        entity
    }

    fun setActiveCheckpointId(sessionId: String, checkpointId: String?) {
        if (checkpointId == null) {
            activeCheckpointIds.remove(sessionId)
        } else {
            activeCheckpointIds[sessionId] = checkpointId
        }
    }

    /**
     * Called before the tool (editFile/writeFile) is going to modify or create a new file.
     * If the file has not been snapshotted during the current Checkpoint cycle, its original state will be saved.
     */
    suspend fun beforeFileModified(
        sessionId: String,
        filePath: String
    ) = withContext(Dispatchers.IO) {
        val checkpointId = activeCheckpointIds[sessionId] ?: return@withContext

        // Duplication check: only the most original snapshot of the same file within the same checkpointId is retained
        if (checkpointDao.countSnapshot(checkpointId, filePath) > 0) {
            return@withContext
        }

        val snapshotDir = File(baseCheckpointDir, "$sessionId/$checkpointId")
        if (!snapshotDir.exists()) {
            snapshotDir.mkdirs()
        }

        val exists = fileAccess.exists(filePath)
        val changeType = if (exists) "MODIFY" else "CREATE"
        val snapshotFileName = "${UUID.randomUUID()}_${File(filePath).name}"
        val snapshotFile = File(snapshotDir, snapshotFileName)

        if (changeType == "MODIFY") {
            val originalContent = fileAccess.readFile(filePath)
            snapshotFile.writeText(originalContent)
        } else {
            snapshotFile.writeText("") // Marks the creation of empty records
        }

        val snapshotEntity = CheckpointFileSnapshotEntity(
            id = UUID.randomUUID().toString(),
            checkpointId = checkpointId,
            filePath = filePath,
            snapshotRelativePath = "$sessionId/$checkpointId/$snapshotFileName",
            changeType = changeType
        )
        checkpointDao.insertFileSnapshot(snapshotEntity)
        FileLogger.i(TAG, "Snapshot: session=$sessionId cp=$checkpointId type=$changeType path=$filePath")
    }

    /**
     * Roll back the code to the initial state of the specified Checkpoint node
     */
    suspend fun restoreCodeToCheckpoint(
        sessionId: String,
        targetCheckpointId: String
    ): Int = withContext(Dispatchers.IO) {
        val allCheckpoints = checkpointDao.getCheckpointsForSession(sessionId)
        val targetIndex = allCheckpoints.indexOfFirst { it.id == targetCheckpointId }
        if (targetIndex == -1) return@withContext 0

        // Collect snapshots of targetCheckpointId and all subsequent Checkpoints, and restore them in reverse order
        val checkpointsToRollback = allCheckpoints.subList(targetIndex, allCheckpoints.size).reversed()
        var restoredFileCount = 0
        FileLogger.i(
            TAG,
            "Restore starts: session=$sessionId target=$targetCheckpointId involving ${checkpointsToRollback.size} checkpoints"
        )

        for (cp in checkpointsToRollback) {
            val snapshots = checkpointDao.getFileSnapshotsForCheckpoint(cp.id)
            for (snapshot in snapshots) {
                val snapshotFile = File(baseCheckpointDir, snapshot.snapshotRelativePath)

                if (snapshot.changeType == "MODIFY") {
                    if (snapshotFile.exists()) {
                        val content = snapshotFile.readText()
                        fileAccess.writeFile(snapshot.filePath, content, overwrite = true)
                        restoredFileCount++
                        FileLogger.i(TAG, "Restore coverage: cp=${cp.id} path=${snapshot.filePath}")
                    }
                } else if (snapshot.changeType == "CREATE") {
                    // If it is a newly created file, it will be safely deleted when rolling back
                    if (fileAccess.exists(snapshot.filePath)) {
                        fileAccess.delete(snapshot.filePath)
                        restoredFileCount++
                        FileLogger.i(TAG, "Restore deletion: cp=${cp.id} path=${snapshot.filePath}")
                    }
                }
            }
        }
        FileLogger.i(TAG, "Restore completed: session=$sessionId Processed $restoredFileCount files in total")
        restoredFileCount
    }

    /**
     * Delete all Checkpoint snapshots and records associated with the Session
     */
    suspend fun clearSessionCheckpoints(sessionId: String) = withContext(Dispatchers.IO) {
        activeCheckpointIds.remove(sessionId)
        checkpointDao.deleteFileSnapshotsForSession(sessionId)
        checkpointDao.deleteCheckpointsForSession(sessionId)
        val sessionDir = File(baseCheckpointDir, sessionId)
        if (sessionDir.exists()) {
            sessionDir.deleteRecursively()
        }
    }

    private companion object {
        const val TAG = "CheckpointManager"
    }
}
