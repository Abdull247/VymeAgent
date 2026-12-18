package vyme.ai.agent.feature.agent.domain.mcp

import vyme.ai.agent.core.util.FileLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Session client of a single MCP server: responsible for handshakes, enumeration tools, and forwarding tool calls.
 *
 * Life cycle: [connect] After completing initialize → notifications/initialized → tools/list,
 * [tools] is the tool descriptor exposed by the server; [callTool] converts a call into `tools/call`.
 * If any step fails, [McpException] will be thrown, and the upper layer (McpManager) will take care of it according to the server granularity, without affecting other servers.
 */
class McpClient(
    val serverName: String,
    private val transport: McpTransport,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private companion object {
        const val TAG = "McpClient"
        const val PROTOCOL_VERSION = "2025-06-18"
    }

    @Volatile
    var tools: List<McpToolDescriptor> = emptyList()
        private set

    /** Full handshake: initialize → initialized notification → tools/list. Returns the number of tools obtained. */
    suspend fun connect(): Int {
        FileLogger.i(TAG, "[$serverName] Start connecting")
        initialize()
        transport.notify("notifications/initialized")
        val count = refreshTools()
        FileLogger.i(TAG, "[$serverName] Handshake completed, $count tools found")
        return count
    }

    private suspend fun initialize() {
        val params = buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            putJsonObject("capabilities") { /* The client does not declare additional capabilities yet */ }
            putJsonObject("clientInfo") {
                put("name", "ai-code-editor")
                put("version", "1.0.0")
            }
        }
        FileLogger.i(TAG, "[$serverName] sends initialize (protocol v$PROTOCOL_VERSION)")
        val t0 = System.currentTimeMillis()
        transport.request("initialize", params)
        FileLogger.i(TAG, "[$serverName] initialize completed (${System.currentTimeMillis() - t0}ms) The serverInfo / capabilities returned by")
        // are not used for the time being. As long as no error is reported, the handshake is considered successful.
    }

    /** Re-pull the tool list (called when configuration changes or manual refresh). */
    suspend fun refreshTools(): Int {
        FileLogger.i(TAG, "[$serverName] Pull tool list tools/list")
        val t0 = System.currentTimeMillis()
        val response = transport.request("tools/list")
        val result = response.result ?: throw McpException(message = "[$serverName] tools/list returned no result")
        tools = runCatching {
            json.decodeFromJsonElement(McpToolsListResult.serializer(), result).tools
        }.getOrElse {
            throw McpException(message = "[$serverName] Failed to parse tool list: ${it.message}", cause = it)
        }
        FileLogger.i(TAG, "[$serverName] tools/list completed, ${tools.size} tools (${System.currentTimeMillis() - t0}ms)")
        return tools.size
    }

    /**
     * Execute a tool call, return the result flattened into text (feed back to the model) and whether an error is reported.
     * MCP’s `tools/call` result is an array of content blocks; here the text blocks are spliced ​​together, and other types give placeholder descriptions.
     * [McpCallResult.isError] is taken directly from the `isError` field in the result to avoid using the text prefix as a criterion.
     */
    suspend fun callTool(toolName: String, arguments: JsonObject): McpCallResult {
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", arguments)
        }
        val response = transport.request("tools/call", params)
        val result = response.result ?: throw McpException(message = "[$serverName] tools/call returned no result")

        val isError = (result["isError"] as? JsonPrimitive)?.contentOrNull == "true"
        val text = flattenContent(result["content"])
        return McpCallResult(text, isError)
    }

    /** Convert the blocks in the content array into plain text: the text block takes text; other blocks take place for the type. */
    private fun flattenContent(content: kotlinx.serialization.json.JsonElement?): String {
        val array = content as? JsonArray ?: return ""
        val sb = StringBuilder()
        for (block in array) {
            val obj = block as? JsonObject ?: continue
            when ((obj["type"] as? JsonPrimitive)?.contentOrNull) {
                "text" -> sb.append((obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                "image" -> sb.append("[image content]")
                "resource" -> sb.append("[resource content]")
                else -> obj["text"]?.let { sb.append((it as? JsonPrimitive)?.contentOrNull.orEmpty()) }
            }
            sb.append("\n")
        }
        return sb.toString().trimEnd()
    }

    fun close() = transport.close()
}

/** One `tools/call` result: flat text + whether to report an error (from the `isError` field of the MCP result). */
data class McpCallResult(val text: String, val isError: Boolean)
