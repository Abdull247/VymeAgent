package vyme.ai.agent.feature.agent.domain.notification

import vyme.ai.agent.feature.agent.domain.model.AgentMode
import vyme.ai.agent.feature.agent.presentation.BACKGROUND_NOTIFICATION_PREFIX
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Notifies the format of two delivery forms: the user message text (the UI prompt bar is extracted by <status>/<summary> regular rules,
 * The prompt bar will become invalid if the format changes) and the `notifications` JSON array used for the ride.
 */
class AgentNotificationFormatterTest {

    private val backgroundTask = PendingNotification(
        kind = AgentNotificationKind.BACKGROUND_TASK,
        sourceId = "term-2",
        title = "gradle build",
        outcome = NotificationOutcome.FAILED,
        command = "./gradlew assemble",
        exitCode = 1,
        tailOutput = "error: <unresolved> & failed"
    )

    private val subAgent = PendingNotification(
        kind = AgentNotificationKind.SUBAGENT,
        sourceId = "sub-1",
        title = "Investigate cache implementation",
        outcome = NotificationOutcome.COMPLETED
    )

    private val stoppedSubAgent = PendingNotification(
        kind = AgentNotificationKind.SUBAGENT,
        sourceId = "sub-2",
        title = "Reconstruct the cache layer",
        outcome = NotificationOutcome.STOPPED,
        detail = "The user stopped this subagent from the UI; the task did not finish."
    )

    private val modeChange = PendingNotification(
        kind = AgentNotificationKind.MODE_CHANGE,
        sourceId = "user",
        title = "ASK",
        outcome = NotificationOutcome.COMPLETED,
        newMode = AgentMode.ASK
    )

    private val userMessage = PendingNotification(
        kind = AgentNotificationKind.USER_MESSAGE,
        sourceId = "session-1",
        title = "",
        outcome = NotificationOutcome.COMPLETED,
        message = "Use <Scheme B> instead & pay attention to compatibility The bare angle brackets in"
    )

    @Test
    fun message_singleBackgroundTask_hasFenceAndFields() {
        val text = AgentNotificationFormatter.buildMessage(listOf(backgroundTask))

        assertTrue(text.startsWith(BACKGROUND_NOTIFICATION_PREFIX))
        assertTrue(text.contains("<task-notification>"))
        assertTrue(text.contains("<task-id>term-2</task-id>"))
        assertTrue(text.contains("<exit-code>1</exit-code>"))
        assertTrue(text.contains("<status>failed</status>"))
        assertTrue(text.contains("<summary>Background task \"gradle build\" finished (exit code 1)</summary>"))
        assertTrue(text.contains("terminal(action=\"read\", tab_id=\"term-2\")"))
    }

    /** tail-output will be mismatched by the UI’s <status>/<summary> regular expression and must be escaped. */
    @Test
    fun message_escapesTailOutput() {
        val text = AgentNotificationFormatter.buildMessage(listOf(backgroundTask))

        assertTrue(text.contains("&lt;unresolved&gt;"))
        assertTrue(text.contains("&amp;"))
        assertFalse(text.contains("<unresolved>"))
    }

    @Test
    fun message_subAgentUsesSubagentTags() {
        val text = AgentNotificationFormatter.buildMessage(listOf(subAgent))

        assertTrue(text.contains("<subagent-notification>"))
        assertTrue(text.contains("<subagent-id>sub-1</subagent-id>"))
        assertTrue(text.contains("<summary>Subagent \"Research cache implementation\" completed</summary>"))
        assertTrue(text.contains("task(action=\"read\", id=\"sub-1\")"))
    }

    @Test
    fun message_mergesMixedKinds() {
        val text = AgentNotificationFormatter.buildMessage(listOf(backgroundTask, subAgent))

        assertTrue(text.contains("There are 2 background completion notifications"))
        assertTrue(text.contains("<task-notification>"))
        assertTrue(text.contains("<subagent-notification>"))
        // When both categories are present, both prompts must be given, so that the AI will know how to retrieve the results.
        assertTrue(text.contains("tab_id=\"term-2\""))
        assertTrue(text.contains("id=\"sub-1\""))
    }

    @Test
    fun jsonArray_carriesStatusSummaryAndHint() {
        val array = AgentNotificationFormatter.buildJsonArray(listOf(backgroundTask, subAgent))

        assertEquals(2, array.size)
        val first = array[0] as JsonObject
        assertEquals("background_task", (first["kind"] as JsonPrimitive).content)
        assertEquals("term-2", (first["task_id"] as JsonPrimitive).content)
        assertEquals("failed", (first["status"] as JsonPrimitive).content)
        assertTrue((first["summary"] as JsonPrimitive).content.contains("gradle build"))
        assertTrue((first["hint"] as JsonPrimitive).content.contains("terminal(action=\"read\""))
        // notice is a fence description: AI can know that this is not a user message by only looking at a single item
        assertTrue((first["notice"] as JsonPrimitive).content.contains("not a message from the user"))

        val second = array[1] as JsonObject
        assertEquals("subagent", (second["kind"] as JsonPrimitive).content)
        assertEquals("sub-1", (second["subagent_id"] as JsonPrimitive).content)
        assertEquals("completed", (second["status"] as JsonPrimitive).content)
    }

