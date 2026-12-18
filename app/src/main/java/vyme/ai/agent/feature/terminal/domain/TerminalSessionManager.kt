package vyme.ai.agent.feature.terminal.domain

import android.content.Context
import android.content.Intent
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.LinuxContainerEngine
import vyme.ai.agent.feature.agent.domain.device.DeviceRootEngine
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import vyme.ai.agent.feature.terminal.presentation.component.AppTerminalSessionClient
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import vyme.ai.agent.feature.workspace.domain.PathHomeResolver
import com.termux.terminal.TerminalSession
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-process resident terminal session pool: the sole owner of all [TerminalSession].
 *
 * The reason why it is placed in [Singleton] instead of ViewModel: the terminal must be "resident in the background", and the session cannot be killed when leaving the terminal page/switching to the chat page.
 * The ViewModel is bound to the navigation route and is popped out of the stack onCleared, which will also kill the proot with finishIfRunning - so the session
 * Ownership is moved up to this manager, and ViewModel degrades to a read-only observation layer. As long as the App process is alive, the session keeps running.
 *
 * Each tag has a stable and AI-friendly unique id (`term-N`). AI can rely on id:
 *  - [startBackgroundCommand] Hang `npm run dev` and the like in the background and get the id;
 *  - [sendInput] Continue to send commands by id;
 *  - [writeBytesToTab] Send control characters by id (such as Ctrl-C=0x03);
 *  - [closeTab] Close and destroy the session by id;
 *  - [getTabOutput] Read terminal content by id (emulator screen buffer).
 *
 * All variable state reading and writing are done on the main thread (UI events, AI workflow calls are sent to the main thread), and no additional locks are required.
 */
