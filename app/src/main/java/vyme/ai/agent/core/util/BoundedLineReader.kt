package vyme.ai.agent.core.util

import java.io.Closeable
import java.io.Reader

/**
 * Single line output upper limit (characters). `BufferedReader.readLine()` Encountered a very long single line (command to dump binary/large files to
 * stdout, such as `cat` executable files, `base64` large files) will spell the entire line into the memory, and the device will directly OOM.
 * If the upper limit is exceeded, the remaining content of the line will be truncated and discarded to ensure that the memory is bounded.
 */
internal const val MAX_STREAM_LINE_CHARS = 64 * 1024

/** A prompt line appended after an extremely long single line is truncated. */
internal const val LINE_TRUNCATED_NOTE = "[Line too long; truncated]"

/** One line of output; [truncated] is true to indicate that the line exceeds [MAX_STREAM_LINE_CHARS] and is truncated. */
internal class StreamLine(val text: String, val truncated: Boolean)

/**
 * Read line by line [reader], the line branch semantics are consistent with [java.io.BufferedReader.readLine] (`\n` / `\r` / `\r\n`),
 * However, the length of a single line is capped [maxChars]: after reaching the upper limit, it will no longer accumulate, and the remaining content of the line will continue to be consumed and discarded to avoid OOM of an overly long single line.
 */
internal class BoundedLineReader(
    private val reader: Reader,
    private val maxChars: Int = MAX_STREAM_LINE_CHARS
) : Closeable {
    private val buf = CharArray(8192)
    private var pos = 0
    private var len = 0
    private var skipLf = false

    override fun close() = reader.close()

    fun readLine(): StreamLine? {
        val sb = StringBuilder()
        var truncated = false
        var sawContent = false
        while (true) {
            if (pos >= len) {
                if (len == -1) return if (sawContent) StreamLine(sb.toString(), truncated) else null
                len = reader.read(buf)
                pos = 0
                continue
            }
            val c = buf[pos++]
            if (skipLf) {
                skipLf = false
                if (c == '\n') continue
            }
            when (c) {
                '\n' -> return StreamLine(sb.toString(), truncated)
                '\r' -> {
                    skipLf = true
                    return StreamLine(sb.toString(), truncated)
                }
                else -> {
                    sawContent = true
                    if (sb.length < maxChars) sb.append(c) else truncated = true
                }
            }
        }
    }
}

/**
 * Lazy line-by-line reading: only the current line is materialized each time (single line capping [MAX_STREAM_LINE_CHARS]), and the entire file is not entered into the memory.
 *
 * Each iteration will call [open] to reopen the reader, so the sequence can be iterated repeatedly; it will be automatically closed when an iteration is completely consumed or an error is thrown.
 */
internal fun boundedLines(open: () -> Reader): Sequence<String> = sequence {
    BoundedLineReader(open()).use { reader ->
        while (true) {
            val line = reader.readLine() ?: break
            yield(line.text)
        }
    }
}