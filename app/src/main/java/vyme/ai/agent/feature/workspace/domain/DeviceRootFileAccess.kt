package vyme.ai.agent.feature.workspace.domain

import android.content.Context
import android.util.Base64
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.core.util.boundedLines
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.agent.domain.device.DeviceRootEngine
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.nio.charset.Charset
import java.nio.file.FileAlreadyExistsException
import java.nio.file.NoSuchFileException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [FileAccessProvider]: All file operations are executed on the real machine by `su -c` as root.
 *
 * Do not use java.io.File direct reading to avoid uid mismatch - the file created by the root shell command belongs to root, and the app uid may not be readable; After
 * unifies the root shell, the file tools and `execute_command` see/operate exactly the same batch of files.
 *
 * Path mapping (container layout aligned to [WorkspacePathMapper]):
 * - `~/workspace[/…]` (including the expanded `$HOME/workspace` alias) → the real machine absolute path of the current workspace;
 * - `~/.vyme[/…]` (including `/root/.vyme` notation) → Global configuration directory [ContainerInstaller.vymeDir];
 * - Other absolute paths (`/etc/…`, `/data/…`) → as real machine paths (the meaning of real machine channels);
 * - Relative path → Hang to the root of the current workspace.
 *
 * Implementation points:
 * - One `su` fork for each operation (Magisk/KernelSU remembers the authorization and does not matter); content transmission uses base64——
 *   Read is returned via stdout, and writing is fed to `base64 -d` via the stdin pipe (not subject to the upper limit of argv length);
 * - Script convention exit code: 0 success / 2 does not exist ([NoSuchFileException]) / 3 already exists ([FileAlreadyExistsException]) /
 *   4 The reading limit is exceeded ([RemoteOutputTooLargeException]) / 5 Length verification failed after writing / Others [IOException];
 * - Known limitations: The old implementation splits the directory listing output by line/tab, and file names containing newlines or tabs will cause parsing exceptions;
 *   has now been changed to `find -printf` + NUL separation (see [DeviceRootListing]), and there is no longer this restriction;
 *   Read and write upper limit [MAX_READ_BYTES]/[MAX_WRITE_BYTES] (the content must exceed the memory as a whole).
 */
