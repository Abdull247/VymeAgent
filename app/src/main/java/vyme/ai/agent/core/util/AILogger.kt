package vyme.ai.agent.core.util

import android.content.Context
import android.util.Log
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * AI provider "complete request/response" log: **One file per session (sessionId)**, each placement is detailed one by one
 * The called URL, request body and response are convenient for offline diagnosis of model interaction problems when there is no packet capture tool.
 *
 * is independent of [FileLogger] (general application log based on talent files): this category is archived in the "session" dimension and is larger in size and
 * The content is more complete (including complete conversation history, tool definitions, and original SSE flows), so it is separated into files and cleaned separately.
 *
 * The file falls in the external private directory `getExternalFilesDir/ai-logs/session-<id>.log` (fallback to internal if unavailable
 * `filesDir/ai-logs/`). All writes are serialized to a single-threaded background execution without blocking the calling coroutine.
 * The request body does not contain the API Key (the key is in the HTTP header, this class only records the URL and body) and can be stored safely.
 *
 * No length truncation: the request/response body is serialized in the writing thread and written directly to the disk, without constructing the entire large string; the original SSE batches
 * Download - Therefore, long history/large attachments will not be OOM, and the log will be kept intact to facilitate problem reproduction. Very large base64 media (images, etc.)
 * Desensitize the **JSON structure** (in the form of field name + value) to placeholders before writing to prevent a single line of several MB from overwhelming the log file.
 *
 * You need to call [init] once in [android.app.Application.onCreate] before use.
 */
object AILogger {

    private const val TAG = "AILogger"
    private const val MAX_AGE_DAYS = 7
    private const val MAX_FILE_BYTES = 20 * 1024 * 1024 // Single session file limit 20MB (complete history is resent in each round, growing rapidly)
    /** The buffering threshold (characters) of the original SSE batch disk placement: when this amount is accumulated, it will be placed on the disk to avoid the entire response remaining in the memory. */
    private const val SSE_FLUSH_CHARS = 64 * 1024
    /** When the field name prompt is base64, the value exceeding this length is regarded as media data. */
    private const val BASE64_MIN_CHARS = 256
    /** Bottom line: Continuous base64 characters at any position exceeding this length are considered media data (no matter what the field is called). */
    private const val BASE64_RUN_CHARS = 1024

