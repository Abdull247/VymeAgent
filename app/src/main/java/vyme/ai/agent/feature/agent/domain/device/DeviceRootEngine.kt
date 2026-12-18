package vyme.ai.agent.feature.agent.domain.device

import android.content.Context
import android.system.Os
import vyme.ai.agent.R
import vyme.ai.agent.core.util.BoundedLineReader
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.core.util.LINE_TRUNCATED_NOTE
import vyme.ai.agent.feature.agent.domain.container.BoundedOutput
import vyme.ai.agent.feature.agent.domain.container.CommandEngine
import vyme.ai.agent.feature.agent.domain.container.CommandEvent
import vyme.ai.agent.feature.agent.domain.container.CommandResult
import vyme.ai.agent.feature.agent.domain.container.ContainerInitState
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.agent.domain.container.MAX_UNBOUNDED_CHARS
import vyme.ai.agent.feature.agent.domain.container.sanitizeCommandForLog
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import vyme.ai.agent.feature.workspace.domain.PathHomeResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Real machine ROOT command execution backend: AI commands do not go through the PRoot sandbox container and are directly executed on the real machine as root.
 *
 * Implementation method (user decision): Each command is executed by `su -c` (`ProcessBuilder(listOf("su", "-c", command))`,
 * argv passed directly without shell escaping). When Magisk/KernelSU is executed for the first time, the authorization box pops up. After the user checks "Remember", subsequent commands will be ignored. Differences between
 *
 * and [vyme.ai.agent.feature.agent.domain.container.LinuxContainerEngine]:
 * - No rootfs/proot installation concept - readiness determination = one `su` probe (`id -u` returns 0);
 * - [projectPath] is the absolute path of the real machine, enter the working directory via `cd '<path>' && <command>`;
 * - The child process environment is the su default root environment (PATH usually contains /system/bin:/system/xbin:/sbin, depending on the su implementation).
 *
 * Security Tip: The command under this channel is run as uid 0, authorization level ([vyme.ai.agent.feature.settings.data.repository.CommandAuthLevel])
 * and catastrophic rm protection are still in effect; the UI has a countdown confirmation when switching to this channel.
 */
