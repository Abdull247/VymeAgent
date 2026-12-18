package vyme.ai.agent.feature.credentials.data

import android.content.Context
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.core.watch.FileChangeHub
import vyme.ai.agent.feature.agent.domain.container.LinuxContainerEngine
import vyme.ai.agent.feature.credentials.domain.model.GitCredential
import vyme.ai.agent.feature.credentials.domain.repository.CredentialRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Customize the file IPC bridge between git credential helper (/root/.vyme/git-credential-vyme in the container) and app.
 *
 * When git in the container lacks credentials, the helper writes `cred-req-<id>` to /root/.vyme (which is bound by PRoot -b and is the same as the host filesDir/vyme
 * inode). This bridge subscribes to [FileChangeHub]'s vyme directory event capture request → Exposes [request] StateFlow for global Compose pop-up window →
 * After the user backfills [respond], write `cred-resp-<id>` plain text KV, the helper will poll and retrieve it and feed it back to git, and git will automatically continue running. Three terminals (UI/AI Bash/
 * Interactive terminal) If git lacks credentials, this unified chain will be used, and there is no need to adapt command paths one by one.
 *
 * Temporary file cleaning: the request file is deleted by the helper after getting the response (the helper knows when it ends), and the response file is also deleted by the helper after it reads it; The
 * app only writes responses and does not delete files it has not written to avoid competing with the helper for deletion. See the rm logic in the helper script for details.
 *
 * Count in transit: Receive request [LinuxContainerEngine.incPromptInFlight], write back response [decPromptInFlight], cooperate
 * [LinuxContainerEngine.launchKillWatchdog] Pause the timeout kill process when the helper is in transit - the user leaves for a few minutes to fill in credentials, git command
 * will not be killed by 120s watchdog.
 *
 * Directory monitoring is handed over to the central service [FileChangeHub] (inotify is basically reliable across PRoot -b for app filesDir, but in some models inotify is
 * The binding directory may be invalid), this bridge starts a new low-frequency bottom polling coroutine ([fallbackPollLoop]) to scan `cred-req-*` unprocessed items; press both
 * requestId deduplication and prevention of double processing.
 *
 * Life cycle: @Singleton = App level, borrow [vyme.ai.agent.AIEditorApp] to call [start]. Pop-up window on any page (terminal page/chat page/Git page)
 * can be played, not limited to Git pages.
 */
