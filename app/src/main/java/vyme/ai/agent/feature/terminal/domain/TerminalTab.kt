package vyme.ai.agent.feature.terminal.domain

import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView

/**
 * The running status of the terminal tag. Finished remains in the list and is not removed for the user/AI to review the output.
 */
sealed interface RunState {
    data object Running : RunState
    data class Finished(val exitCode: Int) : RunState
}

/** The number of terminal output lines carried in the background task completion notification. */
const val TAIL_LINES = 50

/** Intercept the last n lines of the terminal transcript; null input returns null. */
fun String?.takeTailLines(n: Int): String? =
    this?.lines()?.takeLast(n)?.joinToString("\n")

/**
 * The emit event when the background command ends, for ViewModel to subscribe to and notify AI.
 */
data class TabFinishedEvent(
    val tabId: String,
    val title: String,
    val command: String?,
    val exitCode: Int,
    /** The session id that initiated this background command; the callback is routed back to the original session based on this, not the session the user is currently in. */
    val sourceSessionId: String?,
    /** Snapshot of the last [TAIL_LINES] lines of the terminal transcript at the end. Events may be cached until the session is idle before being combined and sent. During this period, the tag may be closed, so they are intercepted in advance at emit. */
    val tailOutput: String? = null
)

/**
 * A terminal tag: session + rendered view + metadata.
 *
 * [view] Backfilled by Compose after creating [TerminalView]; reuse the same session and remount the view when switching tabs.
 * The viewProvider of [client] always reads [view], so no matter how the view is rebuilt, the output can be flushed to the currently mounted view.
 *
 * This type is shared between local and remote terminal modes - the only difference is [com.termux.terminal.SessionBackend] behind [session]
 * (local SubprocessBackend fork process, remote SSH shell stream).
 */
class TerminalTab(
    val id: String,
    title: String,
    val session: TerminalSession,
    val isBackground: Boolean,
    val command: String?,
    val notifyOnExit: Boolean = false,
    /** The session id that initiated this background command; the interaction tag is null. The callback is routed back to the original session accordingly. */
    val sourceSessionId: String? = null,
    val client: com.termux.terminal.TerminalSessionClient? = null,
    runState: RunState
) {
    var title: String = title
        internal set

    @Volatile
    var view: TerminalView? = null

    var runState: RunState = runState
        internal set

    /**
     * Whether a completion event has been sent to the AI. Both bottom monitoring and onFinished may trigger completion.
     * Use this mark to ensure that the same command is called back only once to avoid repeated notifications when the process exits late.
     */
    @Volatile
    var finishedNotified: Boolean = false
}

/**
 * Terminal label summary, used by AI terminal tool to list labels (does not carry runtime objects such as session/view).
 */
data class TabInfo(
    val id: String,
    val title: String,
    val isBackground: Boolean,
    val running: Boolean,
    val command: String?
)
