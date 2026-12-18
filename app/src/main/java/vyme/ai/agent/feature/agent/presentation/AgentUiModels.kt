package vyme.ai.agent.feature.agent.presentation

import androidx.compose.runtime.Immutable
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.provider.RetryErrorInfo
import vyme.ai.agent.feature.workspace.domain.FileEntry
import kotlinx.serialization.Serializable

/**
 * A visible node of the sidebar file tree (flattened to expanded state, carrying [depth] for UI indentation).
 * Expand in place from the root of the workspace: only nodes appearing in [FileBrowseState.Success] are currently visible.
 */
@Immutable
data class FileTreeNode(
    val entry: FileEntry,
    /** The absolute path of the container (such as `~/workspace/app/src`); [isRoot] is the workspace root. */
    val path: String,
    /** Indentation level: The root is 0, its immediate children are 1, and so on. */
    val depth: Int,
    /** Workspace root node: cannot be renamed/deleted, can only be created under it. */
    val isRoot: Boolean,
    /** Whether the directory has been expanded; non-directory is always false. */
    val isExpanded: Boolean,
    /** Failed to read subkeys when expanding the directory (such as insufficient permissions); root reading failed and [FileBrowseState.Error] occurred. */
    val hasError: Boolean = false,
    /** Hit by workspace root .gitignore: UI displayed in orange fade (VSCode-like). */
    val ignored: Boolean = false
)

/** File browsing clipboard: can only hold one item at a time, copy or cut and then paste. */
@Immutable
data class BrowseClipboard(
    /** Directory path where the source entry is located. */
    val sourcePath: String,
    /** Source entry display name (for UI prompts). */
    val sourceName: String,
    /** Whether to cut (delete the source after successful pasting). */
    val isCut: Boolean
)

/** The final result state of a single round of workflow (for use by [AgentUIState.Result]). */
enum class WorkflowStatus {
    SUCCESS, PARTIAL_SUCCESS, FAILED, CANCELLED
}

sealed class AgentUIState {
    object Idle : AgentUIState()
    object Loading : AgentUIState()
    object Streaming : AgentUIState()
    data class Result(val status: WorkflowStatus) : AgentUIState()
    data class Error(val message: String) : AgentUIState()
}

/** The file tree reading status of the "File" tab in the sidebar. If you use SFTP/exec in remote mode, the reading may fail or be slow, so it is divided into three states. */
sealed interface FileBrowseState {
    data object Loading : FileBrowseState
    data class Success(val nodes: List<FileTreeNode>) : FileBrowseState
    data class Error(val detail: String?) : FileBrowseState
}

/** A chat record search hit: conversation title + message fragment for display in the sidebar results row. */
@Immutable
data class ChatSearchHit(
    val sessionId: String,
    val sessionTitle: String,
    val messageId: String,
    /** The text fragment with the hit word as the center (line breaks are folded, and ellipses are added at both ends as needed). */
    val snippet: String,
    val timestamp: Long
)

/** Sidebar chat record search status: flat results of current keywords and hits (in reverse chronological order). */
@Immutable
data class ChatSearchState(
    val query: String = "",
    val loading: Boolean = false,
    val hits: List<ChatSearchHit> = emptyList()
)

/**
 * Single LLM request completion event (including the Token consumed at that time).
 */
