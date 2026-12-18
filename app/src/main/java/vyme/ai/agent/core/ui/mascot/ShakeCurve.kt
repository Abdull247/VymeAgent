package vyme.ai.agent.core.ui.mascot

/**
 * Keyframed wiggle. Amplitudes come from the mascot study and are small on purpose:
 * a wiggle, not a vibration. Values are dp and degrees.
 */
internal class ShakeCurve(
    private val offsets: FloatArray,
    private val x: FloatArray,
    private val y: FloatArray,
    private val rotation: FloatArray,
    private val scale: FloatArray,
) {
    private fun value(table: FloatArray, t: Float): Float {
        if (t <= 0f) return table.first()
        if (t >= 1f) return table.last()
        var index = 0
        while (index < offsets.size - 2 && t > offsets[index + 1]) index++
        val start = offsets[index]
        val end = offsets[index + 1]
        val local = if (end - start <= 0f) 0f else (t - start) / (end - start)
        return table[index] + (table[index + 1] - table[index]) * local
    }

    fun sampleX(t: Float): Float = value(x, t)
    fun sampleY(t: Float): Float = value(y, t)
    fun sampleRotation(t: Float): Float = value(rotation, t)
    fun sampleScale(t: Float): Float = value(scale, t)
}

internal fun shakeCurve(kind: MascotShake): ShakeCurve = when (kind) {
    MascotShake.GENTLE -> ShakeCurve(
        offsets = floatArrayOf(0f, 0.18f, 0.42f, 0.62f, 0.82f, 1f),
        x = floatArrayOf(0f, -3f, 3f, -2f, 2f, 0f),
        y = floatArrayOf(0f, -2f, -3f, 0f, 0f, 0f),
        rotation = floatArrayOf(0f, -1.8f, 1.8f, -1.1f, 0.8f, 0f),
        scale = floatArrayOf(1f, 1.01f, 1.01f, 1f, 1f, 1f),
    )
    MascotShake.PLAYFUL -> ShakeCurve(
        offsets = floatArrayOf(0f, 0.16f, 0.38f, 0.58f, 0.78f, 1f),
        x = floatArrayOf(0f, -5f, 5f, -3f, 3f, 0f),
        y = floatArrayOf(0f, -3f, -4f, 0f, 0f, 0f),
        rotation = floatArrayOf(0f, -2.6f, 2.6f, -1.6f, 1.1f, 0f),
        scale = floatArrayOf(1f, 1.02f, 1.02f, 1.01f, 1f, 1f),
    )
    MascotShake.HELLO -> ShakeCurve(
        offsets = floatArrayOf(0f, 0.14f, 0.34f, 0.54f, 0.74f, 0.9f, 1f),
        x = floatArrayOf(0f, -8f, 8f, -5f, 4f, -2f, 0f),
        y = floatArrayOf(0f, -4f, -5f, -1f, -2f, 0f, 0f),
        rotation = floatArrayOf(0f, -3.2f, 3.2f, -2.1f, 1.4f, -0.6f, 0f),
        scale = floatArrayOf(1f, 1.03f, 1.03f, 1.02f, 1.01f, 1f, 1f),
    )
}
