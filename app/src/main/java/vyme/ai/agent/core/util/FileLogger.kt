package vyme.ai.agent.core.util

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter

import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Log level, from low to high. [NONE] turns off all outputs when used as a threshold (no level ≥ NONE).
 *
 * The order is the severity: logs (logcat and disk placement) below the threshold [FileLogger.minLevel] will be discarded.
 */
enum class LogLevel {
    VERBOSE, DEBUG, INFO, WARN, ERROR, NONE
}

/**
 * Save the logs to the app’s internal storage to facilitate debugging without adb connection.
 *
 * logs are written to the external private directory `getExternalFilesDir/logs/` (fallback to internal `filesDir/logs/` when unavailable),
 * File by talent (log-yyyy-MM-dd.txt). External private directories can be accessed through the file manager in
 * `/storage/emulated/0/Android/data/<package name>/files/logs/` View directly without root.
 * All writes are serialized to a single-threaded background execution to avoid blocking the main thread and interleaving with multi-threads. At the same time, mirror a copy to [android.util.Log].
 *
 * supports filtering by level: logs below [minLevel] (including logcat mirroring and disk placement) will be skipped. Ranked by
 * `LogSettingsRepository` Persistence, `AIEditorApp` synchronized through [setMinLevel] at startup and setting changes.
 * During the development period, the default is [LogLevel.VERBOSE] (full recording).
 *
 * You need to call [init] once in [Application.onCreate] before use.
 */
object FileLogger {

    private const val TAG = "FileLogger"
    private const val MAX_AGE_DAYS = 7
    private const val MAX_FILE_BYTES = 5 * 1024 * 1024 // The upper limit of a single log file is 5MB (the growth is faster under VERBOSE)
    /** Delay in merging flush: a batch of logs will be flushed after being silent for so long. ERROR level does not wait for any delay and will drop immediately. */
    private const val FLUSH_DELAY_MS = 500L

    /** A single thread executes all disk placement actions serially, and is also used as a scheduler for delayed merge flushes. */
    private val ioExecutor = ScheduledThreadPoolExecutor(1) { r ->
        Thread(r, "file-logger").apply { isDaemon = true }
    }
    private val fileNameFormat = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(java.time.ZoneId.systemDefault())
    private val timestampFormat = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(java.time.ZoneId.systemDefault())

    @Volatile
    private var logDir: File? = null

    // The following fields are only accessed by ioExecutor single thread without synchronization.
    private var writer: java.io.BufferedWriter? = null
    private var writerDate: String? = null
    private var flushScheduled = false

    /** The current lowest recording level; logs lower than it will be skipped. The default build type is: debug=VERBOSE (full development period), release=INFO. */
    @Volatile
    var minLevel: LogLevel = LogLevel.VERBOSE
        private set

    /** Set minimum logging level (thread-safe). Called by Settings/Start Sync. */
    fun setMinLevel(level: LogLevel) {
        if (minLevel != level) {
            minLevel = level
            // The level change itself is recorded using logcat to avoid being filtered out by the new threshold.
            Log.i(TAG, "Log level switched to $level")
        }
    }

    private fun shouldLog(level: LogLevel): Boolean = level.ordinal >= minLevel.ordinal

    /** Initialize the log directory. Repeat call safety. */
    fun init(context: Context) {
        if (logDir != null) return
        // Prioritizes external private directories for users to view with a file manager; falls back to internal storage when unavailable.
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(base, "logs").apply { mkdirs() }
        logDir = dir
        // The default level is based on build type: release does not enable full VERBOSE (AI high-frequency tool logs will continue to be flushed).
        // Only takes effect if never set - user/persistent settings subsequently overridden by setMinLevel always take precedence.
        val debuggable = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (minLevel == LogLevel.VERBOSE) {
            minLevel = if (debuggable) LogLevel.VERBOSE else LogLevel.INFO
        }
        ioExecutor.execute { cleanupOldLogs(dir) }
        i(TAG, "FileLogger initialization completed, log directory: ${dir.absolutePath}")
    }

    fun v(tag: String, message: String) {
        if (!shouldLog(LogLevel.VERBOSE)) return
        Log.v(tag, message)
        write("VERBOSE", tag, message, null)
    }

    fun d(tag: String, message: String) {
        if (!shouldLog(LogLevel.DEBUG)) return
        Log.d(tag, message)
        write("DEBUG", tag, message, null)
    }

    fun i(tag: String, message: String) {
        if (!shouldLog(LogLevel.INFO)) return
        Log.i(tag, message)
        write("INFO", tag, message, null)
    }

