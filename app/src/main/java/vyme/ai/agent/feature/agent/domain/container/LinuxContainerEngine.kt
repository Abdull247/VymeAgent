package vyme.ai.agent.feature.agent.domain.container

import vyme.ai.agent.core.util.BoundedLineReader
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.core.util.LINE_TRUNCATED_NOTE
import vyme.ai.agent.R
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local PRoot container command execution backend, implementing [CommandEngine].
 *
 * Zero change from the original logic - just add `: CommandEngine` and add `override` to the public method.
 * [CommandEvent] and [CommandResult] have been promoted to top-level types (see [CommandEngine.kt]),
 * This class no longer defines itself. PRoot exclusive method ([startStdioProcess]/[buildProotInvocation]/
 * [incPromptInFlight] etc.) are not interfaces and are only used by the local MCP stdio / credential helper / terminal PTY.
 */
/**
 * Complete description of a PRoot call: executable file + parameter list + environment variables. The 0th element of
 *
 * [argv] is the proot binary path, and the rest are parameters.
 *
 * Both consumers must get the "complete argv":
 *  - [ProcessBuilder] directly receives the argv list;
 *  - Termux TerminalSession's cmd only uses execvp to find the executable, the real argv is determined by its
 *    The args parameter is composed as it is (native execvp(cmd, argv), argv[0] will not be automatically added), so args must
 *    is also the complete argv "including argv[0]=proot binary", otherwise the entire option will be misplaced by one bit, and proot will
 *    The rootfs path is mistaken for the client program ("is not a regular file"). [executable] is only used for the former cmd slot.
 */
data class ProotInvocation(
    val argv: List<String>,
    val env: Map<String, String>
) {
    val executable: String get() = argv.first()

    /**
     * Full environment array ("KEY=VALUE") for use by Termux [com.termux.terminal.TerminalSession].
     *
     * The environment() of [ProcessBuilder] is initially a copy of the parent process (App) environment, and then overlays [env],
     * Therefore, proot can get system variables such as ANDROID_ROOT/ANDROID_DATA/LD_LIBRARY_PATH; but
     * TerminalSession receives a "complete, non-inherited environment array from the parent process". Feeding only [env] will make proot
     * This dynamically linked Android executable file fails to execute due to lack of system environment and exits instantly (the terminal behaves as
     * "Session has ended" and no other errors are reported in the log). Therefore, the parent process environment is explicitly merged here and the ProcessBuilder semantics are replicated.
     */
    val ptyEnvArray: Array<String>
        get() = (System.getenv() + env).map { "${it.key}=${it.value}" }.toTypedArray()
}

