package vyme.ai.agent.core.ui.mascot

/** One eye phase: show [frame], hold it, then continue. */
internal data class MascotStep(
    val frame: Int,
    val holdMs: Long,
    val fadeMs: Long,
    val effect: MascotShake? = null,
)

/** One idle beat: the steps to play, the mood it leaves behind and the next delay range. */
internal class MascotBeat(
    val steps: List<MascotStep>,
    val endMood: MascotMood,
    val nextDelay: LongRange,
)

/** A wiggle request. [id] changes on every request so the renderer plays repeated shakes. */
data class MascotShakeEvent(val kind: MascotShake, val id: Long)

internal class BeatWeight(
    val id: String,
    val weight: Float,
    val cooldownMs: Long = 0,
)

/** Weighted idle beats. Cooldowns keep shakes, rests and delight bursts apart. */
internal val CURIOUS_BEATS = listOf(
    BeatWeight("blink", 40f),
    BeatWeight("focus", 14f),
    BeatWeight("smile", 19f),
    BeatWeight("delight", 8f, cooldownMs = 7000),
    BeatWeight("rest", 6f, cooldownMs = 12000),
    BeatWeight("shake", 6f, cooldownMs = 9000),
    BeatWeight("hold", 7f),
)

internal val CONTENT_BEATS = listOf(
    BeatWeight("blink", 36f),
    BeatWeight("glance", 18f),
    BeatWeight("delight", 12f, cooldownMs = 7000),
    BeatWeight("rest", 9f, cooldownMs = 12000),
    BeatWeight("shake", 8f, cooldownMs = 9000),
    BeatWeight("hold", 17f),
)
