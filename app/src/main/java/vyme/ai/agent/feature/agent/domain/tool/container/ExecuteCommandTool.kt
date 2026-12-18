package vyme.ai.agent.feature.agent.domain.tool.container

import vyme.ai.agent.feature.agent.domain.container.BoundedOutput
import vyme.ai.agent.feature.agent.domain.container.CommandEngine
import vyme.ai.agent.feature.agent.domain.container.CommandEvent
import vyme.ai.agent.feature.agent.domain.container.DelegatingCommandEngine
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ParameterType
import vyme.ai.agent.feature.agent.domain.tool.PendingToolPermission
import vyme.ai.agent.feature.agent.domain.tool.StreamingAgentTool
import vyme.ai.agent.feature.agent.domain.tool.ToolParameter
import vyme.ai.agent.feature.agent.domain.tool.ToolCapability
import vyme.ai.agent.feature.agent.domain.tool.ToolPermissionPolicy
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import vyme.ai.agent.feature.agent.domain.tool.ToolStreamEvent
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import javax.inject.Inject

/**
 * Tool that allows the AI agent to execute commands inside the Linux container.
 *
 * command is executed in the currently selected workspace directory to enable AI shell operations (npm install, git, etc.)
 * works in the same directory as the file tool.
 *
 * At the same time, [StreamingAgentTool] is implemented: priority is given to line-by-line streaming output, so that the command execution process can be seen in real time in the chat;
 * [execute] is retained as a non-streaming protocol, and the final aggregation result is consistent with both (feeding back to the model remains unchanged).
 */
