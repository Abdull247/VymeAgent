package vyme.ai.agent.feature.terminal.domain

import kotlinx.coroutines.flow.SharedFlow

/**
 * Terminal session backend abstraction: Decouple "where the terminal session runs" from the hard-coded local Termux PTY.
 *
 * [TerminalSessionTool] (AI terminal tool) relies on this interface rather than specific implementation.
 * is forwarded by the DI delegation layer to the corresponding implementation according to the current execution mode:
 * - [TerminalSessionManager]: Local Termux PTY (fork proot process);
 * - `RemoteTerminalSessionManager`: Remote SSH shell channel.
 */
interface TerminalSessionProvider {

    /** The emit event when the background command ends, for ViewModel to subscribe to and notify AI. */
    val tabFinishedEvents: SharedFlow<TabFinishedEvent>

    /** Run a command in the background (such as `npm run dev`) and return the unique tabId. */
    suspend fun startBackgroundCommand(
        command: String,
        title: String? = null,
        notify: Boolean = false,
        sourceSessionId: String? = null
    ): String

    /** Press id to send input to the tag and press Enter to execute. Returns whether the tag was hit and still active. */
    fun sendInput(id: String, input: String, appendNewline: Boolean = true): Boolean

    /** Write the original text to the label by id without automatically appending a carriage return. */
    fun writeToTab(id: String, text: String): Boolean

    /** Write raw bytes (control characters, such as Ctrl-C=0x03) to the tag by id. */
    fun writeBytesToTab(id: String, vararg bytes: Int): Boolean

    /** Read terminal content by id (emulator screen buffer). Return null if there is no such tag. */
    fun getTabOutput(id: String): String?

    /** List summary of all tags. */
    fun listTabs(): List<TabInfo>

    /** Close and destroy the tag. Return whether successful. */
    fun closeTab(id: String): Boolean
}