    /** The JSON form is escaped by kotlinx, and tail_output should keep the original text without XML escaping. */
    @Test
    fun jsonArray_keepsTailOutputRaw() {
        val array = AgentNotificationFormatter.buildJsonArray(listOf(backgroundTask))
        val obj = array[0] as JsonObject

        assertEquals("error: <unresolved> & failed", (obj["tail_output"] as JsonPrimitive).content)
    }

    /**
     * Manually stopped by the user cannot be reported as failed: that will allow the AI ​​to regard the human interruption as a fault to troubleshoot or retry directly.
     * detail carries the stop reason, so that the parent agent only knows "failed".
     */
    @Test
    fun message_stoppedSubAgentCarriesReasonAndNoRetryHint() {
        val text = AgentNotificationFormatter.buildMessage(listOf(stoppedSubAgent))

        assertTrue(text.contains("<status>stopped</status>"))
        assertTrue(text.contains("<summary>Subagent \"Reconstruct the cache layer\" was stopped by the user; the task did not finish</summary>"))
        assertTrue(text.contains("<detail>The user stopped this subagent from the UI; the task did not finish.</detail>"))
        assertTrue(text.contains("do not retry on your own"))
    }

    @Test
    fun jsonArray_stoppedSubAgentCarriesDetail() {
        val array = AgentNotificationFormatter.buildJsonArray(listOf(stoppedSubAgent))
        val obj = array[0] as JsonObject

        assertEquals("stopped", (obj["status"] as JsonPrimitive).content)
        assertTrue((obj["detail"] as JsonPrimitive).content.contains("stopped this subagent"))
    }

    /** Complete normally without detail to avoid occupying context in vain. */
    @Test
    fun jsonArray_completedSubAgentHasNoDetail() {
        val array = AgentNotificationFormatter.buildJsonArray(listOf(subAgent))
        val obj = array[0] as JsonObject

        assertEquals(null, obj["detail"])
    }

    /** Mode switching notification: XML uses <mode-change>, status is changed (the UI will render according to non-failure). */
    @Test
    fun message_modeChangeUsesModeChangeTag() {
        val text = AgentNotificationFormatter.buildMessage(listOf(modeChange))

        assertTrue(text.contains("<mode-change>"))
        assertTrue(text.contains("<new-mode>ASK</new-mode>"))
        assertTrue(text.contains("<status>changed</status>"))
        assertTrue(text.contains("<summary>The user switched the mode to ASK</summary>"))
    }

    @Test
    fun jsonArray_modeChangeCarriesNewMode() {
        val array = AgentNotificationFormatter.buildJsonArray(listOf(modeChange))
        val obj = array[0] as JsonObject

        assertEquals("mode_change", (obj["kind"] as JsonPrimitive).content)
        assertEquals("ASK", (obj["new_mode"] as JsonPrimitive).content)
        assertEquals("changed", (obj["status"] as JsonPrimitive).content)
        assertTrue((obj["hint"] as JsonPrimitive).content.contains("new mode"))
    }

    /**
     * When the user interrupts as a user message, the original text is output directly without the system notification prefix - otherwise the UI will be rendered as
     * The system prompt bar and the text of the completion notification will also be misjudged.
     */
    @Test
    fun message_userMessageIsPlainUserText() {
        val text = AgentNotificationFormatter.buildMessage(listOf(userMessage))

        assertEquals(userMessage.message, text)
        assertFalse(text.startsWith(BACKGROUND_NOTIFICATION_PREFIX))
        assertFalse(text.contains("not a message from the user"))
    }

    /** The JSON form injected by hitchhiking: kind=user_message, notice indicates that it is input by the user rather than a system event. */
    @Test
    fun jsonArray_userMessageCarriesUserNotice() {
        val array = AgentNotificationFormatter.buildJsonArray(listOf(userMessage))
        val obj = array[0] as JsonObject

        assertEquals("user_message", (obj["kind"] as JsonPrimitive).content)
        assertEquals("message", (obj["status"] as JsonPrimitive).content)
        assertEquals(userMessage.message, (obj["message"] as JsonPrimitive).content)
        assertTrue((obj["notice"] as JsonPrimitive).content.contains("user"))
        assertFalse((obj["notice"] as JsonPrimitive).content.contains("not a message from the user"))
    }
}
