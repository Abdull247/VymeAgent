package vyme.ai.agent.feature.agent.domain.tool.skill

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.skill.SkillRepository
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ParameterType
import vyme.ai.agent.feature.agent.domain.tool.ToolParameter
import vyme.ai.agent.feature.agent.domain.tool.ToolCapability
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject

/**
 * Let the AI ​​load the complete command text of a skill on demand.
 *
 * Only the name+description list of each skill is injected into the system prompt (part of it may be omitted due to budget restrictions); when AI determines that a skill is suitable, it calls this tool to obtain
 * SKILL.md text (may include execution steps such as "apk add python3 first, then python ~/.vyme/skills/<name>/x.py"),
 * Then use tools such as read_file/execute_command to act according to the text. The skill directory is `~/.vyme/skills/<name>/` in the current execution environment.
 *
 * Describe the rigid requirements for wording to benchmark Codex/Claude Code (actual test on this machine: 118 corresponding skills in the list, 239 tool calls
 * loadSkill is 0 - soft wording "use when applicable" equals no constraint):
 * Must be loaded before taking action, announce which one is used and why, and give reasons for skipping obvious adaptations.
 */
class LoadSkillTool @Inject constructor(
    private val skillRepository: SkillRepository
) : AgentTool() {
    private companion object {
        const val TAG = "LoadSkillTool"
    }

    override val name = "loadSkill"
    override val capabilities = setOf(ToolCapability.READ_AGENT_CONFIG)
    override val description =
        "Load the full instruction body (SKILL.md) of a named skill. When the task relates to any skill in the \"available skills\" list, " +
            "you must call this tool first, follow that body strictly this turn, then use other tools; " +
            "state which skill you are using and why before acting; if you skip an obviously matching skill, explain first. " +
            "If the user triggered it with `/skill-name`, the body is already injected this turn; do not load it again."

    override val parameters: Map<String, ToolParameter> = mapOf(
        "skill_name" to ToolParameter(
            name = "skill_name",
            type = ParameterType.STRING,
            description = "Skill name to load (must match a name in the system prompt \"available skills\" list).",
            required = true
        )
    )

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        val skillName = args["skill_name"]?.jsonPrimitive?.contentOrNull?.trim()
        if (skillName.isNullOrEmpty()) {
            return ToolResult.Error("Missing required parameter: skill_name", "MISSING_SKILL_NAME")
        }

        val instructions = skillRepository.loadInstructions(skillName)
        if (instructions == null) {
            val available = skillRepository.listSkills().joinToString(", ") { it.name }
            FileLogger.w(TAG, "load_skill not found: $skillName, available: $available")
            return ToolResult.Error(
                "Skill \"$skillName\" not found. Available: ${available.ifEmpty { "(none)" }}",
                "SKILL_NOT_FOUND"
            )
        }

        FileLogger.d(TAG, "load_skill loaded: $skillName (${instructions.length} chars)")
        return ToolResult.Success(JsonPrimitive(instructions))
    }
}
