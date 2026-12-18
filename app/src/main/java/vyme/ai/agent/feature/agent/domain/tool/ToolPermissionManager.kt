package vyme.ai.agent.feature.agent.domain.tool

import vyme.ai.agent.feature.agent.domain.permission.PermissionChoice
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Singleton
class ToolPermissionManager @Inject constructor() {
    /**
     * All pending authorization requests, saved in insertion order (key = request id). When multiple sessions are running in parallel, each session can suspend a request.
     * Non-blocking - so that the sidebar can light up all sessions waiting for authorization at the same time. Permission requests within the same session are processed serially by workflow.
     * Therefore, a session appears at most once in this table.
     */
    private val pending = LinkedHashMap<String, Entry>()
    private val lock = Any()

    /** For pop-up display: the current single request that should be displayed (take the earliest entry), and automatically switch to the next one after resolution. */
    private val _pendingRequest = MutableStateFlow<PendingToolPermission?>(null)
    val pendingRequest: StateFlow<PendingToolPermission?> = _pendingRequest.asStateFlow()

    /** For sidebar: the collection of session ids currently waiting for authorization. */
    private val _awaitingSessionIds = MutableStateFlow<Set<String>>(emptySet())
    val awaitingSessionIds: StateFlow<Set<String>> = _awaitingSessionIds.asStateFlow()

    /** Hangs waiting for the user's selection in the pop-up window (deny/this time/always). Different sessions can be suspended in parallel without blocking each other. */
    suspend fun awaitApproval(request: PendingToolPermission): PermissionChoice {
        val decision = CompletableDeferred<PermissionChoice>()
        synchronized(lock) {
            pending[request.id] = Entry(request, decision)
            publish()
        }
        try {
            return decision.await()
        } finally {
            synchronized(lock) {
                pending.remove(request.id)
                publish()
            }
        }
    }

    /** The UI returns the user's selection and wakes up the pending request corresponding to the id. */
    fun resolve(id: String, choice: PermissionChoice) {
        val entry = synchronized(lock) { pending[id] } ?: return
        entry.decision.complete(choice)
    }

    /** Get the current pending request of a session (stopAgent is used to stop a single session to avoid accidentally getting the pop-up windows of other sessions). */
    fun pendingForSession(sessionId: String): PendingToolPermission? =
        synchronized(lock) { pending.values.firstOrNull { it.request.sessionId == sessionId }?.request }

    /** Called in the lock-holding area: Project the internal table to two external StateFlows. */
    private fun publish() {
        _pendingRequest.value = pending.values.firstOrNull()?.request
        _awaitingSessionIds.value = pending.values.mapNotNull { it.request.sessionId.ifBlank { null } }.toSet()
    }

    private class Entry(
        val request: PendingToolPermission,
        val decision: CompletableDeferred<PermissionChoice>
    )
}
