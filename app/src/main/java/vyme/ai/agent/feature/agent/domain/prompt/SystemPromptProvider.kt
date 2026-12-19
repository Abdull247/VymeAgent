package vyme.ai.agent.feature.agent.domain.prompt

import android.content.Context
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.agent.domain.memory.MemoryRepository
import vyme.ai.agent.feature.agent.domain.memory.MemoryScope
import vyme.ai.agent.feature.agent.domain.model.AgentContext
import vyme.ai.agent.feature.agent.domain.model.AppMode
import vyme.ai.agent.feature.agent.domain.skill.Skill
import vyme.ai.agent.feature.agent.domain.skill.SkillListFormatter
import vyme.ai.agent.feature.agent.domain.skill.SkillRelevanceMatcher
import vyme.ai.agent.feature.agent.domain.skill.SkillRepository
import vyme.ai.agent.feature.agent.domain.subagent.AgentDefinition
import vyme.ai.agent.feature.agent.domain.subagent.AgentDefinitionRepository
import vyme.ai.agent.feature.agent.domain.subagent.InjectPart
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prompt words for assembling the system by module: put the stable baseline first (enjoy KV Cache), only the date changes with low frequency.
 * Most sources maintain content caches to avoid repeated reading and formatting; except for static baseline fragments, each read from disk ensures that edits take effect immediately.
 *
 * Fragments are divided into two categories:
 * - Static baseline: `prompts/` top level `<NN>-<name>.md`, which can be overwritten or added by `prompts.custom/` according to digital identity;
 * - On-Demand Leaf: Unnumbered snippets under `prompts/agent/` (mode reminders, subagent baselines, compression/title hint words), overwritten by the exact same name.
 *
 * `prompts.custom/` When [PromptFragmentResolver.DISABLE_BUILTIN_FILE] exists, the main agent prompt word only consists of custom digital fragments.
 * no longer injects any built-in sources; now use the `{{VYME_*}}` variable to retrieve dynamic content on demand.
 */
