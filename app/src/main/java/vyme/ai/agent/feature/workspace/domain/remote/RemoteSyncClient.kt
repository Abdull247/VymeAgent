package vyme.ai.agent.feature.workspace.domain.remote

class RemoteFileRejectedException(message: String) : Exception(message)

interface RemoteSyncClient {
    suspend fun connect(host: String, port: Int, username: String, auth: RemoteAuth)
    suspend fun disconnect()
    suspend fun listFiles(remotePath: String): List<RemoteFileInfo>
    suspend fun downloadFile(remotePath: String, localPath: String)
    suspend fun uploadFile(localPath: String, remotePath: String)
    suspend fun createDirectory(remotePath: String)
    suspend fun delete(remotePath: String)
    suspend fun isConnected(): Boolean

    /** Atomic reconnection: Disconnect the old connection and re-establish it. Used for synchronization engine detection/failed reconnection,
     *  Avoid being inserted into the semi-connected state by other coroutines between disconnect and connect. * /
    suspend fun reconnect(host: String, port: Int, username: String, auth: RemoteAuth)

    /** Lightweight detection: whether the connection is still available. The isConnected flag is reused by default, and network protocols can be overridden to real round-trips (e.g. SFTP stat / FTP NOOP),
     *  To detect TCP half-open disconnections that are not detected by isConnected. * /
    suspend fun ping(): Boolean = isConnected()
}

data class RemoteFileInfo(
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long
)

sealed class RemoteAuth {
    data class Password(val password: String): RemoteAuth()
    data class PrivateKey(val privateKeyPath: String, val passphrase: String? = null): RemoteAuth()
}
