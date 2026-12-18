package vyme.ai.agent.feature.agent.domain.mcp

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Minimized JSON-RPC 2.0 message model for communicating with MCP server.
 *
 * Only covers the subset currently required by MCP: request/response with id, notification without id.
 * id is incremented by an integer; the server must return it unchanged, and [McpClient] will match the response to the request accordingly.
 */
const val JSONRPC_VERSION = "2.0"

@Serializable
data class JsonRpcRequest(
    val id: Long,
    val method: String,
    val params: JsonElement? = null,
    val jsonrpc: String = JSONRPC_VERSION
)

/** The notification does not have an id and the server does not respond (such as notifications/initialized). */
@Serializable
data class JsonRpcNotification(
    val method: String,
    val params: JsonElement? = null,
    val jsonrpc: String = JSONRPC_VERSION
)

@Serializable
data class JsonRpcResponse(
    val id: Long? = null,
    val result: JsonObject? = null,
    val error: JsonRpcError? = null,
    val jsonrpc: String = JSONRPC_VERSION
)

@Serializable
data class JsonRpcError(
    val code: Int,
    val message: String,
    val data: JsonElement? = null
)

/** Thrown when calling MCP server fails, carrying JSON-RPC error code for easy differentiation by the upper layer. */
class McpException(
    val rpcCode: Int? = null,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

// ---- MCP domain model (return fragment of initialize/tools/list)----

@Serializable
data class McpToolDescriptor(
    val name: String,
    val description: String? = null,
    @SerialName("inputSchema") val inputSchema: JsonObject? = null
)

@Serializable
data class McpToolsListResult(
    val tools: List<McpToolDescriptor> = emptyList(),
    val nextCursor: String? = null
)
