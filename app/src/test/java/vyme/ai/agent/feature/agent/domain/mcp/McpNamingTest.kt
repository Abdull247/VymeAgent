package vyme.ai.agent.feature.agent.domain.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** MCP naming: The tool name assigned to the model must comply with the function-calling specification (^[a-zA-Z0-9_-]{1,64}$). */
class McpNamingTest {

    private val functionCallingName = Regex("[a-zA-Z0-9_-]{1,64}")

    @Test
    fun nonAsciiServerName_isSanitizedToAscii() {
        val name = McpTool.buildNamespacedName("Taobao", "query")
        assertTrue(name, functionCallingName.matches(name))
    }

    @Test
    fun nonAsciiToolName_isSanitizedToAscii() {
        val name = McpTool.buildNamespacedName("github", "Query warehouse")
        assertTrue(name, functionCallingName.matches(name))
    }

    @Test
    fun asciiNames_areKeptAsIs() {
        assertEquals("mcp__github__list-issues", McpTool.buildNamespacedName("github", "list-issues"))
    }

    @Test
    fun longName_staysWithinLimit() {
        val name = McpTool.buildNamespacedName("a".repeat(80), "b".repeat(80))
        assertEquals(64, name.length)
        assertTrue(name, functionCallingName.matches(name))
    }

    @Test
    fun serverNameValidation_rejectsNonAscii() {
        assertTrue(McpServerConfig.isValidName("github"))
        assertTrue(McpServerConfig.isValidName("my-server_1"))
        assertFalse(McpServerConfig.isValidName("\u6dd8\u5b9d"))
        assertFalse(McpServerConfig.isValidName("my server"))
        assertFalse(McpServerConfig.isValidName(""))
    }
}