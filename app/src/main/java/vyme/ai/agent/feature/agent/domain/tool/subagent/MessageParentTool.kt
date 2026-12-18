package vyme.ai.agent.feature.agent.domain.tool.subagent

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.model.AgentContext
import vyme.ai.agent.feature.agent.domain.session.SessionUseCase
import vyme.ai.agent.feature.agent.domain.subagent.SubAgentEvent
import vyme.ai.agent.feature.agent.domain.subagent.SubAgentEventBus
import vyme.ai.agent.feature.agent.domain.subagent.SubAgentEventType
import vyme.ai.agent.feature.agent.domain.tool.AbstractContextualTool
import vyme.ai.agent.feature.agent.domain.tool.ParameterType
import vyme.ai.agent.feature.agent.domain.tool.ToolParameter
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject

/**
 * Subagent → One-way messaging facility for master session `messageParent`.
 *
 * Asynchronous and non-blocking: the call returns immediately, and the message is distributed by the ViewModel according to the main session state (it is delivered by ride when busy, and a new round is triggered when idle).
 * Only available in subagent sessions - the main session's toolset strips it out (see [vyme.ai.agent.feature.agent.presentation.AIAgentViewModel]).
 */
class MessageParentTool @Inject constructor(
    private val sessionUseCase: SessionUseCase,
    private val eventBus: SubAgentEventBus
) : AbstractContextualTool() {

    private companion object {
        const val TAG = "MessageParentTool"
        const val MESSAGE_MAX = 4000
    }

    override val name = "messageParent"

    override val description = "Send a message to the parent session (progress, help, or items that need coordination/decision). Async and non-blocking; replies arrive as later messages."

    override val parameters: Map<String, ToolParameter> = mapOf(
        "message" to ToolParameter(
            name = "message",
            type = ParameterType.STRING,
            description = "Message body for the parent session (progress, questions, or items that need coordination or a decision)",
            required = true
        )
    )

    override suspend fun executeWithContext(args: Map<String, JsonElement>, context: AgentContext): ToolResult {
        val sessionId = context.sessionId ?: return ToolResult.Error("Missing session context", "NO_SESSION")
        val parentSessionId = sessionUseCase.getSessionById(sessionId)?.parentId
            ?: return ToolResult.Error("Current session is not a subagent; cannot message the parent", "NO_PARENT")
        val message = (args["message"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (message.isNullOrBlank()) {
            return ToolResult.Error("Invalid parameter: message cannot be empty", "INVALID_ARGS")
        }
        if (message.length > MESSAGE_MAX) {
            return ToolResult.Error("Message too long (max $MESSAGE_MAX characters)", "INVALID_ARGS")
        }

        eventBus.emit(
            SubAgentEvent(
                subSessionId = sessionId,
                parentSessionId = parentSessionId,
                type = SubAgentEventType.MESSAGE_FROM_SUB,
                detail = message
            )
        )
        FileLogger.i(TAG, "subagent messaged parent: session=$sessionId parent=$parentSessionId")
        return ToolResult.Success(
            buildJsonObject {
                put("state", "sent")
                put("message", "Message sent to the parent session. Continue your work; the parent's reply will arrive later.")
            }
        )
    }
}
