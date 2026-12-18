package vyme.ai.agent.core.ui.mascot

import androidx.annotation.DrawableRes
import vyme.ai.agent.R

/**
 * One expression frame of the Vyme mascot.
 *
 * The source PNGs are 1024 x 1024 RGBA and are not aligned: the body changes size
 * and position between renders. Each frame carries the transform that maps its
 * visible box onto one canonical box, so a crossfade between two frames never
 * moves the body.
 *
 * [scaleX] / [scaleY] are plain factors. [translateXPercent] / [translateYPercent]
 * are percentages of the rendered square, so the alignment holds at every size.
 */
data class MascotFrame(
    val id: Int,
    val key: String,
    @DrawableRes val drawableRes: Int,
    val scaleX: Float,
    val scaleY: Float,
    val translateXPercent: Float,
    val translateYPercent: Float,
)

/** Stable moods. Transient looks (bright, rest, waking) only appear inside actions. */
enum class MascotMood(val baseFrame: Int, val label: String) {
    CURIOUS(7, "Curious"),
    CONTENT(5, "Content"),
}

/** Named wiggle levels. The amplitude is small on purpose: a wiggle, not a vibration. */
enum class MascotShake(val durationMs: Int) {
    GENTLE(620),
    PLAYFUL(700),
    HELLO(840),
}

/** Frame table copied from the mascot study. Keep the numbers as they are. */
object MascotFrames {
    const val CANONICAL_SIZE = 1024f

    val all: List<MascotFrame> = listOf(
        MascotFrame(1, "rest", R.drawable.mascot_frame_1, 1.03835f, 1.03971f, -1.7146f, -2.5440f),
        MascotFrame(2, "soft", R.drawable.mascot_frame_2, 1.00428f, 1.00348f, 1.3062f, -2.1831f),
        MascotFrame(3, "bright", R.drawable.mascot_frame_3, 0.86593f, 0.86747f, 6.4922f, 6.0335f),
        MascotFrame(4, "happy", R.drawable.mascot_frame_4, 0.88889f, 0.88615f, 5.5556f, 5.9952f),
        MascotFrame(5, "content", R.drawable.mascot_frame_5, 0.88889f, 0.88615f, 5.5556f, 5.9952f),
        MascotFrame(6, "waking", R.drawable.mascot_frame_6, 1.00285f, 1.00817f, -0.2404f, -6.1680f),
        MascotFrame(7, "curious", R.drawable.mascot_frame_7, 0.97507f, 0.98070f, 1.5322f, -2.2435f),
    )

    /**
     * Shortest-path graph back to a mood base. Frame 5 has no direct edge to 6,
     * so opening from a happy face passes through the soft frame first.
     */
    val edges: Map<Int, List<Int>> = mapOf(
        1 to listOf(2),
        2 to listOf(1, 3, 5, 6),
        3 to listOf(4),
        4 to listOf(3, 2, 5),
        5 to listOf(4, 2),
        6 to listOf(7, 2),
        7 to listOf(6, 2),
    )

    fun byId(id: Int): MascotFrame = all.first { it.id == id }
}
