package vyme.ai.agent.feature.settings.data.repository

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.settings.domain.model.AIProviderConfig
import vyme.ai.agent.feature.settings.domain.model.KeyRotationStrategy
import vyme.ai.agent.feature.settings.domain.model.ProviderKey
import javax.inject.Inject
import javax.inject.Singleton

/** The result of a Key switch, for the caller to rewrite the credentials and prompt "Switched to the Nth Key". */
data class KeySwitchResult(
    val newKey: String,
    /** New Key serial number starting from 1. */
    val newIndex: Int,
    val total: Int
)

/**
 * Multiple Key Rotator: Decide which API Key a provider should use for a session, and switch to the next one when the Key is unavailable.
 *
 * The status is all in runtime memory state and does not fall into the library: after the process is restarted, it returns to the first Key and the cooling record is cleared - the meaning of multiple keys is
 * When encountering authentication/quota/current limiting issues, it can be bypassed immediately, and there is no semantics that must be maintained across processes.
 *
 * **Session stickiness** is the core constraint here: the server prompt cache is isolated by API Key, and the same session will change the Key on a request-by-request basis.
 * Each round falls on an uncached Key, the cache hit rate returns to zero, and the cost and first word delay deteriorate together. So it is only fetched for the first time in the session
 * Key or the current Key will be changed only when it is judged to be unavailable. In other cases, the same Key will always be stuck.
 */
@Singleton
class ProviderKeyRotator @Inject constructor() {

    /** Configured by the provider Key recorded in the most recent [activeKey], for reading candidates and cooling time when failure is reported. */
    private data class KeySetup(
        val keys: List<ProviderKey>,
        val strategy: KeyRotationStrategy,
        val cooldownMillis: Long
    )

    private val lock = Any()

    private val setups = mutableMapOf<String, KeySetup>()

    /** providerId + Key → Cooling expiration timestamp (milliseconds). */
    private val cooldownUntil = mutableMapOf<String, Long>()

    /** providerId → Key value → Current weight of smooth weighted polling (runtime memory state). */
    private val weightedState = mutableMapOf<String, MutableMap<String, Long>>()

    /** providerId → The most recently selected Key, used for bypass requests such as balance inquiries to obtain the "current active Key". */
    private val lastSelected = mutableMapOf<String, String>()

