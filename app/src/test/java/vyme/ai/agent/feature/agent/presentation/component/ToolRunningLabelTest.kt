package vyme.ai.agent.feature.agent.presentation.component

import vyme.ai.agent.R
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tool name → Classification of running status copy.
 *
 * This table determines whether "what you are doing" in the chat is human language: the key must be consistent with the ToolRegistry registration name (ignoring case),
 * Uncategorized (MCP dynamic tools, custom tools, missing tool names) must fall into the general bag, and you cannot guess the wrong scenario.
 */
class ToolRunningLabelTest {

    @Test
    fun fileEditingTools_mapToEditingFile() {
        assertEquals(R.string.chat_status_editing_file, toolRunningLabelRes("editFile"))
        assertEquals(R.string.chat_status_editing_file, toolRunningLabelRes("writeFile"))
    }

    @Test
    fun fileReadingTools_mapToReadingFile() {
        listOf("readFile", "list", "sendFile", "viewImage").forEach { name ->
            assertEquals(name, R.string.chat_status_reading_file, toolRunningLabelRes(name))
        }
    }

    @Test
    fun networkTools_mapToSearchingWeb() {
        listOf("search", "websearch", "webFetch").forEach { name ->
            assertEquals(name, R.string.chat_status_searching_web, toolRunningLabelRes(name))
        }
    }

    @Test
    fun shellTools_mapToRunningCommand() {
        assertEquals(R.string.chat_status_running_command, toolRunningLabelRes("bash"))
        assertEquals(R.string.chat_status_running_command, toolRunningLabelRes("terminal"))
    }

    @Test
    fun miscTools_mapToTheirOwnScenario() {
        assertEquals(R.string.chat_status_generating_image, toolRunningLabelRes("generateImage"))
        assertEquals(R.string.chat_status_updating_todo, toolRunningLabelRes("todo"))
        assertEquals(R.string.chat_status_starting_subagent, toolRunningLabelRes("task"))
        assertEquals(R.string.chat_status_reading_memory, toolRunningLabelRes("memory"))
    }

    @Test
    fun unknownOrMissingTool_fallsBackToGenericLabel() {
        // MCP dynamic tools, custom tools, and tool names are missing: they are all "Calling tools", and I can't guess the specific scenario.
        listOf("mcp__filesystem__read", "custom_tool", "", null).forEach { name ->
            assertEquals("$name", R.string.chat_status_calling_tool, toolRunningLabelRes(name))
        }
    }

    @Test
    fun matchingIsCaseInsensitive() {
        assertEquals(toolRunningLabelRes("editfile"), toolRunningLabelRes("EditFile"))
        assertEquals(toolRunningLabelRes("bash"), toolRunningLabelRes("BASH"))
    }
}
