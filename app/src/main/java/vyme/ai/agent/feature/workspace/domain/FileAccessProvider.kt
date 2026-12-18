package vyme.ai.agent.feature.workspace.domain

import java.io.File
import java.io.InputStream
import java.nio.charset.Charset

/** Directory entry information for [FileAccessProvider.listFiles] to return. */
data class FileEntry(
    val name: String,
    val isDirectory: Boolean,
    /** File size (bytes); can be 0 for directory. */
    val size: Long,
    /** Last modification time (epoch milliseconds). */
    val lastModified: Long,
    /** The host [File] can be provided in local mode for callers that require a local path (such as [BitmapFactory]); in remote mode, it is null. */
    val localFile: File? = null,
    /** Readable/writable/executable permission bits (rwx string, such as "rwx"); remotely parsed according to SFTP permissions, and a reasonable default will be given when it cannot be obtained. */
    val permissions: String = "---"
)

/**
 * File reading and writing backend abstraction: Decouple "where to read and write files" from the hard-coded local java.io.File.
 *
 * Two sets of implementations:
 * - `LocalFileAccess`: Include a layer of [WorkspacePathMapper] and use java.io.File for direct reading (the original behavior in local mode remains unchanged);
 * - `RemoteSftpFileAccess`: Read and write remote files using SFTP.
 *
 * The path input parameter is unified as the "container path" (`~/workspace/...`) given by AI, which is internally mapped to the local host path or remote path by the implementation.
 * The tool layer (FileTools/ImageTools/ListFilesTool/EditFileTool) relies on this interface rather than the specific implementation.
 * The corresponding instance is injected by DI according to the current execution mode.
 *
 * Abilities that require a local file path (such as [android.graphics.BitmapFactory.decodeFile]) use [readBytes] or
 * [copyToLocal] Get the local temporary file and process it - in remote mode, it will be downloaded to the temporary directory via SFTP.
 */
interface FileAccessProvider {

    /**
     * Read the full text of the file. Throws [NoSuchFileException] when the file does not exist.
     * Remote mode throws [RemoteOutputTooLargeException] for files that exceed the implementation limit to avoid reading the entire article into memory.
     */
    fun readFile(path: String): String

    /**
     * Lazy reading of files line by line for [ReadFileTool] line-by-line window reading: whatever is read is counted, and the entire file is not entered into the memory;
     * A single line exceeding the upper limit (default 64K characters) will be truncated.
     * The sequence can be iterated repeatedly (the underlying read is reopened for each iteration); the caller needs to iterate on the IO thread; [NoSuchFileException] is thrown when the file does not exist.
     */
    fun readLines(path: String): Sequence<String>

    /**
     * Write the full text of the file. If the parent directory does not exist, it will be created automatically. [FileAlreadyExistsException] is thrown when [overwrite] is false and the file already exists.
     * [encoding] Specifies the character encoding of the disk; the default is UTF-8. The caller should return the "encoding detected when reading" as it is.
     * Avoid non-UTF-8 files such as GBK being destroyed by silent transcoding when saving.
     */
    fun writeFile(path: String, content: String, overwrite: Boolean = true, encoding: Charset = Charsets.UTF_8)

    /** file exists. */
    fun exists(path: String): Boolean

    /** Whether the file is a directory. */
    fun isDirectory(path: String): Boolean

    /** Whether the file is a normal file. */
    fun isFile(path: String): Boolean

    /** File size (bytes). */
    fun fileSize(path: String): Long

    /** Last modification time (epoch milliseconds). */
    fun lastModified(path: String): Long

    /** Permission bit string (such as "rwx"). */
    fun permissions(path: String): String

    /**
     * List the entries in the directory. Use [File.listFiles] for local implementation; use SFTP ls for remote implementation.
     * does not contain `.` and `..`. The returned [FileEntry.localFile] is null in remote mode.
     */
    fun listFiles(path: String): List<FileEntry>

    /**
     * Recursively list all ordinary files under [path], the depth does not exceed [maxDepth] (direct children of [path] count as the first level).
     * Returns the path relative to [path] (`/` delimited); returns an empty list if the directory does not exist.
     * For use by skills/subagent directory scans.
     */
    fun listFilesRecursive(path: String, maxDepth: Int): List<String>

