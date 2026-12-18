package vyme.ai.agent.feature.agent.domain.tool

import java.util.Collections
import javax.inject.Singleton

@Singleton
class ToolRegistry {
    // LinkedHashMap retains the registration order (fixed order of built-in tools + dynamic addition of MCP) to avoid adding or deleting tools.
    // Prefix order drift interrupts implicit prefix caching; synchronizedMap ensures concurrent registration/reading safety.
    private val tools = Collections.synchronizedMap(LinkedHashMap<String, AgentTool>())

    fun register(name: String, tool: AgentTool) {
        tools[name] = tool
    }

    fun getTool(name: String): AgentTool? {
        return tools[name]
    }

    fun unregister(name: String) {
        tools.remove(name)
    }

    fun getToolNames(): Set<String> {
        return tools.keys.toSet()
    }

    /**
     * Return to the list of available tools. All tool definitions are still returned in PLAN mode (let AI know that these tools exist and can be referenced in plans),
     * The write operation tool is intercepted at runtime by [vyme.ai.agent.feature.agent.domain.permission.ToolPermissionPolicyEngine] and returns PLAN_MODE_REJECTED.
     */
    fun getAvailableTools(): List<AgentTool> {
        synchronized(tools) {
            return tools.values.toList()
        }
    }

    fun hasTool(name: String): Boolean {
        return tools.containsKey(name)
    }
}
