package vyme.ai.agent.feature.agent.domain.permission

import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ToolCapability
import vyme.ai.agent.feature.agent.domain.tool.instabox.InstaboxTool
import vyme.ai.agent.feature.settings.data.repository.CommandAuthLevel
import vyme.ai.agent.feature.settings.data.repository.ToolSafetySettingsRepository
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tool authorization policy engine: Evaluate whether a tool call should be "automatically released/automatically rejected/asked" before the pop-up window is opened, and the user selects
 * "Always allow" and memorize the rules.
 *
 * Session mode ([vyme.ai.agent.feature.agent.domain.model.AgentMode]) and authorization level
 * ([CommandAuthLevel]) is decoupled and each performs its own duties (aligned with Claude Code's Build/Plan/Ask):
 * - ASK: Read-only Q&A sandbox, all write operations are hard rejected; AI is not allowed to switch planning mode on its own.
 * - PLAN (Plan): Read-only planning sandbox, all write operations are hard rejected; only enter the build after being approved by the plan review panel when exiting.
 * - BUILD (Build): complete tool set; authorization caliber **completely determined by settings** - press "Command Authorization Gear" to divert
 *   (Rule interception/autonomous execution/full permissions), there is no longer a mode-level "full release" switch (the responsibility of the original AUTO mode
 *   is assumed by the "Full Access" gear).
 *
 * Evaluation order (Bash, BUILD mode):
 *   0) Catastrophic rm protection: delete root directory/system key directory/workspace root directory, etc. → hard rejection (can be downgraded to one-time authorization with the elevate parameter);
 *   1) Shizuku high-risk tool: always pops up and cannot be memorized;
 *   2) It can be determined statically and each segment hits the built-in read-only whitelist (ls/git status, etc.) → automatically released;
 *   3) Press "Command Authorization Level" ([CommandAuthLevel]) to divert traffic:
 *      - Rule interception (default): Hit any enabled high-risk interception rule (see [HighRiskRuleMatcher]) → ASK manual confirmation;
 *        The command cannot be determined statically → scan the original text for destructive features (loose version [looksDestructiveLoose]),
 *        No destructive features ALLOW, with destructive features ASK; the rest → ALLOW;
 *      - Autonomous execution: Always ASK and mark [EvalResult.aiReviewable], and the workflow layer will first submit it to the "AI Command Reviewer" for review.
 *        Through direct release, reject/uncertain/failure fall back to manual pop-up window;
 *      - Full permissions: Direct ALLOW, only disaster protection in step 0 is retained (privileges can be escalated; "Disable Security Interception" is also turned off when it is turned on).
 *
 * The command no longer supports "Always Allow" memory: the old project/global ALLOW rules will take effect before the gear, which is equivalent to bypassing high-risk interception.
 * Non-shell tools (file reading/writing/editing, etc.) are matched according to the whole tool (pattern=`*`), and the memory of "Always allow this tool" is retained.
 * (This type of tool has no high-risk rules to match, and removing the memory will cause a pop-up window to appear every time you write a file).
 *
 * [SHIZUKU_TOOL] (Shizuku) is treated as high risk: all ASK and cannot be memorized; directly rejected in ASK/PLAN mode.
 * The "Disable Security Interception" switch takes effect in all modes: after turning it on, catastrophic rm protection and Shizuku step-by-step confirmation are turned off together.
 */
