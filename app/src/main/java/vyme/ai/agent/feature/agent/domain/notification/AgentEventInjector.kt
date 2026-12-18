package vyme.ai.agent.feature.agent.domain.notification

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Inject the pending system event into a tool result. The extraction interface facilitates the reuse of the same injection location and semantics for each function.
 * There is no need to implement the details of "stuffing events into the original results" separately.
 */
interface AgentEventInjector {
    /**
     * @param rawToolResult Raw tool result (usually transport JSON text)
     * @param events System events to be sent
     * @return The result text that can still be parsed downstream after injection
     */
    fun inject(rawToolResult: String, events: List<PendingNotification>): String
}

/**
 * Default implementation: priority is given to injecting events as the `notifications` field at the top level of transport JSON, and the result is still legal JSON.
 * UI's formatToolResult (read-only data/message) and various structured parsing are not affected.
 * When raw is no longer legal JSON (for example, it has been appended by plain text such as a mode switching prompt), it degrades to text append.
 */
class DefaultAgentEventInjector : AgentEventInjector {

    override fun inject(rawToolResult: String, events: List<PendingNotification>): String {
        if (events.isEmpty()) return rawToolResult
        val obj = runCatching { Json.parseToJsonElement(rawToolResult).jsonObject }.getOrNull()
            ?: return rawToolResult + "\n\n" + AgentNotificationFormatter.buildMessage(events)
        return JsonObject(obj + ("notifications" to AgentNotificationFormatter.buildJsonArray(events))).toString()
    }
}