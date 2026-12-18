package vyme.ai.agent.feature.agent.domain.mcp

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.PendingToolPermission
import vyme.ai.agent.feature.agent.domain.tool.ToolCapability
import vyme.ai.agent.feature.agent.domain.tool.ToolParameter
import vyme.ai.agent.feature.agent.domain.tool.ToolPermissionPolicy
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest

/**
 * Adapt an MCP server tool to the [AgentTool] in the application. After registering in the ToolRegistry, it can be recycled and reused by the Agent.
 *
 * Key points:
 * - [toJsonSchema] overwrites the original inputSchema of the transparent transmission server (converted into a normal Kotlin type for Gson serialization),
 *   Bypass restricted ParameterType enumeration - MCP tools can have arbitrarily complex input parameter schemas.
 * - Namespace (`mcp__server__tool`) the [name] exposed by the model and clean it into function-calling legal characters,
 *   Avoid duplicate names of multiple server tools; use the original [remoteName] to go to tools/call when actually calling.
 */
class McpTool(
    private val client: McpClient,
    private val descriptor: McpToolDescriptor
) : AgentTool() {

    companion object {
        private const val TAG = "McpTool"
        private const val NAME_PREFIX = "mcp"

        /**
         * Splice the namespace name and clean it into function-calling legal characters (^[a-zA-Z0-9_-]{1,64}$).
         * can only be judged by ASCII - [Char.isLetterOrDigit] will treat Chinese and other Unicode letters as legal characters.
         */
        internal fun buildNamespacedName(server: String, tool: String): String {
            val raw = "${NAME_PREFIX}__${sanitize(server)}__${sanitize(tool)}"
            if (raw.length <= 64) return raw

            val hash = sha1(raw).take(8)
            val suffix = "__$hash"
            return raw.take(64 - suffix.length).trimEnd('_', '-') + suffix
        }

        private fun sanitize(s: String): String = s.map {
            if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-') it else '_'
        }.joinToString("")

        private fun sha1(value: String): String {
            val digest = MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }

    /** The original tool name on the server, tools/call must use it. */
    val remoteName: String = descriptor.name

    override val name: String = buildNamespacedName(client.serverName, descriptor.name)

    override val description: String =
        descriptor.description ?: "MCP tool ${descriptor.name} (from ${client.serverName})"
    override val capabilities = setOf(ToolCapability.EXTERNAL_TOOL)

    // All MCP tools have unified tool permissions: audit is required by default, and memory can be "always allowed" (see ToolPermissionPolicyEngine).
    override val permissionPolicy = ToolPermissionPolicy.ASK

    // The MCP tool directly uses the original schema without taking the parameters route; retaining the empty map satisfies the base class contract.
    override val parameters: Map<String, ToolParameter> = emptyMap()

    /** Transparently transmit the inputSchema of the server; if missing, it will fall back to the empty object schema. */
    override fun toJsonSchema(): Map<String, Any> {
        val schema = descriptor.inputSchema
        if (schema == null || schema.isEmpty()) {
            return mapOf("type" to "object", "properties" to emptyMap<String, Any>())
        }
        @Suppress("UNCHECKED_CAST")
        return (jsonElementToAny(schema) as? Map<String, Any>)
            ?: mapOf("type" to "object", "properties" to emptyMap<String, Any>())
    }

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        return try {
            FileLogger.d(TAG, "Call MCP tool $name (remote=$remoteName) args=${args.keys}")
            val call = client.callTool(remoteName, JsonObject(args))
            if (call.isError) {
                ToolResult.Error(call.text)
            } else {
                ToolResult.Success(JsonPrimitive(call.text))
            }
        } catch (e: McpException) {
            FileLogger.e(TAG, "MCP tool call failed: $name", e)
            ToolResult.Error("MCP tool execution failed: ${e.message}")
        } catch (e: Exception) {
            FileLogger.e(TAG, "MCP tool call exception: $name", e)
            ToolResult.Error("MCP tool execution error: ${e.message}")
        }
    }

    /** Permission requests displayed when the tool is called, providing clear MCP tool context. */
    override fun buildPermissionRequest(
        callId: String,
        args: Map<String, JsonElement>,
        argsPreview: String
    ): PendingToolPermission {
        return PendingToolPermission(
            id = callId,
            toolName = name,
            title = "Confirm MCP tool",
            summary = "AI requests MCP tool \"$remoteName\" (server $serverName)",
            details = "MCP tool: $remoteName\nServer: $serverName\nArgs: $argsPreview",
            argsPreview = argsPreview
        )
    }

    private val serverName: String get() = client.serverName

    /** kotlinx JsonElement → Normal Kotlin types (Map/List/String/Number/Boolean/null) for Gson to serialize correctly. */
    private fun jsonElementToAny(element: JsonElement): Any? = when (element) {
        is JsonObject -> element.mapValues { (_, v) -> jsonElementToAny(v) }
        is JsonArray -> element.map { jsonElementToAny(it) }
        is JsonNull -> null
        is JsonPrimitive -> when {
            element.isString -> element.content
            element.booleanOrNull != null -> element.booleanOrNull
            element.longOrNull != null -> element.longOrNull
            element.doubleOrNull != null -> element.doubleOrNull
            else -> element.content
        }
    }
}
