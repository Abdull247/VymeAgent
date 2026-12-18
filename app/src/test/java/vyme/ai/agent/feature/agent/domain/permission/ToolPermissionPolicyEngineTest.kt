package vyme.ai.agent.feature.agent.domain.permission

import vyme.ai.agent.feature.agent.domain.model.AgentMode
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ToolCapability
import vyme.ai.agent.feature.settings.data.repository.CommandAuthLevel
import vyme.ai.agent.feature.settings.data.repository.ToolSafetySettingsRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Branch coverage for tool authorization policy engine. Rule loading is injected through mock, focusing on [ToolPermissionPolicyEngine.evaluate] The judgment logic of
 * : PLAN/ASK mode special judgment, full permission block, DENY priority, whitelist/memory rules, rm high-risk deletion protection and non-memorable downgrade.
 * The parsing details of the underlying [ShellCommandParser] / [BuiltInSafeCommands] are covered by their respective independent tests and will not be repeated here.
 */
class ToolPermissionPolicyEngineTest {

    /**
     * Construction policy engine: Authorization rules and gears are injected through mocks; high-risk rules use real default sets by default (close to production behavior),
     * The gear defaults to [CommandAuthLevel.RULE_BASED] (consistent with the warehouse default value) and can be overridden by use case.
     */
    private fun engine(
        vararg rules: PermissionRule,
        safetyDisabled: Boolean = false,
        level: CommandAuthLevel = CommandAuthLevel.RULE_BASED,
        highRiskRules: List<HighRiskRule> = HighRiskRulePresets.RULES
    ): ToolPermissionPolicyEngine {
        val repo = mockk<PermissionRulesRepository>(relaxed = true)
        coEvery { repo.loadEffectiveForCurrentProject() } returns rules.toList()
        val safety = mockk<ToolSafetySettingsRepository>(relaxed = true)
        coEvery { safety.isSafetyInterceptionDisabled() } returns safetyDisabled
        coEvery { safety.getCommandAuthLevel() } returns level
        val highRiskRepo = mockk<HighRiskRulesRepository>(relaxed = true)
        coEvery { highRiskRepo.getRulesOnce() } returns highRiskRules
        return ToolPermissionPolicyEngine(repo, safety, highRiskRepo)
    }

    private fun tool(vararg caps: ToolCapability): AgentTool {
        val t = mockk<AgentTool>(relaxed = true)
        every { t.capabilities } returns caps.toSet()
        every { t.effectiveCapabilities(any()) } returns caps.toSet()
        return t
    }

    private fun bash(command: String) = mapOf("command" to JsonPrimitive(command))

    private fun terminal(action: String) = mapOf("action" to JsonPrimitive(action))

    // ── PLAN mode: writing/execution tools are all rejected ────────────────────────────