@Singleton
class DeviceRootEngine @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val pathHomeResolver: PathHomeResolver,
    private val workspaceRepository: WorkspaceRepository,
    private val containerInstaller: ContainerInstaller
) : CommandEngine {

    // Non-private: Similar implementations such as terminal/file access need to reuse [shellQuote] and timeout constants.
    companion object {
        private const val TAG = "DeviceRootEngine"

        /** Child process stdin connects to an empty device: prevents "waiting for input" type programs from blocking until timeout (same as LinuxContainerEngine). */
        private val STDIN_FROM_DEV_NULL: ProcessBuilder.Redirect =
            ProcessBuilder.Redirect.from(java.io.File("/dev/null"))

        /** Upper command timeout limit (milliseconds), aligned with [CommandEngine.MAX_TIMEOUT_MS]. */
        private const val MAX_TIMEOUT_MS = CommandEngine.MAX_TIMEOUT_MS

        /** Give the process graceful exit grace (milliseconds) after timeout, and kill it after that. */
        private const val TIMEOUT_KILL_GRACE_MS = 200L

        /** su Detection result cache duration (milliseconds): Avoid forking the detection process for each command. */
        private const val PROBE_CACHE_MS = 30_000L

        /** Single quotes surround shell strings (`'` → `'\''`). * /
        fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
    }

    /** The real machine channel does not need to be initialized: the progress is always Ready. */
    private val _initProgress = MutableStateFlow<ContainerInitState>(ContainerInitState.Ready)
    override val initProgress: StateFlow<ContainerInitState> = _initProgress.asStateFlow()

    /** su Detection cache: result + detection time. */
    @Volatile
    private var probeCache: Pair<Boolean, Long>? = null

    /**
     * Detect whether ROOT is available: `su -c id -u` Exit code 0 and the first output line is "0".
     * Results cache [PROBE_CACHE_MS] milliseconds; first probe may trigger su authorization popup (depends on su implementation).
     */
    private fun probeRoot(): Boolean {
        val now = System.currentTimeMillis()
        probeCache?.let { (ok, ts) -> if (now - ts < PROBE_CACHE_MS) return ok }
        val ok = runCatching {
            val process = ProcessBuilder(listOf("su", "-c", "id -u"))
                .redirectErrorStream(true)
                .redirectInput(STDIN_FROM_DEV_NULL)
                .start()
            val output = process.inputStream.bufferedReader().readText()
            val exitCode = process.waitFor()
            exitCode == 0 && output.lineSequence().firstOrNull()?.trim() == "0"
        }.getOrElse {
            FileLogger.w(TAG, "su detection failed: ${it.message}")
            false
        }
        probeCache = ok to now
        return ok
    }

    /** Forced re-detection (used by the "Detect ROOT" button on the settings page to bypass the cache). */
    fun reprobeRoot(): Boolean {
        probeCache = null
        return probeRoot()
    }

    override fun isContainerInstalled(): Boolean = probeRoot()

    override fun isProvisioned(): Boolean = probeRoot()

    override fun defaultShell(): String = "/system/bin/sh"

    override fun notReadyHint(): String? =
        if (probeRoot()) null else context.getString(R.string.device_root_not_ready_hint)

    override suspend fun ensureInstalled() {
        if (!probeRoot()) {
            throw IllegalStateException(context.getString(R.string.device_root_not_ready_hint))
        }
    }

    override fun runCommandStream(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): Flow<CommandEvent> = flow {
        notReadyHint()?.let {
            emit(CommandEvent.Line(it))
            emit(CommandEvent.Exit(null))
            return@flow
        }
        emitAll(streamExec(command, projectPath, timeoutMs))
    }.flowOn(Dispatchers.IO)

    /**
     * Streaming execution (isomorphic to [vyme.ai.agent.feature.agent.domain.container.LinuxContainerEngine]):
     * Line by line emit [CommandEvent.Line], end emit [CommandEvent.Exit]; the timeout is released by the watchdog destroy process
     * readLine blocks, and appends a timeout prompt line and Exit(null).
     */
    private fun streamExec(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): Flow<CommandEvent> = flow {
        val effectiveTimeout = timeoutMs.coerceIn(1L, MAX_TIMEOUT_MS)
        FileLogger.d(TAG, "Execute command (real machine, streaming) cwd=$projectPath timeout=${effectiveTimeout}ms: ${sanitizeCommandForLog(command)}")
        val process = startRootProcess(command, projectPath)
        val timedOut = AtomicBoolean(false)
        val watchScope = CoroutineScope(Dispatchers.IO + Job())
        val watchdog = launchKillWatchdog(watchScope, process, effectiveTimeout, timedOut, command)
        val cancellationHook = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException && process.isAlive) {
                FileLogger.i(TAG, "The command was canceled and the process was terminated: ${sanitizeCommandForLog(command)}")
                runCatching { process.destroy() }
                runCatching { process.destroyForcibly() }
            }
        }
        val reader = BoundedLineReader(InputStreamReader(process.inputStream))
        try {
            while (true) {
                val line = reader.readLine() ?: break
                emit(CommandEvent.Line(if (line.truncated) "${line.text}\n$LINE_TRUNCATED_NOTE" else line.text))
            }
            val exitCode = process.waitFor()
            watchdog.cancel()
            if (timedOut.get()) {
                FileLogger.w(TAG, "Command timeout (${effectiveTimeout}ms) terminated: ${sanitizeCommandForLog(command)}")
                emit(CommandEvent.Line(timeoutNotice(effectiveTimeout)))
                emit(CommandEvent.Exit(null))
            } else {
                if (exitCode != 0) FileLogger.w(TAG, "Command exit code=$exitCode: ${sanitizeCommandForLog(command)}")
                emit(CommandEvent.Exit(exitCode))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Same as container engine: watchdog destroy closing the pipe will cause readLine to throw IOException, and will be diverted according to timeout/exception.
            // Ensure that Exit must be emitted and the output content will not be lost.
            watchdog.cancel()
            if (timedOut.get()) {
                emit(CommandEvent.Line(timeoutNotice(effectiveTimeout)))
                emit(CommandEvent.Exit(null))
            } else {
                FileLogger.e(TAG, "Command read output exception (previous output has been retained): ${sanitizeCommandForLog(command)}", e)
                emit(CommandEvent.Line("[Command execution error: ${e.message}]"))
                emit(CommandEvent.Exit(null))
            }
        } finally {
            cancellationHook?.dispose()
            watchdog.cancel()
            watchScope.cancel()
            runCatching { reader.close() }
            runCatching { process.destroy() }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun runCommandSync(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): String = withContext(Dispatchers.IO) {
        notReadyHint()?.let { return@withContext it }
        execCaptured(command, projectPath, timeoutMs).output
    }

    override suspend fun runCommandSyncWithExit(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult = withContext(Dispatchers.IO) {
        notReadyHint()?.let { return@withContext CommandResult(it, null) }
        val r = execCaptured(command, projectPath, timeoutMs)
        CommandResult(r.output, r.exitCode, r.truncated)
    }

    override suspend fun runCommandSyncUnbounded(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult = withContext(Dispatchers.IO) {
        notReadyHint()?.let { return@withContext CommandResult(it, null) }
        val r = execCaptured(command, projectPath, timeoutMs, unbounded = true)
        CommandResult(r.output, r.exitCode, r.truncated)
    }

    override suspend fun runCommandSyncIfReady(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult? {
        if (!probeRoot()) return null
        val r = execCaptured(command, projectPath, timeoutMs)
        return CommandResult(r.output, r.exitCode, r.truncated)
    }

    /** The internal result of a real machine execution: complete output after limiting + exit code (null in case of timeout/exception). */
    private data class ExecResult(val output: String, val exitCode: Int?, val truncated: Boolean = false)

    /** Execute synchronously and capture output (isomorphic to the container engine: limit accumulation + watchdog + cancel recycling). */
    private suspend fun execCaptured(
        command: String,
        projectPath: String?,
        timeoutMs: Long,
        unbounded: Boolean = false
    ): ExecResult = withContext(Dispatchers.IO) {
        try {
            val effectiveTimeout = timeoutMs.coerceIn(1L, MAX_TIMEOUT_MS)
            FileLogger.d(TAG, "Execute command (real machine, synchronization) cwd=$projectPath timeout=${effectiveTimeout}ms: ${sanitizeCommandForLog(command)}")
            val process = startRootProcess(command, projectPath)
            val timedOut = AtomicBoolean(false)
            val cancellationHook = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException && process.isAlive) {
                    FileLogger.i(TAG, "The command was canceled and the process was terminated: ${sanitizeCommandForLog(command)}")
                    runCatching { process.destroy() }
                    runCatching { process.destroyForcibly() }
                }
            }

            val output = if (unbounded) BoundedOutput.hardCapped(MAX_UNBOUNDED_CHARS) else BoundedOutput()
            var exitCode: Int? = null
            try {
                coroutineScope {
                    val watchdog = launchKillWatchdog(this, process, effectiveTimeout, timedOut, command)
                    val reader = BoundedLineReader(InputStreamReader(process.inputStream))
                    try {
                        while (true) {
                            val line = reader.readLine() ?: break
                            output.append(if (line.truncated) "${line.text}\n$LINE_TRUNCATED_NOTE" else line.text)
                            output.append("\n")
                        }
                        exitCode = process.waitFor()
                    } finally {
                        watchdog.cancel()
                        runCatching { reader.close() }
                    }
                }
            } finally {
                cancellationHook?.dispose()
                runCatching { process.destroy() }
            }

            if (timedOut.get()) {
                FileLogger.w(TAG, "Command timeout (${effectiveTimeout}ms) terminated: ${sanitizeCommandForLog(command)}")
                output.append(timeoutNotice(effectiveTimeout))
                output.append("\n")
                ExecResult(output.build(), null, output.truncated)
            } else {
                ExecResult(output.build(), exitCode, output.truncated)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "Command execution exception: ${sanitizeCommandForLog(command)}", e)
            ExecResult("Error: ${e.message}", null)
        }
    }

    /** Watchdog: If the process is still alive at the end of the process, it will be marked as timed out and gracefully → forcefully terminated (real machine channel without credential pop-up window grace scenario). */
    private fun launchKillWatchdog(
        scope: CoroutineScope,
        process: Process,
        timeoutMs: Long,
        timedOut: AtomicBoolean,
        command: String
    ): Job = scope.launch {
        delay(timeoutMs)
        if (!process.isAlive) return@launch
        timedOut.set(true)
        FileLogger.w(TAG, "The command execution exceeds ${timeoutMs}ms and the process is terminated: ${sanitizeCommandForLog(command)}")
        runCatching { process.destroy() }
        delay(TIMEOUT_KILL_GRACE_MS)
        if (process.isAlive) runCatching { process.destroyForcibly() }
    }

    /** Timeout prompt line (enter output, feed back the model/display to the user). */
    private fun timeoutNotice(timeoutMs: Long): String =
        "[Command timed out after ${timeoutMs}ms and was forcibly terminated]"

    /**
     * Start the command as root: `su -c '<command>'`; if [projectPath] is not empty, enter `cd` first.
     * argv is passed item by item (without shell splicing), and the command text itself is still parsed by the root shell (consistent with container engine semantics).
     *
     * Prefix `export HOME=<filesDir>` first: su will reset HOME to /root (which does not exist on the device),
     * The prompt word agrees that the work distinction name is `~/workspace`——After HOME points to filesDir, the shell inside `~/workspace`
     * Resolve to the same place as the file tool's path alias (a symbolic link created via [refreshWorkspaceLinks]).
     */
    private fun startRootProcess(command: String, projectPath: String?): Process {
        refreshWorkspaceLinks()
        val sb = StringBuilder()
        sb.append("export HOME=").append(shellQuote(pathHomeResolver.home())).append("; ")
        if (!projectPath.isNullOrBlank()) {
            sb.append("cd ").append(shellQuote(projectPath)).append(" && ")
        }
        sb.append(command)
        val pb = ProcessBuilder(listOf("su", "-c", sb.toString()))
        pb.redirectErrorStream(true)
        pb.redirectInput(STDIN_FROM_DEV_NULL)
        return pb.start()
    }

    /** The workspace path of the last successful link establishment: skip if the workspace remains unchanged to avoid repeating stat/symlink for each command. */
    @Volatile
    private var linkedWorkspace: String? = null

    /**
     * Create `workspace` / `.vyme` symbolic links under `$HOME` (App private filesDir), pointing to the current workspace respectively.
     * and the global configuration directory - align the layout of `~/workspace` bind mount and `/root/.vyme` binding in container mode,
     * Let manual `cd ~/workspace` and `ls ~/.vyme` be consistent with the path alias of the file tool in the root shell of the real machine.
     *
     * best-effort: The link is built in the filesDir of ext4 (the app can build it by itself, no need to su), pointing to /sdcard, etc.
     * No problem with external targets; only if the target is already a real directory/file, it will not be overwritten. Any failures are silently ignored - The
     * file tool's alias mapping does not rely on the actual existence of the link.
     */
    fun refreshWorkspaceLinks() {
        val ws = workspaceRepository.currentPath().trim().trimEnd('/')
        if (ws.isEmpty() || ws == linkedWorkspace) return
        val home = context.filesDir.absolutePath
        linkIfPossible(File(home, "workspace"), ws)
        linkIfPossible(File(home, ".vyme"), containerInstaller.vymeDir.absolutePath)
        linkedWorkspace = ws
    }

    /** Create a single symbolic link; [link] will be skipped if it is already a link to the same target, and will not be overwritten if it is already a real file/directory. */
    private fun linkIfPossible(link: File, target: String) {
        runCatching {
            val path = link.toPath()
            if (java.nio.file.Files.isSymbolicLink(path)) {
                val existing = runCatching { Os.readlink(link.absolutePath) }.getOrNull()
                if (existing == target) return
                if (!link.delete()) return
            } else if (link.exists()) {
                return
            }
            Os.symlink(target, link.absolutePath)
        }.onFailure { FileLogger.w(TAG, "Failed to create symbolic link ${link.absolutePath} -> $target: ${it.message}") }
    }
}