    /** carries base64 common field names (Anthropic `source.data`, Attachment `base64Data`, OpenAI `image_url.url`, etc.). */
    private val BASE64_FIELD_NAMES = setOf("data", "base64Data", "image_data", "url")

    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ai-logger").apply { isDaemon = true }
    }
    private val timestampFormat = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(java.time.ZoneId.systemDefault())
    // Aligned with Retrofit's GsonConverter behavior (default field name, ignore null), additionally enable indentation for easier reading,
    // Turn off HTML escaping to avoid converting < > & in prompt into entities, affecting readability.
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    @Volatile
    private var logDir: File? = null

    /** Call count per session: used to match REQUEST / RESPONSE of the same interaction with the same sequence number. */
    private val counters = ConcurrentHashMap<String, AtomicInteger>()

    /** Initialize the log directory. Repeat call safety. */
    fun init(context: Context) {
        if (logDir != null) return
        // Prioritizes external private directories for easy retrieval (under root or adb); falls back to internal storage when unavailable.
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(base, "ai-logs").apply { mkdirs() }
        logDir = dir
        ioExecutor.execute { cleanupOldLogs(dir) }
        FileLogger.i(TAG, "AILogger initialization completed, AI session log directory: ${dir.absolutePath}")
    }

    /**
     * Record the URL and request body of a request, and add 1 to the session count (as the sequence number of this interaction).
     *
     * @return The assigned sequence number `n`, the caller must return it to the corresponding [logResponse] /
     *   [logError] / [beginRawSse], otherwise concurrent requests within the same session (such as title generation in parallel with the main request)
     *   will mismatch the numbers of REQUEST and RESPONSE/ERROR - the latest counter value will be read when the response arrives late.
     */
    fun logRequest(sessionId: String?, provider: String, model: String, method: String, url: String, body: Any?): Int {
        val n = counter(sessionId).incrementAndGet()
        appendToSession(sessionId) { w ->
            w.write("\n")
            w.write("=".repeat(78))
            w.write("\n")
            w.write("${now()}  REQUEST #$n   [$provider / $model]\n")
            w.write("$method $url\n")
            w.write("--- request body ---\n")
            writeBody(w, body)
            w.write("\n")
        }
        return n
    }

    /** Log a non-streaming response object (serialized to JSON using Gson). [seq] must come from the return value of the corresponding [logRequest]. */
    fun logResponse(sessionId: String?, provider: String, body: Any?, seq: Int) {
        appendToSession(sessionId) { w ->
            w.write("${now()}  RESPONSE #$seq   [$provider]\n")
            w.write("--- response body ---\n")
            writeBody(w, body)
            w.write("\n")
        }
    }

    /** Record a request failure (cancellation is not considered a failure and should not go here). [seq] must come from the return value of the corresponding [logRequest]. */
    fun logError(sessionId: String?, provider: String, throwable: Throwable, seq: Int) {
        appendToSession(sessionId) { w ->
            w.write("${now()}  ERROR #$seq   [$provider]\n")
            w.write("${throwable.javaClass.name}: ${throwable.message ?: ""}\n")
        }
    }

    /**
     * Open the raw SSE log handle for a streaming response: the caller [RawSseLog.append] each time it receives a line, and the round ends
     * (success/failure/cancellation). Content is downloaded to disk in batches and does not reside in memory in its entirety.
     *
     * @param seq must come from the return value of the corresponding [logRequest].
     */
    fun beginRawSse(sessionId: String?, provider: String, seq: Int): RawSseLog =
        RawSseLog(sessionId, provider, seq)

    /** The original SSE log buffer handle of a streaming response is accumulated in batches when it reaches the threshold. */
    class RawSseLog internal constructor(
        private val sessionId: String?,
        private val provider: String,
        private val seq: Int
    ) {
        private val buffer = StringBuilder()
        private var headerWritten = false

        fun append(line: String) {
            buffer.append(redactString(line, null)).append('\n')
            if (buffer.length >= SSE_FLUSH_CHARS) flush()
        }

        fun finish() {
            if (buffer.isEmpty() && !headerWritten) {
                headerWritten = true
                writeChunk(header() + "(Empty response)\n")
            } else {
                flush()
            }
        }

        private fun flush() {
            if (buffer.isEmpty() && headerWritten) return
            val chunk = buffer.toString()
            buffer.setLength(0)
            val prefix = if (!headerWritten) {
                headerWritten = true
                header()
            } else ""
            writeChunk(prefix + chunk)
        }

        private fun header(): String =
            "${now()}  RESPONSE #$seq   [$provider / stream]\n--- raw SSE ---\n"

        private fun writeChunk(text: String) {
            appendToSession(sessionId) { w -> w.write(text) }
        }
    }

    private fun counter(sessionId: String?): AtomicInteger =
        counters.getOrPut(sessionId ?: "unknown") { AtomicInteger(0) }

    /** Returns all current session log files, sorted by file name, for usage statistics and cleaning. */
    fun listLogFiles(): List<File> {
        val dir = logDir ?: return emptyList()
        return dir.listFiles { f -> f.isFile && f.name.startsWith("session-") }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    /**
     * Delete all session logs and return the number of released bytes.
     *
     * Queue execution on [ioExecutor] to avoid interleaving with append writes in the queue (each write in this class is append and then closed, and does not hold a handle).
     * At the same time, the calling sequence number is reset. After clearing, the new log starts from #1.
     */
    fun clearLogs(): Long {
        val dir = logDir ?: return 0L
        val freed = java.util.concurrent.atomic.AtomicLong(0)
        val latch = java.util.concurrent.CountDownLatch(1)
        ioExecutor.execute {
            runCatching {
                dir.listFiles { f -> f.isFile && f.name.startsWith("session-") }?.forEach { file ->
                    val size = file.length()
                    if (file.delete()) freed.addAndGet(size)
                }
                counters.clear()
            }.onFailure { Log.e(TAG, "Failed to clear AI session logs", it) }
            latch.countDown()
        }
        runCatching { latch.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        return freed.get()
    }

    private fun now(): String = timestampFormat.format(java.time.Instant.now())

    /** After desensitizing the body, stream it into [w]: the object is serialized through the Gson tree (the entire string is not constructed). */
    private fun writeBody(w: Writer, body: Any?) {
        when (body) {
            null -> w.write("null")
            is String -> w.write(redactString(body, null))
            else -> {
                val tree = runCatching { gson.toJsonTree(body) }.getOrNull()
                if (tree == null) {
                    w.write(redactString(body.toString(), null))
                } else {
                    gson.toJson(redactInPlace(tree), w)
                }
            }
        }
    }

    /** For testing: Serialize the body into JSON text according to log desensitization rules (without writing to disk). */
    internal fun redactToJson(body: Any?): String =
        java.io.StringWriter().also { writeBody(it, body) }.toString()

    /** Recursively traverse the JSON tree and replace the media base64 with placeholders in place (the tree is newly generated by [GsonBuilder] and can be safely modified). */
    private fun redactInPlace(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> {
            element.keySet().toList().forEach { key ->
                val value = element.get(key)
                when {
                    value is JsonObject || value is JsonArray -> redactInPlace(value)
                    value is JsonPrimitive && value.isString ->
                        element.add(key, JsonPrimitive(redactString(value.asString, key)))
                }
            }
            element
        }
        is JsonArray -> {
            for (i in 0 until element.size()) {
                val value = element.get(i)
                when {
                    value is JsonObject || value is JsonArray -> redactInPlace(value)
                    value is JsonPrimitive && value.isString ->
                        element.set(i, JsonPrimitive(redactString(value.asString, null)))
                }
            }
            element
        }
        else -> element
    }

    /**
     * Desensitization of single string values: inline data URL, bare base64 determined by field name, and overly long base64 string at any position
     * Replaced with placeholder. Only match within a single value, not across fields, to avoid the fragility of full-text regular expressions that "change the format and leak".
     */
    private fun redactString(value: String, key: String?): String {
        if (value.isEmpty()) return value
        var out = DATA_URL_REGEX.replace(value) { m -> "[base64 omitted: ${m.value.length} chars]" }
        if (key != null && key in BASE64_FIELD_NAMES && out.length >= BASE64_MIN_CHARS && out.all { it.isBase64Char() }) {
            return "[base64 omitted: ${out.length} chars]"
        }
        out = LONG_BASE64_RUN_REGEX.replace(out) { m -> "[base64 omitted: ${m.value.length} chars]" }
        return out
    }

    private fun Char.isBase64Char(): Boolean =
        this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' ||
            this == '+' || this == '/' || this == '=' || this == '_' || this == '-'

    /** Open the session log file (append mode) on a single thread in the background to execute the write block; if the file exceeds the upper limit, it will be reset first. */
    private fun appendToSession(sessionId: String?, block: (Writer) -> Unit) {
        val dir = logDir ?: return // If it is not initialized, it will be discarded directly to avoid error and screen refresh when there is no directory.
        val safeId = (sessionId ?: "unknown").replace(Regex("[^A-Za-z0-9_-]"), "_")
        ioExecutor.execute {
            runCatching {
                val file = File(dir, "session-$safeId.log")
                if (file.length() > MAX_FILE_BYTES) {
                    // If the upper limit is exceeded, it will be truncated and reopened to avoid unlimited growth of a single file.
                    file.writeText("--- AI session log exceeds ${MAX_FILE_BYTES / 1024 / 1024}MB Reset ---\n")
                }
                BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8)).use { w ->
                    block(w)
                    w.flush()
                }
            }.onFailure { Log.e(TAG, "Failed to write AI session log", it) }
        }
    }

    /** Delete session log files that have not been updated in more than [MAX_AGE_DAYS] days. */
    private fun cleanupOldLogs(dir: File) {
        val cutoff = System.currentTimeMillis() - MAX_AGE_DAYS * 24L * 60 * 60 * 1000
        dir.listFiles { f -> f.isFile && f.name.startsWith("session-") }?.forEach { file ->
            if (file.lastModified() < cutoff) runCatching { file.delete() }
        }
    }

    /** Inline base64 data URL (`data:<mime>;base64,...`, mime can be empty/any). * /
    private val DATA_URL_REGEX = Regex("data:[A-Za-z0-9.+/-]*;base64,[A-Za-z0-9+/=_-]{$BASE64_MIN_CHARS,}")
    /** Bottom line: consecutive base64 characters at any position ≥ [BASE64_RUN_CHARS]. */
    private val LONG_BASE64_RUN_REGEX = Regex("[A-Za-z0-9+/=_-]{$BASE64_RUN_CHARS,}")
}
