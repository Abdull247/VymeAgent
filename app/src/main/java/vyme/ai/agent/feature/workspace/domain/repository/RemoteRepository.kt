package vyme.ai.agent.feature.workspace.domain.repository

import vyme.ai.agent.core.security.KeystoreCipher
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.core.watch.FileChangeHub
import vyme.ai.agent.core.watch.WatchFilter
import vyme.ai.agent.feature.agent.domain.container.SshHostKeyStore
import vyme.ai.agent.feature.agent.domain.container.SshHostKeyVerifier
import vyme.ai.agent.feature.agent.domain.container.SshLoginKeyStore
import vyme.ai.agent.feature.agent.domain.container.SshPrivateKeyStore
import vyme.ai.agent.feature.agent.domain.container.friendlySshError
import vyme.ai.agent.feature.workspace.data.local.dao.RemoteConnectionDao
import vyme.ai.agent.feature.workspace.data.local.entity.RemoteConnectionEntity
import vyme.ai.agent.feature.workspace.data.local.entity.RemoteMountEntity
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import vyme.ai.agent.feature.workspace.domain.model.RemoteConnection
import vyme.ai.agent.feature.workspace.domain.model.RemoteMount
import vyme.ai.agent.feature.workspace.domain.model.RemoteProtocol
import vyme.ai.agent.feature.workspace.domain.model.SyncConnectionState
import vyme.ai.agent.feature.workspace.domain.remote.RemoteAuth
import vyme.ai.agent.feature.workspace.domain.remote.SyncEngine
import vyme.ai.agent.feature.workspace.domain.remote.ftp.FtpSyncClient
import vyme.ai.agent.feature.workspace.domain.remote.sftp.SftpSyncClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RemoteRepository @Inject constructor(
    private val dao: RemoteConnectionDao,
    private val syncSettings: vyme.ai.agent.feature.settings.data.repository.SyncSettingsRepository,
    private val workspaceRepository: WorkspaceRepository,
    private val hostKeyStore: SshHostKeyStore,
    private val hostKeyVerifier: SshHostKeyVerifier,
    private val privateKeyStore: SshPrivateKeyStore,
    private val loginKeyStore: SshLoginKeyStore,
    private val fileChangeHub: FileChangeHub
) {
    private val activeEngines = ConcurrentHashMap<String, SyncEngine>()
    private val activeEngineIds = MutableStateFlow<Set<String>>(emptySet())

    /** The real-time connection health of each mount is written back by SyncEngine.connectionState. */
    private val mountStates = MutableStateFlow<Map<String, SyncConnectionState>>(emptyMap())
    private val stateJobs = ConcurrentHashMap<String, Job>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Automatic connection retry coroutine for each mount, canceled when switching workspaces/manual disconnection. */
    private val autoConnectJobs = ConcurrentHashMap<String, Job>()

    /** Each mounted local file changes the subscription coroutine and is canceled when the mount is disconnected. */
    private val watchJobs = ConcurrentHashMap<String, Job>()

    init {
        // Follow the current workspace: When the App starts (the workspace is ready) and switches workspaces, it will automatically disconnect the mount of non-current workspaces.
        // Connect to the mount with "Automatically connect when application starts" checked in the current workspace (failure will back off and retry until successful).
        scope.launch {
            workspaceRepository.current.collect { workspace ->
                if (workspace != null) {
                    syncMountsToWorkspace(workspace.path)
                }
            }
        }
    }

    /** Align the active mount collection to the current workspace. */
    private suspend fun syncMountsToWorkspace(workspacePath: String) {
        val mounts = dao.getAllMountsOnce()
        // 1. Disconnect active mounts that do not belong to the current workspace (including manually connected ones, ensuring that only the current workspace is synchronized after switching)
        activeEngineIds.value
            .filter { activeId ->
                mounts.firstOrNull { it.id == activeId }?.let { !belongsTo(it, workspacePath) } ?: true
            }
            .forEach { disconnectMount(it) }
        // 2. Automatically connect the mount with autoConnect checked in the current workspace
        mounts.filter { it.autoConnect && belongsTo(it, workspacePath) && it.id !in activeEngineIds.value }
            .forEach { connectMountWithRetry(it.id, workspacePath) }
    }

    private fun belongsTo(mount: RemoteMountEntity, workspacePath: String): Boolean =
        mount.localMountPath == workspacePath || mount.localMountPath.startsWith("$workspacePath/")

    /** Automatic connection with backoff retries: until successful, or the mount no longer belongs to the current workspace/is manually disconnected. */
    private fun connectMountWithRetry(mountId: String, workspacePath: String) {
        autoConnectJobs[mountId]?.cancel()
        autoConnectJobs[mountId] = scope.launch {
            var backoffMs = 30_000L
            while (isActive) {
                val mount = dao.getMountById(mountId) ?: break
                if (!belongsTo(mount, workspacePath)) break
                if (mountId in activeEngineIds.value) break
                val result = connectMount(mountId)
                if (result.isSuccess) break
                FileLogger.w(TAG, "Automatic connection and mounting ${mount.localMountPath} failed: ${result.exceptionOrNull()?.message}, try again after ${backoffMs / 1000}s")
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(5 * 60_000L)
            }
        }
    }

    private companion object {
        const val TAG = "RemoteRepository"
    }

    fun getConnections(): Flow<List<RemoteConnection>> = dao.getAllConnections().map { list ->
        list.map { it.toDomainModel() }
    }
    
    fun getMounts(): Flow<List<RemoteMount>> = combine(
        dao.getAllMounts(),
        activeEngineIds,
        mountStates
    ) { list, activeIds, states ->
        list.map { mountEntity ->
            val connEntity = dao.getConnectionById(mountEntity.connectionId)
            mountEntity.toDomainModel(connEntity?.toDomainModel()).copy(
                isActive = activeIds.contains(mountEntity.id),
                connectionState = states[mountEntity.id]
            )
        }
    }

    suspend fun addConnection(conn: RemoteConnection, auth: RemoteAuth) {
        val authType = if (auth is RemoteAuth.Password) "PASSWORD" else "PRIVATE_KEY"
        val authData = if (auth is RemoteAuth.Password) auth.password else (auth as RemoteAuth.PrivateKey).privateKeyPath
        val passphrase = if (auth is RemoteAuth.PrivateKey) auth.passphrase else null
        // Keep the original creation time when editing (updateConnection reuses this method) to avoid refreshing the sorting position
        val existing = dao.getConnectionById(conn.id)
        val entity = RemoteConnectionEntity(
            id = conn.id,
            name = conn.name,
            protocol = conn.protocol,
            host = conn.host,
            port = conn.port,
            username = conn.username,
            authType = authType,
            authData = if (authType == "PASSWORD") KeystoreCipher.encryptString(authData) else authData,
            // The password is based on the key entry. This is only mirrored to the connection when the key password has a value; the key on the connection is retained when the password is not set.
            // The existing password (which the user filled in the link before upgrading) avoids erasing it by editing the link.
            passphrase = passphrase?.let { KeystoreCipher.encryptString(it) }
                ?: existing?.takeIf { authType == "PRIVATE_KEY" }?.passphrase,
            createdAt = existing?.createdAt ?: System.currentTimeMillis()
        )
        dao.insertConnection(entity)
    }

    suspend fun updateConnection(conn: RemoteConnection, auth: RemoteAuth) {
        // Will overwrite existing connection ID
        addConnection(conn, auth)
    }

    suspend fun deleteConnection(id: String) {
        val entity = dao.getConnectionById(id)
        if (entity != null) {
            // Associated mounts will cascade delete in DB, but we should disconnect them
            val mounts = dao.getMountsByConnectionId(id)
            // Just disconnect everything from memory to be safe, cascading handles DB
            activeEngines.keys.forEach { mountId -> disconnectMount(mountId) }
            dao.deleteConnection(entity)
        }
    }

    suspend fun addMount(mount: RemoteMount) {
        dao.insertMount(RemoteMountEntity(
            id = mount.id,
            connectionId = mount.connectionId,
            remotePath = mount.remotePath,
            localMountPath = mount.localMountPath,
            autoConnect = mount.autoConnect,
            createdAt = System.currentTimeMillis()
        ))
    }
    
    suspend fun updateMount(mount: RemoteMount) {
        dao.updateMount(RemoteMountEntity(
            id = mount.id,
            connectionId = mount.connectionId,
            remotePath = mount.remotePath,
            localMountPath = mount.localMountPath,
            autoConnect = mount.autoConnect
        ))
    }
    
    suspend fun deleteMount(mountId: String) {
        disconnectMount(mountId)
        val entity = dao.getMountById(mountId)
        if (entity != null) {
            dao.deleteMount(entity)
        }
    }

    suspend fun connectMount(mountId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            // Clean up old connections if they already exist to avoid duplicate/concurrent connection leaks engine
            activeEngines[mountId]?.shutdown()
            activeEngines.remove(mountId)
            activeEngineIds.update { it - mountId }
            stopStateWatch(mountId)

            val mountEntity = dao.getMountById(mountId) ?: return@withContext Result.failure(Exception("Mount not found"))
            val connEntity = dao.getConnectionById(mountEntity.connectionId) ?: return@withContext Result.failure(Exception("Connection not found"))
            
            val conn = connEntity.toDomainModel()
            val mount = mountEntity.toDomainModel(conn)

            val client = when (conn.protocol) {
                RemoteProtocol.SFTP -> SftpSyncClient(hostKeyVerifier, privateKeyStore)
                RemoteProtocol.FTP -> FtpSyncClient()
            }

            val auth = resolveAuth(connEntity)

            client.connect(conn.host, conn.port, conn.username, auth)
            
            val engine = SyncEngine(
                mount = mount, 
                connection = conn, 
                syncClient = client,
                auth = auth,
                ignoredPatternsStr = syncSettings.ignoredPatterns.value,
                useGitIgnore = syncSettings.useGitIgnore.value,
                maxSyncBatchSize = syncSettings.maxSyncBatchSize.value
            )
            // Remove the default full download to avoid overwriting local modifications, leaving it to the user to manually click synchronization

            activeEngines[mountId] = engine
            activeEngineIds.update { it + mountId }
            startLocalWatching(mountId, mount, engine)
            startStateWatch(mountId, engine)
            Result.success(Unit)
        } catch (e: Exception) {
            // Mount connection does not pop up for confirmation: prompt the user to first go to the connection configuration page to test the connectivity and complete the confirmation
            val pending = hostKeyVerifier.consumePending()
            if (pending != null) {
                Result.failure(Exception("Host key not confirmed yet; run a connectivity test on the connection config page to confirm it"))
            } else {
                Result.failure(Exception(friendlySshError(e), e))
            }
        }
    }

    /**
     * Local file changes are monitored uniformly by the central service (including pruning and merging batches). Here, only events are put into the mounted synchronization queue;
     * The subscription is canceled when the mount is disconnected. The central service does not hold any handle when no one subscribes.
     */
    private fun startLocalWatching(mountId: String, mount: RemoteMount, engine: SyncEngine) {
        watchJobs.remove(mountId)?.cancel()
        watchJobs[mountId] = scope.launch {
            fileChangeHub.watchHostDir(
                hostDir = File(mount.localMountPath),
                recursive = true,
                filter = WatchFilter(
                    ignoredNames = syncSettings.ignoredPatterns.value
                        .split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
                    followGitignore = syncSettings.useGitIgnore.value
                ),
                fallbackPoll = false
            ).collect { batch ->
                FileLogger.d(TAG, "Synchronous monitoring received changes: mount=$mountId count=${batch.changes.size} truncated=${batch.truncated}")
                for (change in batch.changes) engine.enqueueLocalChange(change.hostPath)
            }
        }
    }

    suspend fun disconnectMount(mountId: String) {
        autoConnectJobs[mountId]?.cancel()
        autoConnectJobs.remove(mountId)
        watchJobs.remove(mountId)?.cancel()
        stopStateWatch(mountId)
        activeEngines[mountId]?.shutdown()
        activeEngines.remove(mountId)
        activeEngineIds.update { it - mountId }
    }

    /** Subscribe to the real-time connection health of a mount and write back to [mountStates]. */
    private fun startStateWatch(mountId: String, engine: SyncEngine) {
        mountStates.update { it + (mountId to engine.connectionState.value) }
        stateJobs[mountId]?.cancel()
        stateJobs[mountId] = scope.launch {
            engine.connectionState.collect { state ->
                mountStates.update { it + (mountId to state) }
            }
        }
    }

    private fun stopStateWatch(mountId: String) {
        stateJobs.remove(mountId)?.cancel()
        mountStates.update { it - mountId }
    }

    suspend fun forceUploadMount(mountId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val engine = activeEngines[mountId] ?: return@withContext Result.failure(Exception("Connect this mount first"))
            engine.uploadWorkspace()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun forceDownloadMount(mountId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val engine = activeEngines[mountId] ?: return@withContext Result.failure(Exception("Connect this mount first"))
            engine.downloadWorkspace()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Saves the host fingerprint confirmed by the user, and then directly connects to the host. */
    fun confirmHostKey(host: String, port: Int, fingerprint: String) {
        hostKeyStore.save(host, port, fingerprint)
    }

    /** Test connectivity: [HostKeyConfirmationRequiredException] is thrown when confirmation is pending (first time/fingerprint change) for UI to pop up for confirmation. */
    suspend fun testConnection(
        host: String,
        port: Int,
        username: String,
        auth: RemoteAuth,
        protocol: RemoteProtocol
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val client = when (protocol) {
                RemoteProtocol.SFTP -> SftpSyncClient(hostKeyVerifier, privateKeyStore)
                RemoteProtocol.FTP -> FtpSyncClient()
            }
            client.connect(host, port, username, auth)
            client.disconnect()
            Result.success(Unit)
        } catch (e: Exception) {
            val pending = hostKeyVerifier.consumePending()
            if (pending != null) {
                throw HostKeyConfirmationRequiredException(
                    pending.host, pending.port, pending.keyType, pending.fingerprint, pending.changed
                )
            }
            Result.failure(Exception(friendlySshError(e), e))
        }
    }

    suspend fun listRemoteDirectories(connectionId: String, path: String): Result<List<String>> = withContext(Dispatchers.IO) {
        try {
            val connEntity = dao.getConnectionById(connectionId) ?: return@withContext Result.failure(Exception("Connection not found"))
            val conn = connEntity.toDomainModel()
            
            val client = when (conn.protocol) {
                RemoteProtocol.SFTP -> SftpSyncClient(hostKeyVerifier, privateKeyStore)
                RemoteProtocol.FTP -> FtpSyncClient()
            }
            val auth = resolveAuth(connEntity)
            
            client.connect(conn.host, conn.port, conn.username, auth)
            val files = client.listFiles(path).filter { it.isDirectory }.map { it.name }
            client.disconnect()
            Result.success(files)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Parse the authentication method of the connection: the key password takes priority from the setting on the key entry, and falls back to the existing password of the connection itself. */
    private fun resolveAuth(connEntity: RemoteConnectionEntity): RemoteAuth =
        if (connEntity.authType == "PASSWORD") {
            RemoteAuth.Password(KeystoreCipher.decryptString(connEntity.authData))
        } else {
            val passphrase = loginKeyStore.entries().firstOrNull { it.path == connEntity.authData }?.passphrase
                ?: connEntity.passphrase?.let { KeystoreCipher.decryptString(it) }
            RemoteAuth.PrivateKey(connEntity.authData, passphrase)
        }

    private fun RemoteConnectionEntity.toDomainModel() = RemoteConnection(
        id = id,
        name = name,
        protocol = protocol,
        host = host,
        port = port,
        username = username,
        password = if (authType == "PASSWORD") KeystoreCipher.decryptString(authData) else "",
        authType = if (authType == "PRIVATE_KEY") "key" else "password",
        authData = authData
    )

    private fun RemoteMountEntity.toDomainModel(conn: RemoteConnection?) = RemoteMount(
        id = id,
        connectionId = connectionId,
        remotePath = remotePath,
        localMountPath = localMountPath,
        isActive = isActive,
        autoConnect = autoConnect,
        connection = conn
    )
}

/** Host key pending confirmation (first connection or fingerprint change), thrown by test connectivity for UI confirmation. */
class HostKeyConfirmationRequiredException(
    val host: String,
    val port: Int,
    val keyType: String,
    val fingerprint: String,
    val changed: Boolean
) : Exception("SSH host key requires confirmation: $host:$port")
