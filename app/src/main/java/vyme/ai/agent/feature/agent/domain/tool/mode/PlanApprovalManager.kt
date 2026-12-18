package vyme.ai.agent.feature.agent.domain.tool.mode

import vyme.ai.agent.feature.agent.data.local.dao.ChatSessionDao
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Management Plan Review Process Suspend/Resume:
 * When AI switches back to BUILD mode from PLAN mode, the workflow calls [awaitApproval] and hangs.
 * Wait until the plan review panel on the UI gets the user decision to resume.
 */
@Singleton
class PlanApprovalManager @Inject constructor(
    private val chatSessionDao: ChatSessionDao
) {
    private val _pendingApproval = MutableStateFlow<PlanApprovalRequest?>(null)
    val pendingApproval: StateFlow<PlanApprovalRequest?> = _pendingApproval.asStateFlow()

    private val scope = CoroutineScope(Dispatchers.IO)
    private var currentDecision: CompletableDeferred<PlanApprovalChoice>? = null
    private var currentSessionId: String? = null

    /** Pending pending user decision in plan review panel. */
    suspend fun awaitApproval(reason: String, sessionId: String? = null): PlanApprovalChoice {
        val decision = CompletableDeferred<PlanApprovalChoice>()
        currentDecision = decision
        currentSessionId = sessionId
        _pendingApproval.value = PlanApprovalRequest(reason = reason)

        try {
            return decision.await()
        } catch (e: CancellationException) {
            // The user did not approve the switch (click "Stop" to cancel the path): PlanModeTool has written the target mode into the DB.
            // Cancellation means it has not been approved and needs to be rolled back, otherwise the mode will be switched directly without approval.
            rollbackModeToPlan(sessionId)
            throw e
        } finally {
            currentDecision = null
            currentSessionId = null
            _pendingApproval.value = null
        }
    }

    /** UI returns user selection, waking up pending [awaitApproval]. */
    fun resolve(choice: PlanApprovalChoice) {
        _pendingApproval.value = null

        // When user rejects, roll back the mode in the database to PLAN (PlanModeTool has written the target mode)
        if (choice == PlanApprovalChoice.REFINE) {
            rollbackModeToPlan(currentSessionId)
        }

        currentDecision?.complete(choice)
    }

    /** Rollback session mode to PLAN (PlanModeTool has written the target mode in advance and reverts when not approved). */
    private fun rollbackModeToPlan(sessionId: String?) {
        val sid = sessionId ?: return
        scope.launch {
            val entity = chatSessionDao.getById(sid)
            if (entity != null && entity.mode != "PLAN") {
                chatSessionDao.upsert(entity.copy(mode = "PLAN"))
            }
        }
    }
}

data class PlanApprovalRequest(val reason: String)

enum class PlanApprovalChoice {
    /** Approve the plan and switch to BUILD mode for execution */
    APPROVE,
    /** Reject, stay in PLAN mode and continue feedback */
    REFINE
}