@Singleton
class LinuxContainerEngine @Inject constructor(
    @param:ApplicationContext private val context: android.content.Context,
    private val containerInstaller: ContainerInstaller,
    private val containerOsDetector: ContainerOsDetector,
    private val containerSettingsRepository: vyme.ai.agent.feature.settings.data.repository.ContainerSettingsRepository,
    private val pathHomeResolver: vyme.ai.agent.feature.workspace.domain.PathHomeResolver
) : CommandEngine {
    /** Real-time progress of container initialization, allowing all portals (terminal page/AI/background terminal/MCP) to share the same status. */
    private val _initProgress = MutableStateFlow<ContainerInitState>(ContainerInitState.Idle)
    override val initProgress: StateFlow<ContainerInitState> = _initProgress.asStateFlow()

    /** Serialize container initialization (including task creation and execution in the background initScope) to avoid concurrent and repeated decompression/configuration of multiple entries. */
    private val initMutex = Mutex()

    /**
     * Independent coroutine scope for container initialization: does not interrupt when any page/caller cancels,
     * Ensure that the initialization continues in the background after exiting the terminal page. You can reuse it next time or wait for its completion.
     */
    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The initialization job currently in progress (protected by [initMutex]), set to null after completion. */
    private var initJob: Job? = null

    /**
     * The currently selected profile (cached from [containerSettingsRepository.activeProfileIdFlow] to avoid synchronous reading of DataStore).
     * The first frame at startup is the built-in Alpine (the same as before the change); it is updated by the flow collector after the profile is switched. fallback to built-in safety.
     */
    @Volatile
    private var currentProfile: ContainerProfile = ContainerProfile.BUILTIN_ALPINE

    init {
        CoroutineScope(Dispatchers.IO).launch {
            containerSettingsRepository.activeProfileIdFlow.collect { id ->
                currentProfile = resolveProfile(id)
            }
        }
    }

    /**
     * Parse the profile by id: Find it from the persistence list, and if you can’t find the first one in the fallback list, then use the built-in Alpine (to ensure that the engine is always available).
     * Persistent Alpine overrides in the list take precedence over the [ContainerProfile.BUILTIN_ALPINE] constant (user-edited configurations take effect).
     */
    private suspend fun resolveProfile(id: String): ContainerProfile {
        val profiles = containerSettingsRepository.customProfilesFlow.first()
        return profiles.firstOrNull { it.id == id }
            ?: profiles.firstOrNull()
            ?: ContainerProfile.BUILTIN_ALPINE
    }

    /**
     * Count of credential requests currently in progress (the logarithm of the custom credential helper blocking and other app pop-up window backfills).
     *
     * By [vyme.ai.agent.feature.credentials.data.CredentialRequestBridge] when receiving cred-req from helper inc,
     * Dec when writing back cred-resp. [launchKillWatchdog] Relax the timeout accordingly - the user's git command is "waiting" while the helper is in transit
     * User fills in credentials" instead of "stuck". Watchdog should not be killed according to regular timeout. For details, please see its modification notes.
     */
    private val credentialPromptInFlight = java.util.concurrent.atomic.AtomicInteger(0)

    /** The credential request is in progress (when the bridge receives the cred-req from the helper). */
    fun incPromptInFlight() { credentialPromptInFlight.incrementAndGet() }

    /** The credential request ends (when bridge writes back cred-resp). */
    fun decPromptInFlight() { credentialPromptInFlight.decrementAndGet() }

    companion object {
        private const val TAG = "LinuxContainerEngine"

        /**
         * Redirect target for child process stdin. The command execution link never writes input to the child process. If the Java default empty pipe is left,
         * Programs that determine behavior based on "whether stdin is readable" (rg without path parameters, package managers waiting for confirmation, etc.) will treat it as
         * The input to be read is blocked until the command times out; connect empty devices to let them get EOF immediately and take the normal branch.
         */
        private val STDIN_FROM_DEV_NULL: ProcessBuilder.Redirect =
            ProcessBuilder.Redirect.from(java.io.File("/dev/null"))

        /** Default command timeout (milliseconds): applied when not explicitly specified to avoid permanently occupying the session when the command is stuck. */
        const val DEFAULT_TIMEOUT_MS = 120_000L

        /** Command timeout upper limit (milliseconds): No matter how large the request is, it will be clamped to this value to prevent de facto "infinite waiting". */
        const val MAX_TIMEOUT_MS = 1_800_000L

        /** Give the process graceful exit grace (milliseconds) after timeout, and kill it after that. */
        private const val TIMEOUT_KILL_GRACE_MS = 200L

        /**
         * Basic package configuration version. Corresponding version of assets/vyme/provision.sh: +1 for synchronization when changing scripts (package list/installation logic/mirror source),
         * triggers the re-execution of the script on the device (apk add is idempotent and will be skipped if the package is already installed).
         * Rootfs INSTALL_VERSION independent of [ContainerInstaller]: rootfs version upgrade will delete rootfs
         * (clear this mark together), so the new rootfs must re-run the configuration; the same script modification under rootfs is triggered by this version number.
         * The mark file is written by the script itself (the content is the version number below, or the skip mark when the custom image user chooses to install manually
         * provision-script-skipped), the App only reads it to determine whether it is completed.
         */
        private const val PROVISION_VERSION = "provision-script-v10"
    }

    /** The mark base package has been configured according to [PROVISION_VERSION] (the content is the version number, or a skip mark manually installed by the user), and is stored in the rootfs directory of the current profile (built-in/customized are independent). */
    private fun provisionMarker(profile: ContainerProfile): java.io.File =
        java.io.File(containerInstaller.rootfsDirFor(profile), ".provisioned")

    /**
     * Streaming execution of commands in the container: emit a [CommandEvent.Line] every time a line is read, and emit when the command ends
     * [CommandEvent.Exit]. The first call triggers a rootfs mount (idempotent).
     *
     * and [runCommandSync] share the same process to build logic. The only difference is that the output is delivered in real time by line.
     * Allows the terminal to see the execution "process" instead of only the final result.
     *
     * [timeoutMs] is the maximum execution time of the command (milliseconds), the default is [DEFAULT_TIMEOUT_MS], the upper limit is [MAX_TIMEOUT_MS].
     * After the timeout, the child process is forcibly terminated and a timeout prompt is appended to the end. The [CommandEvent.Exit] exit code is recorded as null.
     * Since readLine is a blocking read and cannot be interrupted by coroutine timeout alone, an independent watchdog destroy process is used here to unblock it.
     */
    override fun runCommandStream(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): Flow<CommandEvent> = flow {
        // is not automatically initialized when it is not ready (rootfs is not decompressed or the basic package is not configured), and the user is directly prompted to go to the terminal page to complete the initialization.
        notReadyHint()?.let {
            emit(CommandEvent.Line(it))
            emit(CommandEvent.Exit(null))
            return@flow
        }
        emitAll(streamExecNoInstall(command, projectPath, timeoutMs))
    }.flowOn(Dispatchers.IO)
    /**
     * "Bare" implementation of streaming command execution in the container: emit [CommandEvent.Line] every time a line is read, and emit when the command ends
     * [CommandEvent.Exit]. **Do not trigger lazy installation** (do not adjust [ensureInstalled]), assuming rootfs is ready.
     *
     * Extract this method for [runCommandStream] (first [ensureInstalled]) and initialization script execution (first
     * [ContainerInstaller.installRootfsIfNeed], can no longer trigger ensureInstalled otherwise recursively) shared,
     * Let the initialization also get the output line by line to update the progress.
     *
     * [timeoutMs] is the maximum execution time of the command (milliseconds), the default is [DEFAULT_TIMEOUT_MS], the upper limit is [MAX_TIMEOUT_MS].
     * After the timeout, the child process is forcibly terminated and a timeout prompt is appended to the end. The [CommandEvent.Exit] exit code is recorded as null.
     * Since readLine is a blocking read and cannot be interrupted by coroutine timeout alone, an independent watchdog destroy process is used here to unblock it.
     */
    private fun streamExecNoInstall(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): Flow<CommandEvent> = flow {
        val effectiveTimeout = timeoutMs.coerceIn(1L, MAX_TIMEOUT_MS)
        FileLogger.d(TAG, "Execute command (streaming) cwd=$projectPath timeout=${effectiveTimeout}ms: ${sanitizeCommandForLog(command)}")
        val process = startContainerProcess(command, projectPath)
        val timedOut = AtomicBoolean(false)
        // The watchdog runs on an independent scope (independent Job): if it is placed in the coroutineScope of emit, emit's
        // Inconsistency between Job and flow collector will trigger "Flow invariant is violated". It is only used here to kill the process when it times out.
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
                else FileLogger.v(TAG, "Command completed (exit code 0): ${sanitizeCommandForLog(command)}")
                emit(CommandEvent.Exit(exitCode))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // When the watchdog times out, the destroy process will close the stdout pipe, causing the blocked readLine to throw an IOException.
            //(instead of returning null). If it is not absorbed here, the exception will cause the flow to terminate abnormally and CommandEvent.Exit will no longer emit.
            // The collect of the upper executeStream is immediately interrupted, and the output that has been displayed to the user line by line is lost in the final ToolResult.
            // Therefore, the traffic is divided according to whether it times out: if it times out, emit timeout prompt + Exit (null), and the rows that have been emitted are retained;
            // Non-IO exceptions are also converted into a one-line prompt + Exit to prevent the flow from abnormally terminating and losing the output content.
            watchdog.cancel()
            if (timedOut.get()) {
                FileLogger.w(TAG, "Command timeout (${effectiveTimeout}ms) terminated (readLine exception): ${sanitizeCommandForLog(command)}", e)
                emit(CommandEvent.Line(timeoutNotice(effectiveTimeout)))
                emit(CommandEvent.Exit(null))
            } else {
                FileLogger.e(TAG, "Command read output exception (previous output has been retained): ${sanitizeCommandForLog(command)}", e)
                emit(CommandEvent.Line("[Command execution error: ${e.message}]"))
                emit(CommandEvent.Exit(null))
            }
        } finally {
            // Ensure that the child process is recycled when the coroutine is canceled (the user leaves the page, etc.) to avoid leaks
            cancellationHook?.dispose()
            watchdog.cancel()
            watchScope.cancel()
            runCatching { reader.close() }
            runCatching { process.destroy() }
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Execute commands synchronously within the container and return output. The first call triggers a rootfs mount (idempotent).
     *
     * [timeoutMs] is the maximum execution time of the command (milliseconds), the default is [DEFAULT_TIMEOUT_MS], the upper limit is [MAX_TIMEOUT_MS].
     * Forcefully terminate the child process after timeout, return part of the collected output and append a timeout prompt at the end.
     */
    override suspend fun runCommandSync(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): String = withContext(Dispatchers.IO) {
        // will not automatically initialize when it is not ready, and will directly return to the boot text, and the user will go to the terminal page to complete the initialization.
        notReadyHint()?.let { return@withContext it }
        execCaptured(command, projectPath, timeoutMs).output
    }

    /**
     * Same as [runCommandSync], but also returns the exit code (null in case of timeout/exception). Provides callers that need to determine success or failure based on the exit code.
     * Use - such as git write operation: git non-zero exit code is not a process crash, and [runCommandSync] only returns text, which will cause the upper layer to falsely report success.
     */
    override suspend fun runCommandSyncWithExit(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult = withContext(Dispatchers.IO) {
        // will not automatically initialize when it is not ready, and will directly return to the boot text, and the user will go to the terminal page to complete the initialization.
        notReadyHint()?.let { return@withContext CommandResult(it, null) }
        val r = execCaptured(command, projectPath, timeoutMs)
        CommandResult(r.output, r.exitCode, r.truncated)
    }

    /** The internal result of an execution within the container: complete output after limiting + exit code (null in case of timeout/exception). */
    private data class ExecResult(val output: String, val exitCode: Int?, val truncated: Boolean = false)

    /**
     * Only execute the command when the container is ready (rootfs is mounted); rootfs decompression will not be triggered.
     *
     * is used for performance enhancement of read-only tools: for example, search can use rg first, but it cannot be used for an automatically approved search.
     * Implicitly decompresses containers or networked installation environments. Returns null if not installed.
     */
    override suspend fun runCommandSyncIfReady(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult? {
        if (!containerInstaller.isInstalledFor(currentProfile)) return null
        val result = execCaptured(command, projectPath, timeoutMs)
        return CommandResult(result.output, result.exitCode, result.truncated)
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

    /**
     * Execute commands synchronously within the container and capture the output. **Assume rootfs is installed** (no lazy installation/configuration),
     * For reuse of [runCommandSync] (first [ensureInstalled]) and initialization script execution (first [installRootfsIfNeed]),
     * Avoid the configuration process triggering [ensureInstalled] in reverse to form recursion.
     *
     * [timeoutMs] is the maximum execution time of the command (milliseconds), clamped to [MAX_TIMEOUT_MS]. If the timeout occurs, the process will be killed.
     * Return the collected partial output and append a timeout prompt at the end, [ExecResult.exitCode] is recorded as null.
     */
    private suspend fun execCaptured(
        command: String,
        projectPath: String?,
        timeoutMs: Long,
        unbounded: Boolean = false
    ): ExecResult = withContext(Dispatchers.IO) {
        try {
            val effectiveTimeout = timeoutMs.coerceIn(1L, MAX_TIMEOUT_MS)
            FileLogger.d(TAG, "Execute command (synchronization) cwd=$projectPath timeout=${effectiveTimeout}ms: ${sanitizeCommandForLog(command)}")
            val process = startContainerProcess(command, projectPath)
            val timedOut = AtomicBoolean(false)
            val cancellationHook = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException && process.isAlive) {
                    FileLogger.i(TAG, "The command was canceled and the process was terminated: ${sanitizeCommandForLog(command)}")
                    runCatching { process.destroy() }
                    runCatching { process.destroyForcibly() }
                }
            }

            // Limiting accumulation: Only the beginning + the end of the super large output are retained to avoid overwhelming the memory and model context.
            // Unbounded mode retains the beginning of the sequence until MAX_UNBOUNDED_CHARS.
            // If the limit is exceeded, it will stop and be truncated (the caller such as git will prompt "output too large" accordingly).
            val output = if (unbounded) BoundedOutput.hardCapped(MAX_UNBOUNDED_CHARS) else BoundedOutput()
            // Watchdog and read loop concurrency: destroy the process when timeout occurs, causing the blocked readLine to immediately return null and exit the loop.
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
                FileLogger.v(TAG, "Command completed (exit code $exitCode, output ${output.totalChars} characters): ${sanitizeCommandForLog(command)}")
                ExecResult(output.build(), exitCode, output.truncated)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "Command execution exception: ${sanitizeCommandForLog(command)}", e)
            ExecResult("Error: ${e.message}", null)
        }
    }

    /**
     * Start watchdog: If the process is still alive after waiting for [timeoutMs], mark the timeout and gracefully → force termination to relieve the problem
     * readLine in caller blocking. The returned [Job] is canceled by the caller at the normal end.
     *
     * **Pause when credential pop-up window is in progress**: If [credentialPromptInFlight] > 0 (customized git credential helper
     * is blocking and waiting for the app pop-up window to backfill the user's credential request), watchdog is not killed - this git command is "waiting for the user to fill in the credentials"
     * Instead of being "stuck", the regular timeout force kill will cause the user to leave for a few minutes and come back to find that the push has failed and have to start again. Change to recheck every round:
     * If you are in transit, you will have a grace period (1min) before checking again, and you will not kill until you are no longer in transit; the absolute upper limit [MAX_TIMEOUT_MS] (30min) even if you are in transit
     * Also play it safe to avoid waiting indefinitely. The terminal PTY path does not go through watchdog ([TerminalSessionManager] bare tty), which is naturally the most resistant to waiting.
     */
    private fun launchKillWatchdog(
        scope: CoroutineScope,
        process: Process,
        timeoutMs: Long,
        timedOut: AtomicBoolean,
        command: String
    ): Job = scope.launch {
        var remaining = timeoutMs
        var totalWaited = 0L
        while (true) {
            delay(remaining)
            if (!process.isAlive) return@launch
            totalWaited += remaining
            val inflight = credentialPromptInFlight.get()
            if (inflight > 0 && totalWaited < MAX_TIMEOUT_MS) {
                // Credential pop-up window is in progress: a grace period of 1 minute (not exceeding the absolute upper limit), and then check again.
                FileLogger.i(TAG, "Credential pop-up window is in progress (${inflight}), watchdog is suspended, wait for another 60000ms: ${sanitizeCommandForLog(command)}")
                remaining = minOf(60_000L, MAX_TIMEOUT_MS - totalWaited)
                continue
            }
            // Not in transit, or has reached the absolute upper limit of 30 minutes: terminated by normal timeout.
            timedOut.set(true)
            FileLogger.w(TAG, "Command execution exceeds ${timeoutMs}ms (accumulated wait ${totalWaited}ms, inflight=${inflight}), terminate the process: ${sanitizeCommandForLog(command)}")
            runCatching { process.destroy() }
            delay(TIMEOUT_KILL_GRACE_MS)
            if (process.isAlive) runCatching { process.destroyForcibly() }
            return@launch
        }
    }

    /** Timeout prompt line (enter output, feed back the model/display to the user). */
    private fun timeoutNotice(timeoutMs: Long): String =
        "[Command timed out: exceeded ${timeoutMs}ms and was forcibly terminated]"

    /**
     * Start the process: rootfs/proot. If the installation is ready, use PRoot to enter the container; **If it is not ready, execution will be refused**.
     *
     * There used to be a "fallback to the Android native shell" here ([buildNativeProcess],
     * `/system/bin/sh -c` + working directory set as workspace). That's a security risk: user selection of local container channel is
     * comes for the "sandbox". Once the rootfs is not decompressed, the command will be executed **silently** on the real machine shell.
     * There is only one line of warning log in the whole process - the performance is "the container channel is clearly used, but the command takes effect on the device".
     * The sandbox promise cannot be downgraded silently, so it is changed to a hard failure: an error is thrown when it is not ready, and the upper layer converts it into a clear error output.
     */
    private fun startContainerProcess(command: String, projectPath: String?): Process {
        val profile = currentProfile
        if (!containerInstaller.isInstalledFor(profile)) {
            val hint = notReadyHintFor(profile) ?: "Container is not initialized yet"
            FileLogger.e(
                TAG,
                "The container is not ready and execution is refused (native shell fallback is disabled): ${sanitizeCommandForLog(command)}"
            )
            throw IllegalStateException(hint)
        }

        val processBuilder = buildProcessBuilder(buildProotInvocation(command, projectPath))

        // Redirect stderr to stdout so we capture everything in one stream
        processBuilder.redirectErrorStream(true)
        processBuilder.redirectInput(STDIN_FROM_DEV_NULL)
        return processBuilder.start()
    }

    /** Whether the container is ready to be installed (according to the current profile). */
    override fun isContainerInstalled(): Boolean = containerInstaller.isInstalledFor(currentProfile)

    /**
     * Whether the basic package has been configured (according to the mark of the current profile). When entering the terminal for the first time, the initialization menu
     * (assets/vyme/provision.sh) guides the installation. After completion, the script writes a mark; if it is not completed, it will not affect the entry into the shell.
     */
    override fun isProvisioned(): Boolean = isProvisionedFor(currentProfile)

    /** Determine whether the basic package configuration is completed according to the specified profile ([defaultShell] selects bash/sh accordingly). */
    fun isProvisionedFor(profile: ContainerProfile): Boolean {
        val marker = provisionMarker(profile)
        return marker.exists() && marker.readText().trim() == PROVISION_VERSION
    }

    /**
     * When the container is not ready (rootfs is not decompressed), the boot text is returned, and when it is ready, null is returned.
     * Accordingly, the command execution entry is not automatically initialized, fails directly, and guides the user to the terminal page to complete the initialization.
     */
    override fun notReadyHint(): String? = notReadyHintFor(currentProfile)

    /** Determine whether the container is ready according to the specified profile (MCP is used to check before starting the container at runtime). */
    fun notReadyHintFor(profile: ContainerProfile): String? {
        if (containerInstaller.isInstalledFor(profile)) return null
        return context.getString(R.string.container_not_ready_hint)
    }

    /**
     * Container default command shell: [ContainerProfile.shellPath] specified by profile is preferred; when not specified
     * Select `/bin/bash` (the script has bash installed) or `/bin/sh` according to the provision status.
     */
    override fun defaultShell(): String {
        val profile = currentProfile
        profile.shellPath?.takeIf { it.isNotBlank() }?.let { return it }
        return if (isProvisioned()) "/bin/bash" else "/bin/sh"
    }

    /**
     * Ensure container availability idempotently: unpack rootfs/proot (time consuming for first time). All containers (built-in/custom) are consistent -
     * The basic tool installation is not automatically performed at this stage, but is performed through the initialization menu (assets/vyme/provision.sh) when entering the terminal.
     * guides users to choose, and does not block entry to the shell if package installation fails.
     * is only called by the terminal page ([TerminalSessionManager]) as the only initialization entry; the command execution entry is no longer automatically triggered.
     *
     * Time-consuming initialization (decompression) is executed in the engine level [initScope], not with the caller (terminal page viewModelScope)
     * Cancellation and interruption—After exiting the terminal page, the initialization continues in the background. You can reuse the same job next time or wait for its completion.
     * Report the stage progress through [initProgress] throughout the process. Set [ContainerInitState.Failed] when rootfs decompression fails
     * And throw an exception (do not silently set Ready), so that the terminal page enters a failed state and can be retried.
     */
    override suspend fun ensureInstalled() {
        val profile = currentProfile
        val startedAt = System.currentTimeMillis()
        FileLogger.i(
            TAG,
            "ensureInstalled start: profile=${profile.id}(${profile.name}) mode=${profile.mode}" +
                "Installed=${containerInstaller.isInstalledFor(profile)}"
        )
        // Make sure to extract the latest built-in documents before entering the terminal page.
        containerInstaller.extractDocs()
        if (containerInstaller.isInstalledFor(profile)) {
            // Old rootfs (such as imported Ubuntu 26.04) will not be re-decompressed. Here we will check and fix known compatibility issues.
            containerInstaller.repairRootfsCompatibility(containerInstaller.rootfsDirFor(profile))
            _initProgress.value = ContainerInitState.Ready
            refreshContainerHome()
            detectAndCacheOsIfNeeded(profile)
            FileLogger.i(TAG, "ensureInstalled completed (fast path, takes ${System.currentTimeMillis() - startedAt}ms)")
            logContainerDiagnostics("ensureInstalled fast path")
            return
        }
        // Start or reuse the background initialization job; initMutex only protects the creation/reuse of the job, and the real time-consuming work is run in initScope.
        val job = initMutex.withLock {
            val existing = initJob
            if (existing == null || !existing.isActive) {
                FileLogger.i(TAG, "Create background initialization task: profile=${profile.id}")
                initJob = initScope.launch { doInit(profile) }
            } else {
                FileLogger.i(TAG, "Reuse ongoing background initialization tasks: profile=${profile.id}")
            }
            initJob!!
        }
        // Exceptions thrown inside the background job will not be re-thrown by join. The completion callback is recorded here.
        // Avoid "the log is interrupted after starting the installation" and then disappears.
        job.invokeOnCompletion { cause ->
            if (cause != null) FileLogger.e(TAG, "The background initialization task ended abnormally: profile=${profile.id}", cause)
        }
        // Wait for completion; if the caller (terminal page) is canceled, join throws CancellationException, but the background job continues to execute.
        job.join()
        if (containerInstaller.isInstalledFor(profile)) {
            _initProgress.value = ContainerInitState.Ready
            refreshContainerHome()
            detectAndCacheOsIfNeeded(profile)
            FileLogger.i(TAG, "ensureInstalled completed (taking ${System.currentTimeMillis() - startedAt}ms)")
            logContainerDiagnostics("ensureInstalled After completion")
        } else {
            val reason = "Container is not installed (rootfs/proot missing)"
            FileLogger.e(TAG, "ensureInstalled failed: $reason (profile=${profile.id})")
            logContainerDiagnostics("ensureInstalled failed")
            _initProgress.value = ContainerInitState.Failed(reason)
            throw IllegalStateException(reason)
        }
    }

    /**
     * Dump the container running environment (rootfs/proot binary/initialization script/disk space) to the log.
     *
     * These statuses are usually not printed. Once the user reports "the container cannot be started/the terminal is blank", they can only rely on guessing. with the terminal before and after initialization
     * Actively dump once when the session is silent, and there will be locable evidence in the log. Also bring provision.sh's own execution log
     * The tail (written by the script to /root/.vyme/provision.log) is used to determine whether the initialization menu is running.
     */
    fun logContainerDiagnostics(reason: String) {
        runCatching {
            val profile = currentProfile
            val rootfs = containerInstaller.rootfsDirFor(profile)
            val marker = provisionMarker(profile)
            val provision = java.io.File(containerInstaller.vymeDir, "provision.sh")
            fun desc(f: java.io.File?): String = when {
                f == null -> "null"
                !f.exists() -> "missing (${f.absolutePath})"
                f.isDirectory -> "Directory(${f.absolutePath})"
                else -> "${f.absolutePath}[${f.length()}B,executable=${f.canExecute()}]"
            }
            val space = runCatching { rootfs.usableSpace / (1024 * 1024) }.getOrDefault(-1L)
            val ptmx = java.io.File("/dev/ptmx")
            FileLogger.i(
                TAG,
                "Container diagnostics ($reason): profile=${profile.id} mode=${profile.mode} rootfs=${desc(rootfs)}" +
                    "mark=${if (marker.isFile) marker.readText().trim() else "none"} " +
                    "proot=${desc(containerInstaller.prootBin)} loader=${desc(containerInstaller.prootLoader)} " +
                    "loader32=${desc(containerInstaller.prootLoader32)} provision.sh=${desc(provision)} " +
                    "nativeLibDir=${containerInstaller.prootBin.parentFile?.absolutePath} Available Space=${space}MB" +
                    "/dev/ptmx (readable=${ptmx.canRead()}, writable=${ptmx.canWrite()})"
            )
            val provisionLog = java.io.File(containerInstaller.vymeDir, "provision.log")
            if (provisionLog.isFile) {
                val tail = runCatching { provisionLog.readLines().takeLast(20).joinToString(" | ") }.getOrDefault("")
                FileLogger.i(TAG, "provision log tail ($reason): $tail")
            } else {
                FileLogger.i(TAG, "provision.log does not exist (init script never executed): ${provisionLog.absolutePath}")
            }
        }.onFailure { FileLogger.w(TAG, "Output container diagnosis failed", it) }
    }

    /** Really perform one-time initialization in [initScope]: unzip rootfs (basic tools are installed through the initialization menu when entering the terminal). */
    private suspend fun doInit(profile: ContainerProfile) {
        // installRootfsIfNeed will call back the update progress when actually decompressing/deploying (the fast path will not call back if it has been installed)
        containerInstaller.installRootfsIfNeed(profile) { _initProgress.value = it }
    }

    /** Check the container for $HOME and cache it to [vyme.ai.agent.feature.workspace.domain.PathHomeResolver] for each tool to expand ~. */
    private suspend fun refreshContainerHome() {
        runCatching {
            val result = execCaptured("echo \$HOME", projectPath = null, timeoutMs = 3000)
            val home = result.output.trim().ifEmpty { null }
            if (home != null) pathHomeResolver.containerHome = home
        }.onFailure { FileLogger.w(TAG, "Check container /\$HOME failed", it) }
    }

    /**
     * After the container is run for the first time, the system type is identified (read the ID field of /etc/os-release) and written to the cache;
     * There is a cache or recognition failure and skipping. Try again next time. Remote SSH has no local rootfs and is not detected.
     */
    private suspend fun detectAndCacheOsIfNeeded(profile: ContainerProfile) {
        if (profile.mode == ExecutionMode.REMOTE_SSH) return
        if (containerOsDetector.cachedOs(profile.id) != null) return
        runCatching {
            val result = execCaptured(
                "if [ -f /etc/os-release ]; then . /etc/os-release 2>/dev/null; echo \"\$ID\"; fi",
                projectPath = null,
                timeoutMs = 3000
            )
            val osId = result.output.trim().lowercase().ifBlank { null }
            if (osId != null && result.exitCode == 0) {
                containerOsDetector.cacheOs(profile.id, osId)
                FileLogger.i(TAG, "Container system identification: ${profile.id} -> $osId")
            }
        }.onFailure { FileLogger.w(TAG, "Container system identification failed: ${profile.id}", it) }
    }

    /**
     * Execute commands in the container as a permanent process (such as `sshd -D`). Make sure the container is installed before calling.
     * Unlike [runCommandStream], the output stream is not read/consumed here, it is up to the caller to decide what to do with it (usually discard it).
     */
    fun startProotProcess(command: String, projectPath: String?): Process {
        val pb = buildProcessBuilder(buildProotInvocation(command, projectPath))
        pb.redirectErrorStream(true)
        pb.redirectInput(STDIN_FROM_DEV_NULL)
        return pb.start()
    }

    /**
     * Start a program in the container as a permanent process and retain **separated** stdin/stdout/stderr for the caller
     * Two-way streaming communication (such as MCP stdio server: writing JSON-RPC to stdin, reading JSON-RPC from stdout). Key differences between
     *
     * and [startProotProcess]: **not** redirectErrorStream, stderr is kept independently,
     * Ensure that stdout is a clean protocol stream (server logs go to stderr and will not pollute JSON-RPC).
     *
     * [program] is the name/path of the executable file in the container (such as `npx`), [programArgs] is its parameter, and both are
     * `/bin/sh -c 'exec "$0" "$@"'` Transparent transmission item by item to avoid shell quotation marks/escaping issues. [extraEnv] overlays to
     * Container default environment (overrides the item with the same name). Before calling, make sure the container is installed ([ensureInstalled]).
     */
    fun startStdioProcess(
        program: String,
        programArgs: List<String>,
        projectPath: String?,
        extraEnv: Map<String, String> = emptyMap(),
        profile: ContainerProfile = currentProfile
    ): Process {
        val invocation = buildStdioInvocation(program, programArgs, projectPath, extraEnv, profile)
        val pb = buildProcessBuilder(invocation)
        // Intentionally not redirectErrorStream: stdout is left to JSON-RPC, stderr is consumed separately by the caller.
        // also deliberately does not redirect stdin: stdin here is the request channel of JSON-RPC. Connecting /dev/null will cause the server to receive EOF and exit immediately.
        return pb.start()
    }

    /**
     * Construct a PRoot call to "execute a program directly in the container (retaining the separated stream)".
     * Use `sh -c 'exec "$0" "$@"' program arg1 arg2 …` to pass the parameters to execvp as they are to avoid the quotation mark problem.
     */
    private fun buildStdioInvocation(
        program: String,
        programArgs: List<String>,
        projectPath: String?,
        extraEnv: Map<String, String>,
        profile: ContainerProfile
    ): ProotInvocation {
        val argv = buildBaseProotArgv(projectPath, profile)
        argv.add("/bin/sh")
        argv.add("-c")
        argv.add("exec \"\$0\" \"\$@\"")
        argv.add(program)
        argv.addAll(programArgs)
        return ProotInvocation(argv, buildContainerEnv(profile) + profile.env + extraEnv)
    }

    /**
     * Construct the complete PRoot call (argv + env) that enters the container to execute [command].
     * Exposed to terminal session: Termux TerminalSession needs to pass in the executable file and parameters separately.
     */
    fun buildProotInvocation(command: String, projectPath: String?): ProotInvocation {
        val argv = buildBaseProotArgv(projectPath, currentProfile)
        // Use [defaultShell]: After bash is installed, AI commands and terminal sessions will all go to bash; during installation/failure to fall back to /bin/sh.
        argv.add(defaultShell())
        argv.add("-c")
        argv.add(command)
        return ProotInvocation(argv, buildContainerEnv(currentProfile) + currentProfile.env)
    }

    /**
     * Construct public prefix argv for PRoot calls: proot binary + rootfs + standard bindings + pseudo root + workspace bindings,
     * but does not contain the final client command (the `/bin/sh -c …` or `exec` form is appended by each caller).
     */
    private fun buildBaseProotArgv(projectPath: String?, profile: ContainerProfile): MutableList<String> {
        val rootfs = containerInstaller.rootfsDirFor(profile).absolutePath
        val prootBin = containerInstaller.prootBin.absolutePath
        if (!containerInstaller.prootBin.exists()) {
            // Impossible to be missing unless packaging configuration fallback: jniLibs sourceSet or packaging.jniLibs.useLegacyPackaging
            // is lost. At this time, nativeLibraryDir is empty, proroot reports ENOENT and the real reason cannot be seen.
            FileLogger.e(TAG, "proot not in nativeLibraryDir: $prootBin (check jniLibs with useLegacyPackaging)")
        }
        val argv = mutableListOf(
            prootBin,
            "-r", rootfs,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "/system",  // Bind /system to make the host dynamic library available
            "-0"              // Pseudo root, apk, etc. required
        )

        // Bind the current workspace directory to ~/workspace (i.e. /root/workspace) in the container so that commands and file tools can act on the same directory
        if (projectPath != null) {
            argv.add("-b")
            argv.add("$projectPath:/root/workspace")
            argv.add("-w")
            argv.add("/root/workspace")
        }

        // Bind the AI configuration directory to the container /root/.vyme (read and write): Contains skills/ (the instructions read by load_skill are often quoted
        // The script in the skill directory, AI uses execute_command to execute `python /root/.vyme/skills/<name>/x.py`, etc.) and
        // mcp.json (MCP configuration). The host physical directory is independent of rootfs, and container upgrades and reinstallations do not lose user data.
        // The basic interpreter python3(3.12) and git are installed from the initialization menu (provision.sh) when entering the terminal;
        // node and other runtimes are still guaranteed by the skill/user. The -b of proot requires that the source path exists, so make sure the directory has been created first.
        val vymeDir = containerInstaller.vymeDir.apply { mkdirs() }
        argv.add("-b")
        argv.add("${vymeDir.absolutePath}:/root/.vyme")

        // profile: built-in and imported containers are also injected here by default (see ContainerProfile.DEFAULT_PROOT_ARGS),
        // Add the same path manually as the user, ensuring that the parameters fall at the end of argv.
        for (b in profile.extraBindings) {
            argv.add("-b")
            argv.add(b)
        }
        argv.addAll(profile.extraArgs)

        return argv
    }

    /** Standard environment variables of the process in the container (proot loader / dynamic library / PATH / HOME, etc.). */
    private fun buildContainerEnv(profile: ContainerProfile): Map<String, String> {
        // Each container uses /tmp under its own rootfs: the image comes with this directory, but resetting/deleting other containers should not affect this container.
        // And proot requires that PROOT_TMP_DIR already exists, so make sure it is established before starting (same as the processing of -b source path).
        val tmpDir = containerInstaller.prootTmpDirFor(profile).apply { mkdirs() }
        return mapOf(
            // Android proot required environment variables
            "PROOT_TMP_DIR" to tmpDir.absolutePath, // Android does not have /tmp
            // The loader of Termux proot is separated and must be pointed by PROOT_LOADER/_32, otherwise it cannot be injected into the child process and cannot be started.
            "PROOT_LOADER" to containerInstaller.prootLoader.absolutePath,
            "PROOT_LOADER_32" to containerInstaller.prootLoader32.absolutePath,
            // Termux proot dynamic link libtalloc.so / libandroid-shmem.so (colocated with proot nativeLibraryDir),
            // Need to allow linker64 to find them; libc.so/liblog.so takes the system default path (/system/lib64).
            "LD_LIBRARY_PATH" to "${containerInstaller.prootLibDir.absolutePath}:/system/lib64:/system/lib",
            // Description (statx/seccomp): The seccomp filter table of old proot 5.1.0 does not have statx, and Node uses statx to parse it.
            // The module path will get the untranslated ~/workspace/xxx → ENOENT "Cannot find module". Termux proot The seccomp filter table of
            // (5.1.107.x) already contains statx, and the default seccomp mode can be translated correctly, so here
            // **Deliberately not setting PROOT_NO_SECCOMP** - This is exactly how Termux itself uses proot; force full ptrace
            // (PROOT_NO_SECCOMP=1) Instead, a ptrace(PEEKDATA) I/O error was triggered on this device.
            // Prefix /root/.vyme/bin: vyme environment tool in the container (see ContainerInstaller.extractEnvTool).
            "PATH" to "/root/.vyme/bin:/usr/bin:/bin:/usr/sbin:/sbin",
            "HOME" to "/root",
            // The TMPDIR of the host process environment points to the App cache directory (/data/user/0/<pkg>/cache), and /data in the container is not mounted.
            // This path does not exist - mktemp/dpkg, etc. will fail because the temporary directory cannot be found, so they are explicitly overwritten to /tmp in the container.
            "TMPDIR" to "/tmp",
            // The git global configuration points to .gitconfig in the persistent mount (/root/.vyme is bound to the host filesDir/vyme,
            // Cross-rootfs upgrade without loss). git-credentials is placed in this directory, and credential.helper=store is read here;
            // credential.helper is loaded by provision.sh via includeIf-qualified /root/workspace/ (minimized injection).
            "GIT_CONFIG_GLOBAL" to "/root/.vyme/.gitconfig",
            // safe.directory=* Turn off git’s dubious ownership check. The user-selected external workspace is located in
            // sdcardfs/FUSE storage, the synthesized file owner uid is inconsistent with the euid(0) in proot, and git determines the owner as suspicious
            // fatal rejection operation - manifested as `git init` success (init does not check the owner) but then `git rev-parse` all failed,
            // The Git page therefore always displays "Not Initialized". The container is a single-user sandbox, there is no cross-user warehouse, and full release is safe.
            // Use GIT_CONFIG_COUNT to inject rather than write into .gitconfig: it will also take effect immediately for initialized old containers, and the user configuration file will not be changed.
            // Git page/terminal/agent are all started through this environment, covering all local git entries in one place.
            "GIT_CONFIG_COUNT" to "1",
            "GIT_CONFIG_KEY_0" to "safe.directory",
            "GIT_CONFIG_VALUE_0" to "*",
            "TERM" to "xterm-256color",
            "LANG" to "C.UTF-8",
            // Time zone follows the mobile phone: the container image is hard-coded UTC by default (/etc/localtime → Etc/UTC), after injecting TZ
            // date/Python/Node/Go/JVM, etc. are displayed according to the current time zone of the mobile phone; new commands will take effect after changing the mobile phone time zone.
            "TZ" to containerTimeZone(profile)
            // Global HTTP proxy: Inject HTTP_PROXY/HTTPS_PROXY/ALL_PROXY/NO_PROXY when enabled,
            // All curl/git/npm/pip in the container will go through the proxy; when it is closed or the configuration is incomplete, it will be empty and the map will not affect the direct connection.
        ) + vyme.ai.agent.core.net.AppProxy.proxyEnv(context)
    }

    /**
     * The time zone in the container (TZ environment variable value) follows the current system time zone of the mobile phone.
     *
     * glibc recognizes TZ and takes precedence over /etc/localtime. After injection, all local commands in the container are displayed according to the mobile phone time zone.
     * Prioritizes the use of IANA names (including DST rules), but the file must be present in /usr/share/zoneinfo of rootfs——Alpine
     * and other thin images do not have tzdata by default, or it will be missing when the system returns a non-IANA name such as "GMT+08:00"; in this case, it degrades to
     * POSIX notation generated based on the current UTC offset (such as `<UTC+8>-8`) does not process DST but always takes effect.
     */
    private fun containerTimeZone(profile: ContainerProfile): String {
        val timeZone = java.util.TimeZone.getDefault()
        val zoneInfoFile = java.io.File(
            containerInstaller.rootfsDirFor(profile),
            "usr/share/zoneinfo/${timeZone.id}"
        )
        if (zoneInfoFile.isFile) return timeZone.id

        // localMinutes is the local offset relative to UTC (East Eight = +480). The name is written intuitively as UTC+8,
        // The offset sign of POSIX is opposite (the East Eighth District is written as -8). If the two have the same number, they will be displayed as "UTC-8", making people misjudge the West Eighth District.
        // The name only takes the whole hour (musl's std name does not accept ':'), and the offset uses complete hh:mm to ensure that the minute-level time zone is also accurate.
        val localMinutes = timeZone.getOffset(System.currentTimeMillis()) / 60_000
        if (localMinutes == 0) return "UTC0"
        val absMinutes = Math.abs(localMinutes)
        val hours = absMinutes / 60
        val minutes = absMinutes % 60
        val localSign = if (localMinutes > 0) "+" else "-"
        val posixSign = if (localMinutes > 0) "-" else "+"
        val posixOffset = if (minutes == 0) "$hours" else "%d:%02d".format(hours, minutes)
        return "<UTC$localSign$hours>$posixSign$posixOffset"
    }

    private fun buildProcessBuilder(invocation: ProotInvocation): ProcessBuilder {
        val processBuilder = ProcessBuilder(invocation.argv)
        processBuilder.environment().putAll(invocation.env)
        return processBuilder
    }

    // The original buildNativeProcess (/system/bin/sh native fallback) has been deleted: the container channel does not allow silent downgrade to the real machine shell,
    // See comments on startContainerProcess. If you need to execute it on a real machine, you should explicitly use DeviceRootEngine (DEVICE_ROOT channel).
}
