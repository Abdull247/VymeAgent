package vyme.ai.agent.feature.agent.domain.tool.shizuku

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.BoundedOutput
import vyme.ai.agent.feature.agent.domain.shizuku.ShizukuManager
import vyme.ai.agent.feature.agent.domain.shizuku.ShizukuState
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ParameterType
import vyme.ai.agent.feature.agent.domain.tool.PendingToolPermission
import vyme.ai.agent.feature.agent.domain.tool.ToolCapability
import vyme.ai.agent.feature.agent.domain.tool.ToolParameter
import vyme.ai.agent.feature.agent.domain.tool.ToolPermissionPolicy
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import javax.inject.Inject

/**
 * Tool to execute commands as adb shell (uid 2000) via Shizuku.
 *
 * Unlike [vyme.ai.agent.feature.agent.domain.tool.container.ExecuteCommandTool] (local container/remote SSH),
 * This tool directly acts on the Android system itself: it can execute system commands such as `pm` / `am` / `cmd`, read and write `/sdcard`, etc.
 * The user must have installed Shizuku and granted permission to this application, otherwise an error message will be returned. The AIDL call of
 *
 * UserService is synchronous and one-time (no line-by-line postback), so streaming output is not implemented.
 */
class ShizukuTool @Inject constructor(
    private val shizukuManager: ShizukuManager
) : AgentTool() {
    private companion object {
        const val TAG = "ShizukuTool"

        const val DEFAULT_TIMEOUT_SECONDS = 120L
        const val MAX_TIMEOUT_SECONDS = 1_800L
    }

    override val name = "Shizuku"

    override val description =
        "Run a command on the host Android system as adb shell (uid 2000) via Shizuku (same as `adb shell`). Use for `pm`/`am`/`cmd` and /sdcard I/O. " +
            "Requires Shizuku installed and granted; every call shows a confirmation dialog."

    override val permissionPolicy = ToolPermissionPolicy.ASK
    override val capabilities = setOf(ToolCapability.EXECUTE_COMMANDS)

    override val parameters: Map<String, ToolParameter> = mapOf(
        "command" to ToolParameter(
            name = "command",
            type = ParameterType.STRING,
            description = "Shell command to run via adb shell",
            required = true
        ),
        "timeout" to ToolParameter(
            name = "timeout",
            type = ParameterType.INTEGER,
            description = "Max runtime in seconds; the command is killed on timeout. Default $DEFAULT_TIMEOUT_SECONDS, cap $MAX_TIMEOUT_SECONDS.",
            required = false
        )
    )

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
            title = "Confirm Shizuku command",
            summary = command,
            details = "Will run as adb shell on the Android system.\nTimeout: ${timeoutSeconds}s",
            argsPreview = argsPreview
        )
    }

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        val command = args["command"]?.jsonPrimitive?.contentOrNull
            ?: return ToolResult.Error("Missing required parameter: command")

        val state = shizukuManager.state.value
        if (state != ShizukuState.READY) {
            return ToolResult.Error("Shizuku is not ready: ${stateHint(state)}", code = "SHIZUKU_NOT_READY")
        }

        return try {
            val timeoutMs = resolveTimeoutMs(args)
            FileLogger.d(TAG, "Shizuku exec (timeout=${timeoutMs}ms): $command")
            val result = shizukuManager.runCommand(command, timeoutMs)
            val output = BoundedOutput().apply { append(result.output) }.build()
            FileLogger.v(TAG, "Shizuku exec done, ${result.output.length} chars, exit ${result.exitCode}")
            ToolResult.Success(JsonPrimitive(output))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "Shizuku exec failed: $command", e)
            ToolResult.Error("Shizuku command failed: ${e.message}")
        }
    }

    private fun stateHint(state: ShizukuState): String = when (state) {
        ShizukuState.NOT_INSTALLED -> "Shizuku is not installed; install it and start the Shizuku service"
        ShizukuState.NOT_RUNNING -> "Shizuku service is not running; start it in the Shizuku app"
        ShizukuState.PERMISSION_DENIED -> "This app has not been granted Shizuku; grant it in Settings"
        ShizukuState.READY -> ""
    }
}