@Immutable
data class LlmCallEvent(
    val sessionId: String,
    val inputTokens: Int,
    val outputTokens: Int,
    val cachedTokens: Int = 0,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Network request retry status (only used for UI real-time display of "Retrying (N/M)..." prompt).
 * [error] is the error summary that triggered the retry, and the UI displays the specific reason accordingly (such as 429/500/Network disconnected).
 * Decoupled from [AgentUIState]: Retry is a sub-state of Streaming and does not change the top-level agent state machine.
 */
@Immutable
data class RetryState(val attempt: Int, val maxRetries: Int, val error: RetryErrorInfo? = null)

/**
 * Multi-Key automatic switching status (only used for UI real-time display of "switched to N/M Key" prompt).
 * Only exists briefly after switching and before retransmission. It will be cleared when the content is redistributed or the current round ends.
 */
@Immutable
data class KeySwitchState(val newIndex: Int, val total: Int)

@Immutable
data class AgentUIMessage(
    val id: String,
    val role: MessageRole,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val attachments: List<AgentAttachment> = emptyList(),
    // Only TOOL message: used for rendering, does not participate in context playback.
    val toolName: String? = null,
    // TOOL message only: The parameters (JSON text) passed in this call are used to render the "executed instructions".
    val toolArgs: String? = null,
    val isError: Boolean = false,
    // ASSISTANT message only: The thinking process of this round of models is rendered as a collapsible "thinking process" bubble; if not, it is null.
    val reasoning: String? = null,
    // Contextual compression of internal anchors: User bubbles are not shown, rendered as compression dividers.
    val isCompactionMarker: Boolean = false,
    // Summary messages generated by contextual compression: Rendered as expandable compression summary cards, colored to differentiate between tool calls.
    val isContextSummary: Boolean = false,
    // Context compression failure record (TOOL message): Rendered as an expandable failure card to display the failure reason.
    val isCompactionFailure: Boolean = false,
    // Background task completion notification: participates in the model context but does not appear as a normal user bubble, and is rendered as a lightweight prompt bar.
    val isBackgroundNotification: Boolean = false,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    // Only ASSISTANT message: The number of tokens that hit the server cache in the input of this call, and the cache hit rate is calculated based on this number below the bubble.
    val cachedInputTokens: Int = 0
)

@Immutable
@Serializable
data class AgentAttachment(
    val fileName: String,
    val containerPath: String,
    val localPath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val isImage: Boolean
)

enum class MessageRole {
    USER, ASSISTANT, TOOL
}

/**
 * Fixed prefix for background task completion notification. both
 * [vyme.ai.agent.feature.agent.domain.notification.AgentNotificationFormatter] The starting text when generating notification messages,
 * is also the basis for the UI layer to identify such messages (not rendered as normal user bubbles). To change this, you need to synchronize both sides.
 */
const val BACKGROUND_NOTIFICATION_PREFIX = "[system notification - not user input]"

/** Pre-translation prefix persisted in old DB rows; kept for recognition only. */
const val LEGACY_BACKGROUND_NOTIFICATION_PREFIX = "[System Notification - Non-User Input]"

/**
 * Context compression failure logged TOOL message toolName. It is not only a mark when it is dropped into the inventory, but also the basis for the UI to identify failed cards;
 * This message has no matching toolCallId, and [MessagePersistenceUseCase.buildHistory] will be automatically discarded during playback and will not enter the model context.
 */
const val COMPACTION_FAILURE_TOOL_NAME = "Context compaction"

/** Pre-translation toolName persisted in old DB rows; kept for recognition only. */
const val LEGACY_COMPACTION_FAILURE_TOOL_NAME = "Contextual Compression"

/**
 * A snapshot of the results of a session message query.
 * - [sessionId]: The session to which this batch of messages belongs; null means that the session has not been parsed yet (cold start).
 * - [messages]: Filtered, directly renderable message list.
 * - [loaded]: Whether the session data has been read from the database to distinguish between "loading" and "empty session".
 */
@Immutable
data class ChatMessagesState(
    val sessionId: String?,
    val messages: List<AgentUIMessage>,
    val loaded: Boolean,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false
)

/**
 * "No ink" code point: Although it is not blank and does not belong to Format (Cf)/Control (Cc), it is rendered as zero width or pure blank.
 * The key is the Hangul filler family - their Unicode category is Lo (other letters), so **any category-based
 * None of the plans can catch ** and must be explicitly enumerated. This is the real reason why the previous version of "Filtering Cf/Cc Only" failed: some models were
 * The pure tool call round spits out filler characters such as U+3164, and an air bubble leaks out every time the tool is called.
 */
internal val BLANK_GLYPH_CODE_POINTS: Set<Char> = setOf(
    0x115F, 0x1160, 0x3164, 0xFFA0, // Hangul filler (Lo, zero width, cannot be caught by category)
    0x2800,                         // Braille pattern blank (So, pure blank point)
    0x034F,                         // Combination word connector CGJ
    0x17B4, 0x17B5,                 // Khmer proper vowel (zero width)
    0x2060, 0xFEFF,                 // Word connector / BOM (Cf, redundant cover)
    0x200B, 0x200C, 0x200D,         // Zero-width space / ZWNJ / ZWJ (Cf, redundant cover)
).mapTo(HashSet()) { it.toChar() }

/**
 * Whether the text contains "visible (ink out)" content. Judgment = At least one character is neither blank nor invisible (Cf/Cc/Agent),
 * is also not in the [BLANK_GLYPH_CODE_POINTS] blacklist. Much stricter than [CharSequence.isBlank]:
 * The latter only treats whitespace as empty, which will cause zero-width/padding characters to leak whitespace bubbles.
 * This is the only door for "whether to render the assistant bubble". Persistent normalization shares it with each rendering/filter layer. Changing this point will take effect for the entire link.
 * Note: Keep surrogate pairs (emoji, etc.) and ordinary visible characters; the zero-width connector ZWJ is only used when "whether the entire text is empty".
 * will not be eliminated from the display text, so the emoji ligature sequence is not affected.
 */
fun CharSequence.hasVisibleContent(): Boolean {
    var i = 0
    while (i < length) {
        val ch = get(i)
        if (!ch.isWhitespace() && ch.category != CharCategory.FORMAT &&
            ch.category != CharCategory.CONTROL && ch !in BLANK_GLYPH_CODE_POINTS
        ) {
            // The agent division (the completion plane where the emoji is located) is only visible when there are pairs of legal high/low agents. Isolated or incomplete agents are still considered empty.
            if (ch.category != CharCategory.SURROGATE) return true
            if (Character.isHighSurrogate(ch) && i + 1 < length && Character.isLowSurrogate(get(i + 1))) return true
        }
        i++
    }
    return false
}

/**
 * Real-time cumulative output of running tools. Only stored in memory and not dropped into the library: used for real-time overlay display in the message bubble of this tool
 * Command stdout line by line; clear it after the command is completed, and the final complete result will be persisted and dropped into the library normally.
 */
@Immutable
data class RunningToolOutput(val messageId: String, val text: String, val toolName: String = "", val toolArgs: String = "")

data class QueuedRequest(
    val id: String,
    val request: String,
    val modelRequest: String = request,
    val currentFile: String?,
    val selectedCode: String?,
    val projectRoot: String,
    val inputImages: List<AgentImage> = emptyList(),
    val inputAttachments: List<AgentAttachment> = emptyList(),
    val isAutoTrigger: Boolean = false
)
