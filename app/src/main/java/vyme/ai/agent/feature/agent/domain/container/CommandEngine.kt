package vyme.ai.agent.feature.agent.domain.container

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Events generated when streaming commands are executed, for the terminal to render line by line in real time. */
sealed interface CommandEvent {
    /** One line of standard output/error (stderr has been merged into stdout). */
    data class Line(val text: String) : CommandEvent
    /** The command ends, with an exit code (null when the shell cannot be retrieved). */
    data class Exit(val code: Int?) : CommandEvent
}

/**
 * The result of a command execution: complete output after limiting + exit code (null in case of timeout/exception).
 * [outputTruncated] is true, indicating that the output exceeds the upper limit of the engine and is truncated (see [MAX_UNBOUNDED_CHARS] for unlimited channels),
 * Callers should not interpret this output as a complete result.
 */
data class CommandResult(val output: String, val exitCode: Int?, val outputTruncated: Boolean = false)

/**
 * Command execution backend abstraction: Decouple "where to execute the command" from the hard-coded local PRoot.
 *
 * Two sets of implementations:
 * - [LinuxContainerEngine]: Local PRoot container, zero changes to the original logic;
 * - `RemoteSshEngine`: Remote SSH server, executed with sshj exec channel.
 *
 * Tool layer ([vyme.ai.agent.feature.agent.domain.tool.container.ExecuteCommandTool],
 * [vyme.ai.agent.feature.agent.domain.tool.explorer.SearchCodeTool]、
 * [vyme.ai.agent.feature.git.domain.GitRepository]) relies on this interface rather than the specific implementation,
 * The corresponding instance is injected by DI according to the current execution mode.
 *
 * PRoot exclusive method ([LinuxContainerEngine.startStdioProcess],
 * [LinuxContainerEngine.buildProotInvocation], [LinuxContainerEngine.incPromptInFlight], etc.)
 * do not belong to this interface - they are only used by local MCP stdio / credential helper / terminal PTY, and still go local in remote mode.
 */
interface CommandEngine {

    /** Execute the backend initialization progress for real-time display by the UI. In remote mode, it is always [ContainerInitState.Ready]. */
    val initProgress: StateFlow<ContainerInitState>

    /**
     * Streaming command execution: emit a [CommandEvent.Line] every time a line is read, and emit [CommandEvent.Exit] when the command ends.
     * The first call may trigger backend initialization (rootfs will be decompressed locally).
     *
     * [timeoutMs] is the maximum execution time of the command (milliseconds). After timeout, it will be forcibly terminated and a timeout prompt will be appended.
     */
    fun runCommandStream(
        command: String,
        projectPath: String? = null,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): Flow<CommandEvent>

    /**
     * Execute the command synchronously and return the output. The first call may trigger backend initialization.
     * [timeoutMs] is the maximum execution time of the command (milliseconds). It will be forcibly terminated after timeout and return part of the collected output.
     */
    suspend fun runCommandSync(
        command: String,
        projectPath: String? = null,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): String

    /**
     * Same as [runCommandSync], but also returns the exit code (null in case of timeout/exception).
     * For use by callers who need to determine success or failure based on the exit code (such as git write operations).
     */
    suspend fun runCommandSyncWithExit(
        command: String,
        projectPath: String? = null,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): CommandResult

    /**
     * Same as [runCommandSyncWithExit], but the output is **not limited and truncated** (continuous beginning is retained, no prompt is omitted).
     * For use by callers that require the complete text (e.g. git diff page reads diff/file contents):
     * The default limit of the AI tool link (20,000 characters at the beginning and end of [BoundedOutput]) will truncate the placeholder
     * Mixes in the diff data stream, causing the UI to render fake diff lines.
     *
     * Stop retaining and concatenating [CommandResult.outputTruncated] when the output exceeds [MAX_UNBOUNDED_CHARS] characters.
     * Based on this, the caller prompts "Output is too large" instead of parsing half of the data.
     */
    suspend fun runCommandSyncUnbounded(
        command: String,
        projectPath: String? = null,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): CommandResult

    /**
     * Only execute commands when the backend is ready; no initialization is triggered (no rootfs unpacked / no SSH connection established).
     * Returns null when not ready, allowing the caller to take fallback. Used for performance enhancement of read-only tools (for example, rg is preferred for search).
     */
    suspend fun runCommandSyncIfReady(
        command: String,
        projectPath: String? = null,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): CommandResult?

    /** Whether the backend is installed and ready. Locally, judge by rootfs/proot; remotely, judge by whether the SSH connection is alive. */
    fun isContainerInstalled(): Boolean

    /** Whether the basic package has been configured. Locally, it is judged by the provision mark; remotely, it is always true (the tool is guaranteed by the user). */
    fun isProvisioned(): Boolean

    /** Default command shell path. Locally, select bash/sh according to the provision status; remotely, it is usually /bin/bash. */
    fun defaultShell(): String

    /**
     * Whether the backend is ready to execute commands. null indicates ready; non-null indicates the reason why it is not ready.
     * The caller displays it to the user and guides them to complete the initialization (locally it is "Please enter the terminal page to initialize first").
     *
     * The default implementation always returns null (remote SSH connection failure is handled by automatic retry of the first command, which does not fall into this category).
     * [LinuxContainerEngine] Overridden to return boot text by rootfs/provision status.
     */
    fun notReadyHint(): String? = null

    /**
     * Ensures that the backend is available idempotently: rootfs/proot will be decompressed locally and the basic package will be configured (time-consuming for the first time);
     * Establish an SSH connection remotely. It is only called by the terminal page (the only initialization entry), and the command execution entry is no longer automatically triggered.
     */
    suspend fun ensureInstalled()

    companion object {
        /** Command default timeout (milliseconds). */
        const val DEFAULT_TIMEOUT_MS = 120_000L

        /** Command timeout upper limit (milliseconds). */
        const val MAX_TIMEOUT_MS = 1_800_000L
    }
}

/**
 * Desensitize the command string before log printing: the command may be prefixed with env (such as `VYME_PROVIDER_API_KEY=...` in the panel script)
 * or inline credentials (`--header "Authorization: Bearer ..."`). Press the sensitive key name to code the value as `***`.
 */
private val SENSITIVE_COMMAND_VALUE_REGEX = Regex(
    """(?i)(?<![A-Za-z0-9])(api[_-]?key|access[_-]?token|auth[_-]?token|token|password|passwd|secret|authorization|auth[_-]?cookie|cookie)\b\s*([=:])\s*(['"]?)(?:Bearer\s+|Basic\s+)?[^\s'"]+"""
)

fun sanitizeCommandForLog(command: String): String =
    SENSITIVE_COMMAND_VALUE_REGEX.replace(command) { m ->
        m.groupValues[1] + m.groupValues[2] + m.groupValues[3] + "***"
    }
