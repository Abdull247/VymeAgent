package vyme.ai.agent.feature.agent.domain.tool.subagent

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.data.local.dao.AgentMessageDao
import vyme.ai.agent.feature.agent.data.local.dao.ChatSessionDao
import vyme.ai.agent.feature.agent.domain.model.AgentContext
import vyme.ai.agent.feature.agent.domain.model.ReasoningEffort
import vyme.ai.agent.feature.agent.domain.session.SessionUseCase
import vyme.ai.agent.feature.agent.domain.subagent.AgentDefinition
import vyme.ai.agent.feature.agent.domain.subagent.AgentDefinitionRepository
import vyme.ai.agent.feature.agent.domain.subagent.SubAgentEvent
import vyme.ai.agent.feature.agent.domain.subagent.SubAgentEventBus
import vyme.ai.agent.feature.agent.domain.subagent.SubAgentEventType
import vyme.ai.agent.feature.agent.domain.tool.AbstractContextualTool
import vyme.ai.agent.feature.agent.domain.tool.ParameterType
import vyme.ai.agent.feature.agent.domain.tool.ToolCapability
import vyme.ai.agent.feature.agent.domain.tool.ToolParameter
import vyme.ai.agent.feature.agent.domain.tool.ToolPermissionPolicy
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import vyme.ai.agent.feature.agent.presentation.MessageRole
import vyme.ai.agent.feature.settings.domain.repository.AIProviderRepository
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import javax.inject.Inject

/**
 * Sub-agent tool `task`: Unified management of the life cycle of sub-agents.
 *
 * distinguishes the operation type through the `action` parameter:
 * - `create` (default): Create a subagent session and let the AI send messages to it on behalf of the user, and the subagent automatically starts replying.
 * - `send`: Send a message to the specified subagent (can be sent repeatedly). The running sub-agent will be received in the next batch of tool results.
 *   Completed subagents are reawakened; messages are delivered in the order they were sent.
 * - `read`: Read the last output of the specified subagent (the last assistant reply).
 * - `stop`: Stops the execution of the specified subagent (cancels its AI task).
 * - `del`: Delete the specified subagent session and all its messages.
 * - `list`: List all subagents of the current session and their status.
 *
 * Allows up to 5 running subagents at the same time (check upper limit on create).
 * Subagents cannot be nested to create subagents (`task` is not included in its toolset).
 *
 * `create` Available with `agent` parameter to specify a custom subagent definition (`agents/<name>.md`),
 * The model, tool set and system prompt words of the sub-session are determined by the definition; if omitted, the default general sub-agent that inherits the parent session model will be used.
 */