@Singleton
class ToolPermissionPolicyEngine @Inject constructor(
    private val rulesRepo: PermissionRulesRepository,
    private val toolSafetySettings: ToolSafetySettingsRepository,
    private val highRiskRulesRepo: HighRiskRulesRepository
) {
    private companion object {
        /** is a tool that carries shell commands with `command` parameters and performs command-level matching based on command prefixes. */
        val SHELL_TOOLS = setOf("Bash", SHIZUKU_TOOL)

        /** Shizuku tool: directly operate the host Android system as adb shell, and treat it as high risk (all pop-ups, no memory). */
        const val SHIZUKU_TOOL = "Shizuku"

        const val REASON_SHIZUKU =
            "Shizuku runs as adb shell on the host Android system. High-risk; single-use only, cannot be remembered"

        /**
         * The merged terminal session tool: Its `start` action carries shell commands and requires command-level prefix matching;
         * `send`/`read` Actions do not carry commands and are matched by the whole tool. Therefore, route by action in [evaluate].
         */
        const val TERMINAL_TOOL = "terminal"
        const val TERMINAL_SHELL_ACTION = "start"
        val NON_REMEMBERABLE_CAPABILITIES = setOf(
            ToolCapability.MODIFY_AGENT_CONFIG,
            ToolCapability.MODIFY_CONTAINER_ENV
        )

        /**
         * Merged sub-agent tool: read-only and message sending operations (read/list/send) are automatically released without pop-up windows;
         * Write operations (create/stop) are evaluated according to normal rules.
         */
        const val TASK_TOOL = "task"
        private val TASK_AUTO_ACTIONS = setOf("read", "list", "send")

        /**
         * Browser tool: navigate/click/fill/select/evaluate/dialog/back/forward/reload/newTab/closeTab/selectTab is a write operation (PLAN interception),
         * getText/getHtml/getBackbone/screenshot/console/wait/listTabs is read-only (PLAN release).
         */
        const val BROWSER_TOOL = "browser"
        private val BROWSER_READ_ONLY_ACTIONS = setOf("getText", "getHtml", "getBackbone", "screenshot", "console", "wait", "listTabs")

        const val LINUX_MACHINE_TOOL = "linux_machine"

        /**
         * Privilege escalation parameters: When the command is rejected due to built-in security protection (catastrophic rm),
         * can be set to true when calling and retry, downgrading hard rejection to one-time user authorization.
         */
        const val ELEVATE_ARG = "elevate"

        /** Expand target `~` inside the container (PRoot runs as root). */
        const val HOME_DIR = "/root"
        const val HOME_TOKEN = "\$HOME"
        const val HOME_BRACED = "\${HOME}"

        const val REASON_RM_ROOT = "Safety: high-risk delete blocked (root directory)"
        const val REASON_RM_RELATIVE = "Safety: high-risk delete blocked (global or relative-path wildcard)"
        const val REASON_RM_HOME = "Safety: high-risk delete blocked (home directory)"
        const val REASON_RM_WORKSPACE = "Safety: high-risk delete blocked (workspace root)"
        const val REASON_RM_TMP = "Safety: high-risk delete blocked (entire system temp directory)"
        const val REASON_RM_SYSTEM_DIR = "Safety: high-risk delete blocked (critical system directory)"

        const val REASON_PLAN_DENY =
            "Currently in PLAN mode. The sandbox blocks writes and system changes. Use only read-only tools to explore; do not modify files or run commands."

        const val REASON_ASK_DENY =
            "Currently in ASK mode. The sandbox blocks writes and system changes. Stay read-only; if changes are needed, ask the user to switch to Build or Plan mode."

        const val REASON_ASK_NO_PLAN_SWITCH =
            "Currently in ASK mode. The AI must not switch to Plan mode on its own. If planning is needed, the user should switch to Plan mode in the UI."

        /** Relative/wildcard deletion target (determined after normalization): Delete the current directory or any content as a whole. */
        val RELATIVE_WILDCARD_TARGETS = setOf("*", ".*", ".", "..", "../*", "../.*")

        /** Root-level wildcards (`/et*`, `/usr*`, etc.) may be expanded into protected system directories and intercepted directly. */
        val ROOT_LEVEL_GLOB = Regex("^/[^/*?]*[*?]")

        /** The deletion target of the workspace root directory (determined after normalization); the subdirectories of the workspace are not included in this list. */
        val WORKSPACE_ROOT_TARGETS = setOf("workspace", "workspace/*", "$HOME_DIR/workspace", "$HOME_DIR/workspace/*")

        /** Protected system key directory: hits itself or any of its sub-paths to intercept (`/tmp`, workspace subtrees are processed separately). */
        val PROTECTED_SYSTEM_DIRS = setOf(
            "/bin", "/boot", "/dev", "/etc", "/home", "/lib", "/lib64", "/lost+found",
            "/media", "/mnt", "/opt", "/proc", "/root", "/run", "/sbin", "/srv", "/sys", "/usr", "/var"
        )

        /** Suspected destructive program (only used for conservative interception when the command cannot be determined statically). */
        val DESTRUCTIVE_PROGRAM = Regex(
            "(^|[\\s;&|()`<>])(rm|dd|shred|truncate|mkfs(?:\\.[a-z0-9]+)?|wipefs|fdisk|sfdisk|parted|mkswap|blkdiscard)([\\s;&|()`<>]|$)"
        )
    }

    enum class Verdict { ALLOW, DENY, ASK }

    /**
     * @param verdict Evaluation conclusion.
     * @param rememberablePatterns When [verdict] is ASK, "always allow" the memorized pattern; empty means it cannot be remembered.
     *   (The command cannot be determined statically and can only be released once).
     * @param aiReviewable true means that the ASK comes from the "autonomous execution" gear, and the workflow layer should be submitted to the AI command reviewer for review first.
     *   Only fall back to manual pop-ups when review is rejected/indeterminate/failed.
     */
    data class EvalResult(
        val verdict: Verdict,
        val rememberablePatterns: List<String>,
        val denyReason: String? = null,
        val rememberDisabledReason: String? = null,
        /** Override the pop-up window title when using ASK; null means using the tool’s default title. */
        val askTitle: String? = null,
        val aiReviewable: Boolean = false
    )

    suspend fun evaluate(tool: AgentTool?, toolName: String, args: Map<String, JsonElement>, mode: vyme.ai.agent.feature.agent.domain.model.AgentMode): EvalResult {
        val capabilities = tool?.effectiveCapabilities(args).orEmpty()
        if (mode == vyme.ai.agent.feature.agent.domain.model.AgentMode.PLAN && isDangerousTool(toolName, args, capabilities)) {
            return EvalResult(Verdict.DENY, emptyList(), denyReason = REASON_PLAN_DENY)
        }

        if (mode == vyme.ai.agent.feature.agent.domain.model.AgentMode.ASK) {
            // ASK is a pure read-only question and answer mode: write operations are hard rejected like PLAN; at the same time, AI is prohibited from switching plan mode on its own.
            // Mode switching can only be completed by the user on the interface (planMode’s MODIFY_SESSION_STATE capability is not available
            // In the dangerous ability set of isDangerousTool, it needs to be intercepted separately, otherwise it will pop up and be executed).
            if (toolName == "planMode") {
                return EvalResult(Verdict.DENY, emptyList(), denyReason = REASON_ASK_NO_PLAN_SWITCH)
            }
            if (isDangerousTool(toolName, args, capabilities)) {
                return EvalResult(Verdict.DENY, emptyList(), denyReason = REASON_ASK_DENY)
            }
        }

        if (capabilities == setOf(ToolCapability.READ_AGENT_CONFIG)) {
            return EvalResult(Verdict.ALLOW, emptyList())
        }

        // task read-only action (read/list): direct and automatic release (no pop-up window).
        if (toolName == TASK_TOOL) {
            val action = (args["action"] as? JsonPrimitive)?.content?.trim()?.lowercase() ?: "create"
            if (action in TASK_AUTO_ACTIONS) return EvalResult(Verdict.ALLOW, emptyList())
        }

        val level = toolSafetySettings.getCommandAuthLevel()
        // "Disable security interception" takes effect in all modes (the original AUTO exclusive switch will be retired along with AUTO):
        // After turning it on, the catastrophic rm protection and Shizuku will be turned off after confirmation, and all commands will be allowed.
        val safetyDisabled = toolSafetySettings.isSafetyInterceptionDisabled()
        return if (isShellTool(toolName, args)) {
            // Only the "Rule Interception" gear requires high-risk rule sets; "Full Permission" no longer reads the security switch (see evaluateShell).
            val highRiskRules = if (level == CommandAuthLevel.RULE_BASED) highRiskRulesRepo.getRulesOnce() else emptyList()
            evaluateShell(
                args,
                forceAsk = toolName == SHIZUKU_TOOL,
                level = level,
                highRiskRules = highRiskRules,
                safetyDisabled = safetyDisabled
            )
        } else {
            evaluateGeneric(toolName, capabilities, level)
        }
    }

    private fun isDangerousTool(toolName: String, args: Map<String, JsonElement>, capabilities: Set<ToolCapability>): Boolean {
        val dangerousCapabilities = setOf(
            ToolCapability.WRITE_WORKSPACE,
            ToolCapability.EXECUTE_COMMANDS,
            ToolCapability.NETWORK_WRITE,
            ToolCapability.MODIFY_AGENT_CONFIG,
            ToolCapability.MODIFY_CONTAINER_ENV,
            ToolCapability.EXTERNAL_TOOL
        )
        if (capabilities.any { it in dangerousCapabilities }) return true

        // Read-only exploration tools are always safe in PLAN mode
        val safePlanModeTools = setOf("list", "search")
        if (toolName in safePlanModeTools) return false

        val dangerousTools = setOf(
            "writeFile",
            "editFile",
            "Bash"
        )
        if (toolName in dangerousTools) return true
        if (toolName == TERMINAL_TOOL) {
            val action = (args["action"] as? JsonPrimitive)?.content?.trim()?.lowercase()
            return action != "read"
        }
        if (toolName == BROWSER_TOOL) {
            val action = (args["action"] as? JsonPrimitive)?.content?.trim()
            return action !in BROWSER_READ_ONLY_ACTIONS
        }
        if (toolName == LINUX_MACHINE_TOOL) {
            val action = InstaboxTool.cleanAction((args["action"] as? JsonPrimitive)?.content)
            return action !in InstaboxTool.READ_ONLY_ACTIONS
        }
        return false
    }

    /** Whether to match by shell command prefix: tools in [SHELL_TOOLS], or start/send actions of terminal tools. */
    private fun isShellTool(toolName: String, args: Map<String, JsonElement>): Boolean {
        if (toolName in SHELL_TOOLS) return true
        if (toolName == TERMINAL_TOOL) {
            val action = (args["action"] as? JsonPrimitive)?.content?.trim()?.lowercase()
            return action == TERMINAL_SHELL_ACTION || action == "send"
        }
        return false
    }

    /** Whether the call carries the privilege escalation parameter (`elevate: true`). */
    private fun isElevationRequested(args: Map<String, JsonElement>): Boolean =
        (args[ELEVATE_ARG] as? JsonPrimitive)?.content?.trim()?.lowercase() == "true"

    /**
     * Destructive determination (used for diversion of "non-static analysis" commands). I would rather ask more questions than put them in the wrong place - but I can't
     * Judge all read-only troubleshooting commands as corrupt. Only recognized here:
     * 1) [DESTRUCTIVE_PROGRAM] hit (rm/dd/mkfs…, regular boundary contains `()` and backtick,
     *    covers `$(rm -rf x)` such damage hidden inside command substitution);
     * 2) `find … -delete`；
     * 3) Overwrite redirection `> Target`——The target is not /dev/null, not fd copy (2>&1),
     *    and not `>>` append.
     *
     * History: I used the strict version of "containing `>` means destruction", and almost all AI troubleshooting commands were `2>/dev/null`.
     * A large number of commands unrelated to deletion were misjudged as destruction (the two gears of RULE_BASED and AUTO have been revised to loose versions),
     * The strict version implementation has been deleted, only this function is retained.
     */
    private fun looksDestructiveLoose(command: String): Boolean =
        command.contains("-delete") ||
            DESTRUCTIVE_PROGRAM.containsMatchIn(command) ||
            hasOverwriteRedirect(command)

    /** Whether there is overwrite redirection (`> file`). `>>` additions, `2>/dev/null`, `2>&1`, and `<<<` do not count. */
    private fun hasOverwriteRedirect(command: String): Boolean {
        var i = 0
        val n = command.length
        while (i < n) {
            if (command[i] == '>') {
                val double = i + 1 < n && command[i + 1] == '>'
                // The > in herestring (<<<) does not count as a redirect
                if (i > 0 && command[i - 1] == '<') { i++; continue }
                if (!double) {
                    val rest = command.substring(i + 1).trimStart()
                    // Empty target / fd copy (&1) / discard output (/dev/null) are harmless
                    if (rest.isNotEmpty() && !rest.startsWith("&") && !rest.startsWith("/dev/null")) {
                        return true
                    }
                }
                i += if (double) 2 else 1
            } else {
                i++
            }
        }
        return false
    }

    /**
     * Ruling for catastrophic deletion: Downgrade to one-time user authorization (ASK) when carrying privilege escalation parameters, otherwise hard deny (DENY)
     * and prompts in the reason that you can try again with higher authority. AUTO and non-AUTO modes are shared. The privilege escalation only takes effect for this call and cannot be remembered.
     */
    private fun elevationOrDeny(catastrophicReason: String, args: Map<String, JsonElement>): EvalResult =
        if (isElevationRequested(args)) {
            EvalResult(
                verdict = Verdict.ASK,
                rememberablePatterns = emptyList(),
                askTitle = "Confirm elevated high-risk operation",
                rememberDisabledReason = "Command hit built-in safety. Elevation is single-use only and cannot be remembered"
            )
        } else {
            EvalResult(
                Verdict.DENY,
                emptyList(),
                denyReason = "$catastrophicReason. If you truly need this, retry with `$ELEVATE_ARG: true` so the system can ask the user to authorize."
            )
        }

    /** Change the "Always Allow" option to the ALLOW rule (deliver duplicates to the warehouse). */
    suspend fun remember(toolName: String, patterns: List<String>, scope: PermissionScope) {
        patterns.distinct().forEach { pattern ->
            rulesRepo.add(scope, PermissionRule(toolName, pattern, PermissionDecision.ALLOW))
        }
    }

    /**
     * Ruling for non-shell tools (file reading/writing/editing, etc.).
     *
     * The authorization standards of command tools have been unified to three levels + high-risk rules, and the old "project/global" memory rules are no longer involved;
     * However, the "Always Allow" memory is still retained for non-command tools - such tools have no high-risk rules to match.
     * If the memory is removed, a pop-up window will pop up every time you write a file and it cannot be used normally.
     */
    private suspend fun evaluateGeneric(
        toolName: String,
        capabilities: Set<ToolCapability>,
        level: CommandAuthLevel
    ): EvalResult {
        if (capabilities.any { it in NON_REMEMBERABLE_CAPABILITIES }) {
            return EvalResult(
                Verdict.ASK,
                rememberablePatterns = emptyList(),
                rememberDisabledReason = "This tool changes Agent config, the container environment, or calls external dynamic tools. Single-use only to reduce accidental grants"
            )
        }
        // Full permission: both command and non-command tools are allowed.
        if (level == CommandAuthLevel.FULL_ACCESS) {
            return EvalResult(Verdict.ALLOW, emptyList())
        }
        // All memorized tools ALLOW ("Always allow this tool") → Directly release.
        val rules = rulesRepo.loadEffectiveForCurrentProject()
        if (rules.any { it.toolName == toolName && it.decision == PermissionDecision.ALLOW && it.pattern == PermissionRule.WHOLE_TOOL }) {
            return EvalResult(Verdict.ALLOW, emptyList())
        }
        return EvalResult(Verdict.ASK, listOf(PermissionRule.WHOLE_TOOL))
    }

    private fun checkCatastrophicRm(segments: List<List<String>>): String? {
        for (seg in segments) {
            val rmInfo = ShellCommandParser.parseRmInfo(seg)
            if (!rmInfo.isRm) continue
            for (rawPath in rmInfo.targetPaths) {
                catastrophicReasonFor(rawPath)?.let { return it }
            }
        }
        return null
    }

    /** Ruling for single deletion target: If the protected range is hit, the corresponding reason is returned, otherwise null. */
    private fun catastrophicReasonFor(rawPath: String): String? {
        val raw = rawPath.trim()
        if (raw.isEmpty()) return null
        val path = normalizePath(raw)
        return when {
            path == "/" || path == "/*" -> REASON_RM_ROOT
            path in RELATIVE_WILDCARD_TARGETS -> REASON_RM_RELATIVE
            ROOT_LEVEL_GLOB.matches(path) -> REASON_RM_SYSTEM_DIR
            path == HOME_DIR || path == "$HOME_DIR/*" -> REASON_RM_HOME
            path in WORKSPACE_ROOT_TARGETS -> REASON_RM_WORKSPACE
            // Workspace subdirectories (build products, etc.) are normal operations and should be released before system directory determination.
            path.startsWith("$HOME_DIR/workspace/") || path.startsWith("workspace/") -> null
            path == "/tmp" || path == "/tmp/*" -> REASON_RM_TMP
            PROTECTED_SYSTEM_DIRS.any { path == it || path.startsWith("$it/") } -> REASON_RM_SYSTEM_DIR
            else -> null
        }
    }

    /**
     * Lexical path normalization: expand the beginning `~` / `$HOME` / `${HOME}` into the container home directory, fold and repeat `/`,
     * Parses `.` and `..`. Pure string processing does not access the file system, so it cannot cover paths such as `$(...)` that are known only at runtime.
     */
    private fun normalizePath(raw: String): String {
        val expanded = when {
            raw == "~" -> HOME_DIR
            raw.startsWith("~/") -> HOME_DIR + raw.drop(1)
            raw == HOME_TOKEN || raw == HOME_BRACED -> HOME_DIR
            raw.startsWith("$HOME_TOKEN/") -> HOME_DIR + raw.drop(HOME_TOKEN.length)
            raw.startsWith("$HOME_BRACED/") -> HOME_DIR + raw.drop(HOME_BRACED.length)
            else -> raw
        }
        val absolute = expanded.startsWith("/")
        val parts = ArrayDeque<String>()
        for (part in expanded.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty() && parts.last() != "..") parts.removeLast() else if (!absolute) parts.addLast("..")
                else -> parts.addLast(part)
            }
        }
        val joined = parts.joinToString("/")
        return when {
            absolute -> "/$joined"
            joined.isEmpty() -> "."
            else -> joined
        }
    }

    private fun evaluateShell(
        args: Map<String, JsonElement>,
        forceAsk: Boolean = false,
        level: CommandAuthLevel,
        highRiskRules: List<HighRiskRule>,
        safetyDisabled: Boolean = false
    ): EvalResult {
        val command = ((args["command"] ?: args["input"]) as? JsonPrimitive)?.content
            ?: return EvalResult(Verdict.ASK, emptyList())

        val analysis = ShellCommandParser.analyze(command)

        // 0) rm High-risk operation protection: Direct deletion of the system root directory, workspace root directory or system key directory is prohibited.
        //    When carrying privilege escalation parameters, it is downgraded to one-time user authorization. Common to all gears;
        //    Skip when "Disable Security Interception" is turned on (originally AUTO exclusive switch, now effective in all modes).
        if (!safetyDisabled) {
            val catastrophicReason = checkCatastrophicRm(analysis.segments)
            if (catastrophicReason != null) {
                return elevationOrDeny(catastrophicReason, args)
            }
        }

        // 1) Shizuku high-risk tool: Regardless of the built-in whitelist, it will always pop up and cannot be memorized (except when security interception is turned off).
        if (forceAsk && !safetyDisabled) {
            return EvalResult(Verdict.ASK, emptyList(), rememberDisabledReason = REASON_SHIZUKU)
        }

        // 2) It can be determined statically and each segment hits the built-in read-only whitelist (ls/git status, etc.) → automatically released.
        //    must be determined: the segment header of a command replacement attack such as `cat $(rm -rf /)` is still cat and cannot be allowed based on the whitelist.
        if (analysis.analyzable && analysis.segments.isNotEmpty() &&
            analysis.segments.all { BuiltInSafeCommands.isSafe(it) }
        ) {
            return EvalResult(Verdict.ALLOW, emptyList())
        }

        // 3) Gear split.
        //    Note: The old "Project/Global" memory rules (ALLOW/DENY) have been completely offline - it will take effect before the gear.
        //    is equivalent to bypassing the high-risk interception rules; now the authorized caliber is determined by the third gear + high-risk rules.
        return when (level) {
            // Full permission: Disaster protection (checkCatastrophicRm in step 0) is always allowed.
            // Previously, there was a "cannot be statically determined and suspected of being destructive → stop once" policy, but it was based on
            // Strict judgment of "Containing `>` means destruction": As long as any `>` appears in the command, it will hit.
            // `2>/dev/null` This writing method of discarding output also counts. AI troubleshooting commands are almost the same
            // `$()`/`2>/dev/null`, as a result, a large number of commands unrelated to deletion were hard rejected.
            // (elevationOrDeny has no pop-up window and fails directly), which is semantically contradictory to "full permission".
            // Since the user has selected this gear, it will be executed according to its literal meaning.
            CommandAuthLevel.FULL_ACCESS -> EvalResult(Verdict.ALLOW, emptyList())

            // Rule interception: hits high-risk rules → manual confirmation; cannot be determined statically → destroys feature scanning; the rest are automatically released.
            CommandAuthLevel.RULE_BASED -> {
                HighRiskRuleMatcher.matchAny(highRiskRules, command)?.let { hit ->
                    return askWithRememberable(
                        analysis,
                        askTitle = "High-risk rule: ${hit.description.ifBlank { hit.pattern }}"
                    )
                }
                if (!analysis.analyzable) {
                    // cannot be determined statically (command substitution/subshell/loop, etc.). All pop-up windows have appeared before - AI troubleshooting category
                    // The command is full of $() and backticks. The actual test items hit the bottom branch, but the high-risk rules are not used at all.
                    // has been triggered, and the authorization pop-up window is just like harassment. Instead, scan the **original text** for damage characteristics:
                    // DESTRUCTIVE_PROGRAM regular boundary characters include `()` and backtick, which can cover $()
                    // Internal; overwriting redirection (> file) is judged individually (2>/dev/null, >>, 2>&1 are harmless).
                    // No destructive characteristics → Release; Yes → Manual confirmation.
                    if (looksDestructiveLoose(command)) {
                        return askWithRememberable(
                            analysis,
                            askTitle = "Command uses complex construction (substitution/subshell) and looks destructive; needs confirmation"
                        )
                    }
                    return EvalResult(Verdict.ALLOW, emptyList())
                }
                EvalResult(Verdict.ALLOW, emptyList())
            }

            // Autonomous execution: Unified transfer to the AI ​​command reviewer (workflow layer processing). If the review fails, manual processing will be returned.
            CommandAuthLevel.AUTONOMOUS -> askWithRememberable(analysis, aiReviewable = true)
        }
    }

    /**
     * Construct command class ASK ruling. The command's "Always Allow" memory is offline - it will fall into Project/Global Rules,
     * Before the block and high-risk interception rules take effect, it is equivalent to bypassing the authorized block; the command only supports single release.
     */
    private fun askWithRememberable(
        analysis: ShellCommandParser.Analysis,
        askTitle: String? = null,
        aiReviewable: Boolean = false
    ): EvalResult {
        val hasRmUnrememberable = analysis.segments.any { seg ->
            val rmInfo = ShellCommandParser.parseRmInfo(seg)
            rmInfo.isRm && (rmInfo.targetPaths.isEmpty() || rmInfo.isRecursive || rmInfo.isWildcard)
        }
        val reason = if (hasRmUnrememberable) {
            "High-risk delete (recursive/wildcard/forced bulk). Cannot be remembered; single-use only"
        } else {
            "Command auth is managed by auth level + high-risk rules. Single-use only"
        }
        return EvalResult(
            verdict = Verdict.ASK,
            rememberablePatterns = emptyList(),
            rememberDisabledReason = reason,
            askTitle = askTitle,
            aiReviewable = aiReviewable
        )
    }
}
