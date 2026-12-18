package vyme.ai.agent.feature.agent.domain.container

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.workspace.domain.remote.RemoteAuth
import vyme.ai.agent.feature.credentials.domain.model.GitCredential
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.transport.DisconnectListener
import net.schmizz.sshj.userauth.UserAuthException
import com.hierynomus.sshj.common.KeyDecryptionFailedException
import net.schmizz.sshj.userauth.password.PasswordUtils
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "RemoteSshConnection"

/**
 * Shared SSH connection manager: holds two independent sshj [SSHClient]-exec channels for [RemoteSshEngine] to execute commands,
 * SFTP channel for [RemoteSftpFileAccess] to read and write files. The two are isolated, and SFTP's Buffer overflow will not bring down the command channel.
 *
 * The connection configuration (host/port/username/auth) is passed in by the caller during [connect]. Next time after the connection is disconnected [connect]
 * re-established; SFTP channels are established lazily on demand (see [sftp]). Operation serialization on exec side ([mutex]), SFTP side by
 * [RemoteSftpFileAccess] Serialization (sshj's SFTPClient is not thread-safe).
 */
@Singleton
class RemoteSshConnection @Inject constructor(
    private val hostKeyStore: SshHostKeyStore,
    private val hostKeyVerifier: SshHostKeyVerifier,
    private val privateKeyStore: SshPrivateKeyStore,
    private val containerInstaller: ContainerInstaller
) {

    @Volatile
    private var sshClient: SSHClient? = null

    /**
     * Independent SFTP channel: Use one SSH transport each for exec. sshj's SFTP has intermittent Buffer overflow
     * (hierynomus/sshj#461), a crash when sharing transport will also bring down Bash/terminal; after separation, it only affects the file channel.
     * Crash is covered by [invalidateSftp] + next [sftp] rebuild.
     */
    @Volatile
    private var sftpSshClient: SSHClient? = null

    @Volatile
    private var sftpClient: SFTPClient? = null

    private val mutex = Mutex()
    private val sftpLock = Mutex()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    /** Connection status stream for UI to display indicators and workspace initialization to wait for the connection to be ready. */
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    /** Called back after successful reconnection for the workspace to be reloaded. Registered by [startSupervisor]. */
    private var onReconnected: (suspend () -> Unit)? = null
    private var supervisorJob: Job? = null

    /** The real home path on the remote server (check the $HOME cache after successful connection) for the file tool to expand ~. */
    @Volatile
    var remoteHome: String? = null
        private set

    /** Snapshot of current connection configuration for reconnection and path mapping. */
    @Volatile
    var config: RemoteConnectionConfig? = null
        private set

    suspend fun connect(config: RemoteConnectionConfig) = mutex.withLock {
        if (isConnected() && this.config == config) return@withLock
        disconnectInternal()
        this.config = config
        _connectionState.value = ConnectionState.CONNECTING
        try {
            withContext(Dispatchers.IO) {
                val client = newSshClient(config)
                sshClient = client
                // Check the remote real home (root is /root, ordinary users are /home/xxx) for file tool expansion ~
                runCatching {
                    val s = client.startSession()
                    val cmd = s.exec("echo \$HOME")
                    remoteHome = java.io.BufferedReader(java.io.InputStreamReader(cmd.inputStream))
                        .readText().trim().ifEmpty { null }
                    s.close()
                }
                // Register transport disconnection monitoring: push the status immediately when the connection is disconnected, without waiting for supervisor polling
                client.transport.setDisconnectListener { reason, info ->
                    FileLogger.w(TAG, "SSH connection lost: $reason, $info")
                    _connectionState.value = ConnectionState.DISCONNECTED
                }
                FileLogger.i(TAG, "SSH connected ${config.host}:${config.port} as ${config.username}")
            }
            _connectionState.value = ConnectionState.CONNECTED
        } catch (e: Exception) {
            _connectionState.value = ConnectionState.FAILED
            throw e
        }
    }

    fun removeHostKey(host: String, port: Int) {
        hostKeyStore.remove(host, port)
    }

    fun savedHostKeys(): Map<String, String> = hostKeyStore.entries()
    /** No parameters connect: Use the last saved config to reconnect. */
    suspend fun connect() {
        val cfg = config ?: throw IllegalStateException("SSH connection is not configured")
        connect(cfg)
    }

    suspend fun disconnect() = mutex.withLock {
        disconnectInternal()
    }

    private fun disconnectInternal() {
        closeSftpInternal()
        runCatching { sshClient?.disconnect() }
        sshClient = null
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    /** Close and clear the independent SFTP channel; next time [sftp] will be rebuilt according to the current config. */
    private fun closeSftpInternal() {
        runCatching { sftpClient?.close() }
        runCatching { sftpSshClient?.disconnect() }
        sftpClient = null
        sftpSshClient = null
    }

    /** Create an SSH transport and complete authentication and keepalive (one each for exec and SFTP). */
    private fun newSshClient(config: RemoteConnectionConfig): SSHClient = SSHClient().apply {
        addHostKeyVerifier(hostKeyVerifier)
        connect(config.host, config.port)
        when (val auth = config.auth) {
            is RemoteAuth.Password -> authPassword(config.username, auth.password)
            is RemoteAuth.PrivateKey -> {
                val pem = privateKeyStore.readPem(auth.privateKeyPath)
                val passwordFinder = auth.passphrase?.let { PasswordUtils.createOneOff(it.toCharArray()) }
                authPublickey(config.username, loadKeys(pem, null, passwordFinder))
            }
        }
        // Enable SSH heartbeat keep-alive to prevent idle timeout and disconnection
        runCatching {
            connection.keepAlive?.let {
                it.setKeepAliveInterval(30)
                it.start()
            }
        }
    }

    fun isConnected(): Boolean =
        sshClient?.isConnected == true && sshClient?.isAuthenticated == true

    /** Open an exec session to execute the command. The caller is responsible for closing the returned Command. */
    fun startExecSession(command: String): Session.Command {
        val client = sshClient ?: throw IllegalStateException("SSH is not connected")
        val session = client.startSession()
        val cmd = session.exec(command)
        // Immediately send EOF to stdin of the remote process: read-only output for all callers. If not, click "Is stdin readable" on the remote end?
        // The program that determines the behavior (rg without path parameters, etc.) will treat the channel as input to be read and wait until the command times out.
        runCatching { cmd.outputStream.close() }
        return cmd
    }

    /**
     * Open an exec session but keep stdin writable for large content to be transferred via stdin (to avoid command line parameters exceeding remote ARG_MAX).
     * The caller is responsible for writing and closing [Session.Command.outputStream], reading the output, and closing the session.
     */
    fun startExecSessionWithStdin(command: String): Session.Command {
        val client = sshClient ?: throw IllegalStateException("SSH is not connected")
        return client.startSession().exec(command)
    }

    /** Open a new Session for the caller to allocate PTY and start the shell. The caller is responsible for closing the Session. */
    fun startShellSession(): Session {
        val client = sshClient ?: throw IllegalStateException("SSH is not connected")
        return client.startSession()
    }

    /**
     * Get a standalone SFTP client (lazy establishment of a second SSH connection, isolated from the exec). The caller should not close it -
     * is managed centrally by [disconnect]. Discard reconstruction when the connection fails (not connected/unauthenticated), covering the self-healing after the SFTP channel crashes.
     */
    suspend fun sftp(): SFTPClient = sftpLock.withLock {
        val cfg = config ?: throw IllegalStateException("SSH is not configured")
        sftpClient
            ?.takeIf { sftpSshClient?.isConnected == true && sftpSshClient?.isAuthenticated == true }
            ?.let { return@withLock it }
        closeSftpInternal()
        val client = withContext(Dispatchers.IO) { newSshClient(cfg) }
        sftpSshClient = client
        val sftp = withContext(Dispatchers.IO) { client.newSFTPClient() }
        sftpClient = sftp
        sftp
    }

    /** Discard the current SFTP channel (called after channel exception), and [sftp] will be rebuilt next time. */
    suspend fun invalidateSftp() = sftpLock.withLock { closeSftpInternal() }

    /** If it has been configured but not connected, try to reconnect immediately. Returns whether it is finally connected. Triggered automatically when the app returns to the foreground. */
    suspend fun tryReconnectIfDisconnected(): Boolean {
        val cfg = config ?: return false
        if (isConnected()) return true
        _connectionState.value = ConnectionState.CONNECTING
        return runCatching { connect(cfg) }
            .onSuccess {
                FileLogger.i(TAG, "SSH reconnection successful (triggered in the foreground)")
                runCatching { onReconnected?.invoke() }
            }
            .onFailure {
                FileLogger.w(TAG, "SSH reconnection failed (triggered in the foreground)", it)
                _connectionState.value = ConnectionState.FAILED
            }
            .isSuccess
    }

    /**
     * Start the connection supervision coroutine: periodically detect liveness in remote mode, and automatically reconnect when the connection is disconnected (exponential backoff),
     * After successful reconnection, the [onReconnected] callback is triggered (for workspace reloading) and [connectionState] is maintained.
     * Idempotent: repeated calls will not activate multiple supervisors. Only takes effect in remote mode. * /
    fun startSupervisor(scope: CoroutineScope, onReconnected: suspend () -> Unit) {
        this.onReconnected = onReconnected
        if (supervisorJob?.isActive == true) return
        supervisorJob = scope.launch {
            var backoffMs = 5000L
            val maxBackoffMs = 30000L
            while (isActive) {
                delay(backoffMs)
                val cfg = config ?: continue
                if (isConnected()) {
                    backoffMs = 15000 // The connection is normal, and the detection interval is extended (only the bottom line, there is DisconnectListener instant notification when disconnected)
                    continue
                }
                // The connection has been disconnected, try to reconnect.
                tryReconnectIfDisconnected()
                // Exponential backoff after failed reconnection
                if (!isConnected()) {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(maxBackoffMs)
                } else {
                    backoffMs = 15000
                }
            }
        }
    }

    /**
     * Update the ~/workspace symbolic link to point to the remote path of the currently selected workspace, allowing AI to use the ~/workspace/... path
     * Bash commands (pwd, etc.) can directly access the correct workspace directory. Should be called after the workspace is selected/initialized.
     *
     * Skip when `~/workspace` is already a real directory (when the workspace root is assigned to `~/workspace`): At this time `ln` will
     * The link is built **inside** the directory, forming a self-referential infinite loop and destroying the entire workspace; when skipped, the command link will fall back to the real path.
     */
    suspend fun updateWorkspaceSymlink(workspacePath: String) {
        val client = sshClient ?: return
        val ws = workspacePath.trimEnd('/')
        if (ws.isEmpty()) return
        withContext(Dispatchers.IO) {
            runCatching {
                val session = client.startSession()
                val cmd = session.exec(
                    "if [ -d ~/workspace ] && [ ! -L ~/workspace ]; then echo skip; " +
                        "else ln -sfn '$ws' ~/workspace 2>/dev/null; echo done; fi"
                )
                val out = java.io.BufferedReader(java.io.InputStreamReader(cmd.inputStream)).readText().trim()
                session.close()
                if (out == "skip") {
                    FileLogger.w(TAG, "~/workspace is already a real directory, skip the symbolic link (the workspace root may be configured as ~/workspace)")
                }
            }.onFailure { FileLogger.w(TAG, "Failed to update workspace symlink: $ws", it) }
        }
    }

    /**
     * Synchronize the built-in documents to the remote ~/.vyme/docs/, so that the AI in remote mode can work like local mode
     * Check the setup documentation under ~/.vyme/docs/. Full coverage after each connection/reconnection, so that after the App is upgraded
     * The remote document is updated. Docs are plain text and can be written using exec + printf, no SFTP is required.
     *
     * @param docs The path relative to docs/ (can contain subdirectories, such as guide/terminal.md) → file content.
     */
    suspend fun uploadDocs(docs: Map<String, String>) {
        if (docs.isEmpty()) return
        val client = sshClient ?: return
        val home = remoteHome ?: return
        val destDir = home.trimEnd('/') + "/.vyme/docs"
        withContext(Dispatchers.IO) {
            runCatching {
                // Create all subdirectories first and clear out the old .md: Adjusting the document classification between versions will change the path. Just overwriting without cleaning up will leave the old files behind.
                val subDirs = docs.keys.mapNotNull { key ->
                    key.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }
                }.distinct()
                val mkdirArgs = (listOf(destDir) + subDirs.map { "$destDir/$it" }).joinToString(" ") { "'$it'" }
                val prepSession = client.startSession()
                prepSession.exec("mkdir -p $mkdirArgs; find '$destDir' -type f -name '*.md' -delete").join()
                prepSession.close()
                for ((name, content) in docs) {
                    val dest = "$destDir/$name"
                    val escaped = content.replace("\\", "\\\\").replace("'", "'\\\"'\"'")
                    val session = client.startSession()
                    session.exec("printf %s '$escaped' > '$dest'").join()
                    session.close()
                }
                FileLogger.i(TAG, "has synchronized ${docs.size} documents to remote $destDir")
            }.onFailure { FileLogger.w(TAG, "Failed to synchronize documents to remote location", it) }
        }
    }

    /**
     * Release the App’s built-in resources (subagent definitions, panel example scripts, etc.) to remote `~/.vyme/<subdir>/`.
     * Only complete missing files on the server, **do not overwrite existing files** (user modifications are retained), and the script is assigned the executable bit.
     * Same as [uploadDocs], called after connection/reconnection - global agents/scripts in remote mode are subject to the remote end,
     * The built-in default needs to exist on the remote end to "use it out of the box". Binary safe (base64 transport).
     */
    suspend fun uploadBuiltinFiles(
        destSubdir: String,
        files: Map<String, ByteArray>,
        executable: Boolean = false
    ) {
        if (files.isEmpty()) return
        val client = sshClient ?: return
        val home = remoteHome ?: return
        val destDir = home.trimEnd('/') + "/.vyme/" + destSubdir.trim('/')
        withContext(Dispatchers.IO) {
            runCatching {
                val mk = client.startSession()
                mk.exec("mkdir -p '$destDir'").join()
                mk.close()
                for ((name, bytes) in files) {
                    val dest = "$destDir/$name"
                    val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    val chmod = if (executable) " chmod +x '$dest';" else ""
                    val session = client.startSession()
                    session.exec("if [ ! -e '$dest' ]; then printf %s '$b64' | base64 -d > '$dest';$chmod fi").join()
                    session.close()
                }
                FileLogger.i(TAG, "has released ${files.size} built-in files to remote $destDir")
            }.onFailure { FileLogger.w(TAG, "Failed to release built-in files to remote: $destSubdir", it) }
        }
    }

    /**
     * Inject the App’s git credentials into the remote server (only called when the user turns on “automatic injection”):
     * Write `~/.vyme/git-credentials` (store format) + `~/.vyme/gitconfig` + `~/.vyme/gitconfig.credential`.
     *
     * Effective mechanism: [RemoteSshEngine] injects `GIT_CONFIG_GLOBAL=$HOME/.vyme/gitconfig` when executing the command, where
     * `[include] path=~/.gitconfig` Keep the server user’s own global configuration (signature, etc.), `[includeIf "gitdir:<workspace root>/"]`
     * Limits the store helper to be loaded only to the warehouse in the root directory of the workspace - it does not affect the user's manual git on the server, nor does it affect warehouses in other directories.
     *
     * @param credentials List of credentials to inject (one per host).
     * @param workspaceRoot The root path of the remote workspace (AI's ~/workspace mapping directory), which limits the injection scope.
     */
    suspend fun uploadGitCredentialConfig(credentials: List<GitCredential>, workspaceRoot: String) {
        val client = sshClient ?: return
        val home = remoteHome ?: return
        val vymeDir = home.trimEnd('/') + "/.vyme"
        val wsRoot = workspaceRoot.trimEnd('/').ifEmpty { return }
        withContext(Dispatchers.IO) {
            runCatching {
                val mkdirSession = client.startSession()
                mkdirSession.exec("mkdir -p '$vymeDir'").join()
                mkdirSession.close()

                val creds = credentials.joinToString("\n") { c ->
                    "https://${enc(c.username)}:${enc(c.token)}@${c.host}"
                }.let { if (it.isNotEmpty()) "$it\n" else "" }
                writeRemoteFile(client, "$vymeDir/git-credentials", encodeCreds(creds))

                // Upload the credential helper script (locally extracted by ContainerInstaller) and configure it as the only helper;
                // There is no App on the server. Use VYME_CRED_NO_PROMPT to exit directly when a miss occurs instead of waiting for a pop-up window.
                containerInstaller.extractCredentialHelper()
                val helperScript = java.io.File(containerInstaller.vymeDir, "git-credential-vyme").readText()
                writeRemoteFile(client, "$vymeDir/git-credential-vyme", helperScript)
                val chmodSession = client.startSession()
                chmodSession.exec("chmod +x '$vymeDir/git-credential-vyme'").join()
                chmodSession.close()

                val gitconfig = buildString {
                    append("[include]\n")
                    append("    path = ~/.gitconfig\n")
                    append("[includeIf \"gitdir:$wsRoot/\"]\n")
                    append("    path = ~/.vyme/gitconfig.credential\n")
                }
                writeRemoteFile(client, "$vymeDir/gitconfig", gitconfig)

                val credentialConfig = buildString {
                    append("[credential]\n")
                    append("    helper = !VYME_CRED_NO_PROMPT=1 $vymeDir/git-credential-vyme\n")
                }
                writeRemoteFile(client, "$vymeDir/gitconfig.credential", credentialConfig)
                FileLogger.i(TAG, "Injected git credentials to remote $vymeDir (limited to $wsRoot/)")
            }.onFailure { FileLogger.w(TAG, "Failed to inject git credentials into remote", it) }
        }
    }

    /**
     * Undo remote injection: Delete the three configuration/credential files managed by the app.
     * `GIT_CONFIG_GLOBAL` When pointing to a file that does not exist, git will silently skip it, the injection will be invalid, and the server user configuration will not be affected.
     */
    suspend fun removeGitCredentialConfig() {
        val client = sshClient ?: return
        val home = remoteHome ?: return
        val vymeDir = home.trimEnd('/') + "/.vyme"
        withContext(Dispatchers.IO) {
            runCatching {
                val session = client.startSession()
                session.exec("rm -f '$vymeDir/gitconfig' '$vymeDir/gitconfig.credential' '$vymeDir/git-credentials' '$vymeDir/git-credential-vyme' 2>/dev/null; echo done").join()
                session.close()
                FileLogger.i(TAG, "Remote git credential injection revoked")
            }.onFailure { FileLogger.w(TAG, "Undo remote git credential injection failed", it) }
        }
    }

    /** exec + printf writes a text file to the remote (content is the original text, single quotes/backslashes are escaped internally). */
    private suspend fun writeRemoteFile(client: SSHClient, dest: String, content: String) {
        if (content.isEmpty()) {
            // Empty content is directly truncate to avoid the quotation mark ambiguity of printf %s ''
            val session = client.startSession()
            session.exec("printf '' > '$dest'").join()
            session.close()
            return
        }
        val escaped = content.replace("\\", "\\\\").replace("'", "'\\\"'\"'")
        val session = client.startSession()
        session.exec("printf %s '$escaped' > '$dest'").join()
        session.close()
    }

    private fun enc(part: String): String = java.net.URLEncoder.encode(part, "UTF-8")

    /** The same encoding as the app side: base64 and then overall inversion (obfuscated, non-encrypted). */
    private fun encodeCreds(plain: String): String =
        android.util.Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP).reversed()
}