@Singleton
class TerminalSessionManager @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val containerEngine: LinuxContainerEngine,
    private val workspaceRepository: WorkspaceRepository,
    private val modeHolder: ExecutionModeHolder,
    private val deviceRootEngine: DeviceRootEngine,
    private val pathHomeResolver: PathHomeResolver
) : TerminalSessionProvider {
    private companion object {
        const val TAG = "TerminalSessionManager"
        const val TRANSCRIPT_ROWS = 2000
        // The default terminal size used for "start in place" sessions when no view is mounted; the view will be resized to its true size after being mounted. The
        const val DEFAULT_COLUMNS = 80
        const val DEFAULT_ROWS = 24
        /** command prints `[command exited: N]` and waits for a buffer (in milliseconds) of normal onFinished callbacks. */
        const val EXIT_MARKER_GRACE_MS = 1_500L
        /** The interval (milliseconds) for completing the bottom monitoring polling screen buffer. Old value 200ms Each round will build 2000 lines of transcript string,
         *  The CPU continues to be occupied during long commands (build/installation); the overhead can be ignored after the interval is relaxed to 1s and combined with "Skip scanning without output growth". * /
        const val EXIT_MARKER_POLL_MS = 1_000L
        /** matches the positioning prefix of the command exit mark `[command exited: N]` (cooperates with manual parsing of the exit code to avoid full regular scanning). */
        const val EXIT_MARKER_PREFIX = "[command exited: "
        /** How long does it take for the interactive tag to be created without any output before dumping the container diagnosis (active forensics when proot is not up/stuck). */
        const val SILENT_DIAGNOSTIC_DELAY_MS = 10_000L
        /** Candidate path for su binary in real machine ROOT mode (according to common Magisk/KernelSU/SuperSU layout). */
        val SU_CANDIDATES = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su",
            "/su/bin/su", "/data/adb/ksu/bin/su", "/system/bin/failsafe/su"
        )
    }

    /** Whether it is currently a real machine ROOT channel (PTY starts with `su`, not proot). */
    private fun isDevice(): Boolean = modeHolder.currentMode() == ExecutionMode.DEVICE_ROOT

    private val _tabs = MutableStateFlow<List<TerminalTab>>(emptyList())
    val tabs: StateFlow<List<TerminalTab>> = _tabs.asStateFlow()

    private val _activeTabId = MutableStateFlow<String?>(null)
    val activeTabId: StateFlow<String?> = _activeTabId.asStateFlow()

    /** Increments automatically when any label output/status change is triggered, allowing Compose to reorganize and pull the latest screen content. */
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private val _tabFinishedEvents = MutableSharedFlow<TabFinishedEvent>(extraBufferCapacity = 16)
    override val tabFinishedEvents: SharedFlow<TabFinishedEvent> = _tabFinishedEvents.asSharedFlow()

    private val idCounter = AtomicInteger(0)

    private val monitorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val activeTab: TerminalTab? get() = _tabs.value.firstOrNull { it.id == _activeTabId.value }

    fun tab(id: String): TerminalTab? = _tabs.value.firstOrNull { it.id == id }

    /** Whether there is a background terminal label still running (used to determine whether the KeepaliveService can be stopped). */
    fun hasBackgroundTabs(): Boolean =
        _tabs.value.any { it.isBackground && it.runState is RunState.Running }

    /** Called when the terminal page is entered: if there is no label, create an interactive shell. Idempotent. */
    suspend fun ensureInitialTab() {
        if (_tabs.value.isEmpty()) {
            createInteractiveTab()
        } else if (_activeTabId.value == null) {
            _activeTabId.value = _tabs.value.first().id
        }
    }

    /**
     * Create a new interactive shell label and set it as current. Returns the new tag id.
     *
     * will trigger rootfs/proot decompression (idempotent) for the first time; if it fails, an exception will be thrown and handled by the caller.
     */
    suspend fun createInteractiveTab(): String = createTab()

    private suspend fun createTab(): String {
        FileLogger.i(TAG, "Create a new interactive terminal label: start preparing the execution environment (real machine = ${isDevice()})")
        ensureContainer()
        val id = nextId()
        val shellCommand = buildInteractiveCommand()
        FileLogger.i(TAG, "Interactive shell command ($id): $shellCommand")
        val (session, client) = try {
            buildSession(shellCommand)
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to create interactive terminal session ($id)", e)
            if (isDevice()) {
                FileLogger.e(TAG, "Real machine mode su detection=${deviceRootEngine.reprobeRoot()}, please check in the settings when ROOT is not available")
            } else {
                containerEngine.logContainerDiagnostics("Failed to create interactive terminal session")
            }
            throw e
        }
        addTab(
            TerminalTab(
                id = id,
                title = id,
                session = session,
                isBackground = false,
                command = null,
                client = client,
                runState = RunState.Running
            )
        )
        _activeTabId.value = id
        FileLogger.i(TAG, "New interactive terminal label $id: pid=${session.pid} Running=${session.isRunning}")
        scheduleSilentSessionDiagnostic(id)
        return id
    }

    /**
     * Interactive shell startup command. -w has set cwd to /root/workspace, cd is only for back-up; bare sh/bash automatically enters interactive mode on tty,
     * relies on ENV=/etc/profile to load the login environment; exec allows the shell to replace the outer sh -c as the front-end interactive shell.
     * Runs the first initialization menu when starting (the script will automatically judge whether it has been completed/skipped and then exit in seconds); use `;` to separate it to ensure that any failure of the script will not block entry to the shell.
     *
     * Real machine ROOT mode: cwd is set to the real workspace by buildSession; HOME points to the App private filesDir
     * (where `workspace`/`.vyme` symbolic links are maintained by [DeviceRootEngine.refreshWorkspaceLinks]);
     * PS1 uses the mksh parameter expansion form (`$PWD`), and executes exec /system/bin/sh to end the interaction.
     */
    private fun buildInteractiveCommand(): String {
        if (isDevice()) {
            val ws = workspaceRepository.currentPath()
            val home = pathHomeResolver.home()
            return "cd ${DeviceRootEngine.shellQuote(ws)} 2>/dev/null; " +
                "export HOME=${DeviceRootEngine.shellQuote(home)}; " +
                "export PS1='\$PWD # '; " +
                "alias ls='ls --color=auto' 2>/dev/null; alias ll='ls -la' 2>/dev/null; " +
                "exec ${deviceRootEngine.defaultShell()}"
        }
        val startup = "[ -f /root/.vyme/provision.sh ] && sh /root/.vyme/provision.sh; "
        return "cd ~/workspace 2>/dev/null; export ENV=/etc/profile; " +
            startup +
            "export PS1='\\[\\033[01;32m\\]\\u@\\h\\[\\033[00m\\]:\\[\\033[01;34m\\]\\w\\[\\033[00m\\]\\$ '; " +
            "alias ls='ls --color=auto' 2>/dev/null; alias grep='grep --color=auto' 2>/dev/null; alias ll='ls -la --color=auto' 2>/dev/null; " +
            "exec ${containerEngine.defaultShell()}"
    }

    /**
     * Silent session diagnosis: If there is no output for a long time after the interactive label is created, it means that proot may not be up or stuck in kernel mode.
     * (This is exactly what the user reported as "the terminal went blank and got stuck after the decompression was completed"). Actively dump the container status once,
     * Let the logs leave traceable evidence, instead of only seeing "New Tag" and nothing further.
     */
    private fun scheduleSilentSessionDiagnostic(tabId: String) {
        monitorScope.launch {
            delay(SILENT_DIAGNOSTIC_DELAY_MS)
            val tab = tab(tabId) ?: return@launch
            if (tab.runState !is RunState.Running) return@launch
            if (!getTabOutput(tabId).isNullOrBlank()) return@launch
            if (isDevice()) {
                FileLogger.w(TAG, "Terminal label $tabId Still no output after ${SILENT_DIAGNOSTIC_DELAY_MS}ms startup (real machine mode), su detection=${deviceRootEngine.reprobeRoot()}")
            } else {
                FileLogger.w(TAG, "Terminal label $tabId Still no output after ${SILENT_DIAGNOSTIC_DELAY_MS}ms, dump container status")
                containerEngine.logContainerDiagnostics("Terminal Label $tabId Silent")
            }
        }
    }

    /**
     * is an interface reserved for AI: run a command in the background (such as `npm run dev`) and return a unique tabId.
     *
     * After the command is run, `exec /bin/sh` is kept alive so that the label is still a session that can continue to be entered (it can also be reused after the dev server exits).
     * And the output remains in the emulator buffer throughout the process. The user can see the accumulated output when switching to it or the AI uses [getTabOutput].
     */
    override suspend fun startBackgroundCommand(
        command: String,
        title: String?,
        notify: Boolean,
        sourceSessionId: String?
    ): String {
        ensureContainer()
        val id = nextId()
        // Use `ec=$?` to capture the real exit code of the command and then echo it. Otherwise, the echo itself will always be 0 and will overwrite the process exit code, resulting in
        // The exitStatus in the onFinished callback is always 0, which does not match the code echoed on the screen.
        // notify=true: After echo `exit $ec` let the shell end with the real exit code of the command → proot transparent transmission → callback exitStatus
        //   is correct, and the shell naturally exits and stably triggers MSG_PROCESS_EXITED; otherwise, the end of the script is echo, and the process exit code is
        //   is polluted to 0, and in some cases, the process does not exit cleanly and the callback is not triggered.
        // notify=false: `exec ${shell}` is kept alive after echo, and the label can be reused (you can continue to input after the dev server exits);
        //   At this time, the process does not exit or callback, and the exit code is meaningless, which is in line with the dev server scenario design.
        val afterCommand = if (notify) "; exit \$ec" else "; exec ${if (isDevice()) deviceRootEngine.defaultShell() else containerEngine.defaultShell()}"
        val shellCommand = if (isDevice()) {
            "cd ${DeviceRootEngine.shellQuote(workspaceRepository.currentPath())} 2>/dev/null; " +
                "export HOME=${DeviceRootEngine.shellQuote(pathHomeResolver.home())}; " +
                "$command; ec=\$?; echo \"[command exited: \$ec]\"$afterCommand"
        } else {
            "cd ~/workspace 2>/dev/null; export ENV=/etc/profile; " +
                "$command; ec=\$?; echo \"[command exited: \$ec]\"$afterCommand"
        }
        val (session, client) = buildSession(shellCommand)
        addTab(
            TerminalTab(
                id = id,
                title = title ?: id,
                session = session,
                isBackground = true,
                command = command,
                notifyOnExit = notify,
                sourceSessionId = sourceSessionId,
                client = client,
                runState = RunState.Running
            )
        )
        // Background commands do not seize the current tab focus: only set to current if there is no active tab.
        if (_activeTabId.value == null) _activeTabId.value = id

        if (notify) monitorBackgroundExit(id)

        startKeepaliveService()
        FileLogger.i(TAG, "Background command label $id: $command")
        return id
    }

    private fun runningTab(id: String): TerminalTab? {
        val t = tab(id) ?: return null
        return if (t.runState is RunState.Running) t else null
    }

    /** Press id to send input to the tag and press Enter to execute (the entry point for AI to continuously send commands). Returns whether the tag was hit and still active. */
    override fun sendInput(id: String, input: String, appendNewline: Boolean): Boolean {
        val tab = runningTab(id) ?: return false
        val text = if (appendNewline && !input.endsWith("\n")) input + "\n" else input
        writeToSession(tab.session, text)
        return true
    }

    /** Write the original text to the label by id without automatically appending a carriage return. */
    override fun writeToTab(id: String, text: String): Boolean {
        val tab = runningTab(id) ?: return false
        writeToSession(tab.session, text)
        return true
    }

    /** Write raw bytes (control characters, such as Ctrl-C=0x03) to the tag by id. */
    override fun writeBytesToTab(id: String, vararg bytes: Int): Boolean {
        val tab = runningTab(id) ?: return false
        val arr = ByteArray(bytes.size) { bytes[it].toByte() }
        tab.session.write(arr, 0, arr.size)
        return true
    }

    /** Write text to the currently active tab (extra key row: arrow keys/Tab, etc.). */
    fun writeToActive(text: String) {
        activeTab?.let { writeToSession(it.session, text) }
    }

    /** Write raw bytes (control characters, such as Ctrl-C=0x03) to the currently active tag. */
    fun writeBytesToActive(vararg bytes: Int) {
        val tab = activeTab ?: return
        val arr = ByteArray(bytes.size) { bytes[it].toByte() }
        tab.session.write(arr, 0, arr.size)
    }

    /**
     * Read the terminal content by id (the complete transcript buffered by the emulator screen) for AI to pull.
     * Return null means there is no such tag.
     */
    override fun getTabOutput(id: String): String? {
        val tab = tab(id) ?: return null
        return runCatching {
            tab.session.emulator?.screen?.transcriptText?.trimEnd('\n')
        }.getOrNull() ?: ""
    }

    /** List the summary of all tags (id/title/background or not/running status/command) for AI to select targets. */
    override fun listTabs(): List<TabInfo> = _tabs.value.map {
        TabInfo(
            id = it.id,
            title = it.title,
            isBackground = it.isBackground,
            running = it.runState is RunState.Running,
            command = it.command
        )
    }

    /** Switch the current label. */
    fun activate(id: String) {
        if (_tabs.value.any { it.id == id }) _activeTabId.value = id
    }

    /** Close and destroy the tag (user actively closes/AI close). Remove from the list and kill the session. */
    override fun closeTab(id: String): Boolean {
        val tab = tab(id) ?: return false
        runCatching { tab.session.finishIfRunning() }
        tab.view = null
        val remaining = _tabs.value.filterNot { it.id == id }
        _tabs.value = remaining
        if (_activeTabId.value == id) {
            _activeTabId.value = remaining.lastOrNull()?.id
        }
        bumpRevision()

        if (tab.isBackground) maybeStopKeepalive(tab)
        notifyTerminalCount()
        FileLogger.i(TAG, "Closed terminal tab $id")
        return true
    }

    fun closeAllTabs(notify: Boolean = true) {
        _tabs.value.forEach { tab ->
            runCatching { tab.session.finishIfRunning() }
            tab.view = null
        }
        _tabs.value = emptyList()
        _activeTabId.value = null
        bumpRevision()
        if (notify) notifyTerminalCount()
    }

    fun rename(id: String, title: String) {
        tab(id)?.let {
            it.title = title
            bumpRevision()
        }
    }

    private suspend fun ensureContainer() {
        val startedAt = System.currentTimeMillis()
        if (isDevice()) {
            // Real machine channel without container concept: readiness determination = one su detection (if it fails, ensureInstalled will throw an exception)
            deviceRootEngine.ensureInstalled()
            deviceRootEngine.refreshWorkspaceLinks()
            FileLogger.i(TAG, "Real machine ROOT ready (takes ${System.currentTimeMillis() - startedAt}ms)")
            return
        }
        containerEngine.ensureInstalled()
        if (!containerEngine.isContainerInstalled()) {
            throw IllegalStateException("Container is not installed (missing rootfs/proot)")
        }
        FileLogger.i(TAG, "Container is ready (taking ${System.currentTimeMillis() - startedAt}ms)")
    }

    private fun nextId(): String = "term-${idCounter.incrementAndGet()}"

    /**
     * Complete bottom-up monitoring: termux’s session end relies on PTY reading EOF, while the proot host process may
     * Probabilistically does not exit (even if its bash has executed exit, proot still holds /dev/pts and does not release it), resulting in onFinished
     * Tasks that never call back and notify=true do not trigger notifications. bash must print `[command exited: N]` before actually exiting.
     * Use this as a reliable signal for the end of the command: short buffer after monitoring (to allow time for normal callback), and force the end if it is still Running.
     */
    /** Locate the exit marker `[command exited: N]` in the last line of the output text and parse the exit code; returns null if not found.
     *  requires that the exit mark must appear as an independent line (starting with a newline or at the beginning of the text) and positioned backward from the end to avoid misjudgment in the PTY command line echo. * /
    private fun extractExitCode(output: String): Int? {
        val tail = output.takeLast(1000)
        val idx = tail.lastIndexOf(EXIT_MARKER_PREFIX)
        if (idx < 0) return null
        if (idx > 0 && tail[idx - 1] != '\n' && tail[idx - 1] != '\r') return null
        var end = idx + EXIT_MARKER_PREFIX.length
        if (end >= tail.length || !tail[end].isDigit()) return null
        var code = 0
        while (end < tail.length && tail[end].isDigit()) {
            code = code * 10 + (tail[end] - '0')
            end++
        }
        return if (end < tail.length && tail[end] == ']') code else null
    }

    private fun monitorBackgroundExit(tabId: String) {
        monitorScope.launch {
            var seenMarker = false
            var lastOutputLen = -1
            while (true) {
                val tab = tab(tabId) ?: return@launch
                if (tab.runState !is RunState.Running) return@launch
                val output = getTabOutput(tabId) ?: return@launch
                if (!seenMarker) {
                    // Skip scanning when the output does not increase: only compare the length, omitting the full positioning exit mark in each round.
                    if (output.length != lastOutputLen) {
                        lastOutputLen = output.length
                        if (extractExitCode(output) != null) seenMarker = true
                    }
                } else {
                    delay(EXIT_MARKER_GRACE_MS)
                    // Check again after buffering: If the normal onFinished callback has been triggered, the status is no longer Running, and you can exit directly here.
                    val current = tab(tabId) ?: return@launch
                    if (current.runState is RunState.Running) {
                        val exitCode = extractExitCode(getTabOutput(tabId) ?: "") ?: 0
                        current.runState = RunState.Finished(exitCode)
                        bumpRevision()
                        FileLogger.i(TAG, "Bottom line: Tag $tabId detects exit mark, forced end exit=$exitCode")
                        if (current.isBackground) maybeStopKeepalive(current)
                        if (current.notifyOnExit && !current.finishedNotified) {
                            current.finishedNotified = true
                            _tabFinishedEvents.tryEmit(
                                TabFinishedEvent(
                                    current.id, current.title, current.command, exitCode, current.sourceSessionId,
                                    tailOutput = getTabOutput(current.id)?.takeTailLines(TAIL_LINES)
                                )
                            )
                        }
                    }
                    return@launch
                }
                delay(EXIT_MARKER_POLL_MS)
            }
        }
    }

    private fun addTab(tab: TerminalTab) {
        _tabs.value = _tabs.value + tab
        bumpRevision()
        notifyTerminalCount()
    }

    private fun notifyTerminalCount() {
        TerminalKeepaliveService.setTerminalCount(appContext, _tabs.value.size)
    }

    private fun writeToSession(session: TerminalSession, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        session.write(bytes, 0, bytes.size)
    }

    private fun bumpRevision() {
        _revision.value = _revision.value + 1
    }

    /**
     * Construct a PTY session (container proot / real machine su), and connect the output/end callback.
     *
     * client's viewProvider/onFinished all use session as the key to check back [_tabs]: sessions correspond to labels one-to-one.
     * Therefore, there is no need to inject the tab reference into the client in advance (to avoid the chicken-and-egg situation of "the tab does not exist when the client is constructed").
     */
    private fun buildSession(shellCommand: String): Pair<TerminalSession, AppTerminalSessionClient> {
        val workspace = workspaceRepository.currentPath()
        // Executable/argv/environment/cwd branch by channel; argv[0] must be consistent with executable
        // (Termux TerminalSession's cmd is only used for execvp lookups, the real argv is constructed from args as is).
        val executable: String
        val argv: Array<String>
        val env: Array<String>
        val cwd: String
        if (isDevice()) {
            executable = resolveSuExecutable()
            argv = arrayOf(executable, "-c", shellCommand)
            // The TerminalSession environment array does not inherit from the parent process and is explicitly merged (same semantics as proot's ptyEnvArray);
            // su will reset HOME. The export has been corrected in shellCommand. The HOME here is just a cover-up.
            env = (System.getenv() + mapOf(
                "HOME" to pathHomeResolver.home(),
                "TERM" to "xterm-256color"
            )).map { "${it.key}=${it.value}" }.toTypedArray()
            cwd = if (java.io.File(workspace).isDirectory) workspace else appContext.filesDir.absolutePath
            FileLogger.i(TAG, "PTY startup (real machine): workspace=$workspace su=$executable")
        } else {
            val invocation = containerEngine.buildProotInvocation(shellCommand, workspace)
            executable = invocation.executable
            argv = invocation.argv.toTypedArray()
            env = invocation.ptyEnvArray
            cwd = appContext.filesDir.absolutePath
            FileLogger.i(
                TAG,
                "PTY startup: workspace=$workspace Executable=$executable" +
                    "(exists=${java.io.File(executable).exists()}) argv=\${argv.joinToString(" ")}"
            )
            FileLogger.d(TAG, "PTY environment variable keys: \${invocation.env.keys.joinToString(",")}")
        }
        lateinit var session: TerminalSession
        val client = AppTerminalSessionClient(
            context = appContext,
            viewProvider = { _tabs.value.firstOrNull { it.session === session }?.view },
            onFinished = { finished ->
                _tabs.value.firstOrNull { it.session === finished }?.let { target ->
                    target.runState = RunState.Finished(finished.exitStatus)
                    bumpRevision()
                    FileLogger.i(TAG, "Terminal label ${target.id} End of session exit=${finished.exitStatus}")
                    if (target.isBackground) maybeStopKeepalive(target)
                    if (target.notifyOnExit && !target.finishedNotified) {
                        target.finishedNotified = true
                        _tabFinishedEvents.tryEmit(
                            TabFinishedEvent(
                                target.id, target.title, target.command, finished.exitStatus, target.sourceSessionId,
                                tailOutput = getTabOutput(target.id)?.takeTailLines(TAIL_LINES)
                            )
                        )
                    }
                }
            }
        )
        session = TerminalSession(executable, cwd, argv, env, TRANSCRIPT_ROWS, client)
        session.updateSize(DEFAULT_COLUMNS, DEFAULT_ROWS)
        FileLogger.i(TAG, "PTY session created: pid=${session.pid} Running=${session.isRunning}")
        return session to client
    }

    /** Parse su executable file path: detect according to common layout, fall back to bare "su" if not found (rely on execvp to search PATH). */
    private fun resolveSuExecutable(): String =
        SU_CANDIDATES.firstOrNull { java.io.File(it).exists() } ?: "su"

    private fun startKeepaliveService() {
        TerminalKeepaliveService.startSession(appContext)
        FileLogger.i(TAG, "Background keep-alive Service has been started")
    }

    private fun stopKeepaliveService() {
        TerminalKeepaliveService.stopSession(appContext)
        FileLogger.i(TAG, "Background keep-alive Service has stopped")
    }

    private fun maybeStopKeepalive(closingTab: TerminalTab) {
        if (closingTab.isBackground && _tabs.value.none { it.isBackground && it.runState is RunState.Running }) {
            stopKeepaliveService()
        }
    }
}