@Singleton
class SystemPromptProvider @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val skillRepository: SkillRepository,
    private val memoryRepository: MemoryRepository,
    private val promptFragmentCatalog: PromptFragmentCatalog,
    private val containerInstaller: ContainerInstaller,
    private val agentDefinitionRepository: AgentDefinitionRepository,
    private val executionModeHolder: ExecutionModeHolder
) {
    // Abstract independent Source
    interface PromptSource {
        fun build(ctx: AgentContext): String?
    }

    private inner class StaticRuleSource : PromptSource {
        // Read the disk again every time: the string is consistent when not edited, and the KV Cache is hit as usual; it takes effect immediately after editing, without restarting.
        // Runtime content such as skills/memory is carried by the {{VYME_*}} variable in the 99-runtime-context.md fragment at the end.
        override fun build(ctx: AgentContext): String = promptFragmentCatalog.renderStatic(ctx.projectRoot)
    }

    private inner class ActiveSkillsSource : PromptSource {
        // When the list is downgraded by the budget, the log is only recorded once: build() will be reached for each round of LLM calls, and the screen will be refreshed after each round of LLM calls.
        @Volatile private var degradationLogged = false

        // Session-level cache: Scan the disk only once within the same (sessionId, projectRoot), keep the system prompt stable to hit the KV cache;
        // The cache will naturally be invalidated and rebuilt when opening a new session/switching workspace/restarting the app. If the scan fails, an empty list will be returned without caching. Try again in the next round.
        private val cachedListsByKey = ConcurrentHashMap<SourceCacheKey, List<Skill>>()

        /** Enable skill list snapshot: the system prompt list is shared with relevant skill reminders for each round to avoid repeated scanning. */
        fun skills(ctx: AgentContext): List<Skill> {
            val key = SourceCacheKey(ctx.sessionId, ctx.projectRoot)
            cachedListsByKey[key]?.let { return it }
            val skills = try {
                skillRepository.listSkills()
            } catch (e: Exception) {
                FileLogger.w(TAG, "Scan skill failed: ${e.message}", e)
                return emptyList()
            }
            cachedListsByKey[key] = skills
            trimIfNeeded()
            return skills
        }

        override fun build(ctx: AgentContext): String? {
            val skills = skills(ctx)
            if (skills.isEmpty()) return null
            val content = SkillListFormatter.format(skills)
            if (content.isEmpty()) return null
            logDegradationOnce(skills, content)
            return content
        }

        private fun trimIfNeeded() {
            if (cachedListsByKey.size > SOURCE_CACHE_LIMIT) cachedListsByKey.clear()
        }

        private fun logDegradationOnce(skills: List<Skill>, formatted: String) {
            if (degradationLogged) return
            // The number of lines is sufficient (each skill is listed with a description), indicating that downgrade is not triggered and the log is not disturbed.
            if (formatted.lines().size >= skills.size) return
            degradationLogged = true
            val fullChars = skills.sumOf { it.name.length + it.description.length + 4 }
            FileLogger.i(
                TAG,
                "Skill list downgraded by budget: ${skills.size} skills, full list about $fullChars characters," +
                    "Actual ${formatted.length} characters injected (budget ${SkillListFormatter.DEFAULT_CHAR_BUDGET})"
            )
        }
    }

    /** Subagent-specific streamlined baseline: only retains tool usage, path conventions, and security boundaries, excluding main agent-specific rules such as mode switching and ending summary. */
    private inner class SubAgentBaseSource : PromptSource {
        @Volatile private var cached: String? = null

        override fun build(ctx: AgentContext): String =
            cached ?: resolvePrompt(SUBAGENT_BASE_FILE)
                .replace(LEADING_COMMENT, "")
                .trim()
                .also { cached = it }
    }

    /**
     * List of available subagents (only injected into the main agent): Let the AI ​​know which custom agents are available for dispatch.
     * Session-level caching prevents system prompt jitters from interrupting the KV cache caused by each round of disk scanning.
     */
    private inner class SubAgentListSource : PromptSource {
        private val cachedByKey = ConcurrentHashMap<SourceCacheKey, String>()

        override fun build(ctx: AgentContext): String? {
            val key = SourceCacheKey(ctx.sessionId, ctx.projectRoot)
            val cached = cachedByKey[key]
            if (cached != null) return cached.ifEmpty { null }
            val entries = try {
                agentDefinitionRepository.listEnabled()
            } catch (e: Exception) {
                FileLogger.w(TAG, "Failed to scan subagent definition: ${e.message}", e)
                return null
            }
            if (entries.isEmpty()) {
                cachedByKey[key] = ""
                return null
            }

            val list = entries.joinToString("\n") { entry ->
                "- ${entry.definition.name}: ${entry.definition.description.ifBlank { "(no description)" }}"
            }
            val content = list
            cachedByKey[key] = content
            trimIfNeeded()
            return content
        }

        private fun trimIfNeeded() {
            if (cachedByKey.size > SOURCE_CACHE_LIMIT) cachedByKey.clear()
        }
    }

    private inner class ProjectRuleSource : PromptSource {
        @Volatile private var cached: String? = null
        private var lastModified: Long = 0
        private var lastProjectRoot: String = ""

        override fun build(ctx: AgentContext): String? {
            if (ctx.projectRoot.isBlank()) return null
            val agentsFile = File(ctx.projectRoot, AGENTS_FILE)
            val claudeFile = File(ctx.projectRoot, CLAUDE_FILE)
            val file = when {
                agentsFile.isFile && agentsFile.canRead() -> agentsFile to AGENTS_FILE
                claudeFile.isFile && claudeFile.canRead() -> claudeFile to CLAUDE_FILE
                else -> return null
            }
            
            val currentMod = file.first.lastModified()
            // If the file has not been modified and the path is consistent, directly return to the snapshot baseline to avoid repeated reading and formatting
            if (ctx.projectRoot == lastProjectRoot && currentMod == lastModified && cached != null) {
                return cached
            }
            
            val text = try { file.first.readText() } catch (e: Exception) { return null }
            if (text.isBlank()) return null
            
            cached = if (text.length > MAX_AGENTS_CHARS) {
                text.take(MAX_AGENTS_CHARS) + "\n… (${file.second} too long, truncated)"
            } else {
                text
            }.trim()
            lastModified = currentMod
            lastProjectRoot = ctx.projectRoot
            return cached
        }
    }

    private inner class WorkspaceSource : PromptSource {
        override fun build(ctx: AgentContext): String =
            if (ctx.projectRoot.isNotBlank()) "~/workspace" else "(no workspace selected)"
    }

    private inner class EnvironmentSource : PromptSource {
        override fun build(ctx: AgentContext): String =
            when (executionModeHolder.currentMode()) {
                ExecutionMode.LOCAL_PROOT -> "local container (PRoot)"
                ExecutionMode.REMOTE_SSH -> "remote SSH server"
                ExecutionMode.DEVICE_ROOT ->
                    "device ROOT (commands run as root via su on this device, not sandboxed; system changes are real and may be irreversible — be careful)"
            }
    }

    /** The memory list is split into two pure lists: global/project, for use by `{{VYME_MEMORY_GLOBAL}}` / `{{VYME_MEMORY_PROJECT}}` variables. */
    private data class MemoryLists(val global: String?, val project: String?)

    private inner class MemoryListSource {
        // Session-level cache: Read the disk only once within the same (sessionId, projectRoot), keep the system prompt stable to hit the KV cache;
        // The cache will naturally be invalidated and rebuilt when opening a new session/switching workspace/restarting the app. Empty groups are represented by null fields.
        private val cachedByKey = ConcurrentHashMap<SourceCacheKey, MemoryLists>()

        fun build(ctx: AgentContext): MemoryLists {
            val key = SourceCacheKey(ctx.sessionId, ctx.projectRoot)
            cachedByKey[key]?.let { return it }
            val memories = try { memoryRepository.listMemories(ctx.projectRoot) } catch (e: Exception) {
                return MemoryLists(null, null)
            }
            val global = memories.filter { it.scope == MemoryScope.GLOBAL }
                .takeIf { it.isNotEmpty() }
                ?.joinToString("\n") { "- ${it.name}: ${it.description.ifBlank { "none" } }" }
            val project = memories.filter { it.scope == MemoryScope.PROJECT }
                .takeIf { it.isNotEmpty() }
                ?.joinToString("\n") { "- ${it.name}: ${it.description.ifBlank { "none" } }" }
            val result = MemoryLists(global, project)
            cachedByKey[key] = result
            trimIfNeeded()
            return result
        }

        private fun trimIfNeeded() {
            if (cachedByKey.size > SOURCE_CACHE_LIMIT) cachedByKey.clear()
        }
    }

    /** Session-level cache key: The same session and the same workspace share a snapshot to avoid system prompt changes caused by rescanning the disk in each round. */
    private data class SourceCacheKey(val sessionId: String?, val projectRoot: String)

    private val staticRuleSource = StaticRuleSource()
    private val subAgentBaseSource = SubAgentBaseSource()
    private val subAgentListSource = SubAgentListSource()
    private val memoryListSource = MemoryListSource()

    private val activeSkillsSource = ActiveSkillsSource()
    private val projectRuleSource = ProjectRuleSource()
    private val workspaceSource = WorkspaceSource()
    private val environmentSource = EnvironmentSource()

    private val customDir: File
        get() = File(containerInstaller.vymeDir, "prompts.custom")

    /** Customize the top-level digital fragment of the directory (Digital Identity → File), scan it only once during the process (refresh only after restarting the App). */
    private val customFragmentsByNumber: Map<Int, File> by lazy {
        PromptFragmentResolver.numberedFragments(customDir).toMap()
    }

    fun build(agentContext: AgentContext): String {
        agentContext.agentDefinition?.let { return buildForSubAgent(it, agentContext) }

        if (PromptFragmentResolver.isBuiltinDisabled(customDir)) {
            return buildCustomOnly(agentContext)
        }

        // 1. Obtain the baseline snapshot of each Source.
        val rawStatic = staticRuleSource.build(agentContext)
        val skillsContent = activeSkillsSource.build(agentContext)
        val subAgentsContent = subAgentListSource.build(agentContext)
        val memories = memoryListSource.build(agentContext)
        val projectRules = projectRuleSource.build(agentContext)
        val workspaceContent = workspaceSource.build(agentContext)
        val environmentContent = environmentSource.build(agentContext)

        // 2. Variables are expanded in place: `{{VYME_*}}` is replaced with pure data; fragments of unwritten variables are retained as they are.
        val staticContent = renderVariables(
            rawStatic,
            skillsContent,
            memories.global,
            memories.project,
            subAgentsContent,
            projectRules,
            workspaceContent,
            environmentContent,
            currentDate()
        )

        // 4. Compress the extra blank lines left by the expansion of the empty list; put the stable baseline first and concentrate the dynamic content in the last fragment, which is beneficial to KV Cache.
        // The sidebar personality (Chat companion / Code agent) closes the prompt so the model knows where it runs and what the Chat tool cap is.
        return collapseBlankLines(
            staticContent +
                buildPersonality(agentContext) +
                buildPersonalMemory(agentContext) +
                buildWorkspaceEnvironment(agentContext)
        )
    }

    /**
     * Personality of the active sidebar surface: `agent/chat-mode.md` on Chat, `agent/code-mode.md` on Code.
     * Read from disk on each build so a `prompts.custom/` override takes effect without a restart.
     */
    private fun buildPersonality(ctx: AgentContext): String {
        val file = if (ctx.appMode == AppMode.CHAT) CHAT_MODE_FILE else CODE_MODE_FILE
        val content = runCatching { resolvePrompt(file) }
            .onFailure { FileLogger.w(TAG, "Failed to read personality fragment $file: ${it.message}", it) }
            .getOrNull()
            ?.replace(LEADING_COMMENT, "")
            ?.trim()
            .orEmpty()
        return if (content.isEmpty()) "" else "\n\n$content"
    }

    /**
     * Personal memory of this user (name, interests, goals, preferred style...), filled by the agent
     * workflow from the local store. The fragment is skipped when nothing is known yet, so a fresh
     * install keeps the exact same prompt as before.
     */
    private fun buildPersonalMemory(ctx: AgentContext): String {
        val memory = ctx.personalMemory.trim()
        if (memory.isEmpty()) return ""
        val file = PERSONAL_MEMORY_FILE
        val content = runCatching { resolvePrompt(file) }
            .onFailure { FileLogger.w(TAG, "Failed to read personality fragment $file: ${it.message}", it) }
            .getOrNull()
            ?.replace(LEADING_COMMENT, "")
            ?.replace(PERSONAL_MEMORY_VAR, memory)
            ?.trim()
            .orEmpty()
        return if (content.isEmpty()) "" else "\n\n$content"
    }

    /**
     * Selected environment of the workspace (sidebar "Environments"). Skipped on Device, so the
     * default prompt stays byte for byte the same. The fragment tells the model where the heavy work
     * must run and which remote tool drives it.
     */
    private fun buildWorkspaceEnvironment(ctx: AgentContext): String {
        val environment = ctx.workspaceEnvironment
        if (!environment.isRemote) return ""
        val content = runCatching { resolvePrompt(WORKSPACE_ENVIRONMENT_FILE) }
            .onFailure { FileLogger.w(TAG, "Failed to read environment fragment $WORKSPACE_ENVIRONMENT_FILE: ${it.message}", it) }
            .getOrNull()
            ?.replace(LEADING_COMMENT, "")
        if (content.isNullOrBlank()) return ""
        val tool = environment.remoteToolName
        val rules = if (tool == null) {
            ""
        } else {
            "Use the `$tool` tool to drive it. This tool is available in this chat."
        }
        return "\n\n" + content
            .replace(WORKSPACE_ENVIRONMENT_VAR, environment.promptLabel)
            .replace(WORKSPACE_ENVIRONMENT_RULES_VAR, rules)
            .replace(WORKSPACE_ENVIRONMENT_TOOL_VAR, tool.orEmpty())
            .trim()
    }

    /**
     * "Relevant skills" reminder in each round (compared to Claude Code's "Skills relevant to your task:").
     *
     * The skill list in the system prompt is only injected once per session. The model will be forgotten after running a few rounds of tools; before the current round of requests is sent,
     * Pushing the most relevant skills with descriptions to the user based on their latest input is a key move to increase the `loadSkill` call rate.
     * When hit, a short piece of text is returned, which is appended by the caller to the end of the latest user message in this round - without leaving the library or changing the system prompt.
     * The system prompts and historical messages remain unchanged byte by byte, and the provider prefix cache is hit as usual (KV Cache friendly).
     * Missed/no skill returns null.
     */
    fun buildSkillHint(ctx: AgentContext, latestUserText: String): String? {
        if (latestUserText.isBlank()) return null
        val skills = activeSkillsSource.skills(ctx)
        if (skills.isEmpty()) return null
        return SkillRelevanceMatcher.buildHint(skills, latestUserText)
    }

    /**
     * [PromptFragmentResolver.DISABLE_BUILTIN_FILE] When in effect: only output the top-level digital fragment of `prompts.custom/`,
     * does not inject any built-in sources; dynamic content is only retrieved on demand through the `{{VYME_*}}` variable.
     */
    private fun buildCustomOnly(ctx: AgentContext): String {
        val content = promptFragmentCatalog.renderCustomOnly(ctx.projectRoot)
        if (content.isEmpty()) {
            FileLogger.w(
                TAG,
                "is enabled ${PromptFragmentResolver.DISABLE_BUILTIN_FILE}, but there is no <two digits>-<name>.md fragment under $customDir, and the system prompt word is empty"
            )
            return ""
        }
        val memories = memoryListSource.build(ctx)
        return renderVariables(
            content,
            activeSkillsSource.build(ctx),
            memories.global,
            memories.project,
            subAgentListSource.build(ctx),
            projectRuleSource.build(ctx),
            workspaceSource.build(ctx),
            environmentSource.build(ctx),
            currentDate()
        )
    }

    /**
     * Assemble prompt words according to sub-agent definition: only inject the fragments listed in [AgentDefinition.inject], and then connect the agent's own prompt words.
     * does not inject the list of available subagents (subagents cannot be nested and dispatched). The `{{VYME_*}}` variable in the definition body will also be expanded.
     */
    private fun buildForSubAgent(
        definition: AgentDefinition,
        agentContext: AgentContext
    ): String = buildString {
        if (InjectPart.MAIN_RULES in definition.inject) {
            append(staticRuleSource.build(agentContext))
            append("\n\n")
        }
        if (InjectPart.BASE in definition.inject) {
            append(subAgentBaseSource.build(agentContext))
            append("\n\n")
        }

        val memories = memoryListSource.build(agentContext)
        append(
            renderVariables(
                definition.prompt,
                activeSkillsSource.build(agentContext),
                memories.global,
                memories.project,
                subAgentListSource.build(agentContext),
                projectRuleSource.build(agentContext),
                workspaceSource.build(agentContext),
                environmentSource.build(agentContext),
                currentDate()
            )
        )

        if (InjectPart.SKILLS in definition.inject) {
            activeSkillsSource.build(agentContext)?.let {
                append("\n\n")
                append(it)
            }
        }
        if (InjectPart.MEMORY in definition.inject) {
            listOfNotNull(memories.global, memories.project).takeIf { it.isNotEmpty() }?.let { groups ->
                append("\n\n")
                append(groups.joinToString("\n\n"))
            }
        }
        if (InjectPart.PROJECT_RULES in definition.inject) {
            projectRuleSource.build(agentContext)?.let {
                append("\n\n")
                append(it)
            }
        }

        append("\n\n")
        append(
            renderVariables(
                resolvePrompt(SUBAGENT_CONTEXT_FILE),
                null,
                null,
                null,
                null,
                null,
                workspaceSource.build(agentContext),
                environmentSource.build(agentContext),
                currentDate(),
                definition.name
            )
        )
    }

    /** Replace the `{{VYME_*}}` placeholder in the clip with the real content; the placeholders that do not appear remain the same and do not affect other placeholders such as `{{INSTRUCTION}}`. */
    private fun renderVariables(
        text: String,
        skills: String?,
        memoryGlobal: String?,
        memoryProject: String?,
        subAgents: String?,
        projectRules: String?,
        workspace: String,
        environment: String,
        date: String,
        subAgentName: String = ""
    ): String {
        var out = text
        out = out.replace(SKILLS_VAR, skills.orEmpty())
        out = out.replace(MEMORY_GLOBAL_VAR, memoryGlobal.orEmpty())
        out = out.replace(MEMORY_PROJECT_VAR, memoryProject.orEmpty())
        out = out.replace(SUBAGENTS_VAR, subAgents.orEmpty())
        out = out.replace(PROJECT_RULES_VAR, projectRules.orEmpty())
        out = out.replace(WORKSPACE_VAR, workspace)
        out = out.replace(ENVIRONMENT_VAR, environment)
        out = out.replace(DATE_VAR, date)
        out = out.replace(SUBAGENT_NAME_VAR, subAgentName)
        return out
    }

    private fun currentDate(): String =
        java.time.ZonedDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd"))

    /** Convert more than 3 consecutive line breaks into 2: after variable expansion, the empty list will leave extra blank lines. */
    private fun collapseBlankLines(text: String): String =
        text.trim().replace(Regex("\\n{3,}"), "\n\n")

    /**
     * Parse single prompt word fragments according to priority:
     * - The name is the top layer `<NN>-*.md`: First search for the overlay at the top layer `prompts.custom/` according to the numerical identity (the tail name can be changed freely),
     * - Other names (including `agent/` subdirectories): Find and overwrite them in `prompts.custom/<name>` according to the exact same name;
     * Then it falls to `prompts/<name>` (local default copy), and finally assets (built-in cover).
     *
     * The local copy is fully released by [ContainerInstaller.extractPrompts] at startup, and will be updated after the App is upgraded.
     */
    fun resolvePrompt(name: String): String {
        PromptFragmentResolver.parseNumber(name)
            ?.let { number -> readFileOrNull(customFragmentsByNumber[number])?.let { return it } }
        readFileOrNull(File(customDir, name))?.let { return it }
        readFileOrNull(File(File(containerInstaller.vymeDir, "prompts"), name))?.let { return it }
        return context.assets.open("prompts/$name").bufferedReader().use { it.readText() }
    }

    private fun readFileOrNull(file: File?): String? {
        if (file == null || !file.isFile) return null
        return try {
            file.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            FileLogger.w(TAG, "Failed to read prompt word ${file.name}: ${e.message}", e)
            null
        }
    }

    private companion object {
        const val TAG = "SystemPromptProvider"
        const val AGENTS_FILE = "AGENTS.md"
        const val CLAUDE_FILE = "CLAUDE.md"
        const val SUBAGENT_BASE_FILE = "agent/subagent-base.md"
        const val SUBAGENT_CONTEXT_FILE = "agent/subagent-context.md"
        /** Sidebar personalities: Chat is the light companion, Code is the engineering agent. */
        const val CHAT_MODE_FILE = "agent/chat-mode.md"
        const val CODE_MODE_FILE = "agent/code-mode.md"
        const val PERSONAL_MEMORY_FILE = "agent/personal-memory.md"
        const val PERSONAL_MEMORY_VAR = "{{VYME_PERSONAL_MEMORY}}"
        const val WORKSPACE_ENVIRONMENT_FILE = "agent/workspace-environment.md"
        const val WORKSPACE_ENVIRONMENT_VAR = "{{VYME_WORKSPACE_ENVIRONMENT}}"
        const val WORKSPACE_ENVIRONMENT_RULES_VAR = "{{VYME_WORKSPACE_ENVIRONMENT_RULES}}"
        const val WORKSPACE_ENVIRONMENT_TOOL_VAR = "{{VYME_WORKSPACE_ENVIRONMENT_TOOL}}"
        const val MAX_AGENTS_CHARS = 32_000
        /** The upper limit of the number of session-level cache keys: Once exceeded, the entire cache is cleared to prevent long-term accumulation; the number of normal sessions is much smaller than this. */
        const val SOURCE_CACHE_LIMIT = 32
        val LEADING_COMMENT = Regex("(?s)^\\s*<!--.*?-->\\s*")

        /** Built-in static baseline: digital identity → standardize file names to determine the default splicing order. */
        // Runtime variables available in the fragment are replaced with real content when rendering
        const val SKILLS_VAR = "{{VYME_SKILLS}}"
        const val MEMORY_GLOBAL_VAR = "{{VYME_MEMORY_GLOBAL}}"
        const val MEMORY_PROJECT_VAR = "{{VYME_MEMORY_PROJECT}}"
        const val SUBAGENTS_VAR = "{{VYME_SUBAGENTS}}"
        const val PROJECT_RULES_VAR = "{{VYME_PROJECT_RULES}}"
        const val WORKSPACE_VAR = "{{VYME_WORKSPACE}}"
        const val ENVIRONMENT_VAR = "{{VYME_ENVIRONMENT}}"
        const val DATE_VAR = "{{VYME_DATE}}"
        const val SUBAGENT_NAME_VAR = "{{VYME_SUBAGENT_NAME}}"
    }
}