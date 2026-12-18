package vyme.ai.agent.feature.agent.domain.tool.question

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manage the park-and-resume process of the ask_user_question tool.
 *
 * Mirror [vyme.ai.agent.feature.agent.domain.tool.ToolPermissionManager] design:
 * The tool side call [awaitAnswer] hangs; the UI side observes the [pendingQuestion] rendering panel;
 * Call [resolve] to wake up the tool side after user selection.
 *
 * Only one pending issue (mutex serialization) is allowed at the same time, and does not interfere with the permission pop-up window.
 */
@Singleton
class AskUserQuestionManager @Inject constructor() {

    private val requestMutex = Mutex()

    private val _pendingQuestion = MutableStateFlow<PendingUserQuestion?>(null)

    /** UI observes this StateFlow to decide whether to display the problem panel. */
    val pendingQuestion: StateFlow<PendingUserQuestion?> = _pendingQuestion.asStateFlow()

    private var currentId: String? = null
    private var currentDecision: CompletableDeferred<UserQuestionAnswer>? = null

    /**
     * Tool-side call: initiate a question request and wait for the user to answer.
     * Only one request is allowed at the same time (serialization is guaranteed by [requestMutex]).
     */
    suspend fun awaitAnswer(question: PendingUserQuestion): UserQuestionAnswer = requestMutex.withLock {
        val decision = CompletableDeferred<UserQuestionAnswer>()
        currentId = question.id
        currentDecision = decision
        _pendingQuestion.value = question

        try {
            decision.await()
        } finally {
            if (currentId == question.id) {
                currentId = null
                currentDecision = null
                _pendingQuestion.value = null
            }
        }
    }

    /**
     * UI side call: After the user completes the selection, the answer is sent back and the pending [awaitAnswer] is awakened.
     */
    @Synchronized
    fun resolve(id: String, answer: UserQuestionAnswer) {
        if (currentId != id) return
        _pendingQuestion.value = null
        currentDecision?.complete(answer)
    }
}