class TaskTool @Inject constructor(
    private val sessionUseCase: SessionUseCase,
    private val chatSessionDao: ChatSessionDao,
    private val agentMessageDao: AgentMessageDao,
    private val eventBus: SubAgentEventBus,
    private val agentDefinitionRepository: AgentDefinitionRepository,
    private val aiProviderRepository: AIProviderRepository
) : AbstractContextualTool() {

    private companion object {
        const val TAG = "TaskTool"
        const val TASK_DESCRIPTION_MAX = 30
        /** The type identifier of the sub-session record when no agent is specified. */
        const val DEFAULT_SUBAGENT_TYPE = "subagent"
    }

    override val name = "task"
    override val permissionPolicy = ToolPermissionPolicy.ASK
    override val capabilities = setOf(ToolCapability.MODIFY_SESSION_STATE)

    override fun effectiveCapabilities(args: Map<String, JsonElement>): Set<ToolCapability> {
        val action = (args["action"] as? JsonPrimitive)?.content?.trim()?.lowercase() ?: "create"
        return when (action) {
            "read", "list", "send" -> emptySet()
            else -> setOf(ToolCapability.MODIFY_SESSION_STATE)
        }
    }

    override val description = "Manage subagents: create, send messages, read results, stop, delete, list. Subagents have independent context and full tools, can run in parallel, at most 5 at once. You are notified when they finish; do not poll. Use send to append instructions or follow up on a finished subagent; a running subagent may also message you. create can take agent to pick a custom subagent."

    override val parameters: Map<String, ToolParameter> = mapOf(
        "action" to ToolParameter(
            name = "action",
            type = ParameterType.STRING,
            description = "Action: create (default, spawn a subagent and run a task) / send (message a subagent, repeatable) / read (last subagent output) / stop (stop execution) / del (delete the subagent session and its messages) / list (list all subagents of this session)",
            required = false
        ),
        "id" to ToolParameter(
            name = "id",
            type = ParameterType.STRING,
            description = "Sub-session id (required for read/send/stop/del; from the id returned by task)",
            required = false
        ),
        "description" to ToolParameter(
            name = "description",
            type = ParameterType.STRING,
            description = "Subagent task description (for create; used as the sub-session title, e.g. \"Fix login bug\")",
            required = false
        ),
        "prompt" to ToolParameter(
            name = "prompt",
            type = ParameterType.STRING,
            description = "Full instructions for the subagent (required for create); becomes its first user message. The subagent sees a fresh context.",
            required = false
        ),
        "agent" to ToolParameter(
            name = "agent",
            type = ParameterType.STRING,
            description = "Custom subagent name (optional for create): a name from the system prompt \"available subagents\" list, using its prompt, model, and tools. Omit to use the default general subagent that inherits this session's model.",
            required = false
        ),
        "message" to ToolParameter(
            name = "message",
            type = ParameterType.STRING,
            description = "Message body for the subagent (required for send). Repeatable; a running subagent receives it soon, a finished one is woken again.",
            required = false
        )
    )

    override suspend fun executeWithContext(args: Map<String, JsonElement>, context: AgentContext): ToolResult {
        val action = (args["action"] as? JsonPrimitive)?.content?.trim()?.lowercase() ?: "create"
        return when (action) {
            "create" -> createSubagent(args, context)
            "send" -> sendToSubagent(args, context)
            "read" -> readSubagent(args, context)
            "stop" -> stopSubagent(args, context)
            "del" -> deleteSubagent(args, context)
            "list" -> listSubagents(context)
            else -> ToolResult.Error("Unknown action: $action; supported: create / send / read / stop / del / list", "INVALID_ARGS")
        }
    }

    /** Create subagent and start execution. */
    private suspend fun createSubagent(args: Map<String, JsonElement>, context: AgentContext): ToolResult {
        val parentSessionId = context.sessionId ?: return ToolResult.Error("Missing session context", "NO_SESSION")
        val parentSession = sessionUseCase.getSessionById(parentSessionId)
            ?: return ToolResult.Error("Current session not found", "SESSION_NOT_FOUND")

        // Check concurrency cap
        if (eventBus.isFull) {
            return ToolResult.Error(
                "Subagent limit reached (at most ${SubAgentEventBus.MAX_RUNNING} running). Wait for one to finish or stop it before creating another",
                "MAX_SUBAGENTS_REACHED"
            )
        }

        val prompt = (args["prompt"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (prompt.isNullOrBlank()) {
            return ToolResult.Error("Invalid parameter: prompt cannot be empty", "INVALID_ARGS")
        }
        val description = (args["description"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?.replace(Regex("\\s+"), " ")
            ?.take(TASK_DESCRIPTION_MAX)
            ?: "Subagent task"

        // When specifying an agent, the definition must be found: if you write the wrong name, an error will be reported and the available names will be listed. It will not silently fall back to a general subagent.
        // Otherwise, you will complete the entire mission with the wrong tool set and prompt words.
        val agentName = (args["agent"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
        var definition: AgentDefinition? = null
        if (agentName != null) {
            definition = agentDefinitionRepository.find(agentName)
            if (definition == null) {
                val available = agentDefinitionRepository.listEnabled().map { it.definition.name }
                val hint = if (available.isEmpty()) "no custom subagents defined" else "available: ${available.joinToString(", ")}"
                return ToolResult.Error("Subagent definition not found: $agentName ($hint)", "AGENT_NOT_FOUND")
            }
        }

        // Create subagent session
        val subSession = sessionUseCase.newSubSessionEntity(
            title = description,
            parentId = parentSessionId,
            parent = parentSession,
            subagentType = definition?.name ?: DEFAULT_SUBAGENT_TYPE,
            providerId = definition?.providerId?.let { resolveProviderId(it) },
            model = definition?.model,
            reasoningEffort = definition?.reasoningEffort?.let { effort ->
                ReasoningEffort.entries.firstOrNull { it.apiValue == effort }?.name
            },
            mode = definition?.mode
        )
        sessionUseCase.upsertSession(subSession)
        val subSessionId = subSession.id

        // Notify ViewModel to start AI workflow on child session
        eventBus.emit(
            SubAgentEvent(
                subSessionId = subSessionId,
                parentSessionId = parentSessionId,
                type = SubAgentEventType.SPAWNED,
                detail = prompt
            )
        )
        FileLogger.i(TAG, "subagent created: session=$subSessionId parent=$parentSessionId agent=${definition?.name ?: "-"}")

        return ToolResult.Success(
            buildJsonObject {
                put("id", subSessionId)
                put("state", "running")
                definition?.let { put("agent", it.name) }
                put("message", "Subagent created and started. You will be notified when it finishes. Use task(action=\"read\", id=...) to read output, task(action=\"stop\", id=...) to stop it.")
            }
        )
    }

    /**
     * Send a message to the specified subagent (can be sent repeatedly).
     *
     * The event is handed over to ViewModel and distributed according to the recipient status: the running sub-agent puts the message into the notification queue and delivers it in the next batch of tool results;
     * The completed sub-agent is reawakened and starts a new round. Do not deliver directly at the tool layer to reuse the same set of busy/idle distribution logic.
     */
    private suspend fun sendToSubagent(args: Map<String, JsonElement>, context: AgentContext): ToolResult {
        val parentSessionId = context.sessionId ?: return ToolResult.Error("Missing session context", "NO_SESSION")
        val subSessionId = (args["id"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (subSessionId.isNullOrBlank()) {
            return ToolResult.Error("Invalid parameter: id cannot be empty", "INVALID_ARGS")
        }
        val message = (args["message"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (message.isNullOrBlank()) {
            return ToolResult.Error("Invalid parameter: message cannot be empty", "INVALID_ARGS")
        }
        val sub = sessionUseCase.getSessionById(subSessionId)
            ?: return ToolResult.Error("Sub-session not found: $subSessionId", "SESSION_NOT_FOUND")
        if (sub.parentId != parentSessionId) {
            return ToolResult.Error("Can only message subagents spawned by the current session", "NOT_YOUR_SUBAGENT")
        }

        eventBus.emit(
            SubAgentEvent(
                subSessionId = subSessionId,
                parentSessionId = parentSessionId,
                type = SubAgentEventType.MESSAGE_FROM_PARENT,
                detail = message
            )
        )
        FileLogger.i(TAG, "sent message to subagent: session=$subSessionId parent=$parentSessionId")
        return ToolResult.Success(
            buildJsonObject {
                put("id", subSessionId)
                put("state", "delivered")
                put("message", "Message delivered to the subagent. A running one receives it with the next tool results; a finished one is woken again. You can keep using send.")
            }
        )
    }

    /**
     * Parse the provider field in the definition into the real provider id: first match exactly by id, then ignore case matching by name.
     * Allows users to directly write the provider name seen in settings in frontmatter. If none match, null is returned (inherited from the parent session).
     */
    private suspend fun resolveProviderId(raw: String): String? {
        aiProviderRepository.getProviderById(raw)?.let { return it.id }
        val all = aiProviderRepository.getAllProviders().first()
        return all.firstOrNull { it.name.equals(raw, ignoreCase = true) }?.id
    }

    /** Read the last output of the specified subagent. */
    private suspend fun readSubagent(args: Map<String, JsonElement>, context: AgentContext): ToolResult {
        val subSessionId = (args["id"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (subSessionId.isNullOrBlank()) {
            return ToolResult.Error("Invalid parameter: id cannot be empty", "INVALID_ARGS")
        }
        val sub = sessionUseCase.getSessionById(subSessionId)
            ?: return ToolResult.Error("Sub-session not found: $subSessionId", "SESSION_NOT_FOUND")
        if (sub.parentId != context.sessionId) {
            return ToolResult.Error("Can only read subagents spawned by the current session", "NOT_YOUR_SUBAGENT")
        }

        val messages = agentMessageDao.getMessagesBySessionOnce(subSessionId)
        // Get the last assistant reply with content (skip the reasoning-only intermediate message)
        val lastAssistant = messages.lastOrNull {
            it.role == MessageRole.ASSISTANT.name && it.content.isNotBlank()
        }
        val fallback = messages.lastOrNull { it.role == MessageRole.USER.name }
        val content = when {
            lastAssistant != null -> lastAssistant.content
            fallback != null -> "(Subagent has not replied yet) request: ${fallback.content.take(500)}"
            else -> "(Subagent session is empty)"
        }
        val last = runCatching { messages.lastOrNull()?.timestamp ?: 0L }.getOrDefault(0L)
        return ToolResult.Success(
            buildJsonObject {
                put("id", subSessionId)
                put("title", sub.title)
                put("updatedAt", last)
                put("lastOutput", content)
            }
        )
    }

    /** Stops the execution of the specified subagent. */
    private suspend fun stopSubagent(args: Map<String, JsonElement>, context: AgentContext): ToolResult {
        val subSessionId = (args["id"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (subSessionId.isNullOrBlank()) {
            return ToolResult.Error("Invalid parameter: id cannot be empty", "INVALID_ARGS")
        }
        val sub = sessionUseCase.getSessionById(subSessionId)
            ?: return ToolResult.Error("Sub-session not found: $subSessionId", "SESSION_NOT_FOUND")
        if (sub.parentId != context.sessionId) {
            return ToolResult.Error("Can only stop subagents spawned by the current session", "NOT_YOUR_SUBAGENT")
        }

        eventBus.emit(
            SubAgentEvent(
                subSessionId = subSessionId,
                parentSessionId = context.sessionId!!,
                type = SubAgentEventType.STOPPED
            )
        )
        return ToolResult.Success(
            buildJsonObject {
                put("id", subSessionId)
                put("state", "stopping")
                put("message", "Stop requested; cancelling the subagent's AI task.")
            }
        )
    }

    /** Delete the specified subagent session (including its messages). If it is still running, request to stop first. */
    private suspend fun deleteSubagent(args: Map<String, JsonElement>, context: AgentContext): ToolResult {
        val subSessionId = (args["id"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (subSessionId.isNullOrBlank()) {
            return ToolResult.Error("Invalid parameter: id cannot be empty", "INVALID_ARGS")
        }
        val sub = sessionUseCase.getSessionById(subSessionId)
            ?: return ToolResult.Error("Sub-session not found: $subSessionId", "SESSION_NOT_FOUND")
        if (sub.parentId != context.sessionId) {
            return ToolResult.Error("Can only delete subagents spawned by the current session", "NOT_YOUR_SUBAGENT")
        }
        if (eventBus.activeSubSessionIds.value.contains(subSessionId)) {
            eventBus.emit(
                SubAgentEvent(
                    subSessionId = subSessionId,
                    parentSessionId = context.sessionId!!,
                    type = SubAgentEventType.STOPPED
                )
            )
        }
        sessionUseCase.deleteSession(subSessionId)
        FileLogger.i(TAG, "subagent deleted: session=$subSessionId parent=${context.sessionId}")
        return ToolResult.Success(
            buildJsonObject {
                put("id", subSessionId)
                put("state", "deleted")
                put("message", "Subagent deleted (including all of its messages).")
            }
        )
    }

    /** List all subagents for the current session. */
    private suspend fun listSubagents(context: AgentContext): ToolResult {
        val parentSessionId = context.sessionId ?: return ToolResult.Error("Missing session context", "NO_SESSION")
        val subs = chatSessionDao.getSubSessionsByParentOnce(parentSessionId)
        val activeIds = eventBus.activeSubSessionIds.value

        val jsonArray = buildJsonArray {
            subs.forEach { entity ->
                addJsonObject {
                    put("id", entity.id)
                    put("title", entity.title)
                    put("state", if (entity.id in activeIds) "running" else "completed")
                    put("createdAt", entity.createdAt)
                    put("updatedAt", entity.updatedAt)
                }
            }
        }

        return ToolResult.Success(
            buildJsonObject {
                put("subagents", jsonArray)
                put("count", subs.size)
                put("runningCount", activeIds.size)
                put("maxRunning", SubAgentEventBus.MAX_RUNNING)
            }
        )
    }
}