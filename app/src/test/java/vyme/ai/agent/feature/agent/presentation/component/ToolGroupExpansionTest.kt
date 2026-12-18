package vyme.ai.agent.feature.agent.presentation.component

import vyme.ai.agent.feature.agent.presentation.AgentAttachment
import vyme.ai.agent.feature.agent.presentation.AgentUIMessage
import vyme.ai.agent.feature.agent.presentation.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Continuous tool call group expansion determination + entire round of task collapse.
 *
 * Group expansion or not = **Manual selection of upper persistence** ([AIAgentViewModel.toolExpansionOverrides], press [toolGroupKey] to get):
 * If there is no manual recording, it will be collapsed - tool calls will not be expanded by default.
 *
 * The whole round of folding (outermost layer) only recognizes [AIAgentViewModel.turnExpansionOverrides]; when not recorded, "default expansion in the last round of running,
 * The rest are collapsed by default." When the task is completed, activeTurnKey returns to null and is automatically collapsed.
 *
 * Structure: Tool grouping and process items are hung in [ChatRenderItem.turnProcess] of the wheel item (the same as the folding header Composable,
 * Overall animation when expanded); the top-level items are only "user messages/wheel headers/frequently displayed items and results".
 */
class ToolGroupExpansionTest {

    private fun user(id: String) =
        AgentUIMessage(id = id, role = MessageRole.USER, content = "hi")

    private fun tool(id: String) = AgentUIMessage(id = id, role = MessageRole.TOOL, content = "done")

    private fun assistant(id: String) =
        AgentUIMessage(id = id, role = MessageRole.ASSISTANT, content = "Take a look")

    private val groupKey = "toolgroup:t1"

    private fun items(
        messages: List<AgentUIMessage>,
        overrides: Map<String, Boolean> = emptyMap(),
        turnOverrides: Map<String, Boolean> = emptyMap(),
        activeTurnKey: String? = null,
    ) = buildChatItems(messages, overrides, turnOverrides, activeTurnKey)

    /** The only wheel item among the top-level items. */
    private fun List<ChatRenderItem>.header() = first { it.turnHeader != null }

    /** Group items of tools carried by all wheel heads (expanded in wheel head order). */
    private fun List<ChatRenderItem>.groupItems(): List<ChatRenderItem> =
        flatMap { it.turnProcess }.filter { it.toolGroup != null }

    // ---- Continuous tool call grouping ----

    @Test
    fun expandedTurn_groupCollapsesByDefault() {
        // When the whole round is expanded (the last round is running), the continuous tool grouping is still collapsed by default
        val items = items(listOf(user("u0"), tool("t1"), tool("t2")), activeTurnKey = "turn:u0")
        val groups = items.groupItems()
        assertEquals(1, groups.size)
        assertFalse(groups.first().groupExpanded)
    }

    @Test
    fun singleTool_isNotGrouped() {
        // When there is only one tool, it will not be converted into "1 tool call" and will be displayed directly as a normal tool row.
        val items = items(listOf(user("u0"), tool("t1")), activeTurnKey = "turn:u0")
        assertEquals(0, items.groupItems().size)
        assertTrue(items.header().turnProcess.any { it.key == "t1" })
    }

    @Test
    fun noGroupAutoExpands() {
        // Return: In the past, "the group is still running" or "this round is still in progress and this is the last group" would automatically pop up the entire group.
        // Now all are closed by default, and historical groups and latest groups are treated equally.
        val messages = listOf(
            user("u0"),
            tool("t1"), tool("t2"),
            assistant("a1"),
            tool("t3"), tool("t4"),
        )
        val groups = items(messages, activeTurnKey = "turn:u0").groupItems()
        assertEquals(2, groups.size)
        assertTrue("All are closed by default", groups.none { it.groupExpanded })
    }

    @Test
    fun manualExpand_survivesRebuild() {
        val messages = listOf(user("u0"), tool("t1"), tool("t2"))
        val expanded = items(messages, overrides = mapOf(groupKey to true), activeTurnKey = "turn:u0")
        assertTrue(expanded.groupItems().first().groupExpanded)
        // Overwrite and rebuild with the same copy (this is the path taken by reorganization after list scrolling and recycling/page switching): the status must be consistent
        val rebuilt = items(messages, overrides = mapOf(groupKey to true), activeTurnKey = "turn:u0")
        assertTrue(rebuilt.groupItems().first().groupExpanded)
        assertEquals(expanded.size, rebuilt.size)
    }

    @Test
    fun manualCollapse_isRespected() {
        val items = items(
            listOf(user("u0"), tool("t1"), tool("t2")),
            overrides = mapOf(groupKey to false),
            activeTurnKey = "turn:u0",
        )
        assertFalse("Manually folded: keep folded", items.groupItems().first().groupExpanded)
    }

    @Test
    fun userMessageBreaksGrouping() {
        val messages = listOf(
            user("u0"),
            tool("t1"), tool("t2"),
            user("u1"),
            tool("t3"), tool("t4"),
        )
        val groups = items(messages, turnOverrides = mapOf("turn:u0" to true, "turn:u1" to true)).groupItems()
        assertEquals(2, groups.size)
        assertEquals("toolgroup:t1", groups[0].key)
        assertEquals("toolgroup:t3", groups[1].key)
    }

