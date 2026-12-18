package vyme.ai.agent.feature.agent.domain.mcp

import kotlinx.serialization.json.JsonObject

/**
 * MCP transport layer abstraction: Send a JSON-RPC request to the server and get back a single response.
 *
 * Deliberately made pluggable interfaces: remote [StreamableHttpTransport], child process in the container [StdioTransport],
 * [McpClient] is not aware of specific transmission implementations.
 */
interface McpTransport {
    /**
     * Sends a request that requires a response, blocking until the paired [JsonRpcResponse] is obtained.
     * Transport/protocol error thrown as [McpException].
     */
    suspend fun request(method: String, params: JsonObject? = null): JsonRpcResponse

    /** Send a notification that does not require a response (fire-and-forget). */
    suspend fun notify(method: String, params: JsonObject? = null)

    /** Release underlying resources (connections, sessions, etc.). Can be called repeatedly. */
    fun close()
}