    /**
     * Reads the full text of multiple files in batches and returns `path -> content`; when reading a single file fails, this entry is absent (not thrown).
     *
     * implements [readFile] one by one by default. Real machine ROOT / SFTP "one call = one cross-process or cross-network round trip" The channel of
     * must be overwritten as a round-trip batch retrieval: skill scanning and sub-agent scanning will read hundreds of files at a time.
     * Reading one by one will degenerate into hundreds of child process forks (tens to hundreds of milliseconds each), directly dragging the caller to ANR.
     */
    fun readFiles(paths: List<String>): Map<String, String> {
        if (paths.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(paths.size)
        for (p in paths) runCatching { readFile(p) }.onSuccess { out[p] = it }
        return out
    }

    /**
     * Read the first [maxBytes] characters of multiple files in batches (truncated by characters, UTF-8 boundary alignment is not guaranteed——
     * is only used for parsing frontmatter and other scenarios that only care about file headers).
     *
     * Default implementation = [readFiles] and then truncate one by one; "one call = one cross-process or cross-network round trip" for real machine ROOT / SFTP
     * The channel **must** be rewritten as a round-trip batch retrieval: locating skills by skill name requires reading hundreds of SKILL.md file headers.
     * Reading one by one will degenerate into hundreds of child process forks (tens to hundreds of milliseconds each). Drag loadSkill directly to ANR.
     * The same set of return conventions as [readFiles]: entries that fail to read are absent and will not be thrown.
     */
    fun readFileHeads(paths: List<String>, maxBytes: Int): Map<String, String> {
        if (paths.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(paths.size)
        for (p in paths) runCatching { readFile(p) }.onSuccess { out[p] = it.take(maxBytes) }
        return out
    }

    /**
     * Read the raw bytes of the file. For use by tools such as [ViewImageTool] that require binary data.
     * In remote mode, if the caller needs a local file path, use [copyToLocal] instead; if the file is too large, [RemoteOutputTooLargeException] will be thrown.
     */
    fun readBytes(path: String): ByteArray

    /**
     * Write the raw bytes of the file. If the parent directory does not exist, it will be created automatically. [FileAlreadyExistsException] is thrown when [overwrite] is false and the file already exists.
     * is used by tools such as [GenerateImageTool] that need to download binary data (pictures, etc.), and is also used for binary writing such as uploading attachments;
     * Still use [writeFile] for text content.
     */
    fun writeBytes(path: String, bytes: ByteArray, overwrite: Boolean = true)

    /**
     * Streaming writing to a file from [input] returns the number of bytes written; the content does not reside in memory as a whole.
     * If the parent directory does not exist, it will be automatically created. [FileAlreadyExistsException] is thrown when [overwrite] is false and the file already exists.
     * is used in scenarios such as uploading large attachments.
     */
    fun writeStream(path: String, input: InputStream, overwrite: Boolean = true): Long

    /**
     * Copies the file to a local temporary file and returns its [File].
     * Local mode directly returns the mapped host [File] (without copying);
     * Remote mode SFTP downloads to the cache directory and returns local temporary files.
     * For use by [ViewImageTool] (requires local path to BitmapFactory) and so on.
     */
    fun copyToLocal(path: String): File

    /** Delete files or empty directories. */
    fun delete(path: String)

    /** Recursively delete files or directories (if the directory is not empty, delete it together with the contents). Returns silently if the target does not exist. */
    fun deleteRecursively(path: String)

    /**
     * Rename/Move. [FileAlreadyExistsException] is thrown when [newPath] already exists,
     * [path] does not exist, [NoSuchFileException] will be thrown, and if other failures occur, [java.io.IOException] will be thrown.
     */
    fun rename(path: String, newPath: String)

    /**
     * Copy a file or directory (with sub-content) to [newPath]. [NoSuchFileException] is thrown when [path] does not exist,
     * Other failures throw [java.io.IOException]. Thrown when [overwrite] is false and [newPath] already exists
     * [FileAlreadyExistsException]; overridden when true.
     */
    fun copy(path: String, newPath: String, overwrite: Boolean = false)

    /**
     * Move (cut) [path] to [newPath]. [NoSuchFileException] is thrown when [path] does not exist,
     * Other failures throw [java.io.IOException]. Thrown when [overwrite] is false and [newPath] already exists
     * [FileAlreadyExistsException]; overridden when true.
     * Implements available rename or "copy + delete source".
     */
    fun move(path: String, newPath: String, overwrite: Boolean = false)

    /** Create a directory (including parent directory). */
    fun mkdirs(path: String)

    /** Get the parent directory path (in container path form). */
    fun parentPath(path: String): String?

    /** Restore the internal real path to the container path from the AI ​​perspective (for echo). */
    fun toDisplayPath(path: String): String
}

/**
 * Whether the name of a single directory entry is legal: not empty, not containing path separators, not `.` or `..`.
 * Block `../` this type of input that will jump out of the current directory for new/renamed file browsing.
 */
fun isValidFileEntryName(name: String): Boolean {
    val trimmed = name.trim()
    return trimmed.isNotEmpty() &&
        !trimmed.contains('/') &&
        !trimmed.contains('\\') &&
        trimmed != "." &&
        trimmed != ".."
}
