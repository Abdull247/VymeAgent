package vyme.ai.agent.feature.agent.domain.tool

import vyme.ai.agent.feature.agent.domain.model.AgentImage
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

@Serializable
sealed class ToolResult {
    @Serializable
    @SerialName("success")
    data class Success(
        val data: JsonElement,
        val images: List<AgentImage> = emptyList()
    ) : ToolResult()

    @Serializable
    @SerialName("error")
    data class Error(val message: String, val code: String = "UNKNOWN") : ToolResult()

    @Serializable
    @SerialName("partial")
    data class Partial(val data: JsonElement, val message: String) : ToolResult()
}

private val ToolResultTransportJson = Json {
    classDiscriminator = "status"
    encodeDefaults = true
}

fun ToolResult.toTransportString(): String {
    return ToolResultTransportJson.encodeToString(this)
}

data class ToolParameter(
    val name: String,
    val type: ParameterType,
    val description: String,
    val required: Boolean = true,
    val enum: List<String>? = null,
    /**
     * When [type] is [ParameterType.ARRAY], the JSON Schema describing the array elements (incorporated as-is
     * function-calling’s items field). For example, when the element is an object, pass
     * `{"type":"object","properties":{...},"required":[...]}`. If empty, items will not be output.
     */
    val itemsSchema: Map<String, Any>? = null
)

enum class ParameterType {
    STRING, INTEGER, BOOLEAN, ARRAY, OBJECT
}

enum class ToolPermissionPolicy {
    AUTO_APPROVE, ASK
}

enum class ToolCapability {
    READ_WORKSPACE,
    WRITE_WORKSPACE,
    EXECUTE_COMMANDS,
    NETWORK_READ,
    NETWORK_WRITE,
    READ_AGENT_CONFIG,
    MODIFY_AGENT_CONFIG,
    MODIFY_CONTAINER_ENV,
    USER_INTERACTION,
    MODIFY_SESSION_STATE,
    MODIFY_TODO_STATE,
    EXTERNAL_TOOL
}

data class PendingToolPermission(
    val id: String,
    val toolName: String,
    val title: String,
    val summary: String,
    val details: String,
    val argsPreview: String,
    /**
     * "Always allow" will remember the pattern list (the shell command is the command prefix: subcommand distributor remembers `git pull` This type of subcommand
     * prefix, common program notation is `cat`/`ls`; non-shell tools are `*`).
     * If it is empty, it means that the call cannot be remembered (the command cannot be determined statically), and the UI should disable "always allow" and only allow a single release.
     * Filled in after evaluation by [vyme.ai.agent.feature.agent.domain.permission.ToolPermissionPolicyEngine].
     */
    val rememberablePatterns: List<String> = emptyList(),
    val rememberDisabledReason: String? = null,
    /** The session id that initiated this authorization request. When multiple sessions are running in parallel, it is used to distinguish the pop-up windows on the UI and light up the sidebar to wait for authorization instructions. */
    val sessionId: String = "",
    /**
     * The danger description given by the AI command reviewer in the "Autonomous Execution" gear (filled in when the review is rejected/uncertain and transferred to manual);
     * Non-empty pop-up windows should be displayed in an eye-catching style to remind users of the consequences of execution.
     */
    val reviewNote: String? = null
)

abstract class AgentTool {
    abstract val name: String
    abstract val description: String
    abstract val parameters: Map<String, ToolParameter>
    open val permissionPolicy: ToolPermissionPolicy = ToolPermissionPolicy.AUTO_APPROVE
    open val capabilities: Set<ToolCapability> = emptySet()

    open fun effectiveCapabilities(args: Map<String, JsonElement>): Set<ToolCapability> {
        return capabilities
    }

    abstract suspend fun execute(args: Map<String, JsonElement>): ToolResult

    open suspend fun executeWithContext(args: Map<String, JsonElement>, context: vyme.ai.agent.feature.agent.domain.model.AgentContext): ToolResult {
        return execute(args)
    }
    open fun buildPermissionRequest(
        callId: String,
        args: Map<String, JsonElement>,
        argsPreview: String
    ): PendingToolPermission {
        return PendingToolPermission(
            id = callId,
            toolName = name,
            title = "Confirm tool",
            summary = "AI requests $name",
            details = argsPreview,
            argsPreview = argsPreview
        )
    }

    /**
     * Generate parameter descriptions that conform to JSON Schema, which are used to actually pass them to the function-calling interface of large models
     * (OpenAI’s function.parameters / Anthropic’s input_schema).
     *
     * Set to open: External tools such as MCP carry arbitrary original inputSchema and cannot use restricted [ParameterType]
     * For enumeration expression, you need to override this method to directly transparently transmit the server schema.
     */
    open fun toJsonSchema(): Map<String, Any> {
        val properties = LinkedHashMap<String, Any>()
        val required = mutableListOf<String>()
        parameters.forEach { (key, param) ->
            val prop = LinkedHashMap<String, Any>()
            prop["type"] = param.type.name.lowercase()
            prop["description"] = param.description
            param.enum?.let { prop["enum"] = it }
            if (param.type == ParameterType.ARRAY) param.itemsSchema?.let { prop["items"] = it }
            properties[key] = prop
            if (param.required) required.add(key)
        }
        return mapOf(
            "type" to "object",
            "properties" to properties,
            "required" to required
        )
    }
}

@Serializable
data class ToolCall(
    val id: String,
    val name: String,
    val arguments: Map<String, JsonElement>
)

/**
 * Streamable execution tools: gradually emit process output (such as line-by-line stdout of a command) before the final result is generated,
 * Allow the UI to display the "execution process" in real time instead of only the final result.
 *
 * The implementation class should also implement [AgentTool.execute] as a non-streaming backend; the workflow should take precedence over [executeStream].
 */
interface StreamingAgentTool {
    fun executeStream(args: Map<String, JsonElement>, context: vyme.ai.agent.feature.agent.domain.model.AgentContext): Flow<ToolStreamEvent>
}

/** Events generated during the execution of streaming tools. */
sealed class ToolStreamEvent {
    /** A new piece of process output (usually one line). */
    data class Progress(val chunk: String) : ToolStreamEvent()
    /** The execution ends, and the final aggregation result is attached (for feeding back to the model). */
    data class Completed(val result: ToolResult) : ToolStreamEvent()
}