@Singleton
class DeviceRootFileAccess @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val workspaceRepository: WorkspaceRepository,
    private val pathHomeResolver: PathHomeResolver,
    private val containerInstaller: ContainerInstaller
) : FileAccessProvider {

    private companion object {
        const val TAG = "DeviceRootFileAccess"

        /** The upper limit of single file reading (bytes), and [RemoteOutputTooLargeException] is thrown when the limit is exceeded. */
        const val MAX_READ_BYTES = 8L * 1024 * 1024

        /** Single write upper limit (bytes): The content needs to be base64 and passed through stdin as a whole. */
        const val MAX_WRITE_BYTES = 8L * 1024 * 1024

        /** Single shell output cumulative upper limit (bytes): base64 of an 8MB file ≈ 11.2MB, leaving a margin of 12MB. */
        const val MAX_OUTPUT_BYTES = 12 * 1024 * 1024

        /**
         * Single batch budget (bytes) for batch reading of file headers: the header is only a few thousand bytes, and the file headers of hundreds of skills can be retrieved with one su round trip;
         * Subject to [MAX_OUTPUT_BYTES] (base64 scaled up by about 1/3, half taken to leave margin).
         */
        const val HEAD_READ_BUDGET_BYTES = 4L * 1024 * 1024

        /** General operation timeout (milliseconds). */
        const val DEFAULT_TIMEOUT_MS = 60_000L

        /** Directory enumeration timeout (milliseconds): item-by-item stat for large directories is slower, relax. */
        const val LIST_TIMEOUT_MS = 120_000L

        /** Number of files per batch read in batches: The upper limit of 8MB for a single file is conservatively taken as a small value to ensure that the output of a single batch does not hit [MAX_OUTPUT_BYTES]. */
        const val BATCH_READ_CHUNK = 32

        val STDIN_FROM_DEV_NULL: ProcessBuilder.Redirect =
            ProcessBuilder.Redirect.from(File("/dev/null"))

        fun q(s: String): String = DeviceRootEngine.shellQuote(s)
    }

    // ---------- Path Mapping ----------

    /** Parse the path provided by AI into the absolute path of the real machine. */
    private fun resolve(path: String): String {
        val ws = workspaceRepository.currentPath().trim().trimEnd('/')
        val home = pathHomeResolver.home().trimEnd('/')
        val wsAlias = "$home/workspace"
        val vymeAlias = "$home/.vyme"
        val vymeReal = containerInstaller.vymeDir.absolutePath
        val p0 = path.trim()
        val p = pathHomeResolver.expandHome(p0)
        return when {
            p0 == "~/workspace" || p0 == "~/workspace/" || p == wsAlias || p == ws -> ws
            p0.startsWith("~/workspace/") -> joinPath(ws, p0.removePrefix("~/workspace/"))
            p.startsWith("$wsAlias/") -> joinPath(ws, p.removePrefix("$wsAlias/"))
            p0 == "~/.vyme" || p == vymeAlias ||
                p == WorkspacePathMapper.VYME_ROOT -> vymeReal
            p0.startsWith("~/.vyme/") -> File(vymeReal, p0.removePrefix("~/.vyme/")).path
            p.startsWith("$vymeAlias/") -> File(vymeReal, p.removePrefix("$vymeAlias/")).path
            p.startsWith("${WorkspacePathMapper.VYME_ROOT}/") ->
                File(vymeReal, p.removePrefix("${WorkspacePathMapper.VYME_ROOT}/")).path
            p.startsWith("/") -> p
            ws.isNotEmpty() -> File(ws, p).path
            else -> p
        }
    }

    private fun joinPath(root: String, suffix: String): String =
        if (root.isEmpty()) "/$suffix" else "$root/$suffix"

    private fun parentDir(real: String): String {
        val idx = real.trimEnd('/').lastIndexOf('/')
        return if (idx <= 0) "/" else real.substring(0, idx)
    }

    // ---------- shell execution ----------

    private data class ShResult(val output: String, val exitCode: Int, val truncated: Boolean)

    /**
     * via `su -c` Execute the script synchronously and capture all output. Sequence: write stdin (optional) → read stdout to EOF → waitFor,
     * One-way flow without pipeline deadlock; watchdog timeout destroy/forcibly unblocks read.
     */
    private fun sh(script: String, stdin: ByteArray? = null, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ShResult {
        val pb = ProcessBuilder(listOf("su", "-c", script))
        pb.redirectErrorStream(true)
        if (stdin == null) pb.redirectInput(STDIN_FROM_DEV_NULL)
        val process = pb.start()
        val timedOut = AtomicBoolean(false)
        val watchdog = Thread({ runShWatchdog(process, timeoutMs, timedOut) }, WATCHDOG_THREAD_NAME)
        watchdog.isDaemon = true
        watchdog.start()
        try {
            if (stdin != null) {
                // The child process may exit early (such as exit 3 with overwrite=false) → Broken pipe is normal and ignored
                try {
                    process.outputStream.use { it.write(stdin); it.flush() }
                } catch (e: IOException) {
                    FileLogger.d(TAG, "stdin write interruption (child process has exited): ${e.message}")
                }
            }
            val output = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var truncated = false
            while (true) {
                val n = try {
                    process.inputStream.read(buf)
                } catch (e: IOException) {
                    break // Watchdog destroy close pipe
                }
                if (n < 0) break
                if (output.size() < MAX_OUTPUT_BYTES) output.write(buf, 0, n) else truncated = true
            }
            val exit = try {
                process.waitFor()
            } catch (e: InterruptedException) {
                -1
            }
            if (timedOut.get()) throw IOException("root shell execution timed out (>${timeoutMs}ms)")
            return ShResult(output.toString(Charsets.UTF_8.name()), exit, truncated)
        } finally {
            watchdog.interrupt()
            runCatching { process.destroy() }
        }
    }

    /** Throw the corresponding exception according to the script exit code convention; 0 is returned directly. */
    private fun ShResult.throwForError(displayPath: String) {
        when (exitCode) {
            0 -> return
            2 -> throw NoSuchFileException(displayPath)
            3 -> throw FileAlreadyExistsException(displayPath)
            4 -> throw RemoteOutputTooLargeException(
                "File exceeds the device channel read limit (${MAX_READ_BYTES / 1024 / 1024}MB): $displayPath"
            )
            5 -> throw IOException("Write verification failed (length mismatch on disk): $displayPath")
            else -> throw IOException("root shell failed (exit=$exitCode): ${output.take(300)}")
        }
    }

    /** Single condition test: exit 0 → true. */
    private fun testFlag(real: String, flag: String): Boolean =
        sh("test $flag ${q(real)}").exitCode == 0

    // ---------- Read ----------

    override fun readFile(path: String): String = String(readBytes(path), Charsets.UTF_8)

    /**
     * Read line by line. Different from local/remote implementation: each iteration of the real machine channel re-reads the entire file through `su` (non-streaming),
     * is subject to the [MAX_READ_BYTES] upper limit; the sequence is still iterable, and single-line truncation is guaranteed by [boundedLines].
     */
    override fun readLines(path: String): Sequence<String> =
        boundedLines { StringReader(readFile(path)) }

    override fun readBytes(path: String): ByteArray {
        val real = resolve(path)
        val r = sh(
            "sz=\$(stat -c %s ${q(real)} 2>/dev/null) || exit 2; " +
                "[ \"\$sz\" -gt $MAX_READ_BYTES ] && exit 4; " +
                "base64 < ${q(real)}"
        )
        r.throwForError(path)
        val clean = r.output.filter { !it.isWhitespace() }
        return runCatching { Base64.decode(clean, Base64.DEFAULT) }
            .getOrElse { throw IOException("base64 decoding failed: $path (${it.message})") }
    }

    /**
     * Batch reading: `su -c` sub-processes retrieve the entire batch of file contents at a time (`path` lines + base64 lines are output alternately).
     *
     * The real machine channel must fork a su process every time [sh] (tens to hundreds of milliseconds), and read hundreds of [readFile] one by one
     * The skill file will degrade into hundreds of round trips - that is the reason why the skill scan drags the main thread to ANR, not the file itself.
     * Batching is only to avoid the single output limit [MAX_OUTPUT_BYTES] (base64 will increase the volume by about 1/3).
     */
    override fun readFiles(paths: List<String>): Map<String, String> {
        if (paths.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(paths.size)
        paths.chunked(BATCH_READ_CHUNK).forEach { chunk -> out.putAll(readFilesChunk(chunk)) }
        return out
    }

    private fun readFilesChunk(paths: List<String>): Map<String, String> {
        val realPaths = paths.map { resolve(it) }
        val r = sh(
            "while IFS= read -r p; do " +
                "printf '%s\\n' \"\$p\"; " +
                "sz=\$(stat -c %s \"\$p\" 2>/dev/null) || { printf '\\n'; continue; }; " +
                "[ \"\$sz\" -gt $MAX_READ_BYTES ] && { printf '\\n'; continue; }; " +
                "base64 < \"\$p\" 2>/dev/null | tr -d '\\n'; printf '\\n'; " +
                "done",
            stdin = realPaths.joinToString("\n").toByteArray(Charsets.UTF_8),
            timeoutMs = LIST_TIMEOUT_MS
        )
        return parsePathContentPairs(r.output, realPaths, paths)
    }

    /**
     * File header batch reading: once `su -c` the sub-process retrieves the first [maxBytes] bytes of the entire batch of files (`path` lines + base64 lines are output alternately).
     *
     * The same protocol as [readFilesChunk], the difference is that only `head -c` takes the file header - when locating the skill according to the name of the frontmatter,
     * Hundreds of SKILL.md only need the file header to match, without having to pull the entire body through the shell pipeline. A single batch is divided according to the cumulative head budget
     * ([HEAD_READ_BUDGET_BYTES]), small files can be processed in one batch, and it is still one su round trip.
     */
    override fun readFileHeads(paths: List<String>, maxBytes: Int): Map<String, String> {
        if (paths.isEmpty() || maxBytes <= 0) return emptyMap()
        val out = LinkedHashMap<String, String>(paths.size)
        val chunk = mutableListOf<String>()
        var budget = 0L
        for (p in paths) {
            chunk.add(p)
            budget += maxBytes
            if (budget >= HEAD_READ_BUDGET_BYTES) {
                out.putAll(readFileHeadsChunk(chunk, maxBytes))
                chunk.clear()
                budget = 0
            }
        }
        if (chunk.isNotEmpty()) out.putAll(readFileHeadsChunk(chunk, maxBytes))
        return out
    }

    private fun readFileHeadsChunk(paths: List<String>, maxBytes: Int): Map<String, String> {
        val realPaths = paths.map { resolve(it) }
        val r = sh(
            "while IFS= read -r p; do " +
                "printf '%s\\n' \"\$p\"; " +
                "head -c $maxBytes \"\$p\" 2>/dev/null | base64 2>/dev/null | tr -d '\\n'; printf '\\n'; " +
                "done",
            stdin = realPaths.joinToString("\n").toByteArray(Charsets.UTF_8),
            timeoutMs = LIST_TIMEOUT_MS
        )
        return parsePathContentPairs(r.output, realPaths, paths)
    }

    /**
     * Parse the output of batch reading: "real path lines + base64 lines" are arranged in pairs, consistent with the input order;
     * Entries that failed to read (blank line/base64 bad block/exceeding upper limit skip) are absent.
     */
    private fun parsePathContentPairs(
        output: String,
        realPaths: List<String>,
        paths: List<String>
    ): Map<String, String> {
        val lines = output.lineSequence().toList()
        val byRealPath = LinkedHashMap<String, String>(lines.size / 2)
        var i = 0
        while (i + 1 < lines.size) {
            val key = lines[i]
            val encoded = lines[i + 1].filter { !it.isWhitespace() }
            i += 2
            if (encoded.isEmpty()) continue
            val bytes = runCatching { Base64.decode(encoded, Base64.DEFAULT) }.getOrNull() ?: continue
            byRealPath[key] = String(bytes, Charsets.UTF_8)
        }
        val out = LinkedHashMap<String, String>(paths.size)
        paths.forEachIndexed { index, path ->
            byRealPath[realPaths[index]]?.let { out[path] = it }
        }
        return out
    }

    override fun exists(path: String): Boolean = testFlag(resolve(path), "-e")

    override fun isDirectory(path: String): Boolean = testFlag(resolve(path), "-d")

    override fun isFile(path: String): Boolean = testFlag(resolve(path), "-f")

    override fun fileSize(path: String): Long =
        sh("stat -c %s ${q(resolve(path))} 2>/dev/null").output.trim().toLongOrNull() ?: 0L

    override fun lastModified(path: String): Long =
        (sh("stat -c %Y ${q(resolve(path))} 2>/dev/null").output.trim().toLongOrNull() ?: 0L) * 1000

    override fun permissions(path: String): String {
        val a = sh("stat -c %A ${q(resolve(path))} 2>/dev/null").output.trim()
        // %A is in the form of "-rw-r--r--": take the three digits of owner; if it cannot be obtained, the root perspective can read, write and execute by default
        return if (a.length >= 4) a.substring(1, 4) else "rwx"
    }

    override fun listFiles(path: String): List<FileEntry> {
        val real = resolve(path)
        // Fast path: One find -printf to get back all attributes (single su fork, see DeviceRootListing).
        val r = sh(DeviceRootListing.findScript(real), timeoutMs = LIST_TIMEOUT_MS)
        if (r.exitCode == 0) return DeviceRootListing.parseFindOutput(r.output, real)
        // Bottom line: When find -printf is unavailable (old toybox), the old itemized stat script is returned. The behavior remains the same, but it is slow.
        FileLogger.d(TAG, "find -printf enumeration is not available (exit=${r.exitCode}), fallback to the old script: $path")
        val legacy = sh(DeviceRootListing.legacyScript(real), timeoutMs = LIST_TIMEOUT_MS)
        legacy.throwForError(path)
        return DeviceRootListing.parseLegacyOutput(legacy.output, real)
    }

    override fun listFilesRecursive(path: String, maxDepth: Int): List<String> {
        val real = resolve(path)
        val r = sh(
            "[ -d ${q(real)} ] || exit 0; " +
                "cd ${q(real)} && find . -maxdepth $maxDepth -type f 2>/dev/null",
            timeoutMs = LIST_TIMEOUT_MS
        )
        if (r.exitCode != 0) return emptyList()
        return r.output.lineSequence()
            .filter { it.isNotBlank() }
            .map { it.removePrefix("./") }
            .toList()
    }

    // ---------- Write ----------

    /** Write the file body: base64 is fed to `base64 -d` via the stdin pipe, and the stat is used to verify the length after being placed (aligned with Local’s post-write verification). */
    private fun writeBytesInternal(path: String, bytes: ByteArray, overwrite: Boolean) {
        if (bytes.size > MAX_WRITE_BYTES) {
            throw IOException("Write content exceeds the device channel limit (${MAX_WRITE_BYTES / 1024 / 1024}MB): $path")
        }
        val real = resolve(path)
        val script = buildString {
            if (!overwrite) append("[ -e ").append(q(real)).append(" ] && exit 3; ")
            append("mkdir -p ").append(q(parentDir(real))).append(" || exit 1; ")
            append("base64 -d > ").append(q(real)).append(" || exit 1; ")
            append("sz=\$(stat -c %s ").append(q(real)).append(" 2>/dev/null || echo -1); ")
            append("[ \"\$sz\" = \"").append(bytes.size).append("\" ] || exit 5")
        }
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        sh(script, stdin = b64.toByteArray(Charsets.US_ASCII)).throwForError(path)
        FileLogger.i(TAG, "Write (real machine): '$path' -> $real (${bytes.size} bytes)")
    }

    override fun writeFile(path: String, content: String, overwrite: Boolean, encoding: Charset) =
        writeBytesInternal(path, content.toByteArray(encoding), overwrite)

    override fun writeBytes(path: String, bytes: ByteArray, overwrite: Boolean) =
        writeBytesInternal(path, bytes, overwrite)

    override fun writeStream(path: String, input: InputStream, overwrite: Boolean): Long {
        // In the same way as readBytes, it needs to pass through the entire memory (base64 via stdin); cap is consistent with the write upper limit.
        val acc = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_WRITE_BYTES) {
                throw IOException("Write content exceeds the device channel limit (${MAX_WRITE_BYTES / 1024 / 1024}MB): $path")
            }
            acc.write(buf, 0, n)
        }
        writeBytesInternal(path, acc.toByteArray(), overwrite)
        return total
    }

    // ---------- Directory/File Operation ----------

    override fun mkdirs(path: String) {
        // Align Local (mkdirs return value ignored): Silent on failure
        sh("mkdir -p ${q(resolve(path))} 2>/dev/null; exit 0")
    }

    override fun delete(path: String) {
        // Align Local (file.delete() return value ignored): does not exist/fails silently
        val real = resolve(path)
        sh(
            "if [ -d ${q(real)} ] && [ ! -L ${q(real)} ]; then " +
                "rmdir ${q(real)} 2>/dev/null; " +
                "else rm -f ${q(real)} 2>/dev/null; fi; exit 0"
        )
    }

    override fun deleteRecursively(path: String) {
        val real = resolve(path)
        val r = sh("[ -e ${q(real)} ] || [ -L ${q(real)} ] || exit 0; rm -rf ${q(real)}")
        if (r.exitCode != 0) throw IOException("delete failed: $real (${r.output.take(200)})")
    }

    override fun rename(path: String, newPath: String) {
        val src = resolve(path)
        val dst = resolve(newPath)
        val script = "[ -e ${q(src)} ] || [ -L ${q(src)} ] || exit 2; " +
            "if [ -e ${q(dst)} ] || [ -L ${q(dst)} ]; then exit 3; fi; " +
            "mkdir -p ${q(parentDir(dst))} || exit 1; " +
            "mv ${q(src)} ${q(dst)} || exit 1"
        sh(script).throwForError(path)
    }

    override fun copy(path: String, newPath: String, overwrite: Boolean) {
        val src = resolve(path)
        val dst = resolve(newPath)
        if (dst == src || dst.startsWith("$src/")) {
            throw IOException("destination is the source or its descendant: $newPath")
        }
        val script = buildString {
            append("[ -e ").append(q(src)).append(" ] || [ -L ").append(q(src)).append(" ] || exit 2; ")
            append("if [ -e ").append(q(dst)).append(" ] || [ -L ").append(q(dst)).append(" ]; then ")
            if (overwrite) append("rm -rf ").append(q(dst)).append(" || exit 1; ") else append("exit 3; ")
            append("fi; ")
            append("mkdir -p ").append(q(parentDir(dst))).append(" || exit 1; ")
            append("cp -r ").append(q(src)).append(" ").append(q(dst)).append(" || exit 1")
        }
        sh(script).throwForError(path)
    }

    override fun move(path: String, newPath: String, overwrite: Boolean) {
        val src = resolve(path)
        val dst = resolve(newPath)
        if (dst == src || dst.startsWith("$src/")) {
            throw IOException("destination is the source or its descendant: $newPath")
        }
        // mv cross-file system automatically degrades to copy+delete
        val script = buildString {
            append("[ -e ").append(q(src)).append(" ] || [ -L ").append(q(src)).append(" ] || exit 2; ")
            append("if [ -e ").append(q(dst)).append(" ] || [ -L ").append(q(dst)).append(" ]; then ")
            if (overwrite) append("rm -rf ").append(q(dst)).append(" || exit 1; ") else append("exit 3; ")
            append("fi; ")
            append("mkdir -p ").append(q(parentDir(dst))).append(" || exit 1; ")
            append("mv ").append(q(src)).append(" ").append(q(dst)).append(" || exit 1")
        }
        sh(script).throwForError(path)
    }

    // ---------- Local transfer ----------

    override fun copyToLocal(path: String): File {
        val real = resolve(path)
        // Workspace/sdcard and other apps can directly read the path without copying the fast path (same as Local semantics);
        // Only the path readable by root falls into the cache directory after reading bytes with su.
        val direct = File(real)
        if (direct.isFile && direct.canRead()) return direct
        val bytes = readBytes(path)
        val dir = File(context.cacheDir, "device_copy").apply { mkdirs() }
        val name = File(real).name.ifBlank { "file" }
        val tmp = File(dir, "${real.hashCode().toString(16)}-$name")
        tmp.writeBytes(bytes)
        return tmp
    }

    override fun parentPath(path: String): String? {
        val real = resolve(path).trimEnd('/')
        val idx = real.lastIndexOf('/')
        if (idx < 0) return null
        val parent = if (idx == 0) "/" else real.substring(0, idx)
        if (parent == real) return null
        return toDisplayPath(parent)
    }

    override fun toDisplayPath(path: String): String {
        val ws = workspaceRepository.currentPath().trim().trimEnd('/')
        val vymeReal = containerInstaller.vymeDir.absolutePath
        val p = path.trim().trimEnd('/').ifEmpty { "/" }
        return when {
            ws.isNotEmpty() && p == ws -> "~/workspace"
            ws.isNotEmpty() && p.startsWith("$ws/") -> "~/workspace/" + p.removePrefix("$ws/")
            p == vymeReal -> "~/.vyme"
            p.startsWith("$vymeReal/") -> "~/.vyme/" + p.removePrefix("$vymeReal/")
            // The remaining paths under the real machine channel are the real paths and are echoed as they are.
            else -> path
        }
    }
}

