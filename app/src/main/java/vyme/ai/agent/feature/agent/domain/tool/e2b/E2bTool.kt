package vyme.ai.agent.feature.agent.domain.tool.e2b

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ParameterType
import vyme.ai.agent.feature.agent.domain.tool.PendingToolPermission
import vyme.ai.agent.feature.agent.domain.tool.ToolCapability
import vyme.ai.agent.feature.agent.domain.tool.ToolParameter
import vyme.ai.agent.feature.agent.domain.tool.ToolPermissionPolicy
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import vyme.ai.agent.feature.settings.data.repository.E2bConfig
import vyme.ai.agent.feature.settings.data.repository.RemoteEnvironmentSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Base64
import javax.inject.Inject

/**
 * E2B cloud sandbox tool. Runs commands, code and file changes inside a disposable Firecracker
 * sandbox through envd, and keeps the sandbox id so later turns reuse the same machine.
 */
class E2bTool @Inject constructor(
    private val settings: RemoteEnvironmentSettingsRepository,
    private val client: E2bClient
) : AgentTool() {

    override val name = "e2b_sandbox"
    override val description =
        "E2B cloud sandbox (Firecracker microVM, /home/user, root shell). " +
            "Use it when the user selected the E2B environment for the workspace, when the job is too heavy for the phone, " +
            "or when a clean disposable Linux machine is the best place to build, install dependencies and run tests. " +
            "The sandbox is reused across turns until it is killed or expires."
    override val capabilities = setOf(
        ToolCapability.EXECUTE_COMMANDS,
        ToolCapability.NETWORK_WRITE,
        ToolCapability.NETWORK_READ,
        ToolCapability.EXTERNAL_TOOL
    )
    override val permissionPolicy = ToolPermissionPolicy.ASK

    override fun effectiveCapabilities(args: Map<String, JsonElement>): Set<ToolCapability> {
        val action = cleanAction(argString(args, "action"))
        return if (action in READ_ONLY_ACTIONS) setOf(ToolCapability.NETWORK_READ) else capabilities
    }

    override val parameters: Map<String, ToolParameter> = mapOf(
        "action" to ToolParameter(
            name = "action",
            type = ParameterType.STRING,
            description = "Sub-tool: create, connect, info, list, kill, pause, resume, run_command, run_code, " +
                "install, list_processes, kill_process, files_list, files_read, files_write, files_mkdir, " +
                "files_remove, files_exists.",
            required = true
        ),
        "sandboxId" to ToolParameter("sandboxId", ParameterType.STRING, "Existing E2B sandbox id. Default: the sandbox saved for this app.", required = false),
        "template" to ToolParameter("template", ParameterType.STRING, "Template when creating. Default from settings (base).", required = false),
        "timeoutSec" to ToolParameter("timeoutSec", ParameterType.INTEGER, "Sandbox lifetime in seconds, 60 to 3600. Default from settings.", required = false),
        "command" to ToolParameter("command", ParameterType.STRING, "Shell command for run_command.", required = false),
        "code" to ToolParameter("code", ParameterType.STRING, "Source to execute for run_code.", required = false),
        "language" to ToolParameter("language", ParameterType.STRING, "Language for run_code: python, javascript, typescript, bash. Default python.", required = false),
        "cwd" to ToolParameter("cwd", ParameterType.STRING, "Working directory. Default /home/user.", required = false),
        "timeoutMs" to ToolParameter("timeoutMs", ParameterType.INTEGER, "Command timeout in milliseconds. Default 120000, max 600000.", required = false),
        "background" to ToolParameter("background", ParameterType.BOOLEAN, "Start run_command detached and return at once.", required = false),
        "pid" to ToolParameter("pid", ParameterType.INTEGER, "Process id for kill_process.", required = false),
        "path" to ToolParameter("path", ParameterType.STRING, "Path for filesystem actions. Default /home/user.", required = false),
        "content" to ToolParameter("content", ParameterType.STRING, "File contents for files_write.", required = false),
        "files" to ToolParameter(
            name = "files",
            type = ParameterType.ARRAY,
            description = "Multiple files for files_write. Each item has path and content.",
            required = false,
            itemsSchema = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "path" to mapOf("type" to "string"),
                    "content" to mapOf("type" to "string")
                ),
                "required" to listOf("path", "content")
            )
        ),
        "packages" to ToolParameter(
            name = "packages",
            type = ParameterType.ARRAY,
            description = "Package names for install.",
            required = false,
            itemsSchema = mapOf("type" to "string")
        ),
        "manager" to ToolParameter("manager", ParameterType.STRING, "Package manager for install: pip, npm or apt. Default pip.", required = false)
    )

    override fun buildPermissionRequest(
        callId: String,
        args: Map<String, JsonElement>,
        argsPreview: String
    ): PendingToolPermission {
        val action = cleanAction(argString(args, "action")) ?: "unknown"
        return PendingToolPermission(
            id = callId,
            toolName = name,
            title = "Remote E2B sandbox",
            summary = "AI requests e2b_sandbox ($action) on a cloud Linux sandbox",
            details = argsPreview,
            argsPreview = argsPreview
        )
    }

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        val config = settings.getE2bConfig()
        if (!config.enabled) {
            return ToolResult.Error(
                "E2B is disabled. Enable it in Settings → Remote Environments → E2B.",
                "DISABLED"
            )
        }
        if (config.apiKey.isBlank()) {
            return ToolResult.Error(
                "E2B API key is not configured. Save your key in Settings → Remote Environments → E2B.",
                "NO_KEY"
            )
        }
        val rawAction = argString(args, "action")
            ?: return ToolResult.Error("Missing required parameter: action", "MISSING_ACTION")
        val action = cleanAction(rawAction)
            ?: return ToolResult.Error(
                "Unknown e2b_sandbox action: $rawAction. Valid: ${ACTIONS.joinToString(", ")}",
                "UNKNOWN_ACTION"
            )
        return withContext(Dispatchers.IO) {
            try {
                dispatch(config, action, args)
            } catch (e: E2bApiException) {
                FileLogger.e(TAG, "E2B API error ${e.code}: ${e.message}")
                ToolResult.Error(e.message, "E2B_${e.code}")
            } catch (e: Exception) {
                FileLogger.e(TAG, "E2B tool failed", e)
                ToolResult.Error(e.message ?: "E2B request failed", "E2B_ERROR")
            }
        }
    }

    private suspend fun dispatch(
        config: E2bConfig,
        action: String,
        args: Map<String, JsonElement>
    ): ToolResult {
        return when (action) {
        "create" -> createSandbox(config, args)
        "connect" -> {
            val info = ensureSandbox(config, args)
            ok(summarize(info))
        }
        "info" -> ok(summarize(client.getSandbox(config, resolveSandboxId(config, args))))
        "list" -> listSandboxes(config)
        "kill" -> killSandbox(config, args)
        "pause" -> pauseSandbox(config, args)
        "resume" -> resumeSandbox(config, args)
        "run_command" -> runCommand(args)
        "run_code" -> runCode(args)
        "install" -> install(args)
        "list_processes" -> exec(args, "ps -eo pid,user,stat,etime,cmd --no-headers")
        "kill_process" -> {
            val pid = argInt(args, "pid") ?: return missing("pid")
            exec(args, "kill $pid")
        }
        "files_list" -> filesList(args)
        "files_read" -> filesRead(args)
        "files_write" -> filesWrite(args)
        "files_mkdir" -> exec(args, "mkdir -p ${shellQuote(sandboxPath(argString(args, "path") ?: HOME))}")
        "files_remove" -> {
            val path = argString(args, "path") ?: return missing("path")
            exec(args, "rm -rf ${shellQuote(sandboxPath(path))}")
        }
        "files_exists" -> filesExists(args)
        else -> ToolResult.Error("Unknown action: $action", "UNKNOWN_ACTION")
        }
    }

    private suspend fun createSandbox(config: E2bConfig, args: Map<String, JsonElement>): ToolResult {
        val template = argString(args, "template") ?: config.template
        val timeout = argInt(args, "timeoutSec") ?: config.timeoutSec
        val created = client.createSandbox(config, template, timeout)
        val id = E2bClient.sandboxIdOf(created)
            ?: return ToolResult.Error("Create did not return a sandbox id", "CREATE_FAILED")
        settings.setE2bSandboxId(id)
        return ok(summarize(created))
    }

    /** Reuses the saved sandbox (resuming it when paused) or creates a new one. */
    private suspend fun ensureSandbox(config: E2bConfig, args: Map<String, JsonElement>): JsonObject {
        val id = resolveSandboxId(config, args)
        val existing = runCatching { client.getSandbox(config, id) }.getOrNull()
        return when {
            existing == null -> createAndReturn(config, args)
            existing.state() == "paused" -> {
                client.resumeSandbox(config, id, argInt(args, "timeoutSec") ?: config.timeoutSec)
                client.getSandbox(config, id)
            }
            else -> existing
        }
    }

    private suspend fun createAndReturn(config: E2bConfig, args: Map<String, JsonElement>): JsonObject {
        val template = argString(args, "template") ?: config.template
        val timeout = argInt(args, "timeoutSec") ?: config.timeoutSec
        val created = client.createSandbox(config, template, timeout)
        val newId = E2bClient.sandboxIdOf(created)
            ?: throw E2bApiException(500, "E2B did not return a sandbox id")
        settings.setE2bSandboxId(newId)
        return created
    }

    private suspend fun runCommand(args: Map<String, JsonElement>): ToolResult {
        val command = argString(args, "command") ?: return missing("command")
        val wrapped = if (argBool(args, "background")) {
            "nohup bash -lc ${shellQuote(command)} >/tmp/vyme-bg.log 2>&1 & echo \$!"
        } else {
            command
        }
        return exec(args, wrapped)
    }

    private suspend fun runCode(args: Map<String, JsonElement>): ToolResult {
        val code = argString(args, "code") ?: return missing("code")
        val language = (argString(args, "language") ?: "python").lowercase()
        val (ext, runner) = when (language) {
            "javascript", "js" -> ".mjs" to "node"
            "typescript", "ts" -> ".ts" to "npx --yes tsx"
            "bash", "sh", "shell" -> ".sh" to "bash"
            else -> ".py" to "python3"
        }
        val remote = "/tmp/vyme-run$ext"
        val encoded = Base64.getEncoder().encodeToString(code.toByteArray(Charsets.UTF_8))
        return exec(args, "printf %s ${shellQuote(encoded)} | base64 -d > $remote && $runner $remote")
    }

    private suspend fun install(args: Map<String, JsonElement>): ToolResult {
        val packages = argStringList(args, "packages")
        if (packages.isEmpty()) return missing("packages")
        val joined = packages.joinToString(" ") { shellQuote(it) }
        val command = when ((argString(args, "manager") ?: "pip").lowercase()) {
            "npm" -> "npm install -g $joined"
            "apt", "apt-get" -> "apt-get update && apt-get install -y $joined"
            else -> "pip install $joined"
        }
        return exec(args, command)
    }

    private suspend fun exec(args: Map<String, JsonElement>, command: String): ToolResult {
        val config = settings.getE2bConfig()
        val info = ensureSandbox(config, args)
        val sandboxId = E2bClient.sandboxIdOf(info) ?: resolveSandboxId(config, args)
        val token = E2bClient.accessTokenOf(info).orEmpty()
        val cwd = sandboxPath(argString(args, "cwd") ?: HOME)
        val timeoutSec = ((argInt(args, "timeoutMs") ?: 120_000).coerceIn(1_000, 600_000) / 1000)
        val result = client.runCommand(config, sandboxId, token, command, cwd, timeoutSec)
        return ok(buildJsonObject {
            put("ok", result.exitCode == 0)
            put("sandboxId", sandboxId)
            put("exitCode", result.exitCode)
            put("stdout", JsonPrimitive(clip(result.stdout, 6000)))
            put("stderr", JsonPrimitive(clip(result.stderr, 4000)))
        })
    }

    private suspend fun filesList(args: Map<String, JsonElement>): ToolResult {
        val path = sandboxPath(argString(args, "path") ?: HOME)
        return exec(args, "ls -la ${shellQuote(path)}")
    }

    private suspend fun filesRead(args: Map<String, JsonElement>): ToolResult {
        val path = sandboxPath(argString(args, "path") ?: return missing("path"))
        return exec(args, "cat ${shellQuote(path)}")
    }

    private suspend fun filesWrite(args: Map<String, JsonElement>): ToolResult {
        val items = mutableListOf<Pair<String, String>>()
        argString(args, "path")?.let { path ->
            val content = argString(args, "content") ?: return missing("content")
            items += sandboxPath(path) to content
        }
        (args["files"] as? JsonArray)?.forEach { item ->
            val obj = item as? JsonObject ?: return@forEach
            val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val content = obj["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
            items += sandboxPath(path) to content
        }
        if (items.isEmpty()) return missing("path")
        val script = items.joinToString("\n") { (path, content) ->
            val encoded = Base64.getEncoder().encodeToString(content.toByteArray(Charsets.UTF_8))
            "mkdir -p \$(dirname ${shellQuote(path)}) && printf %s ${shellQuote(encoded)} | base64 -d > ${shellQuote(path)}"
        }
        return exec(args, script)
    }

    private suspend fun filesExists(args: Map<String, JsonElement>): ToolResult {
        val path = sandboxPath(argString(args, "path") ?: return missing("path"))
        return exec(args, "test -e ${shellQuote(path)} && echo exists || echo missing")
    }

    private suspend fun killSandbox(config: E2bConfig, args: Map<String, JsonElement>): ToolResult {
        val id = resolveSandboxId(config, args)
        client.killSandbox(config, id)
        if (config.sandboxId == id) settings.setE2bSandboxId("")
        return lifecycleResult("kill", id)
    }

    private suspend fun pauseSandbox(config: E2bConfig, args: Map<String, JsonElement>): ToolResult {
        val id = resolveSandboxId(config, args)
        client.pauseSandbox(config, id)
        return lifecycleResult("pause", id)
    }

    private suspend fun resumeSandbox(config: E2bConfig, args: Map<String, JsonElement>): ToolResult {
        val id = resolveSandboxId(config, args)
        client.resumeSandbox(config, id, argInt(args, "timeoutSec") ?: config.timeoutSec)
        return lifecycleResult("resume", id)
    }

    private fun lifecycleResult(action: String, id: String): ToolResult = ok(buildJsonObject {
        put("ok", true)
        put("action", action)
        put("sandboxId", id)
    })

    private suspend fun listSandboxes(config: E2bConfig): ToolResult {
        val sandboxes = client.listSandboxes(config)
        return ok(buildJsonObject {
            put("count", sandboxes.size)
            put("sandboxes", buildJsonArray {
                sandboxes.forEach { item -> (item as? JsonObject)?.let { add(summarize(it)) } }
            })
        })
    }

    private fun summarize(obj: JsonObject): JsonObject = buildJsonObject {
        put("sandboxId", JsonPrimitive(E2bClient.sandboxIdOf(obj).orEmpty()))
        SUMMARY_FIELDS.forEach { key -> obj[key]?.let { value -> put(key, value) } }
        put("home", HOME)
    }

    private fun resolveSandboxId(config: E2bConfig, args: Map<String, JsonElement>): String =
        argString(args, "sandboxId")
            ?: config.sandboxId.takeIf { it.isNotBlank() }
            ?: throw E2bApiException(400, "No E2B sandbox yet. Run e2b_sandbox with action=create first.")

    companion object {
        private const val TAG = "E2bTool"
        const val HOME = "/home/user"
        private val SUMMARY_FIELDS = listOf(
            "state", "templateID", "templateId", "alias", "domain",
            "startedAt", "endAt", "expiresAt", "cpuCount", "memoryMB"
        )
        val ACTIONS = setOf(
            "create", "connect", "info", "list", "kill", "pause", "resume",
            "run_command", "run_code", "install", "list_processes", "kill_process",
            "files_list", "files_read", "files_write", "files_mkdir", "files_remove", "files_exists"
        )
        val READ_ONLY_ACTIONS = setOf("info", "list", "files_list", "files_read", "files_exists", "list_processes")

        fun cleanAction(value: String?): String? {
            val action = value?.trim()?.lowercase()?.replace('-', '_') ?: return null
            val aliases = mapOf(
                "exec" to "run_command",
                "execute" to "run_command",
                "shell" to "run_command",
                "bash" to "run_command",
                "cmd" to "run_command",
                "python" to "run_code",
                "node" to "run_code",
                "ls" to "files_list",
                "read" to "files_read",
                "write" to "files_write",
                "mkdir" to "files_mkdir",
                "rm" to "files_remove",
                "delete" to "kill",
                "destroy" to "kill",
                "suspend" to "pause"
            )
            val resolved = aliases[action] ?: action
            return resolved.takeIf { it in ACTIONS }
        }

        fun argString(args: Map<String, JsonElement>, key: String): String? =
            (args[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        fun argInt(args: Map<String, JsonElement>, key: String): Int? =
            (args[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()

        fun argBool(args: Map<String, JsonElement>, key: String): Boolean {
            val raw = (args[key] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: return false
            return raw == "true" || raw == "1"
        }

        fun argStringList(args: Map<String, JsonElement>, key: String): List<String> {
            val el = args[key] ?: return emptyList()
            return when (el) {
                is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                is JsonPrimitive -> el.contentOrNull?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
                else -> emptyList()
            }
        }

        fun sandboxPath(path: String): String {
            val trimmed = path.trim()
            if (trimmed.isEmpty() || trimmed == "~" || trimmed == ".") return HOME
            if (trimmed.startsWith("~/")) return HOME + trimmed.removePrefix("~")
            if (trimmed.startsWith("/")) return trimmed
            return "$HOME/$trimmed"
        }

        fun clip(text: String, max: Int): String =
            if (text.length <= max) text else text.take(max) + "\n…[truncated]"

        fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        fun ok(data: JsonObject): ToolResult = ToolResult.Success(data)

        fun missing(param: String): ToolResult =
            ToolResult.Error("Missing required parameter: $param", "MISSING_PARAM")
    }
}

private fun JsonObject.state(): String? = this["state"]?.jsonPrimitive?.contentOrNull