/** Remote SSH connection status for UI indicator and workspace initialization timing judgment. */
enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    FAILED
}

/** Translate SSH connection exceptions into friendly prompts for the tool layer to echo back to the AI/user. */
fun friendlySshError(e: Throwable): String {
    val msg = e.message.orEmpty()
    return when {
        e is KeyDecryptionFailedException ->
            "SSH auth failed: private-key passphrase is wrong or the key format is unsupported ($msg)"
        e is UserAuthException ->
            "SSH auth failed: username, password, or key was rejected ($msg)"
        "ECONNREFUSED" in msg || "Connection refused" in msg ->
            "Cannot reach the SSH server (connection refused). Confirm the host is up and the port is correct"
        "UnknownHost" in msg || "unknown host" in msg ->
            "Cannot reach the SSH server (unknown host). Check the hostname"
        "Auth fail" in msg || "authentication" in msg ->
            "SSH auth failed. Check the username and password"
        "Network is unreachable" in msg ->
            "Network is unreachable. Check the connection"
        "SocketTimeout" in msg || "timed out" in msg ->
            "Timed out connecting to the SSH server. Check the network or server status"
        "SSH not connected" in msg || "SSH is not connected" in msg ->
            "SSH is not connected. Wait for it to recover or check Settings"
        else -> "SSH connection failed: ${e.message ?: "unknown error"}"
    }
}

/** Remote SSH connection configuration. */
data class RemoteConnectionConfig(
    val host: String,
    val port: Int = 22,
    val username: String,
    val auth: RemoteAuth,
    /** The workspace root path on the remote server (AI's ~/workspace is mapped to this path). */
    val remoteWorkspacePath: String
)