    fun w(tag: String, message: String, throwable: Throwable? = null) {
        if (!shouldLog(LogLevel.WARN)) return
        Log.w(tag, message, throwable)
        write("WARN", tag, message, throwable)
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        if (!shouldLog(LogLevel.ERROR)) return
        Log.e(tag, message, throwable)
        write("ERROR", tag, message, throwable)
    }

    /** Return all current log files, sorted by file name (i.e. date), for use in interfaces such as "View Log". */
    fun listLogFiles(): List<File> {
        val dir = logDir ?: return emptyList()
        return dir.listFiles { f -> f.isFile && f.name.startsWith("log-") }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    /**
     * Delete all log files and return the number of released bytes.
     *
     * The deletion action must be queued to [ioExecutor]: the file of the current day is being held by [writer] without closing and clearing the date mark first.
     * Subsequent writes will continue to fall into the deleted inode, and the log will be lost silently until the file is changed across the day.
     */
    fun clearLogs(): Long {
        val dir = logDir ?: return 0L
        val freed = java.util.concurrent.atomic.AtomicLong(0)
        val latch = java.util.concurrent.CountDownLatch(1)
        ioExecutor.execute {
            runCatching {
                writer?.close()
                writer = null
                writerDate = null
                flushScheduled = false
                dir.listFiles { f -> f.isFile && f.name.startsWith("log-") }?.forEach { file ->
                    val size = file.length()
                    if (file.delete()) freed.addAndGet(size)
                }
            }.onFailure { Log.e(TAG, "Failed to clear logs", it) }
            latch.countDown()
        }
        runCatching { latch.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        return freed.get()
    }

    private fun write(level: String, tag: String, message: String, throwable: Throwable?) {
        val dir = logDir ?: return // If it is not initialized, only logcat will be run, and the disk will not be placed.
        val now = java.time.Instant.now()
        // Media desensitization before downloading: prevent oversized base64 (pictures, etc.) from overwhelming daily log files; logcat still prints as it is (with system truncation protection).
        val redacted = MediaRedactor.redact(message)
        val line = buildString {
            append(timestampFormat.format(now))
            append(" ").append(level)
            append(" [").append(tag).append("] ")
            append(redacted)
            if (throwable != null) {
                append("\n").append(stackTraceToString(throwable))
            }
            append("\n")
        }
        ioExecutor.execute {
            runCatching {
                val date = fileNameFormat.format(now)
                val file = File(dir, "log-$date.txt")
                // Change files across days; if a single file exceeds the upper limit, it will be reset and reopened. The writer is only accessible by this thread.
                // Always open additionally: The written log cannot be cleared even if the process is restarted or started twice on the same day.
                if (writerDate != date) {
                    writer?.close()
                    writer = FileOutputStream(file, true).bufferedWriter()
                    writerDate = date
                } else if (file.length() > MAX_FILE_BYTES) {
                    writer?.close()
                    file.writeText("--- Log file exceeds ${MAX_FILE_BYTES / 1024 / 1024}MB Reset ---\n")
                    writer = FileOutputStream(file, true).bufferedWriter()
                }
                writer?.append(line)
                // ERROR will be placed immediately; the rest will be merged into FLUSH_DELAY_MS and then flushed.
                // If the process is killed by the system during the buffering period, the last few hundred milliseconds of logs will be lost and cannot be saved to a larger threshold.
                if (level == "ERROR") {
                    flushWriter()
                } else if (!flushScheduled) {
                    flushScheduled = true
                    ioExecutor.schedule({ runCatching { flushWriter() } }, FLUSH_DELAY_MS, TimeUnit.MILLISECONDS)
                }
            }.onFailure {
                Log.e(TAG, "Failed to write log", it)
            }
        }
    }

    /**
     * Synchronize flush buffer log (called by emergency paths such as crash handler).
     * Submit to the end of the ioExecutor queue for execution to ensure that all previously queued additions have been placed; the caller thread will be blocked for up to 2s.
     */
    fun flushSync() {
        val latch = java.util.concurrent.CountDownLatch(1)
        ioExecutor.execute {
            flushWriter()
            latch.countDown()
        }
        runCatching { latch.await(2, java.util.concurrent.TimeUnit.SECONDS) }
    }

    /** Push the buffered log to the underlying file. Only allowed to be called on [ioExecutor] single thread. */
    private fun flushWriter() {
        runCatching { writer?.flush() }
        flushScheduled = false
    }

    private fun stackTraceToString(throwable: Throwable): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        return sw.toString().trimEnd()
    }

    /** Delete log files older than [MAX_AGE_DAYS] days. */
    private fun cleanupOldLogs(dir: File) {
        val cutoff = System.currentTimeMillis() - MAX_AGE_DAYS * 24L * 60 * 60 * 1000
        dir.listFiles { f -> f.isFile && f.name.startsWith("log-") }?.forEach { file ->
            if (file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }
}