    /**
     * providerId + sessionId → Key to which the session is stuck. There is no upper bound on the number of sessions, and the access sequence LRU is used to hold the memory.
     * The old session that has been eliminated can just request to redistribute the key next time. There is no correctness problem.
     */
    private val sessionKeys = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_TRACKED_SESSIONS
    }

    /**
     * Get the Key currently used by [config] on [sessionId]; there is no available Key, or all Keys return null when cooling down.
     * At the same time, it takes a snapshot of the provider's Key configuration for subsequent [reportFailure] use.
     */
    fun activeKey(config: AIProviderConfig, sessionId: String?): String? {
        val keys = config.effectiveApiKeys
        if (keys.isEmpty()) return null
        synchronized(lock) {
            setups[config.id] = KeySetup(
                keys = keys,
                strategy = config.keyRotationStrategy,
                cooldownMillis = config.keyCooldownMinutes.coerceAtLeast(0) * 60_000L
            )

            val bindKey = sessionId?.let { sessionBinding(config.id, it) }
            val bound = bindKey?.let { sessionKeys[bindKey] }
            if (bound != null && keys.any { it.value == bound } && !isCoolingDown(config.id, bound)) return bound

            val chosen = pick(config.id, keys, config.keyRotationStrategy, exclude = emptySet()) ?: return null
            if (bindKey != null) sessionKeys[bindKey] = chosen
            lastSelected[config.id] = chosen
            return chosen
        }
    }

    /**
     * Read-only access to the currently active Key of the provider: no session binding is established, and the polling cursor is not advanced.
     * is used for bypass requests such as balance inquiries - they should reflect "which Key is being used in the chat" and should not interfere with the rotation rhythm.
     */
    fun currentKey(config: AIProviderConfig): String? {
        val keys = config.effectiveApiKeys
        if (keys.isEmpty()) return null
        synchronized(lock) {
            val last = lastSelected[config.id]
            if (last != null && keys.any { it.value == last } && !isCoolingDown(config.id, last)) return last
            return keys.firstOrNull { !isCoolingDown(config.id, it.value) }?.value ?: keys.first().value
        }
    }

    /**
     * Report a failure attributable to [key]: **immediately** switch to the next available Key, put [key] into cooldown and rebind the session,
     * Returns the switching result; returns null when there are no switchable candidates (candidates have been tried, or all are cooling down) - **no cooling** [key] at this time,
     * Avoid locking the last available Key and preventing users from making requests for a period of time.
     *
     * [triedKeys] is the Key that has been tried in this request (including [key] itself), which is used to avoid trying the same Key repeatedly in the same request.
     */
    fun reportFailure(
        providerId: String,
        sessionId: String?,
        key: String,
        triedKeys: Set<String> = emptySet()
    ): KeySwitchResult? {
        synchronized(lock) {
            val setup = setups[providerId] ?: return null
            if (setup.keys.none { it.value == key }) return null

            // First confirm that there are switchable candidates. If not, don’t cool down - cooling down the last available Key will only make the user completely unavailable for a period of time.
            val next = pick(providerId, setup.keys, setup.strategy, exclude = triedKeys + key) ?: return null
            if (setup.cooldownMillis > 0) {
                cooldownUntil[stateKey(providerId, key)] = System.currentTimeMillis() + setup.cooldownMillis
            }
            sessionId?.let { sessionKeys[sessionBinding(providerId, it)] = next }
            lastSelected[providerId] = next
            val index = setup.keys.indexOfFirst { it.value == next } + 1
            FileLogger.i(TAG, "Key switching provider=$providerId ${key.masked()} → ${next.masked()} (No. $index/${setup.keys.size})")
            return KeySwitchResult(newKey = next, newIndex = index, total = setup.keys.size)
        }
    }

    /**
     * Select an optional Key according to the strategy: exclude [exclude] (already tried this time) and keys in cooling, and those with weight ≤ 0 will not participate;
     * Returns null if no options are available. Without a rollback of "return to the earliest expired key and try again after full cooldown" - that would be equivalent to using a Key that is known to be unavailable.
     */
    private fun pick(
        providerId: String,
        keys: List<ProviderKey>,
        strategy: KeyRotationStrategy,
        exclude: Set<String>
    ): String? {
        val participants = keys.filter {
            it.weight > 0 && it.value !in exclude && !isCoolingDown(providerId, it.value)
        }
        if (participants.isEmpty()) return null
        return when (strategy) {
            KeyRotationStrategy.SEQUENTIAL -> participants.first().value
            KeyRotationStrategy.ROUND_ROBIN -> weightedRoundRobin(providerId, participants)
        }
    }

    /**
     * Smooth weighted round robin (SWRR): In each round, add its own weight to each candidate, take the one with the highest current weight, and then subtract the total candidate weight from the selected candidate.
     * There is no need to expand into a virtual list by weight, the weight can reach millions; it is evenly distributed and does not always fall on the same Key.
     */
    private fun weightedRoundRobin(providerId: String, participants: List<ProviderKey>): String {
        val current = weightedState.getOrPut(providerId) { mutableMapOf() }
        var total = 0L
        var best = participants.first()
        var bestWeight = Long.MIN_VALUE
        for (candidate in participants) {
            val next = (current[candidate.value] ?: 0L) + candidate.weight
            current[candidate.value] = next
            total += candidate.weight
            if (next > bestWeight) {
                bestWeight = next
                best = candidate
            }
        }
        current[best.value] = (current[best.value] ?: 0L) - total
        return best.value
    }

    private fun isCoolingDown(providerId: String, key: String): Boolean {
        val until = cooldownUntil[stateKey(providerId, key)] ?: return false
        if (System.currentTimeMillis() >= until) {
            cooldownUntil.remove(stateKey(providerId, key))
            return false
        }
        return true
    }

    private fun stateKey(providerId: String, key: String) = "$providerId\u0000$key"

    private fun sessionBinding(providerId: String, sessionId: String) = "$providerId\u0000$sessionId"

    /** Log desensitization: Only the last 4 digits are left to avoid writing the complete key into the log file. */
    private fun String.masked(): String = if (length <= 4) "****" else "****${takeLast(4)}"

    private companion object {
        const val TAG = "ProviderKeyRotator"
        const val MAX_TRACKED_SESSIONS = 200
    }
}
