package vyme.ai.agent.feature.workspace.domain.remote

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.core.util.GitIgnoreMatcher
import vyme.ai.agent.feature.workspace.domain.model.SyncConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SyncEngine(
    private val mount: vyme.ai.agent.feature.workspace.domain.model.RemoteMount,
    private val connection: vyme.ai.agent.feature.workspace.domain.model.RemoteConnection,
    private val syncClient: RemoteSyncClient,
    private val auth: RemoteAuth,
    private val ignoredPatternsStr: String,
    private val useGitIgnore: Boolean,
    private val maxSyncBatchSize: Int
) {
    companion object {
        private const val TAG = "SyncEngine"
        private const val PING_INTERVAL_MS = 15_000L
        private const val RECONNECT_BASE_MS = 5_000L
        private const val RECONNECT_MAX_MS = 60_000L
        private const val FILE_SYNC_DELAY_MS = 50L

        /** The upper limit of the path queue to be synchronized; when it is exceeded, the oldest item is discarded to prevent unbounded growth of memory when a large number of changes are made. */
        private const val MAX_PENDING_SYNC = 4096
    }

    private val customIgnores = ignoredPatternsStr.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    private var gitIgnorePatterns = emptyList<String>()

    private fun isIgnored(path: String): Boolean {
        // Uniformly convert the path segment to "relative mount root" for matching: the GitIgnoreMatcher contract is a relative path segment.
        // Directly passing the host/remote absolute path will cause the prefix segment to participate in the matching, and may be hit by mistake (for example, gitignore writes `data` and
        // host path happens to have /data prefix). Local paths are stripped of localMountPath, and remote paths are stripped of remotePath.
        val relative = path
            .removePrefix(mount.localMountPath)
            .removePrefix(mount.remotePath)
            .trimStart('/', File.separatorChar)
        val parts = relative.split(File.separatorChar, '/').filter { it.isNotEmpty() }

        // 1. Check custom ignore rules (mainly for directory names and file names)
        if (parts.any { it in customIgnores }) return true

        // 2. Check .gitignore rules
        if (useGitIgnore && gitIgnorePatterns.isNotEmpty()) {
            if (GitIgnoreMatcher.isIgnored(gitIgnorePatterns, parts)) {
                return true
            }
        }
        return false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val retryCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private val _connectionState = MutableStateFlow(SyncConnectionState.CONNECTED)
    /** Connection health: If the detection fails, it will go to RECONNECTING. If the reconnection is successful, it will go back to CONNECTED for UI display. */
    val connectionState: StateFlow<SyncConnectionState> = _connectionState.asStateFlow()
    
    // Use Channel for buffering and anti-shake (accumulate within the upper limit, discard the oldest item when full)
    private val syncChannel = Channel<String>(
        capacity = MAX_PENDING_SYNC,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    init {
        if (useGitIgnore) {
            val gitignore = File(mount.localMountPath, ".gitignore")
            if (gitignore.exists()) {
                gitIgnorePatterns = gitignore.readLines()
                    .filter { it.isNotBlank() && !it.startsWith("#") }
                    .map { it.trim().removeSuffix("/") }
            }
        }

        scope.launch {
            while (isActive) {
                // Wait for the first event in the queue
                val firstItem = syncChannel.receive()
                val batch = mutableSetOf(firstItem) // Use Set to remove duplicates to avoid triggering multiple uploads of the same file in a very short period of time

                // Try to collect more ready events, but do not exceed the maximum batch size
                while (batch.size < maxSyncBatchSize) {
                    val next = syncChannel.tryReceive().getOrNull() ?: break
                    batch.add(next)
                }

                // Process batches sequentially
                for (localPath in batch) {
                    handleLocalChange(localPath)
                }

                // If the batch limit is reached, it means that it may be in the stage of massive modification. Please delay briefly to allow the server to buffer it.
                if (batch.size >= maxSyncBatchSize) {
                    delay(300)
                }
            }
        }

        // Automatically reconnect when disconnected. Supervisor: Periodically detect activity. If disconnected, press Backoff to reconnect.
        scope.launch {
            var backoffMs = RECONNECT_BASE_MS
            while (isActive) {
                delay(PING_INTERVAL_MS)
                if (!syncClient.ping()) {
                    FileLogger.w(TAG, "Sync: The connection has been disconnected (${connection.name}), and automatic reconnection has started.")
                    _connectionState.value = SyncConnectionState.RECONNECTING
                    while (isActive && !syncClient.ping()) {
                        delay(backoffMs)
                        try {
                            syncClient.reconnect(connection.host, connection.port, connection.username, auth)
                            backoffMs = RECONNECT_BASE_MS
                            _connectionState.value = SyncConnectionState.CONNECTED
                            FileLogger.i(TAG, "Sync: Automatic reconnection successful (${connection.name})")
                        } catch (e: Exception) {
                            FileLogger.e(TAG, "Sync: Automatic reconnection failed (${connection.name}), retry after ${backoffMs / 1000}s: ${e.message}")
                            backoffMs = (backoffMs * 2).coerceAtMost(RECONNECT_MAX_MS)
                        }
                    }
                }
            }
        }
    }

    /**
     * Pull all remote workspaces to local
     */
    suspend fun downloadWorkspace() = withContext(Dispatchers.IO) {
        if (!syncClient.isConnected()) {
            throw IllegalStateException("Client not connected")
        }
        val localRoot = File(mount.localMountPath)
        if (!localRoot.exists()) {
            localRoot.mkdirs()
        }
        
        // Simple recursive download implementation
        suspend fun pull(remoteDir: String, localDir: File) {
            val files = syncClient.listFiles(remoteDir)
            for (file in files) {
                if (isIgnored("$remoteDir/${file.name}")) continue
                val rPath = "$remoteDir/${file.name}"
                val lFile = File(localDir, file.name)
                if (file.isDirectory) {
                    lFile.mkdirs()
                    pull(rPath, lFile)
                } else {
                    try {
                        syncClient.downloadFile(rPath, lFile.absolutePath)
                        delay(FILE_SYNC_DELAY_MS)
                    } catch (e: Exception) {
                        FileLogger.e(TAG, "Download Error for $rPath: ${e.message}")
                        if (e !is RemoteFileRejectedException) forceReconnect()
                    }
                }
            }
        }
        pull(mount.remotePath, localRoot)
    }

    /**
     * Push the local workspace to the remote in full
     */
    suspend fun uploadWorkspace() = withContext(Dispatchers.IO) {
        if (!syncClient.isConnected()) {
            throw IllegalStateException("Client not connected")
        }
        val localRoot = File(mount.localMountPath)
        if (!localRoot.exists()) return@withContext

        suspend fun push(localDir: File, remoteDir: String) {
            val files = localDir.listFiles() ?: return
            for (file in files) {
                if (isIgnored(file.absolutePath)) continue
                val rPath = "$remoteDir/${file.name}"
                if (file.isDirectory) {
                    // The remote directory may have been created by previous synchronization, and the error if it already exists can be ignored.
                    try { syncClient.createDirectory(rPath) } catch (e: Exception) {
                        FileLogger.w(TAG, "Sync: Remote directory creation failed $rPath: ${e.message}")
                    }
                    push(file, rPath)
                } else {
                    try {
                        syncClient.uploadFile(file.absolutePath, rPath)
                        delay(FILE_SYNC_DELAY_MS)
                    } catch (e: Exception) {
                        FileLogger.e(TAG, "Upload Error for $rPath: ${e.message}")
                        if (e is RemoteFileRejectedException) continue
                        forceReconnect()
                        // If the full synchronization fails, it will also be put into the incremental queue and retransmitted.
                        scope.launch {
                            delay(1000)
                            syncChannel.send(file.absolutePath)
                        }
                    }
                }
            }
        }
        push(localRoot, mount.remotePath)
    }

    /**
     * External (central service subscription to [vyme.ai.agent.feature.workspace.domain.repository.RemoteRepository]) discovery
     * Delivered after local changes; shares the same queue with failed retries, maintaining the original batch processing and throttling semantics.
     */
    fun enqueueLocalChange(localPath: String) {
        FileLogger.d(TAG, "[diag] enqueueLocalChange localPath=$localPath ignored=${isIgnored(localPath)}")
        syncChannel.trySend(localPath)
    }

    private suspend fun handleLocalChange(localPath: String) {
        if (isIgnored(localPath)) return
        val file = File(localPath)
        // Calculate the corresponding remote path
        val relativePath = localPath.removePrefix(mount.localMountPath).removePrefix("/")
        val remotePath = "${mount.remotePath}/$relativePath"

        try {
            if (file.exists()) {
                if (file.isDirectory) {
                    syncClient.createDirectory(remotePath)
                    FileLogger.i(TAG, "Sync: Created remote directory $remotePath")
                } else {
                    syncClient.uploadFile(localPath, remotePath)
                    FileLogger.i(TAG, "Sync: Uploaded to $remotePath")
                    delay(FILE_SYNC_DELAY_MS)
                }
            } else {
                syncClient.delete(remotePath)
                FileLogger.i(TAG, "Sync: Deleted $remotePath")
                delay(FILE_SYNC_DELAY_MS)
            }
            retryCounts.remove(localPath) // Clear retry count after success
        } catch (e: Exception) {
            FileLogger.e(TAG, "Sync Error for $localPath: ${e.message}", e)
            if (e is RemoteFileRejectedException) {
                retryCounts.remove(localPath)
                FileLogger.w(TAG, "Sync: The server rejected the path, skipping reconnection and retry: $remotePath")
                return
            }
            forceReconnect()
            val count = retryCounts.getOrDefault(localPath, 0)
            if (count < 3) {
                retryCounts[localPath] = count + 1
                FileLogger.i(TAG, "Sync: Retry ${count + 1}/3 for $localPath")
                // Put failed files back into the queue
                scope.launch {
                    delay(1000)
                    syncChannel.send(localPath)
                }
            } else {
                FileLogger.e(TAG, "Sync: Max retries reached for $localPath. Giving up.")
                retryCounts.remove(localPath)
            }
        }
    }

    fun shutdown() {
        _connectionState.value = SyncConnectionState.DISCONNECTED
        scope.cancel()
    }

    private suspend fun forceReconnect() {
        try {
            // Disconnection and reconnection must be completed atomically, otherwise other coroutines may be inserted into the semi-connected state to operate.
            syncClient.reconnect(connection.host, connection.port, connection.username, auth)
            _connectionState.value = SyncConnectionState.CONNECTED
            FileLogger.i(TAG, "Sync: Force reconnected to server successfully.")
        } catch (e: Exception) {
            FileLogger.e(TAG, "Sync: Failed to force reconnect: ${e.message}")
        }
    }
}