/** The grace time for the process to exit automatically after the watchdog destroys. */
private const val WATCHDOG_GRACE_MS = 200L

/** Watchdog thread name: readable in crash report, no longer a string of Thread-N. */
private const val WATCHDOG_THREAD_NAME = "RootShWatchdog"

/**
 * `su -c` Watchdog thread body (extracted from [DeviceRootFileAccess.sh] as a file-level function to facilitate single test recurrence of interrupt race conditions).
 *
 * Timing: After sleeping [timeoutMs] → if the process is still alive, it will be timed out and `destroy` → after grace [WATCHDOG_GRACE_MS] `destroyForcibly`.
 *
 * Interruption safety (v1.0.4 real machine crash root cause): When the main process ends normally, it will finally `interrupt()` this thread,
 * The interruption may completely fall "after the timeout and before/during the grace sleep" - ** Both sleeps must be caught
 * InterruptedException**. The old code only protected the first time. The second time it ran naked and the exception escaped `run()` and was defaulted.
 * Uncaptured processor causes the entire app to crash (this can be reproduced by opening the drawer directory in DEVICE_ROOT mode).
 */
internal fun runShWatchdog(process: Process, timeoutMs: Long, timedOut: AtomicBoolean) {
    try {
        Thread.sleep(timeoutMs)
    } catch (_: InterruptedException) {
        return
    }
    if (!process.isAlive) return
    timedOut.set(true)
    runCatching { process.destroy() }
    runCatching { Thread.sleep(WATCHDOG_GRACE_MS) }
    if (process.isAlive) runCatching { process.destroyForcibly() }
}
