package vyme.ai.agent.feature.agent.domain.container

/**
 * The output hard limit (characters) of unlimited commands (git diff / file content, etc.): truncated and concatenated if exceeded
 * [CommandResult.outputTruncated], to avoid unbounded output from overwhelming the memory.
 */
const val MAX_UNBOUNDED_CHARS = 8 * 1024 * 1024

/**
 * Accumulate command output but limit memory usage: retain "the first [headLimit] characters" and "the last [tailLimit] characters",
 * discards the middle to avoid overly large output (such as `cat` large files/installation logs) from overwhelming memory, model context and UI rendering.
 *
 * Why both head+tail are left: The beginning usually contains the command intention and starting information, and the end usually contains errors and final results. Both of them have a negative impact on the model.
 * is most valuable to users; the massive repetitive output in the middle can be safely omitted, and the number of discarded characters is marked at the omission.
 *
 * Thread safety: append will be called from the coroutine that reads stdout/stderr concurrently, so it is method-level synchronized.
 */
class BoundedOutput(
    private val headLimit: Int = DEFAULT_HEAD,
    private val tailLimit: Int = DEFAULT_TAIL
) {
    private val head = StringBuilder()
    // Keep only the sliding window of the most recent tailLimit characters (discarded from the head if exceeded).
    private val tail = StringBuilder()
    private var total = 0L

    /** Total number of raw characters received (before truncation). */
    val totalChars: Long
        @Synchronized get() = total

    /** Whether intermediate truncation occurs (the received volume exceeds the head+tail capacity). */
    val truncated: Boolean
        @Synchronized get() = total > head.length.toLong() + tail.length.toLong()

    @Synchronized
    fun append(text: String) {
        if (text.isEmpty()) return
        total += text.length
        if (head.length < headLimit) {
            val room = headLimit - head.length
            if (text.length <= room) {
                head.append(text)
                return
            }
            // Fill up the beginning first, and the rest overflows into the tail window.
            head.append(text, 0, room)
            appendTail(text, room, text.length)
        } else {
            appendTail(text, 0, text.length)
        }
    }

    private fun appendTail(text: String, start: Int, end: Int) {
        tail.append(text, start, end)
        if (tail.length > tailLimit) tail.delete(0, tail.length - tailLimit)
    }

    /** Assemble the final text: complete output when not truncated; head + omit prompt + tail when truncated. */
    @Synchronized
    fun build(): String {
        if (!truncated) return head.toString() + tail.toString()
        val omitted = total - head.length - tail.length
        return buildString {
            append(head)
            if (tail.isEmpty()) {
                append("\n\n…[Output too long; omitted ")
                append(omitted)
                append(" characters]…")
            } else {
                append("\n\n…[Output too long; omitted ")
                append(omitted)
                append(" characters in the middle; keeping head and tail only]…\n\n")
                append(tail)
            }
        }
    }

    companion object {
        const val DEFAULT_HEAD = 20_000
        const val DEFAULT_TAIL = 20_000

        /**
         * Only keep the hard-capped mode from the beginning to [maxChars] characters (tail capacity is 0).
         *
         * Different from the default head+tail: the omitted prompt only appears at the end, because the caller (git diff / file content)
         * will parse the output line by line, and inserting prompts in the middle will destroy the parsing.
         */
        fun hardCapped(maxChars: Int): BoundedOutput = BoundedOutput(maxChars, 0)
    }
}
