package vyme.ai.agent.feature.settings.data.repository

import vyme.ai.agent.feature.settings.domain.model.AIProviderConfig
import vyme.ai.agent.feature.settings.domain.model.KeyRotationStrategy
import vyme.ai.agent.feature.settings.domain.model.ProviderKey
import vyme.ai.agent.feature.settings.domain.model.ProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderKeyRotatorTest {

    private fun config(
        id: String = "provider-1",
        apiKey: String = "key-1",
        apiKeys: List<ProviderKey> = emptyList(),
        multiKeyEnabled: Boolean = false,
        keyRotationStrategy: KeyRotationStrategy = KeyRotationStrategy.SEQUENTIAL,
        keyFailoverThreshold: Int = 2,
        keyCooldownMinutes: Int = 5
    ) = AIProviderConfig(
        id = id,
        name = "Test Provider",
        type = ProviderType.OPENAI,
        apiKey = apiKey,
        baseUrl = "https://example.com",
        defaultModel = "gpt-test",
        multiKeyEnabled = multiKeyEnabled,
        apiKeys = apiKeys,
        keyRotationStrategy = keyRotationStrategy,
        keyFailoverThreshold = keyFailoverThreshold,
        keyCooldownMinutes = keyCooldownMinutes
    )

    /** Multi-Key mode: effectiveApiKeys takes apiKeys (non-empty ones after removing blanks). */
    private fun multiKeyConfig(
        keys: List<String>,
        strategy: KeyRotationStrategy = KeyRotationStrategy.SEQUENTIAL,
        threshold: Int = 2,
        cooldownMinutes: Int = 5,
        id: String = "provider-1"
    ) = config(
        id = id,
        apiKey = "unused",
        apiKeys = keys.map { ProviderKey(it) },
        multiKeyEnabled = true,
        keyRotationStrategy = strategy,
        keyFailoverThreshold = threshold,
        keyCooldownMinutes = cooldownMinutes
    )

    // ---------- activeKey ----------

    /** Single Key is returned directly without any selection logic. */
    @Test
    fun activeKey_singleKey_returnsIt() {
        val rotator = ProviderKeyRotator()

        assertEquals("key-1", rotator.activeKey(config(), "session-1"))
    }

    /** Returns null when there is no available Key (single Key is empty, multiple Keys are not configured). */
    @Test
    fun activeKey_emptyKeys_returnsNull() {
        val rotator = ProviderKeyRotator()

        assertNull(rotator.activeKey(config(apiKey = ""), "session-1"))
    }

    /** Sequential strategy: Multiple calls in the same session stick to the same Key (the server prompt cache is isolated by Key). */
    @Test
    fun activeKey_sequential_sameSessionIsSticky() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"))

        val first = rotator.activeKey(cfg, "session-1")
        repeat(5) {
            assertEquals(first, rotator.activeKey(cfg, "session-1"))
        }
    }

    /** Sequential strategy: Different sessions start from the first uncooled Key. */
    @Test
    fun activeKey_sequential_newSessionStartsFromFirst() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"))

        assertEquals("key-a", rotator.activeKey(cfg, "session-1"))
        assertEquals("key-a", rotator.activeKey(cfg, "session-2"))
        assertEquals("key-a", rotator.activeKey(cfg, "session-3"))
    }

    /** Polling strategy: New sessions take turns to get the starting key. */
    @Test
    fun activeKey_roundRobin_rotatesStartingKeyPerNewSession() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(
            keys = listOf("key-a", "key-b", "key-c"),
            strategy = KeyRotationStrategy.ROUND_ROBIN
        )

        assertEquals("key-a", rotator.activeKey(cfg, "session-1"))
        assertEquals("key-b", rotator.activeKey(cfg, "session-2"))
        assertEquals("key-c", rotator.activeKey(cfg, "session-3"))
        assertEquals("key-a", rotator.activeKey(cfg, "session-4"))
    }

    /** Under the polling strategy, the same session still sticks to the same Key and does not drift with the cursor. */
    @Test
    fun activeKey_roundRobin_sameSessionStaysSticky() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(
            keys = listOf("key-a", "key-b"),
            strategy = KeyRotationStrategy.ROUND_ROBIN
        )

        val first = rotator.activeKey(cfg, "session-1")
        repeat(3) {
            assertEquals(first, rotator.activeKey(cfg, "session-1"))
        }
        // Other sessions are not affected and continue to rotate
        assertEquals("key-b", rotator.activeKey(cfg, "session-2"))
    }

    /** No binding is established when sessionId is null: the polling strategy advances the cursor every time it is called. */
    @Test
    fun activeKey_nullSession_roundRobinAdvancesEveryCall() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(
            keys = listOf("key-a", "key-b"),
            strategy = KeyRotationStrategy.ROUND_ROBIN
        )

        assertEquals("key-a", rotator.activeKey(cfg, null))
        assertEquals("key-b", rotator.activeKey(cfg, null))
        assertEquals("key-a", rotator.activeKey(cfg, null))
    }

    /** Cooling Keys are not selected for new sessions. */
    @Test
    fun activeKey_skipsCoolingDownKey() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"), cooldownMinutes = 60)

        // First create a configuration snapshot and select key-a. Then key-a fails continuously and reaches the threshold and enters cooling mode.
        rotator.activeKey(cfg, "session-1")
        rotator.reportFailure("provider-1", "session-1", "key-a")
        rotator.reportFailure("provider-1", "session-1", "key-a")

        // New sessions can no longer select key-a that is in cooling mode.
        assertEquals("key-b", rotator.activeKey(cfg, "session-2"))
    }

    // ---------- currentKey ----------

    /** currentKey returns the Key selected by activeKey last time. */
    @Test
    fun currentKey_returnsLastSelectedKey() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"))

        rotator.activeKey(cfg, "session-1") // Select key-a

        assertEquals("key-a", rotator.currentKey(cfg))
    }

    /** currentKey does not advance the polling cursor: the first new session after a read-only call still starts from the original cursor position. */
    @Test
    fun currentKey_doesNotAdvanceRoundRobinCursor() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(
            keys = listOf("key-a", "key-b"),
            strategy = KeyRotationStrategy.ROUND_ROBIN
        )

        // Only call currentKey (do not call activeKey)
        rotator.currentKey(cfg)
        rotator.currentKey(cfg)

        // The cursor is not advanced and the first new session still starts at key-a
        assertEquals("key-a", rotator.activeKey(cfg, "session-1"))
    }

    /** During cold start (without any historical calls), currentKey returns the first uncooled Key. */
    @Test
    fun currentKey_noSelection_returnsFirstUsableKey() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"))

        // currentKey does not rely on the configuration snapshot created by activeKey and is directly available
        assertEquals("key-a", rotator.currentKey(cfg))
    }

    // ---------- reportFailure ----------

    /** Immediate switch after failure: no cumulative count, the switch result will be returned upon first reporting. */
    @Test
    fun reportFailure_switchesImmediately() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"))

        rotator.activeKey(cfg, "session-1") // Create configuration snapshot

        val switched = rotator.reportFailure("provider-1", "session-1", "key-a")

        assertNotNull(switched)
        assertEquals("key-b", switched!!.newKey)
        assertEquals(2, switched.newIndex)
        assertEquals(2, switched.total)
    }

    /** After failed switchover, rebind the session to a new Key: all subsequent calls in the same session will use the new Key. */
    @Test
    fun reportFailure_rebindsSessionToNewKey() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"))

        rotator.activeKey(cfg, "session-1") // key-a

        val switched = rotator.reportFailure("provider-1", "session-1", "key-a")

        assertNotNull(switched)
        assertEquals("key-b", switched!!.newKey)
        assertEquals(2, switched.newIndex)
        assertEquals(2, switched.total)
        // Session rebind to new Key
        assertEquals("key-b", rotator.activeKey(cfg, "session-1"))
    }

    /** Returns null directly when the configuration snapshot has not been created (activeKey has not been called). */
    @Test
    fun reportFailure_withoutPriorSetup_returnsNull() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"))

        assertNull(rotator.reportFailure("provider-1", "session-1", "key-a"))
    }

    /** There is no switch target for single Key configuration: return null. */
    @Test
    fun reportFailure_singleKey_returnsNull() {
        val rotator = ProviderKeyRotator()
        val cfg = config()

        rotator.activeKey(cfg, "session-1")

        assertNull(rotator.reportFailure("provider-1", "session-1", "key-1"))
        assertNull(rotator.reportFailure("provider-1", "session-1", "key-1"))
    }

    /** Report Key that does not belong to the provider: return null. */
    @Test
    fun reportFailure_unknownKey_returnsNull() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"))

        rotator.activeKey(cfg, "session-1")

        assertNull(rotator.reportFailure("provider-1", "session-1", "key-unknown"))
    }

    /** After failed switching, the original Key enters cooling (when the cooling time is non-zero). */
    @Test
    fun reportFailure_switchAppliesCooldown() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"), cooldownMinutes = 60)

        rotator.activeKey(cfg, "session-1") // key-a
        rotator.reportFailure("provider-1", "session-1", "key-a")
        rotator.reportFailure("provider-1", "session-1", "key-a")

        // key-a is cooling down. It will no longer be selected for new sessions.
        assertEquals("key-b", rotator.activeKey(cfg, "session-2"))
    }

    /** A cooling time of 0 means no cooling: the original Key can still be selected by the new session after switching. */
    @Test
    fun reportFailure_cooldownZero_noCooldownApplied() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"), cooldownMinutes = 0)

        rotator.activeKey(cfg, "s1") // key-a
        rotator.reportFailure("provider-1", "s1", "key-a")
        rotator.reportFailure("provider-1", "s1", "key-a")

        // No cooling, key-a is available again; new sessions start from the first uncooled Key under the sequential policy
        assertEquals("key-a", rotator.activeKey(cfg, "s2"))
    }

    /** Failed switching under the polling strategy will also take effect, and the switching will continue to advance the polling cursor. */
    @Test
    fun reportFailure_roundRobin_switchesAndAdvancesCursor() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(
            keys = listOf("key-a", "key-b", "key-c"),
            strategy = KeyRotationStrategy.ROUND_ROBIN
        )

        rotator.activeKey(cfg, "s1") // key-a (cursor 0→1)
        val switched = rotator.reportFailure("provider-1", "s1", "key-a")

        // Cursor=1: Candidate [b,c,a], avoid key-a → key-b
        assertEquals("key-b", switched!!.newKey)
        // The cursor is advanced (1→2), and the next new session starts from key-c
        assertEquals("key-c", rotator.activeKey(cfg, "s2"))
    }

    /** Keys that have been tried will no longer be returned repeatedly; null will be returned when all candidates have been tried. */
    @Test
    fun reportFailure_excludesTriedKeysAndReturnsNullWhenExhausted() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b", "key-c"))

        rotator.activeKey(cfg, "session-1")
        val switched = rotator.reportFailure(
            "provider-1", "session-1", "key-c", setOf("key-a", "key-b", "key-c")
        )

        assertNull(switched)
    }

    /** The current Key will not be cooled down when there are no switchable candidates to avoid locking the last available Key. */
    @Test
    fun reportFailure_noAlternative_doesNotCoolDownCurrentKey() {
        val rotator = ProviderKeyRotator()
        val cfg = multiKeyConfig(keys = listOf("key-a", "key-b"), cooldownMinutes = 60)

        rotator.activeKey(cfg, "s1") // key-a
        rotator.reportFailure("provider-1", "s1", "key-a") // Switch to key-b, key-a cool down

        // key-b is the last available candidate: return null without cooling it
        assertNull(rotator.reportFailure("provider-1", "s1", "key-b"))
        assertEquals("key-b", rotator.activeKey(cfg, "s2"))
    }

    // ---------- Weighted polling ----------

    /** Weighted polling: New sessions are allocated according to weight ratio (at 1:3, the high-weight Key is approximately three times the low-weight Key). */
    @Test
    fun activeKey_weightedRoundRobin_distributesByWeight() {
        val rotator = ProviderKeyRotator()
        val cfg = config(
            apiKeys = listOf(ProviderKey("key-a", 1), ProviderKey("key-b", 3)),
            multiKeyEnabled = true,
            keyRotationStrategy = KeyRotationStrategy.ROUND_ROBIN
        )

        val counts = mutableMapOf<String, Int>()
        repeat(40) { i ->
            val key = rotator.activeKey(cfg, "session-$i")!!
            counts[key] = (counts[key] ?: 0) + 1
        }

        assertEquals(10, counts["key-a"])
        assertEquals(30, counts["key-b"])
    }

    /** Keys with weight ≤ 0 do not participate in scheduling: they will never be selected under polling. */
    @Test
    fun activeKey_nonPositiveWeightIsExcluded() {
        val rotator = ProviderKeyRotator()
        val cfg = config(
            apiKeys = listOf(ProviderKey("key-a", 0), ProviderKey("key-b", 1)),
            multiKeyEnabled = true,
            keyRotationStrategy = KeyRotationStrategy.ROUND_ROBIN
        )

        repeat(5) { i ->
            assertEquals("key-b", rotator.activeKey(cfg, "session-$i"))
        }
    }

    /** When all Key weights are ≤ 0, there is no schedulable Key and null is returned. */
    @Test
    fun activeKey_allNonPositiveWeights_returnsNull() {
        val rotator = ProviderKeyRotator()
        val cfg = config(
            apiKeys = listOf(ProviderKey("key-a", 0), ProviderKey("key-b", 0)),
            multiKeyEnabled = true
        )

        assertNull(rotator.activeKey(cfg, "session-1"))
    }
}