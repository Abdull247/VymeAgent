package vyme.ai.agent.feature.agent.domain.notification

import vyme.ai.agent.feature.agent.domain.model.AgentMode
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** The source type of notifications to be sent. */
enum class AgentNotificationKind { BACKGROUND_TASK, SUBAGENT, AGENT_MESSAGE, MODE_CHANGE, USER_MESSAGE }

/**
 * How the asynchronous task ends. [STOPPED] and [FAILED] must be distinguished: manual termination by the user is not an execution error.
 * Confusing will cause the AI to treat human interruptions as failures to troubleshoot or try again.
 */
enum class NotificationOutcome { COMPLETED, FAILED, STOPPED }

/**
 * An asynchronous completion notification to be sent to the AI ​​(background terminal command/subagent).
 *
 * @property sourceId Terminal tabId or subagent session id, AI adjusts terminal(read) / task(read) accordingly to obtain complete results.
 * @property detail Supplementary end reason: error message when the subagent fails, description when it is terminated; null when completed normally.
 * @property message [AgentNotificationKind.AGENT_MESSAGE] / [AgentNotificationKind.USER_MESSAGE] message text.
 * Direction of @property fromParent [AgentNotificationKind.AGENT_MESSAGE]: true means the sender is the main session (the recipient is a subagent),
 *   false means the sender is a subagent (the recipient is the main session). For Formatter to generate corresponding reply prompts.
 * @property newMode [AgentNotificationKind.MODE_CHANGE] Target mode: the new mode after the user switches during work.
 * @property seq [AgentNotificationCenter] The monotonic sequence number allocated for accurate ack after peek; it is 0 when not queued.
 */
data class PendingNotification(
    val kind: AgentNotificationKind,
    val sourceId: String,
    val title: String,
    val outcome: NotificationOutcome,
    val command: String? = null,
    val exitCode: Int? = null,
    val tailOutput: String? = null,
    val detail: String? = null,
    val message: String? = null,
    val fromParent: Boolean = false,
    val newMode: AgentMode? = null,
    val seq: Long = 0
)

/**
 * Session-level pending notification queue: Background task and sub-agent completion events are first queued when the AI ​​is busy, and are delivered by one of two paths.
 *
 * - **Ride** (preferred): After each batch of AI tools is executed, [StatefulAgentWorkflow][vyme.ai.agent.feature.agent.domain.workflow.StatefulAgentWorkflow]
 *   peek notification injection tool results, delivered immediately within this round, saving an LLM round trip of "waiting for the end of this round and starting another round".
 * - **Back to the bottom**: When the AI ​​does not call any tools in the entire round, the ViewModel triggers a new round as a system notification message after [drain] in the finally of this round.
 *
 * The queue entry comes from the main thread (ViewModel receives the Flow event), and peek/ack comes from the IO coroutine executed by the tool, so all operations are locked.
 * [peek] and [ack] are divided into two stages rather than taken directly: the notification is not delivered until the tool result is actually dropped (ToolCallFinished has been sent).
 * When the notification is canceled midway, the notification remains in the queue and is handed over to the next batch of tools or the back-up path.
 */
@Singleton
class AgentNotificationCenter @Inject constructor() {

    private val lock = Any()
    private val pending = mutableMapOf<String, MutableList<PendingNotification>>()
    private val seqGenerator = AtomicLong(0)

    /** Enqueue a notification and return its assigned sequence number. */
    fun enqueue(sessionId: String, item: PendingNotification): Long {
        val seq = seqGenerator.incrementAndGet()
        synchronized(lock) {
            pending.getOrPut(sessionId) { mutableListOf() }.add(item.copy(seq = seq))
        }
        return seq
    }

    /** Read all pending notifications currently in this session (without removing them). */
    fun peek(sessionId: String): List<PendingNotification> = synchronized(lock) {
        pending[sessionId]?.toList() ?: emptyList()
    }

    /** Confirm that it has been delivered: Removed by serial number, new entries added after peek will not be affected. */
    fun ack(sessionId: String, seqs: Collection<Long>) {
        if (seqs.isEmpty()) return
        synchronized(lock) {
            val list = pending[sessionId] ?: return
            list.removeAll { it.seq in seqs }
            if (list.isEmpty()) pending.remove(sessionId)
        }
    }

    /** Atom takes away all pending notifications of this session. */
    fun drain(sessionId: String): List<PendingNotification> = synchronized(lock) {
        pending.remove(sessionId) ?: emptyList()
    }

    fun pendingCount(sessionId: String): Int = synchronized(lock) {
        pending[sessionId]?.size ?: 0
    }

    fun clear(sessionId: String) {
        synchronized(lock) { pending.remove(sessionId) }
    }

    fun clearAll() {
        synchronized(lock) { pending.clear() }
    }
}
