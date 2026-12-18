package vyme.ai.agent.feature.agent.domain.tool

import kotlinx.serialization.json.JsonElement

/**
 * A tool base class that can be executed only with session context ([vyme.ai.agent.feature.agent.domain.model.AgentContext]).
 *
 * Unified workflow `StatefulAgentWorkflow` Use [executeWithContext] for all tools and never call [execute] directly.
 * Therefore, subclasses only need to rewrite [executeWithContext]. This base class implements [execute] as "throw `UnsupportedOperationException`".
 * Used to clearly express at compile time/calling time: This tool does not have an execution path out of context. Compared with "returning a fixed Error",
 * Throwing exceptions can immediately expose incorrect calls (for example, if someone adds a non-context execution branch in the future but forgets to take the context), it will not
 * "Missing context" is disguised as a seemingly normal tool failure result.
 */
abstract class AbstractContextualTool : AgentTool() {

    /**
     * This tool only supports [executeWithContext], this path will not be provided, and calling it is regarded as a programming error.
     * Reserve implementations to satisfy the abstract signature of [AgentTool.execute].
     */
    final override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        throw UnsupportedOperationException(
            "${javaClass.simpleName} can only run via executeWithContext and needs AgentContext."
        )
    }
}