@Singleton
class CredentialRequestBridge @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val credentialRepository: CredentialRepository,
    private val containerEngine: LinuxContainerEngine,
    private val fileChangeHub: FileChangeHub
) {
    private companion object {
        const val TAG = "CredentialRequestBridge"
        const val REQ_PREFIX = "cred-req-"
        const val RESP_PREFIX = "cred-resp-"
        /** Bottom polling interval: Even when the inotify of the central service fails, the request can be captured within ~1s. */
        const val FALLBACK_POLL_MS = 1000L
        /** seen The upper limit of deduplication capacity exceeds the oldest one. */
        const val SEEN_CAP = 64
    }

    /** The current pending credential request (host comes from the host field of the git credential protocol). null means nothing is pending. */
    data class CredentialRequest(
        val requestId: String,
        val host: String
    )

    private val _request = MutableStateFlow<CredentialRequest?>(null)
    val request: StateFlow<CredentialRequest?> = _request.asStateFlow()

    /** Reset the processed/in-transit requestId to prevent event subscription and back-up polling from triggering the same event. */
    private val seen = LinkedHashSetWithCap(SEEN_CAP)

    private val seenMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var started = false
    private var vymeDir: File? = null

    /**
     * Start listening: Subscribe to the vyme directory event capture request of the central service, and start the polling coroutine. Idempotent and repeatable.
     */
    fun start() {
        val dir = File(context.filesDir, "vyme").apply { mkdirs() }
        vymeDir = dir
        if (!started) {
            started = true
            // The requested file falls under the ~/.vyme root and is monitored by the central service; this bridge only performs business-side filtering, deduplication and pop-up windows.
            scope.launch {
                fileChangeHub.watchVyme().collect { batch ->
                    for (change in batch.changes) {
                        val name = File(change.hostPath).name
                        if (!name.startsWith(REQ_PREFIX) || name.endsWith(".tmp")) continue
                        handleRequest(File(dir, name), name)
                    }
                }
            }
            FileLogger.i(TAG, "has subscribed to vyme directory events and listens to ${dir.absolutePath}")
        }
        // Bottom polling: Some models can still get requests when -b directory inotify fails; and clean up the remnants of the last session.
        scope.launch { cleanupStale(dir); fallbackPollLoop(dir) }
    }

    /** Bottom-up polling: Scan cred-req-* files that are not in seen to make up for missed reports from central services. The app is permanent and never exits. */
    private suspend fun fallbackPollLoop(dir: File) {
        while (true) {
            delay(FALLBACK_POLL_MS)
            runCatching {
                dir.listFiles { f -> f.name.startsWith(REQ_PREFIX) && !f.name.endsWith(".tmp") }
                    ?.forEach { f -> handleRequest(f, f.name) }
            }
        }
    }

    /** Clean up the remaining cred-req/cred-resp from the last session when starting to avoid accidentally triggering pop-ups. */
    private fun cleanupStale(dir: File) {
        runCatching {
            dir.listFiles { f -> f.name.startsWith(REQ_PREFIX) || f.name.startsWith(RESP_PREFIX) }
                ?.forEach { it.delete() }
        }
    }

    /** Parse the request file → Set [request], and inc is in progress. Event subscription and polling both go here, relying on seen to remove duplicates. */
    private suspend fun handleRequest(file: File, name: String) {
        val requestId = name.removePrefix(REQ_PREFIX)
        val fresh = seenMutex.withLock { seen.addCapped(requestId) }
        if (!fresh) return   // Already processed, skipped
        // The file has been deleted by the helper or is empty (the startup residue has been cleaned up, and it should not be here normally), skip it.
        if (!file.exists() || file.length() == 0L) return
        val text = runCatching { file.readText() }.getOrNull() ?: return
        val host = text.lineSequence()
            .firstOrNull { it.startsWith("host=") }
            ?.removePrefix("host=")
            ?.trim()
            ?.lowercase()
            ?: ""
        if (host.isBlank()) return
        containerEngine.incPromptInFlight()
        FileLogger.i(TAG, "Received credential request host=$host id=$requestId")
        _request.value = CredentialRequest(requestId, host)
    }

    /**
     * After the user fills in the credentials, confirm: write response plain text KV + save the credential file (one per host, no need to fill in later) + dec in transit + clear [request].
     * [host] is taken from [CredentialRequest] (the Git process will not delete the req before receiving the resp, but the host is already in the request, so direct transmission is more stable).
     */
    fun respond(requestId: String, host: String, username: String, token: String) {
        val dir = vymeDir ?: File(context.filesDir, "vyme")
        scope.launch {
            writeRespAtomically(dir, requestId, "username=$username\npassword=$token\n")
            runCatching {
                val h = host.trim().lowercase()
                credentialRepository.save(
                    GitCredential(id = h, host = h, username = username.trim(), token = token)
                )
            }.onFailure { FileLogger.e(TAG, "Failed to save backfill credentials", it) }
            containerEngine.decPromptInFlight()
            clearIfCurrent(requestId)
            FileLogger.i(TAG, "Backfilled credentials id=$requestId host=$host")
        }
    }

    /** User cancel pop-up window: write cancel response (helper exits with a non-zero value to let git report authentication failure) + dec in transit + clear status. */
    fun cancel(requestId: String) {
        val dir = vymeDir ?: File(context.filesDir, "vyme")
        scope.launch {
            writeRespAtomically(dir, requestId, "cancel=1\n")
            containerEngine.decPromptInFlight()
            clearIfCurrent(requestId)
            FileLogger.i(TAG, "User cancellation credential pop-up window id=$requestId")
        }
    }

    private fun clearIfCurrent(requestId: String) {
        if (_request.value?.requestId == requestId) _request.value = null
    }

    /** Write .tmp first and then rename the file atomically to avoid the helper polling and reading half of the file. */
    private fun writeRespAtomically(dir: File, requestId: String, content: String) {
        val target = File(dir, RESP_PREFIX + requestId)
        val tmp = File(dir, "$RESP_PREFIX${requestId}.tmp")
        runCatching {
            tmp.writeText(content)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeText(content)
                tmp.delete()
            }
        }.onFailure { FileLogger.e(TAG, "Failed to write credential response file", it) }
    }
}

/** [LinkedHashSet] with a capacity upper limit, the oldest entry will be automatically eliminated when exceeding [cap]. Provides [CredentialRequestBridge.seen] for deduplication. */
private class LinkedHashSetWithCap(private val cap: Int) : LinkedHashSet<String>() {
    fun addCapped(id: String): Boolean {
        if (contains(id)) return false
        add(id)
        if (size > cap) {
            iterator().next().let { remove(it) }
        }
        return true
    }
}