    @Test
    fun toolWithAttachments_isNotGrouped() {
        // The file line generated by sendFile / generateImage is the result itself: it does not participate in the "N tool calls" folding,
        // also does not participate in full-round folding (always displayed). It is a first-level item in itself and cuts the left and right batches of tools at the same time.
        val file = AgentAttachment(
            fileName = "report.pdf",
            containerPath = "~/workspace/report.pdf",
            localPath = "/tmp/report.pdf",
            mimeType = "application/pdf",
            sizeBytes = 1024,
            isImage = false,
        )
        val messages = listOf(
            user("u0"),
            tool("t1"), tool("t2"),
            tool("send").copy(toolName = "sendFile", attachments = listOf(file)),
            tool("t3"), tool("t4"),
        )
        val items = items(messages, activeTurnKey = "turn:u0")
        // send is a frequently displayed item: a top-level independent item
        assertTrue("Tools with attachments are top-level frequently displayed items", items.any { it.key == "send" })
        val groups = items.groupItems()
        assertEquals(listOf("toolgroup:t1", "toolgroup:t3"), groups.map { it.key })
        assertTrue("Grouping is closed by default", groups.none { it.groupExpanded })
        // send is not a member of any group
        assertFalse(groups.any { group -> group.toolGroup.orEmpty().any { it.id == "send" } })
    }

    // ---- The whole round of tasks is folded ----

    @Test
    fun activeTurn_expandsByDefault() {
        // The last round and the agent is busy: the folded header displays "Executing" and is expanded by default, and the process items are mounted as usual
        val items = items(listOf(user("u0"), tool("t1"), tool("t2")), activeTurnKey = "turn:u0")
        val header = items.header().turnHeader!!
        assertTrue(header.running)
        assertTrue(header.expanded)
        assertEquals(1, items.groupItems().size)
    }

    @Test
    fun activeTurn_keepsAssistantBeforeFollowingTools() {
        val items = items(
            listOf(user("u0"), assistant("a1"), tool("t1"), tool("t2")),
            activeTurnKey = "turn:u0",
        )
        assertEquals(listOf("a1", "toolgroup:t1"), items.header().turnProcess.map { it.key })
        assertFalse(items.any { it.key == "a1" })
    }

    @Test
    fun activeTurn_keepsSuccessiveAssistantMessagesInOrder() {
        val messages = listOf(user("u0"), assistant("a1"), tool("t1"), assistant("a2"))
        val running = items(messages, activeTurnKey = "turn:u0")
        assertEquals(listOf("a1", "t1", "a2"), running.header().turnProcess.map { it.key })
        assertFalse(running.any { it.key == "a2" })

        val finished = items(messages, turnOverrides = mapOf("turn:u0" to true))
        assertEquals(listOf("a1", "t1"), finished.header().turnProcess.map { it.key })
        assertEquals(1, finished.count { it.key == "a2" })
    }

    @Test
    fun finishedTurn_autoCollapses() {
        // Finish work (activeTurnKey returns to null): The folding header turns to "Complete" and is closed by default; the process data is still there and is closed by animation.
        val items = items(listOf(user("u0"), tool("t1"), tool("t2")), activeTurnKey = null)
        val header = items.header().turnHeader!!
        assertFalse(header.running)
        assertFalse(header.expanded)
        assertEquals(1, items.groupItems().size)
    }

    @Test
    fun manualTurnExpand_survivesFinish() {
        // Manually expanded by the user: the task will not be automatically closed after completion
        val items = items(
            listOf(user("u0"), tool("t1"), tool("t2")),
            turnOverrides = mapOf("turn:u0" to true),
            activeTurnKey = null,
        )
        val header = items.header().turnHeader!!
        assertTrue(header.expanded)
        assertEquals(1, items.groupItems().size)
    }

    @Test
    fun plainTextTurn_hasNoHeader() {
        // Plain text wheel without process (no thinking, no tools): reduced to the status quo, without folding head
        val messages = listOf(
            user("u0"),
            AgentUIMessage(id = "a1", role = MessageRole.ASSISTANT, content = "Direct answer"),
        )
        val items = items(messages, activeTurnKey = null)
        assertTrue(items.none { it.turnHeader != null })
        assertTrue(items.any { it.key == "a1" })
    }

    @Test
    fun resultReasoning_becomesProcessItem() {
        // The assistant’s thinking at the end of the round is extracted as a process item; the result text block no longer renders the thinking repeatedly
        val messages = listOf(
            user("u0"),
            AgentUIMessage(id = "a1", role = MessageRole.ASSISTANT, content = "Final answer", reasoning = "Think about it"),
        )
        val items = items(messages, turnOverrides = mapOf("turn:u0" to true), activeTurnKey = null)
        assertTrue("Thinking about becoming a wheel-head process item", items.header().turnProcess.any { it.key == "a1#reasoning" })
        assertFalse("Thoughts on non-repeated rendering of result text blocks", items.first { it.key == "a1" }.reasoningVisible)
    }
}
