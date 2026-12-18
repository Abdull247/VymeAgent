package vyme.ai.agent.feature.agent.presentation.component

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Criteria for "same round continuation" of streaming text: page cutting/item recycling and remounting will be used to determine the recovered typing progress and
 * Think about whether the timing can be inherited, so we focus on covering situations such as wheel changes (the text becomes shorter, the beginning changes, the flow is interrupted) and other situations that cannot be inherited.
 */
class StreamContinuityTest {

    private fun seen(text: String): Pair<Int, Int> = text.length to streamHeadFingerprint(text)

    @Test
    fun prefixGrowth_isContinuation() {
        val (chars, head) = seen("Hello, let me take a look first")
        assertTrue(isStreamContinuation("Hello, let me take a look at the project structure first", chars, head))
    }

    @Test
    fun unchangedText_isContinuation() {
        val text = "A reply that has been output"
        val (chars, head) = seen(text)
        assertTrue(isStreamContinuation(text, chars, head))
    }

    @Test
    fun shorterText_isNotContinuation() {
        val (chars, head) = seen("A long piece of content has been output in the last round")
        assertFalse(isStreamContinuation("A new round has just begun", chars, head))
    }

    @Test
    fun differentHeadSameLength_isNotContinuation() {
        val (chars, head) = seen("The beginning of the previous round")
        assertFalse(isStreamContinuation("The beginning of another round", chars, head))
    }

    @Test
    fun emptyText_isNotContinuation() {
        val (chars, head) = seen("Content that was output before the stream was interrupted")
        assertFalse(isStreamContinuation("", chars, head))
    }

    @Test
    fun nothingSeenYet_isNotContinuation() {
        assertFalse(isStreamContinuation("Just started outputting", 0, 0))
        assertFalse(isStreamContinuation("", 0, 0))
    }

    @Test
    fun growthBeyondSampleWindow_isContinuation() {
        // The seen text continues to grow after exceeding the sampling window: only the first 64 characters are compared, and it is still judged as a continuation of the same round.
        val seenText = "x".repeat(80) + "End of previous section"
        val (chars, head) = seen(seenText)
        assertTrue(isStreamContinuation(seenText + "Continue to output new content", chars, head))
    }

    @Test
    fun longTextWithDifferentHead_isNotContinuation() {
        val (chars, head) = seen("a".repeat(100))
        assertFalse(isStreamContinuation("b".repeat(120), chars, head))
    }

    @Test
    fun surrogatePairs_measuredInChars() {
        // Fingerprints and lengths are calculated in char, and the emoji proxy pair will not cause the same round to be judged as a change of rounds.
        val (chars, head) = seen("Progress🚀🚀")
        assertTrue(isStreamContinuation("Progress🚀🚀continue", chars, head))
    }
}
