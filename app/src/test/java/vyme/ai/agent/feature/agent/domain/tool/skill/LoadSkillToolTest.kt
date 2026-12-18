package vyme.ai.agent.feature.agent.domain.tool.skill

import vyme.ai.agent.feature.agent.domain.skill.Skill
import vyme.ai.agent.feature.agent.domain.skill.SkillRepository
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LoadSkillTool] parameter verification and warehouse delegation behavior.
 *
 * Covers 10-18 Entrance to real machine crash: AI calls loadSkill(re-analyze) and the process dies——
 * The root cause is in the execution chain (full scan), and the tool layer ensures that parameters and error path behavior do not return.
 */
class LoadSkillToolTest {

    private val repository = mockk<SkillRepository>()
    private val tool = LoadSkillTool(repository)

    private fun args(name: String?): Map<String, JsonElement> =
        if (name == null) emptyMap() else mapOf("skill_name" to JsonPrimitive(name))

    @Test
    fun execute_returnsInstructionsFromRepository() = runBlocking {
        every { repository.loadInstructions("re-analyze") } returns "Skill text"

        val result = tool.execute(args("re-analyze"))

        assertTrue(result is ToolResult.Success)
        assertEquals(
            "Skill text",
            ((result as ToolResult.Success).data as JsonPrimitive).content
        )
    }

    @Test
    fun execute_missingNameReturnsError() = runBlocking {
        val result = tool.execute(args(null))

        assertTrue(result is ToolResult.Error)
        assertEquals("MISSING_SKILL_NAME", (result as ToolResult.Error).code)
    }

    @Test
    fun execute_blankNameReturnsError() = runBlocking {
        val result = tool.execute(args("   "))

        assertTrue(result is ToolResult.Error)
        assertEquals("MISSING_SKILL_NAME", (result as ToolResult.Error).code)
    }

    @Test
    fun execute_unknownSkillListsAvailableOnes() = runBlocking {
        every { repository.loadInstructions("nope") } returns null
        every { repository.listSkills() } returns listOf(
            Skill(name = "re-analyze", description = "Reverse analysis", instructions = "x")
        )

        val result = tool.execute(args("nope"))

        assertTrue(result is ToolResult.Error)
        val error = result as ToolResult.Error
        assertEquals("SKILL_NOT_FOUND", error.code)
        assertTrue(error.message.contains("re-analyze"))
    }

    @Test
    fun execute_passesNameThrough() = runBlocking {
        every { repository.loadInstructions(any()) } returns "Text"

        val result = tool.execute(args("Re-Analyze"))

        assertTrue(result is ToolResult.Success)
    }
}
