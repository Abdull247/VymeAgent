package vyme.ai.agent.core.ui.mascot

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Drives the seven-frame Vyme mascot: blink loop, mood changes, greets and wiggles.
 *
 * This class is reusable outside the mascot composable. It only owns state and timing;
 * [VymeMascot] renders it. Create one with [rememberMascotAnimator] and call [start]
 * when the mascot becomes visible.
 *
 * Rules kept from the original study:
 * - The current frame stays fully opaque and the next frame fades in on top of it, so the
 *   body never dims in the middle of a crossfade.
 * - Every hold, fade and delay comes from a range, and cooldowns stop actions from clustering.
 * - One token guards the loop: a new action cancels the old one and its scheduled beat.
 */
@Stable
class MascotAnimator(
    private val scope: CoroutineScope,
    private val random: Random = Random.Default,
) {
    /** One alpha per frame id - 1. Only opacity changes; alignment lives in [MascotFrames]. */
    internal val layers: List<Animatable<Float, AnimationVector1D>> =
        MascotFrames.all.map { Animatable(0f) }

    var currentFrame by mutableIntStateOf(1)
        private set

    var mood by mutableStateOf(MascotMood.CURIOUS)
        private set

    var shakeEvent by mutableStateOf<MascotShakeEvent?>(null)
        private set

    var reducedMotion by mutableStateOf(false)
        private set

    var isStarted by mutableStateOf(false)
        private set

    var isPaused by mutableStateOf(false)
        private set

    private var hasVisibleBase = false
    private var token = 0
    private var fadeToken = 0
    private var loopJob: Job? = null
    private var actionJob: Job? = null
    private var fadeJob: Job? = null
    private var lastAction: String? = null
    private var lastShake = Long.MIN_VALUE
    private var lastRest = Long.MIN_VALUE
    private var lastDelight = Long.MIN_VALUE
    private var hidden = false
    private var wasRunningBeforeHidden = false

    /** Wakes the mascot up and starts the idle loop. Safe to call more than once. */
    fun start() {
        if (isStarted) return
        isStarted = true
        showFrame(1, fadeMs = 0)
        scheduleIntro()
    }

    /** Releases every job and timer. The animator can be started again afterwards. */
    fun release() {
        token++
        loopJob?.cancel()
        actionJob?.cancel()
        fadeJob?.cancel()
        fadeJob = null
        loopJob = null
        actionJob = null
        isStarted = false
        isPaused = false
        hidden = false
        wasRunningBeforeHidden = false
        hasVisibleBase = false
        layers.forEach { layer -> scope.launch { layer.snapTo(0f) } }
    }

    fun pause() {
        if (!isStarted || isPaused) return
        isPaused = true
        token++
        loopJob?.cancel()
        actionJob?.cancel()
        loopJob = null
        actionJob = null
    }

    fun resume() {
        if (!isStarted || !isPaused) return
        isPaused = false
        moveToMoodBase(delayRange = 700L..1500L)
    }

    fun toggle() {
        if (isPaused) resume() else pause()
    }

    fun applyReducedMotion(value: Boolean) {
        reducedMotion = value
    }

    /** Called when the host leaves the screen: stops the loop and the current action. */
    fun onHidden() {
        if (!isStarted) return
        hidden = true
        wasRunningBeforeHidden = !isPaused
        token++
        loopJob?.cancel()
        actionJob?.cancel()
        loopJob = null
        actionJob = null
    }

    /** Called when the host comes back: settles on the mood base and continues. */
    fun onVisible() {
        if (!isStarted || !hidden) return
        hidden = false
        if (isPaused || !wasRunningBeforeHidden) return
        wasRunningBeforeHidden = false
        moveToMoodBase(delayRange = 1000L..1900L)
    }

    // region frames

    /** Fades [id] in on top of the current base. A fade of 0 switches at once. */
    internal fun showFrame(id: Int, fadeMs: Int) {
        val layer = layers.getOrNull(id - 1) ?: return
        currentFrame = id
        val fade = if (reducedMotion) fadeMs.coerceAtMost(80) else fadeMs

        if (!hasVisibleBase || fade <= 0) {
            settleOn(id)
            return
        }

        fadeToken += 1
        val myToken = fadeToken
        fadeJob?.cancel()
        fadeJob = scope.launch {
            layer.animateTo(1f, tween(durationMillis = fade, easing = LinearEasing))
            if (myToken == fadeToken && currentFrame == id) settleOn(id)
        }
    }

    /** Makes [id] the only fully opaque layer. */
    private fun settleOn(id: Int) {
        fadeToken += 1
        fadeJob?.cancel()
        fadeJob = null
        hasVisibleBase = true
        val snapshot = layers.map { it.value }
        scope.launch {
            layers.forEachIndexed { index, layer ->
                val target = if (index == id - 1) 1f else 0f
                if (snapshot[index] != target) layer.snapTo(target)
            }
        }
    }

    // endregion

    // region loop

    private fun scheduleIntro() {
        token += 1
        val myToken = token
        actionJob?.cancel()
        actionJob = scope.launch {
            val steps = listOf(
                MascotStep(1, holdMs = 520, fadeMs = 0),
                MascotStep(2, holdMs = 180, fadeMs = 180),
                MascotStep(6, holdMs = 220, fadeMs = 190),
                MascotStep(7, holdMs = 0, fadeMs = 300),
            )
            if (!runSteps(steps, myToken)) return@launch
            mood = MascotMood.CURIOUS
            scheduleNext(1500L..2800L)
        }
    }

    private fun scheduleNext(range: LongRange) {
        loopJob?.cancel()
        if (!isStarted || isPaused || hidden) return
        var wait = randomBetween(range)
        if (random.nextFloat() < 0.12f) wait += randomBetween(1200L..2600L)
        loopJob = scope.launch {
            delay(wait)
            runNextBeat()
        }
    }

    private fun runNextBeat() {
        if (!isStarted || isPaused || hidden) return
        val action = pickBeat()
        lastAction = action
        if (action == "hold") {
            scheduleNext(1100L..2400L)
            return
        }

        val now = SystemClock.uptimeMillis()
        val beat = buildAction(action)
        when (action) {
            "shake" -> lastShake = now
            "rest" -> lastRest = now
            "delight" -> lastDelight = now
        }

        token += 1
        val myToken = token
        actionJob?.cancel()
        actionJob = scope.launch {
            if (!runSteps(beat.steps, myToken)) return@launch
            mood = beat.endMood
            scheduleNext(beat.nextDelay)
        }
    }

    private fun pickBeat(): String {
        val table = if (mood == MascotMood.CURIOUS) CURIOUS_BEATS else CONTENT_BEATS
        val now = SystemClock.uptimeMillis()

        var total = 0f
        val weights = table.map { item ->
            var weight = item.weight
            if (item.id == lastAction) {
                weight *= when (item.id) {
                    "blink" -> 0.35f
                    "hold" -> 0.2f
                    else -> 0.55f
                }
            }
            if (item.cooldownMs > 0 && now - lastCooldown(item.id) < item.cooldownMs) weight = 0f
            total += weight
            item.id to weight
        }
        if (total <= 0f) return "blink"

        var roll = random.nextFloat() * total
        for ((id, weight) in weights) {
            roll -= weight
            if (roll <= 0f) return id
        }
        return "blink"
    }

    private fun lastCooldown(action: String): Long = when (action) {
        "shake" -> lastShake
        "rest" -> lastRest
        "delight" -> lastDelight
        else -> Long.MIN_VALUE / 2
    }

    private suspend fun runSteps(steps: List<MascotStep>, myToken: Int): Boolean {
        for ((index, step) in steps.withIndex()) {
            if (myToken != token) return false
            val isLast = index == steps.lastIndex
            val fade = if (isLast) step.fadeMs else minOf(step.fadeMs, (step.holdMs - 16).coerceAtLeast(0))
            showFrame(step.frame, fade.toInt())
            step.effect?.let { playShake(it) }
            if (step.holdMs > 0) {
                delay(step.holdMs)
                if (myToken != token) return false
            }
        }
        return myToken == token
    }

    private fun runAction(
        steps: List<MascotStep>,
        endMood: MascotMood,
        nextDelay: LongRange,
    ) {
        settleOn(currentFrame)
        token += 1
        val myToken = token
        actionJob?.cancel()
        actionJob = scope.launch {
            if (!runSteps(steps, myToken)) return@launch
            mood = endMood
            if (!isPaused) scheduleNext(nextDelay)
        }
    }

    /** Walks the shortest path from the current frame back to the mood base. */
    private fun moveToMoodBase(delayRange: LongRange) {
        val base = mood.baseFrame
        val steps = pathToBase(base, currentFrame)
        if (steps.isEmpty()) {
            scheduleNext(delayRange)
            return
        }
        runAction(steps, endMood = mood, nextDelay = delayRange)
    }

    private fun pathToBase(target: Int, from: Int): List<MascotStep> {
        if (from == target) return emptyList()
        val queue = ArrayDeque(listOf(listOf(from)))
        val seen = mutableSetOf(from)
        while (queue.isNotEmpty()) {
            val path = queue.removeFirst()
            for (next in MascotFrames.edges[path.last()].orEmpty()) {
                if (!seen.add(next)) continue
                val nextPath = path + next
                if (next == target) {
                    return nextPath.drop(1).mapIndexed { index, frame ->
                        val isLast = index == nextPath.size - 2
                        MascotStep(
                            frame = frame,
                            holdMs = if (isLast) 0 else randomBetween(100L..170L),
                            fadeMs = if (isLast) randomBetween(200L..280L) else randomBetween(110L..160L),
                        )
                    }
                }
                queue.addLast(nextPath)
            }
        }
        return listOf(MascotStep(target, holdMs = 0, fadeMs = 240))
    }

    private fun randomBetween(range: LongRange): Long =
        range.first + (random.nextDouble() * (range.last - range.first + 1)).toLong()

    // endregion

    // region actions

    /** Short hello reaction with the brightest eyes. */
    fun greet() {
        if (!isStarted || isPaused) return
        val fromContent = mood == MascotMood.CONTENT
        val steps = if (fromContent) {
            listOf(
                MascotStep(2, holdMs = randomBetween(80L..110L), fadeMs = 90),
                MascotStep(3, holdMs = randomBetween(180L..240L), fadeMs = 140, effect = MascotShake.HELLO),
                MascotStep(4, holdMs = randomBetween(140L..190L), fadeMs = 120),
                MascotStep(5, holdMs = randomBetween(650L..850L), fadeMs = 220),
            )
        } else {
            listOf(
                MascotStep(2, holdMs = randomBetween(90L..120L), fadeMs = 90),
                MascotStep(3, holdMs = randomBetween(190L..250L), fadeMs = 140, effect = MascotShake.HELLO),
                MascotStep(4, holdMs = randomBetween(140L..190L), fadeMs = 120),
                MascotStep(5, holdMs = randomBetween(650L..850L), fadeMs = 220),
                MascotStep(6, holdMs = randomBetween(130L..180L), fadeMs = 130),
                MascotStep(7, holdMs = 0, fadeMs = randomBetween(220L..300L)),
            )
        }
        runAction(steps, if (fromContent) MascotMood.CONTENT else MascotMood.CURIOUS, 1500L..2600L)
    }

    /** Playful wiggle with a bright eye sequence. */
    fun shake() {
        if (!isStarted || isPaused) return
        val fromContent = mood == MascotMood.CONTENT
        val steps = if (fromContent) {
            listOf(
                MascotStep(4, holdMs = randomBetween(120L..170L), fadeMs = 130),
                MascotStep(3, holdMs = randomBetween(200L..260L), fadeMs = 140, effect = MascotShake.PLAYFUL),
                MascotStep(4, holdMs = randomBetween(140L..190L), fadeMs = 120),
                MascotStep(5, holdMs = randomBetween(550L..750L), fadeMs = 200),
            )
        } else {
            listOf(
                MascotStep(2, holdMs = randomBetween(80L..110L), fadeMs = 90),
                MascotStep(5, holdMs = randomBetween(110L..160L), fadeMs = 120),
                MascotStep(3, holdMs = randomBetween(200L..260L), fadeMs = 140, effect = MascotShake.PLAYFUL),
                MascotStep(4, holdMs = randomBetween(140L..190L), fadeMs = 120),
                MascotStep(5, holdMs = randomBetween(500L..700L), fadeMs = 200),
                MascotStep(6, holdMs = randomBetween(120L..170L), fadeMs = 130),
                MascotStep(7, holdMs = 0, fadeMs = randomBetween(200L..280L)),
            )
        }
        lastShake = SystemClock.uptimeMillis()
        runAction(steps, if (fromContent) MascotMood.CONTENT else MascotMood.CURIOUS, 1800L..3200L)
    }

    private fun playShake(kind: MascotShake) {
        if (reducedMotion) return
        shakeEvent = MascotShakeEvent(kind, shakeEvent?.id?.plus(1) ?: 1L)
    }

    private fun buildAction(action: String): MascotBeat = when (action) {
        "blink" -> {
            val slow = random.nextFloat() < 0.22f
            val double = !slow && random.nextFloat() < 0.18f
            MascotBeat(blinkSteps(mood.baseFrame, slow, double), mood, if (double) 1800L..3200L else 1400L..3800L)
        }
        "focus" -> MascotBeat(
            listOf(
                MascotStep(6, holdMs = randomBetween(170L..300L), fadeMs = 110),
                MascotStep(7, holdMs = 0, fadeMs = randomBetween(170L..230L)),
            ),
            MascotMood.CURIOUS, 1200L..3000L
        )
        "smile" -> MascotBeat(
            listOf(
                MascotStep(6, holdMs = randomBetween(100L..150L), fadeMs = 100),
                MascotStep(2, holdMs = randomBetween(90L..130L), fadeMs = 100),
                MascotStep(5, holdMs = 0, fadeMs = randomBetween(220L..300L)),
            ),
            MascotMood.CONTENT, 1900L..4400L
        )
        "glance" -> MascotBeat(
            listOf(
                MascotStep(2, holdMs = randomBetween(100L..140L), fadeMs = 110),
                MascotStep(6, holdMs = randomBetween(130L..210L), fadeMs = 110),
                MascotStep(7, holdMs = 0, fadeMs = randomBetween(190L..260L)),
            ),
            MascotMood.CURIOUS, 1500L..3600L
        )
        "delight" -> {
            val fromCurious = mood == MascotMood.CURIOUS
            val withShake = random.nextFloat() < 0.55f
            MascotBeat(
                listOf(
                    MascotStep(if (fromCurious) 2 else 4, holdMs = randomBetween(100L..150L), fadeMs = 110),
                    MascotStep(
                        3,
                        holdMs = randomBetween(180L..260L),
                        fadeMs = 140,
                        effect = if (withShake) MascotShake.GENTLE else null,
                    ),
                    MascotStep(4, holdMs = randomBetween(130L..190L), fadeMs = 120),
                    MascotStep(5, holdMs = randomBetween(800L..1400L), fadeMs = 230),
                ),
                MascotMood.CONTENT, 2100L..4400L
            )
        }
        "rest" -> MascotBeat(
            listOf(
                MascotStep(2, holdMs = randomBetween(110L..160L), fadeMs = 130),
                MascotStep(1, holdMs = randomBetween(1500L..3000L), fadeMs = 160),
                MascotStep(2, holdMs = randomBetween(130L..180L), fadeMs = 140),
                MascotStep(6, holdMs = randomBetween(150L..220L), fadeMs = 130),
                MascotStep(7, holdMs = 0, fadeMs = randomBetween(220L..300L)),
            ),
            MascotMood.CURIOUS, 1700L..3800L
        )
        "shake" -> {
            val fromCurious = mood == MascotMood.CURIOUS
            val steps = if (fromCurious) {
                listOf(
                    MascotStep(2, holdMs = randomBetween(80L..110L), fadeMs = 90),
                    MascotStep(5, holdMs = randomBetween(110L..160L), fadeMs = 120),
                    MascotStep(3, holdMs = randomBetween(200L..260L), fadeMs = 140, effect = MascotShake.GENTLE),
                    MascotStep(4, holdMs = randomBetween(140L..190L), fadeMs = 120),
                    MascotStep(5, holdMs = randomBetween(500L..700L), fadeMs = 200),
                    MascotStep(6, holdMs = randomBetween(120L..170L), fadeMs = 130),
                    MascotStep(7, holdMs = 0, fadeMs = randomBetween(200L..280L)),
                )
            } else {
                listOf(
                    MascotStep(4, holdMs = randomBetween(120L..170L), fadeMs = 130),
                    MascotStep(3, holdMs = randomBetween(200L..260L), fadeMs = 140, effect = MascotShake.GENTLE),
                    MascotStep(4, holdMs = randomBetween(140L..190L), fadeMs = 120),
                    MascotStep(5, holdMs = randomBetween(500L..700L), fadeMs = 200),
                )
            }
            MascotBeat(steps, if (fromCurious) MascotMood.CURIOUS else MascotMood.CONTENT, 1900L..3900L)
        }
        else -> MascotBeat(emptyList(), mood, 1200L..2400L)
    }

    private fun blinkSteps(returnFrame: Int, slow: Boolean, double: Boolean): List<MascotStep> {
        val scale = if (slow) 1.5f else 1f
        fun fade() = (randomBetween(60L..85L) * scale).toLong()
        fun beat(): List<MascotStep> {
            val fadeMs = fade()
            return listOf(
                MascotStep(2, holdMs = (randomBetween(55L..80L) * scale).toLong(), fadeMs = fadeMs),
                MascotStep(1, holdMs = (randomBetween(45L..75L) * scale).toLong(), fadeMs = (fadeMs * 0.8f).toLong()),
                MascotStep(2, holdMs = (randomBetween(65L..95L) * scale).toLong(), fadeMs = (fadeMs * 0.9f).toLong()),
                MascotStep(returnFrame, holdMs = 0, fadeMs = (randomBetween(80L..120L) * scale).toLong()),
            )
        }

        val steps = beat().toMutableList()
        if (double) {
            val closeFade = steps[3].fadeMs
            steps[3] = steps[3].copy(holdMs = maxOf(randomBetween(110L..170L), closeFade + 30))
            steps += beat()
        }
        return steps
    }

    // endregion
}
