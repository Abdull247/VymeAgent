package vyme.ai.agent.feature.agent.domain.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The consumption semantics of the notification queue: peek does not remove, ack only removes confirmed items, drain is removed atomically, and multiple sessions do not interfere with each other.
 * These properties ensure that the same background notification will not be delivered by both the tool result and the hidden path at the end of this round.
 */
class AgentNotificationCenterTest {

    private fun task(id: String) = PendingNotification(
        kind = AgentNotificationKind.BACKGROUND_TASK,
        sourceId = id,
        title = "build $id",
        outcome = NotificationOutcome.COMPLETED,
        exitCode = 0
    )

    @Test
    fun peek_doesNotRemove() {
        val center = AgentNotificationCenter()
        center.enqueue("s1", task("term-1"))

        assertEquals(1, center.peek("s1").size)
        assertEquals(1, center.peek("s1").size)
        assertEquals(1, center.pendingCount("s1"))
    }

    @Test
    fun ack_removesOnlyAckedItems() {
        val center = AgentNotificationCenter()
        center.enqueue("s1", task("term-1"))
        val peeked = center.peek("s1")
        // Newly arrived events after peek should not be accidentally deleted by this ack.
        center.enqueue("s1", task("term-2"))

        center.ack("s1", peeked.map { it.seq })

        val remaining = center.peek("s1")
        assertEquals(1, remaining.size)
        assertEquals("term-2", remaining.first().sourceId)
    }

    @Test
    fun drain_takesAllAndClears() {
        val center = AgentNotificationCenter()
        center.enqueue("s1", task("term-1"))
        center.enqueue("s1", task("term-2"))

        val drained = center.drain("s1")

        assertEquals(listOf("term-1", "term-2"), drained.map { it.sourceId })
        assertEquals(0, center.pendingCount("s1"))
        assertTrue(center.drain("s1").isEmpty())
    }

    @Test
    fun sessionsAreIsolated() {
        val center = AgentNotificationCenter()
        center.enqueue("s1", task("term-1"))
        center.enqueue("s2", task("term-2"))

        center.clear("s1")

        assertEquals(0, center.pendingCount("s1"))
        assertEquals(1, center.pendingCount("s2"))
    }

    @Test
    fun clearAll_removesEverySession() {
        val center = AgentNotificationCenter()
        center.enqueue("s1", task("term-1"))
        center.enqueue("s2", task("term-2"))

        center.clearAll()

        assertEquals(0, center.pendingCount("s1"))
        assertEquals(0, center.pendingCount("s2"))
    }
}