class ExecuteCommandTool @Inject constructor(
    private val delegatingEngine: DelegatingCommandEngine,
    private val workspaceRepository: WorkspaceRepository
) : AgentTool(), StreamingAgentTool {
    private companion object {
        const val TAG = "ExecuteCommandTool"

        /** Default timeout (seconds), aligned with [LinuxContainerEngine.DEFAULT_TIMEOUT_MS]. */
        const val DEFAULT_TIMEOUT_SECONDS = 120L

        /** Maximum timeout in seconds, aligned with [LinuxContainerEngine.MAX_TIMEOUT_MS]. */
        const val MAX_TIMEOUT_SECONDS = 1_800L
    }

    override val name = "Bash"
    override val description = "Run a one-shot shell command and return output synchronously. Default env follows the user's preferred execution environment. Set env explicitly: \"device\" for host Android (/storage, dumpsys/pm/am); \"container\" for the full Linux toolchain (git/npm/python/gcc/make). Default \"auto\" follows preferences. For long-running or resident tasks (installing deps, starting services), use `terminal` instead of `&`."
    override val permissionPolicy = ToolPermissionPolicy.ASK
    override val capabilities = setOf(ToolCapability.EXECUTE_COMMANDS)

    override val parameters: Map<String, ToolParameter> = mapOf(
        "command" to ToolParameter(
            name = "command",
            type = ParameterType.STRING,
            description = "Shell command to run",
            required = true
        ),
        "timeout" to ToolParameter(
            name = "timeout",
            type = ParameterType.INTEGER,
            description = "Max runtime in seconds; the command is killed on timeout. Default $DEFAULT_TIMEOUT_SECONDS, cap $MAX_TIMEOUT_SECONDS. Raise it for slow commands such as installing dependencies.",
            required = false
        ),
        "elevate" to ToolParameter(
            name = "elevate",
            type = ParameterType.BOOLEAN,
            description = "Elevate retry: if a command was blocked by built-in safety (catastrophic deletion, etc.) and you truly need it, set true to retry; the user is prompted for a one-time grant (not remembered). No effect in PLAN mode.",
            required = false
        ),
        "env" to ToolParameter(
            name = "env",
            type = ParameterType.STRING,
            description = "Execution environment. \"auto\" (default) follows the user's preferred env; \"device\" runs on the host (for /storage, dumpsys/pm/am, device status); \"container\" runs in the local Linux container (git/npm/python/gcc/make and other toolchain work). Use auto day to day; set the other env only when you need it.",
            required = false
        )
    )

    /** Parse the env parameter as the execution environment; default or illegal values ​​fall back to AUTO (follow user preferences). */
    private fun resolveEnv(args: Map<String, JsonElement>): DelegatingCommandEngine.TargetEnv {
        val raw = args["env"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: return DelegatingCommandEngine.TargetEnv.AUTO
        return when (raw) {
            "container", "linux", "proot" -> DelegatingCommandEngine.TargetEnv.CONTAINER
            "device", "host", "root" -> DelegatingCommandEngine.TargetEnv.DEVICE
            "remote", "ssh" -> DelegatingCommandEngine.TargetEnv.REMOTE
            else -> DelegatingCommandEngine.TargetEnv.AUTO
        }
    }

    /** Parses the timeout (seconds) parameter and clamps it to the legal range, returning milliseconds; by default, the default value is used. */
    private fun resolveTimeoutMs(args: Map<String, JsonElement>): Long {
        val seconds = args["timeout"]?.jsonPrimitive?.longOrNull ?: DEFAULT_TIMEOUT_SECONDS
        return seconds.coerceIn(1L, MAX_TIMEOUT_SECONDS) * 1000L
    }

    override fun buildPermissionRequest(
        callId: String,
        args: Map<String, JsonElement>,
        argsPreview: String
    ): PendingToolPermission {
        val command = args["command"]?.jsonPrimitive?.contentOrNull ?: "unknown command"
        val timeoutSeconds = resolveTimeoutMs(args) / 1000L
        return PendingToolPermission(
            id = callId,
            toolName = name,
            title = "Confirm command",
            summary = command,
            details = "Will run in the current execution environment.\nTimeout: ${timeoutSeconds}s",
            argsPreview = argsPreview
        )
    }

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        val command = args["command"]?.jsonPrimitive?.contentOrNull
            ?: return ToolResult.Error("Missing required parameter: command")

        return try {
            val env = resolveEnv(args)
            // All environments pass the absolute path of the host as the workspace: use -b inside the container engine to bind it to /root/workspace in the container.
            // You cannot use toContainerPath() first - it returns the literal ~/workspace, and proot cannot resolve the path on the host.
            // As a result, binding fails and /root/workspace in the container becomes an empty space (the resident terminal takes the absolute path of the host, so it is normal).
            val workdir = workspaceRepository.currentPath()
            val engine = delegatingEngine.engineFor(env)
            // Do a readiness check first when explicitly selecting the environment: when the container is not installed/initialized, give the AI ​​a clear reason instead of letting the command fail inexplicably.
            if (env != DelegatingCommandEngine.TargetEnv.AUTO) {
                engine.notReadyHint()?.let { hint ->
                    return ToolResult.Error("Execution environment not ready (${env.name}): $hint")
                }
            }
            val timeoutMs = resolveTimeoutMs(args)
            FileLogger.d(TAG, "execute_command (env=${env.name}, timeout=${timeoutMs}ms): $command")
            val output = engine.runCommandSync(command, workdir, timeoutMs)
            FileLogger.v(TAG, "execute_command done, ${output.length} chars")
            ToolResult.Success(JsonPrimitive(output))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "execute_command failed: $command", e)
            ToolResult.Error("Command failed: ${e.message}")
        }
    }

    /**
     * Streaming execution: line by line emit [ToolStreamEvent.Progress], command end emit [ToolStreamEvent.Completed],
     * The final result is equivalent to [execute] (also limited by [BoundedOutput]: only the beginning + the end are retained for very large output),
     * Ensure that the content fed back to the model is consistent and will not overwhelm the context.
     */
    override fun executeStream(
        args: Map<String, JsonElement>,
        context: vyme.ai.agent.feature.agent.domain.model.AgentContext
    ): Flow<ToolStreamEvent> = flow {
        val command = args["command"]?.jsonPrimitive?.contentOrNull
        if (command == null) {
            emit(ToolStreamEvent.Completed(ToolResult.Error("Missing required parameter: command")))
            return@flow
        }

        // Limiting accumulation: The final result fed back to the model only retains the beginning + the end to avoid overlying the context with large output.
        val accumulated = BoundedOutput()
        try {
            val env = resolveEnv(args)
            // Same as execute: all environments pass the absolute path of the host, and -b inside the container engine is mapped to /root/workspace.
            val workdir = workspaceRepository.currentPath()
            val engine = delegatingEngine.engineFor(env)
            if (env != DelegatingCommandEngine.TargetEnv.AUTO) {
                engine.notReadyHint()?.let { hint ->
                    emit(ToolStreamEvent.Completed(ToolResult.Error("Execution environment not ready (${env.name}): $hint")))
                    return@flow
                }
            }
            val timeoutMs = resolveTimeoutMs(args)
            FileLogger.d(TAG, "execute_command(stream, env=${env.name}, timeout=${timeoutMs}ms): $command")
            engine.runCommandStream(command, workdir, timeoutMs).collect { event ->
                when (event) {
                    is CommandEvent.Line -> {
                        accumulated.append(event.text)
                        accumulated.append("\n")
                        emit(ToolStreamEvent.Progress(event.text))
                    }
                    is CommandEvent.Exit -> { /* End the aggregation in unity after the stream completes */ }
                }
            }
            FileLogger.v(TAG, "execute_command(stream) done, ${accumulated.totalChars} chars")
            emit(ToolStreamEvent.Completed(ToolResult.Success(JsonPrimitive(accumulated.build()))))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Bottom line: When the underlying flow terminates abnormally, the Progress that has been emitted to the user line by line should still be retained as the final result.
            // instead of being overwritten by the empty Error thrown here (otherwise the model will only see "execution failed" and all the previously displayed output will be lost).
            FileLogger.e(TAG, "execute_command(stream) exception (kept ${accumulated.totalChars} chars): $command", e)
            val saved = accumulated.build()
            val result = if (saved.isNotEmpty()) {
                ToolResult.Success(JsonPrimitive(saved))
            } else {
                ToolResult.Error("Command failed: ${e.message}")
            }
            emit(ToolStreamEvent.Completed(result))
        }
    }
}
