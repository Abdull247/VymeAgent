package vyme.ai.agent.feature.agent.presentation.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Typewriter rate and closing behavior.
 *
 * The key points are two pitfalls that have been stepped on before:
 * 1. The display rate is capped by a dead limit, and the lag only increases when the model spits out fast (the old implementation’s steady-state lag is about 1.8×the upstream rate,
 *    (often hundreds of words), the entire paragraph jumps out once the upstream ends - so here it is asserted that the lag is bounded at common upstream rates;
 * 2. The end of the upstream cannot be completed in one frame. The remaining text must be typed at a constant speed within a constant duration without dragging.
 */
class TypewriterRateTest {

    private companion object {
        /** Frame interval for simulation (seconds): 60fps. */
        const val FRAME_SEC = 1f / 60f

        /** Common upstream articulation rates (characters/second): slow model to explosive articulation. */
        val TYPICAL_UPSTREAM_RATES = listOf(20f, 50f, 100f, 200f)
    }

    /**
     * Simulates hysteresis convergence with "constant speed upstream + frame-by-frame advancement display" and returns the steady-state hysteresis (characters) after 10 seconds.
     * Is the same as the implementation in the UI: upstream accumulates by frame, displays advance by [typewriterRate] and caps the upstream progress.
     */
    private fun steadyStateLag(upstreamCps: Float): Float {
        var arrived = 0f
        var shown = 0f
        repeat(600) {
            arrived += upstreamCps * FRAME_SEC
            val lag = arrived - shown
            if (lag > 0f) {
                val rate = typewriterRate(lag = lag, arrivalRate = upstreamCps)
                shown = minOf(arrived, shown + rate * FRAME_SEC)
            }
        }
        return arrived - shown
    }

    /** Press [typewriterDrainRate] to determine the number of frames required to complete [lag] characters at a constant speed. */
    private fun drainFrames(lag: Float): Int {
        val rate = typewriterDrainRate(lag)
        var remaining = lag
        var frames = 0
        while (remaining > 0f && frames < 10_000) {
            remaining -= rate * FRAME_SEC
            frames++
        }
        return frames
    }

    @Test
    fun noLag_zeroRate() {
        assertEquals(0f, typewriterRate(lag = 0f, arrivalRate = 100f), 0.001f)
        assertEquals(0f, typewriterRate(lag = -5f, arrivalRate = 100f), 0.001f)
    }

    @Test
    fun followsUpstreamRate_soLagCannotGrowUnbounded() {
        // Even when the lag is very small and the upstream is fast, it must almost keep up: following term = upstream speed × 0.95
        val rate = typewriterRate(lag = 1f, arrivalRate = 200f)
        assertTrue("rate=$rate should be no less than 95% of the upstream rate", rate >= 200f * 0.95f)
    }

    @Test
    fun lagBeyondTarget_breaksNormalCeiling() {
        // After the lag exceeds the standard, it is allowed to exceed the normal upper limit. This is the key to bounded lag.
        val rate = typewriterRate(lag = 40f, arrivalRate = 0f)
        assertTrue("rate=$rate should exceed the normal upper limit", rate > 220f)
        assertTrue("rate=$rate should not exceed the emergency upper limit", rate <= 1600f)
    }

    @Test
    fun lagWithinTarget_keepsTypingFeel() {
        // You should not speed up when the lag is very small: the lower limit ensures that "you can see what you are typing", and the upper limit ensures that you will not be blown up.
        val rate = typewriterRate(lag = 5f, arrivalRate = 0f)
        assertTrue("rate=$rate should not exceed the normal upper limit", rate <= 220f)
        assertTrue("rate=$rate should not be lower than the minimum rate", rate >= 30f)
    }

    @Test
    fun lagStaysSmall_atTypicalUpstreamRates() {
        TYPICAL_UPSTREAM_RATES.forEach { upstream ->
            val lag = steadyStateLag(upstream)
            // The old implementation steady-state lag is about 1.8×upstream (100 characters/second → about 180 words), here it must be single digits to more than ten words
            assertTrue("Upstream ${upstream} Steady-state hysteresis at characters/second $lag words, too large", lag <= 14f)
        }
    }

    @Test
    fun lagStaysBounded_atBurstUpstreamRate() {
        // Explosive enunciation (such as some channels saving a large paragraph at a time): the lag can be larger, but it must still be bounded
        val lag = steadyStateLag(1000f)
        assertTrue("Steady-state lag during explosive articulation $lag words, should be bounded", lag <= 80f)
    }

    @Test
    fun drainFinishesShortLagWithinTargetWindow() {
        // The common remaining amount (a dozen words to a few words) should be completed near the target duration (0.2 seconds) and cannot be dragged to a visible pause.
        listOf(1f, 5f, 12f, 30f, 60f).forEach { lag ->
            val seconds = drainFrames(lag) * FRAME_SEC
            assertTrue("The remaining $lag words were collected in $seconds seconds, exceeding the target window.", seconds <= 0.2f + FRAME_SEC)
        }
    }

    @Test
    fun drainNeverStalls_andHonoursMinRate() {
        // When there is very little left, it cannot be lower than the minimum rate (otherwise it will be stuck in half and wait for the next frame to be rounded)
        assertEquals(30f, typewriterDrainRate(0.01f), 0.001f)
        // Even when there is a lot left, it won’t go by in a flash.
        assertEquals(400f, typewriterDrainRate(10_000f), 0.001f)
        assertTrue(drainFrames(1f) in 1..3)
    }

    @Test
    fun drainRateDegradesGracefully_withHugeBacklog() {
        // Even in extreme situations (when you cut the page and come back to find that there are hundreds of words in the backlog), you must be able to finish typing, and it must not be slower than the minimum speed.
        val seconds = drainFrames(240f) * FRAME_SEC
        assertTrue("The remaining 240 words closed in $seconds seconds", seconds <= 0.62f)
    }
}
