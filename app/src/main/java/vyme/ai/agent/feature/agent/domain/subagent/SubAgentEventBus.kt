package vyme.ai.agent.feature.agent.domain.subagent

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Subagent event type. The first four are life cycle events; the last two are message sending and receiving events, which only deliver content and do not affect the active collection.
 */
enum class SubAgentEventType {
    SPAWNED, COMPLETED, FAILED, STOPPED,

    /** The main session sends a message to the subagent (the sender is the parent session). */
    MESSAGE_FROM_PARENT,

    /** The subagent sends a message to the main session (the sender is the subsession). */
    MESSAGE_FROM_SUB
}

/**
 * Subagent lifecycle events.
 *
 * @property subSessionId Subagent session id.
 * @property parentSessionId Parent session id (parentId in child session record).
 * @property type Event type.
 * @property detail Additional notes: SPAWNED is the task command; COMPLETED/FAILED is the final output/error message of the subagent;
 *   MESSAGE_FROM_PARENT / MESSAGE_FROM_SUB is the message body.
 */
data class SubAgentEvent(
    val subSessionId: String,
    val parentSessionId: String,
    val type: SubAgentEventType,
    val detail: String = ""
)

/**
 * Subagent event bus: TaskTool issues SPAWNED (subagent has been created), ViewModel automatically collects
 * Start the AI workflow on the sub-session; when the sub-session workflow ends, the ViewModel will send COMPLETED/FAILED again.
 * The parent session injects background notifications accordingly (analogous to terminal’s notify=true asynchronous callback).
 *
 * Also maintain a collection of active sub-agent session ids for TaskTool to query the concurrency upper limit (up to 5 running).
 */
@Singleton
class SubAgentEventBus @Inject constructor() {
    private val _events = MutableSharedFlow<SubAgentEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<SubAgentEvent> = _events.asSharedFlow()

    /** A collection of currently active (running) subagent session ids. */
    private val _activeSubSessionIds = MutableStateFlow<Set<String>>(emptySet())
    val activeSubSessionIds: StateFlow<Set<String>> = _activeSubSessionIds.asStateFlow()

    /** Number of running subagents. */
    val activeCount: Int get() = _activeSubSessionIds.value.size

    /** Whether the concurrency limit has been reached. */
    val isFull: Boolean get() = activeCount >= MAX_RUNNING

    /**
     * Directly remove a subagent from the active set without broadcasting events; return whether it was active before.
     *
     * Users take this path when manually stopping or deleting a running child session on the interface: cannot use [emit] instead,
     * Because ViewModel will call back stopAgentSession after receiving the STOPPED event, forming an infinite loop.
     * The return value is also used to distinguish between "user manual termination" and "TaskTool has been processed" (the latter returns false),
     * Avoid duplicate delivery of notifications to the parent agent.
     */
    fun release(subSessionId: String): Boolean {
        val current = _activeSubSessionIds.value
        if (subSessionId !in current) return false
        _activeSubSessionIds.value = current - subSessionId
        return true
    }

    fun emit(event: SubAgentEvent) {
        // Synchronously maintain active collections
        when (event.type) {
            SubAgentEventType.SPAWNED -> {
                _activeSubSessionIds.value = _activeSubSessionIds.value + event.subSessionId
            }
            SubAgentEventType.COMPLETED, SubAgentEventType.FAILED, SubAgentEventType.STOPPED -> {
                _activeSubSessionIds.value = _activeSubSessionIds.value - event.subSessionId
            }
            SubAgentEventType.MESSAGE_FROM_PARENT, SubAgentEventType.MESSAGE_FROM_SUB -> {
                // Sending and receiving messages does not change the running status, and the active set remains unchanged.
            }
        }
        _events.tryEmit(event)
    }

    companion object {
        /** Maximum number of subagents running simultaneously. The judgment is based on this. The tool layer only quotes it and does not write another copy. */
        const val MAX_RUNNING = 5
    }
}