    @Test
    fun planMode_deniesWorkspaceWriteTool() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.WRITE_WORKSPACE), "writeFile", emptyMap(), AgentMode.PLAN)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
        assertNotNull(r.denyReason)
    }

    @Test
    fun planMode_deniesBash() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("ls -la"), AgentMode.PLAN)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }

    @Test
    fun planMode_deniesTerminalStart() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "terminal", terminal("start"), AgentMode.PLAN)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }

    @Test
    fun planMode_allowsReadOnlyExplorerTool() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.READ_WORKSPACE), "list", emptyMap(), AgentMode.PLAN)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
    }

    @Test
    fun planMode_allowsTerminalRead() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.READ_WORKSPACE), "terminal", terminal("read"), AgentMode.PLAN)
        // When there are no rules, press ASK (memorable) instead of DENY
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
    }

    // ── Full permissions: direct release but retain catastrophic rm protection ────────────────────
    // (The "full permission" semantics of the original AUTO session mode are assumed by the "full permission" gear, and AUTO has been retired)

    @Test
    fun fullAccessLevel_allowsAnyTool() = runTest {
        val e = engine(level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(tool(ToolCapability.WRITE_WORKSPACE), "writeFile", emptyMap(), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun fullAccessLevel_allowsBash() = runTest {
        val e = engine(level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("ls -la"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun fullAccessLevel_stillBlocksCatastrophicRm() = runTest {
        val e = engine(level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf /"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
        assertTrue(r.denyReason?.startsWith("Safety: high-risk delete blocked (root directory)") == true)
    }

    @Test
    fun fullAccessLevel_stillBlocksWorkspaceRm() = runTest {
        val e = engine(level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf ~/workspace/*"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }

    @Test
    fun disabledSafety_allModes_allowsCatastrophicRm() = runTest {
        // "Disable Security Interception" now takes effect in all modes (the original AUTO exclusive switch will be retired along with AUTO)
        val e = engine(safetyDisabled = true, level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf /"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    // ── ASK mode: Hard rejection of write operations, and prohibiting AI from switching into PLAN on its own ─────────────

    @Test
    fun askMode_deniesWriteTool() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.WRITE_WORKSPACE), "writeFile", emptyMap(), AgentMode.ASK)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }

    @Test
    fun askMode_deniesBash() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("ls -la"), AgentMode.ASK)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }

    @Test
    fun askMode_deniesPlanModeSwitch() = runTest {
        // The ability of planMode is not in the dangerous ability set and must be intercepted separately, otherwise it will pop up and be executed.
        val e = engine()
        val r = e.evaluate(
            tool(ToolCapability.MODIFY_SESSION_STATE),
            "planMode",
            mapOf("action" to JsonPrimitive("enter")),
            AgentMode.ASK
        )
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }

    @Test
    fun askMode_allowsReadOnlyTool() = runTest {
        val e = engine(
            PermissionRule("list", PermissionRule.WHOLE_TOOL, PermissionDecision.ALLOW)
        )
        val r = e.evaluate(tool(ToolCapability.READ_WORKSPACE), "list", emptyMap(), AgentMode.ASK)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun planMode_deniesLinuxMachineWrite() = runTest {
        val e = engine()
        val r = e.evaluate(
            tool(ToolCapability.EXECUTE_COMMANDS, ToolCapability.NETWORK_WRITE, ToolCapability.EXTERNAL_TOOL),
            "linux_machine",
            mapOf("action" to JsonPrimitive("run_command")),
            AgentMode.PLAN
        )
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }

    @Test
    fun planMode_allowsLinuxMachineRead() = runTest {
        val e = engine()
        val r = e.evaluate(
            tool(ToolCapability.NETWORK_READ),
            "linux_machine",
            mapOf("action" to JsonPrimitive("info")),
            AgentMode.PLAN
        )
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
    }

    @Test
    fun askMode_deniesLinuxMachineWrite() = runTest {
        val e = engine()
        val r = e.evaluate(
            tool(ToolCapability.EXECUTE_COMMANDS, ToolCapability.NETWORK_WRITE, ToolCapability.EXTERNAL_TOOL),
            "linux_machine",
            mapOf("action" to JsonPrimitive("files_write")),
            AgentMode.ASK
        )
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }

    @Test
    fun askMode_allowsLinuxMachineRead() = runTest {
        val e = engine()
        val r = e.evaluate(
            tool(ToolCapability.NETWORK_READ),
            "linux_machine",
            mapOf("action" to JsonPrimitive("files_list")),
            AgentMode.ASK
        )
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
    }

    // ── Read-only Agent configuration automatic release ────────────────────────────────────

    @Test
    fun readAgentConfig_capabilityAutoAllow() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.READ_AGENT_CONFIG), "customTool", emptyMap(), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    // ── task read-only action is released, whole DENY is still in effect ──────────────────────── The read-only action of

    @Test
    fun taskReadAction_allowsWithoutRules() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXTERNAL_TOOL), "task", terminal("read"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun taskReadAction_alwaysAllowed() = runTest {
        // task goes through the quick release branch of evaluate, which matches the rule earlier than the gear position. The rule does not affect the result.
        val e = engine(
            PermissionRule("task", PermissionRule.WHOLE_TOOL, PermissionDecision.DENY)
        )
        val r = e.evaluate(tool(ToolCapability.EXTERNAL_TOOL), "task", terminal("read"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    // ── Memory rules are offline: shell authorization is only determined by "gear + high-risk rules" ──────────

    @Test
    fun shellDenyRuleIgnored_authLevelDecides() = runTest {
        // ALLOW/DENY memory rules of command tools have been offline as a whole (will take effect before the gear position, bypassing high-risk interception).
        // ls hits the built-in read-only whitelist → released, DENY rules are not involved.
        val e = engine(
            PermissionRule("Bash", "ls", PermissionDecision.DENY)
        )
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("ls -la"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    // ── Cannot be determined statically: if there are no damage characteristics, it will be released ─────────────────────────────

    @Test
    fun unanalyzableBenignCommand_allowed() = runTest {
        // Command substitution invalidates the static judgment, but no hits are found when scanning the original text for destructive features → release (AI troubleshooting commands often contain $())
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("echo $(whoami)"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    // ── Built-in security whitelist for automatic release ──────────────────────────────────────

    @Test
    fun safeCommand_autoAllowed() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("ls -la"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun mixOfSafeAndNonHighRisk_allowed() = runTest {
        // High-risk rules only cover recursive/wildcard/batch deletion, and bare `rm x` misses; the entire command can be statically determined → released.
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("ls -la && rm x"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    // ── Memorized ALLOW rules ─────────────────────────────────────────

    @Test
    fun rememberedPrefix_allows() = runTest {
        val e = engine(
            PermissionRule("Bash", "git pull", PermissionDecision.ALLOW)
        )
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("git pull origin main"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun rememberedPrefix_doesNotMatchOtherSubcommand() = runTest {
        // "Rule interception" gear semantics: git clone misses high-risk rules and can be statically determined → directly released (no further questioning);
        // It also verified that the "git pull" memory rule will not mistakenly allow other git subcommands and then be blocked by high-risk rules.
        val e = engine(
            PermissionRule("Bash", "git pull", PermissionDecision.ALLOW)
        )
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("git clone https://x"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    // ── rm Fine verification: No target / recursive / wildcard rules shall not be allowed ───────────────

    @Test
    fun bareRmRuleIgnored_nonRecursiveRmAllowed() = runTest {
        val e = engine(
            PermissionRule("Bash", "rm", PermissionDecision.ALLOW)
        )
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm file.txt"), AgentMode.BUILD)
        // Rules are not involved; `rm file.txt` Non-recursive/no wildcard, high-risk rules are missed → Release
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun nonRecursiveRmRule_doesNotAllowRecursiveRm() = runTest {
        val e = engine(
            PermissionRule("Bash", "rm file.txt", PermissionDecision.ALLOW)
        )
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf /some/dir"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.rememberablePatterns.isEmpty()) // Recursive deletion cannot be remembered
        assertNotNull(r.rememberDisabledReason)
    }

    @Test
    fun recursiveRmRuleIgnored_stillAsks() = runTest {
        // ALLOW memory rules have been offline, recursively delete high-risk rules → manual confirmation and cannot be memorized
        val e = engine(
            PermissionRule("Bash", "rm -rf /tmp/build", PermissionDecision.ALLOW)
        )
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf /tmp/build"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.rememberablePatterns.isEmpty())
        assertNotNull(r.rememberDisabledReason)
    }

    // ── Catastrophic rm protection also takes effect in BUILD mode ────────────────────────

    @Test
    fun catastrophicRm_deniedEvenWithAllowRule() = runTest {
        val e = engine(
            PermissionRule("Bash", "rm -rf", PermissionDecision.ALLOW)
        )
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf /"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }

    @Test
    fun systemDirRm_denied() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf /etc"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }

    // ── Elevate privileges: carry elevate to downgrade hard rejection to one-time authorization ───────────────────

    @Test
    fun catastrophicRm_elevate_asksUser() = runTest {
        val e = engine()
        val r = e.evaluate(
            tool(ToolCapability.EXECUTE_COMMANDS),
            "Bash",
            mapOf("command" to JsonPrimitive("rm -rf /"), "elevate" to JsonPrimitive(true)),
            AgentMode.BUILD
        )
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.rememberablePatterns.isEmpty())
        assertNotNull(r.askTitle)
    }

    @Test
    fun catastrophicRm_denyReasonHintsElevate() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf /"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
        assertTrue(r.denyReason?.contains("elevate") == true)
    }

    @Test
    fun catastrophicRm_fullAccessLevel_elevate_asksUser() = runTest {
        val e = engine(level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(
            tool(ToolCapability.EXECUTE_COMMANDS),
            "Bash",
            mapOf("command" to JsonPrimitive("rm -rf /"), "elevate" to JsonPrimitive(true)),
            AgentMode.BUILD
        )
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
    }

    // ── Path normalization: multiple equivalent writing methods need to be intercepted, and the workspace subdirectory is allowed ─────────────

    private suspend fun denied(command: String): Boolean =
        engine().evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash(command), AgentMode.BUILD).verdict ==
            ToolPermissionPolicyEngine.Verdict.DENY

    @Test
    fun abnormalPathSpellings_denied() = runTest {
        assertTrue(denied("rm -rf //etc"))
        assertTrue(denied("rm -rf /./etc"))
        assertTrue(denied("rm -rf /etc/../etc"))
        assertTrue(denied("rm -rf /tmp/../etc"))
        assertTrue(denied("rm -rf /foo/../"))
        assertTrue(denied("rm -rf \$HOME"))
        assertTrue(denied("rm -rf \${HOME}/foo"))
        assertTrue(denied("rm -rf /et*"))
        assertTrue(denied("rm -rf /usr*"))
        assertTrue(denied("rm -rf /srv"))
        assertTrue(denied("rm -rf /mnt"))
    }

    @Test
    fun workspaceSubdir_allowed() = runTest {
        assertTrue(!denied("rm -rf ~/workspace/build"))
        assertTrue(!denied("rm -rf ~/workspace/app/src"))
        assertTrue(!denied("rm -rf /tmp/build"))
    }

    @Test
    fun workspaceRoot_stillDenied() = runTest {
        assertTrue(denied("rm -rf ~/workspace"))
        assertTrue(denied("rm -rf ~/workspace/*"))
        assertTrue(denied("rm -rf ~/workspace/.."))
    }

    // ── Full permission level: Commands that cannot be determined statically are released literally ─────────────────────

    @Test
    fun fullAccess_unanalyzableBenign_allowed() = runTest {
        val e = engine(level = CommandAuthLevel.FULL_ACCESS)
        assertEquals(
            ToolPermissionPolicyEngine.Verdict.ALLOW,
            e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("echo \$(date)"), AgentMode.BUILD).verdict
        )
    }

    @Test
    fun fullAccess_unanalyzableBenignWithStderrRedirect_allowed() = runTest {
        // Return (10-18 real machine reproduction): The original AUTO branch used the strict judgment of "containing `>` means it is destroyed", but
        // ShellCommandParser determines `> /dev/null` as not statically determined - the two conditions are superimposed, The read-only troubleshooting command (getprop/pidof/cat /proc/...) of strip `> /dev/null` of
        // was
        // Hard rejection. It has now been unified into a loose judgment (only find -delete / destructive program / overwrite redirection),
        // And "full permissions" are released literally, and there is no longer a second cover to intercept.
        val e = engine(level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(
            tool(ToolCapability.EXECUTE_COMMANDS),
            "Bash",
            bash("id; getprop ro.product.cpu.abi; getenforce 2>/dev/null; cat /proc/sys/kernel/perf_event_paranoid 2>/dev/null; echo \"--- dfm proc ---\"; pidof com.tencent.tmgp.dfm 2>/dev/null || echo \"not running\"; echo \"--- dfm installed ---\"; ls /data/app/ | grep -i tmgp.dfm"),
            AgentMode.BUILD
        )
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun ruleBased_unanalyzableDestructiveInSubstitution_stillAsks() = runTest {
        // The security boundary is not relaxed due to false positive fixes: find -delete hidden in command substitution still requires manual confirmation in the "Rule Interception" gear.
        val e = engine()
        val r = e.evaluate(
            tool(ToolCapability.EXECUTE_COMMANDS),
            "Bash",
            bash("echo \$(find /data -name '*.tmp' -delete)"),
            AgentMode.BUILD
        )
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.rememberablePatterns.isEmpty())
    }

    @Test
    fun safetyDisabled_unanalyzable_allowed() = runTest {
        val e = engine(safetyDisabled = true, level = CommandAuthLevel.FULL_ACCESS)
        assertEquals(
            ToolPermissionPolicyEngine.Verdict.ALLOW,
            e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("cat > /etc/passwd"), AgentMode.BUILD).verdict
        )
    }

    // ── Shizuku high-risk tools: all pop-ups, cannot be memorized, and full permissions are not exempt ─────────

    private fun shizuku(command: String) = mapOf("command" to JsonPrimitive(command))

    @Test
    fun shizuku_buildMode_asksWithoutRememberable() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Shizuku", shizuku("pm list packages"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.rememberablePatterns.isEmpty())
        assertNotNull(r.rememberDisabledReason)
    }

    @Test
    fun shizuku_safeCommandStillAsks() = runTest {
        val e = engine()
        // The built-in security whitelist (ls) is not applicable to Shizuku, and a pop-up window is still required.
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Shizuku", shizuku("ls -la /sdcard"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.rememberablePatterns.isEmpty())
    }

    @Test
    fun shizuku_rememberedAllowRuleIgnored() = runTest {
        val e = engine(PermissionRule("Shizuku", "pm", PermissionDecision.ALLOW))
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Shizuku", shizuku("pm list packages"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.rememberablePatterns.isEmpty())
    }

    @Test
    fun shizuku_denyRuleStillAsks() = runTest {
        // Shizuku always uses the forceAsk branch (pop-up window and cannot be memorized), DENY rules are not involved → the result is ASK
        val e = engine(PermissionRule("Shizuku", "pm", PermissionDecision.DENY))
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Shizuku", shizuku("pm list packages"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.rememberablePatterns.isEmpty())
    }

    @Test
    fun shizuku_fullAccess_asks() = runTest {
        // Full permission is not exempted Shizuku confirms one by one
        val e = engine(level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Shizuku", shizuku("pm list packages"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.rememberablePatterns.isEmpty())
        assertNotNull(r.rememberDisabledReason)
    }

    @Test
    fun shizuku_safetyDisabled_allows() = runTest {
        // "Disable security interception" takes effect in all modes and gears: Shizuku no longer confirms one by one.
        val e = engine(safetyDisabled = true, level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Shizuku", shizuku("pm list packages"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun shizuku_planMode_denied() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Shizuku", shizuku("pm list packages"), AgentMode.PLAN)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }

    // ── Non-shell tools ───────────────────────────────────────────

    @Test
    fun genericTool_wholeRuleAllows() = runTest {
        val e = engine(
            PermissionRule("writeFile", PermissionRule.WHOLE_TOOL, PermissionDecision.ALLOW)
        )
        val r = e.evaluate(tool(ToolCapability.WRITE_WORKSPACE), "writeFile", emptyMap(), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun genericTool_unrememberableCapability_asksOnce() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.MODIFY_AGENT_CONFIG), "editFile", emptyMap(), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.rememberablePatterns.isEmpty())
        assertNotNull(r.rememberDisabledReason)
    }

    @Test
    fun genericTool_wholeDenyRule_asks() = runTest {
        // Non-shell tools only recognize the "whole tool ALLOW" memory, and the DENY rule does not generate a hard rejection → falls to the default whole tool ASK
        val e = engine(
            PermissionRule("writeFile", PermissionRule.WHOLE_TOOL, PermissionDecision.DENY)
        )
        val r = e.evaluate(tool(ToolCapability.WRITE_WORKSPACE), "writeFile", emptyMap(), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertEquals(listOf(PermissionRule.WHOLE_TOOL), r.rememberablePatterns)
    }

    // ── remember: After removing duplicates, store items one by one ──────────────────────────────────

    @Test
    fun remember_dedupesAndAddsEach() = runTest {
        val repo = mockk<PermissionRulesRepository>(relaxed = true)
        coEvery { repo.add(any(), any()) } just runs
        val e = ToolPermissionPolicyEngine(repo, mockk(relaxed = true), mockk(relaxed = true))

        e.remember("Bash", listOf("git pull", "git pull", "ls"), PermissionScope.PROJECT)

        coVerify(exactly = 2) { repo.add(PermissionScope.PROJECT, any()) }
        coVerify { repo.add(PermissionScope.PROJECT, PermissionRule("Bash", "git pull", PermissionDecision.ALLOW)) }
        coVerify { repo.add(PermissionScope.PROJECT, PermissionRule("Bash", "ls", PermissionDecision.ALLOW)) }
    }

    // ── "Rule interception" gear: Hit high-risk rules → Manual confirmation; ordinary commands are directly released ─────────────

    @Test
    fun ruleBased_highRiskHit_asksWithRuleTitle() = runTest {
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf /tmp/build"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.askTitle?.startsWith("High-risk rule") == true)
        // Recursive deletion cannot be remembered
        assertTrue(r.rememberablePatterns.isEmpty())
        assertNotNull(r.rememberDisabledReason)
    }

    @Test
    fun ruleBased_nonRecursiveRmWithoutRuleHit_allows() = runTest {
        // The bare rm single file is not covered by high-risk rules (high-risk is only recursive/wildcard/batch) and can be statically determined → released
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm file.txt"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun ruleBased_allRulesDisabled_allows() = runTest {
        // After the user deactivates all high-risk rules, ordinary commands that can be statically determined are directly released.
        val e = engine(highRiskRules = HighRiskRulePresets.RULES.map { it.copy(enabled = false) })
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm file.txt"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun ruleBased_unanalyzableBenign_allowed() = runTest {
        // High-risk rules are not hit and cannot be determined statically (including command substitution) → Scan the original text for damage features, and let it pass if there is no hit.
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("echo $(whoami)"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun ruleBased_unanalyzableDestructive_asks() = runTest {
        // Cannot be determined statically and the original text contains destructive features → Manual confirmation and cannot be memorized
        val e = engine()
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf $(echo /tmp/x)"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.rememberablePatterns.isEmpty())
    }

    // ── "Full Authority" gear: Direct release, only disaster protection and optional pockets are retained ──────────────────

    @Test
    fun fullAccess_allowsHighRiskCommand() = runTest {
        val e = engine(level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("git reset --hard origin/main"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun fullAccess_unanalyzableDestructive_isAllowed() = runTest {
        // "Full permissions" are implemented literally: everything except disaster protection will be released, and there will no longer be a second interception
        val e = engine(level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("cat > /etc/passwd"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun fullAccess_safetyDisabled_allowsUnanalyzable() = runTest {
        val e = engine(level = CommandAuthLevel.FULL_ACCESS, safetyDisabled = true)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("cat > /etc/passwd"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun fullAccess_allowsNonDestructiveCommandWithStderrRedirect() = runTest {
        // Return: looksDestructive previously treated any command containing `>` as destructive.
        // causes troubleshooting commands unrelated to deletion such as "Cannot be determined statically + 2>/dev/null" to be hard rejected.
        val e = engine(level = CommandAuthLevel.FULL_ACCESS)
        val r = e.evaluate(
            tool(ToolCapability.EXECUTE_COMMANDS),
            "Bash",
            bash("cat $(find . -name '*.log') 2>/dev/null | head -50"),
            AgentMode.BUILD
        )
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun fullAccess_safetyDisabled_allowsCatastrophicRm() = runTest {
        // "Disable Security Interception" is now effective for all modes and gears (the original AUTO exclusive switch will disappear with AUTO)
        val e = engine(level = CommandAuthLevel.FULL_ACCESS, safetyDisabled = true)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf /"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    // ── "Autonomous execution" gear: unified mark aiReviewable exchange workflow layer AI review ─────────────

    @Test
    fun autonomous_marksAiReviewable() = runTest {
        val e = engine(level = CommandAuthLevel.AUTONOMOUS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("git clone https://x"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.aiReviewable)
        // The "always allow" memory of the command has been offline and only supports single release.
        assertTrue(r.rememberablePatterns.isEmpty())
        assertNotNull(r.rememberDisabledReason)
    }

    @Test
    fun autonomous_safeCommand_stillAutoAllowed() = runTest {
        // The built-in whitelist takes priority over gear diversion: ls is still directly released and does not enter AI review.
        val e = engine(level = CommandAuthLevel.AUTONOMOUS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("ls -la"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ALLOW, r.verdict)
    }

    @Test
    fun autonomous_recursiveRm_reviewableButNotRememberable() = runTest {
        val e = engine(level = CommandAuthLevel.AUTONOMOUS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf /tmp/build"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.ASK, r.verdict)
        assertTrue(r.aiReviewable)
        assertTrue(r.rememberablePatterns.isEmpty())
        assertNotNull(r.rememberDisabledReason)
    }

    @Test
    fun autonomous_catastrophicRm_stillDenied() = runTest {
        // Before the gears are diverted, disaster protection cannot be executed independently and cannot be forced into
        val e = engine(level = CommandAuthLevel.AUTONOMOUS)
        val r = e.evaluate(tool(ToolCapability.EXECUTE_COMMANDS), "Bash", bash("rm -rf /etc"), AgentMode.BUILD)
        assertEquals(ToolPermissionPolicyEngine.Verdict.DENY, r.verdict)
    }
}