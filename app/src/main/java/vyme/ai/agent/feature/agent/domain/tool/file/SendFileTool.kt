package vyme.ai.agent.feature.agent.domain.tool.file

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ParameterType
import vyme.ai.agent.feature.agent.domain.tool.ToolCapability
import vyme.ai.agent.feature.agent.domain.tool.ToolParameter
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import vyme.ai.agent.feature.settings.data.repository.GeneralSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLConnection
import javax.inject.Inject

/**
 * Send the workspace files to the chat area for display in the form of "file lines" (one file per line: thumbnail/type icon + file name + size·path),
 * Click to open it with the system corresponding app, and the picture will be previewed in full screen in the app.
 *
 * Atomic semantics: all files must exist and be legal, if any one fails, the whole fails (no file lines are rendered),
 * The error message lists the failed items one by one, and the AI can correct the paths and call it again.
 * File data (content/base64) does not enter the model context, the model only receives the file metadata text.
 */
class SendFileTool @Inject constructor(
    private val fileAccess: FileAccessProvider,
    private val generalSettingsRepository: GeneralSettingsRepository
) : AgentTool() {
    override val name = "sendFile"

    /**
     * The upper limit of single file size can be adjusted in preferences (default 100MB). Tool definition ([description] / [parameters]) is determined by the model side
     * Read and it is a non-suspension attribute, so [cachedMaxFileSizeMb] is used to cache the latest setting value; the actual verification is suspended within [execute] The authoritative value read by
     * shall prevail.
     */
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var cachedMaxFileSizeMb = DEFAULT_MAX_FILE_SIZE_MB

    init {
        settingsScope.launch {
            generalSettingsRepository.sendFileMaxSizeMbFlow.collect { cachedMaxFileSizeMb = it }
        }
    }

    override val description get() =
        "Send existing workspace files to the chat for the user. All files must exist and be valid; any failure fails the whole call. Display only — does not read content into context."

    override val capabilities = setOf(ToolCapability.READ_WORKSPACE)

    override val parameters get() = mapOf(
        "paths" to ToolParameter(
            name = "paths",
            type = ParameterType.ARRAY,
            description = "Paths to send. Supports ~/workspace/... project files or absolute container paths. At most $MAX_FILES files; each file ≤ ${cachedMaxFileSizeMb}MB.",
            required = true,
            itemsSchema = mapOf("type" to "string")
        ),
        "names" to ToolParameter(
            name = "names",
            type = ParameterType.ARRAY,
            description = "Optional display names, one-to-one with paths; defaults to the file name.",
            required = false,
            itemsSchema = mapOf("type" to "string")
        )
    )

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        return try {
            val paths = (args["paths"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            if (paths.isEmpty()) {
                return ToolResult.Error("Missing required parameter: paths", "MISSING_PATHS")
            }
            if (paths.size > MAX_FILES) {
                return ToolResult.Error("At most $MAX_FILES files per call, got ${paths.size}", "TOO_MANY_FILES")
            }
            val names = (args["names"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?.map { it.trim() }
                .orEmpty()
            if (names.isNotEmpty() && names.size != paths.size) {
                return ToolResult.Error("names count (${names.size}) does not match paths count (${paths.size})", "ARGS_MISMATCH")
            }

            // Atomic verification: Success is achieved only if all of them pass. If any one fails, the whole fails and all failed items are listed.
            val maxSizeMb = generalSettingsRepository.sendFileMaxSizeMb()
            val maxSizeBytes = maxSizeMb * 1024L * 1024L
            val failures = mutableListOf<String>()
            paths.forEachIndexed { index, path ->
                when {
                    !fileAccess.exists(path) -> failures.add("File not found: $path")
                    !fileAccess.isFile(path) -> failures.add("Path is not a file: $path")
                    fileAccess.fileSize(path) > maxSizeBytes -> {
                        val sizeMb = fileAccess.fileSize(path) / (1024 * 1024)
                        failures.add("File exceeds ${maxSizeMb}MB limit: $path (${sizeMb}MB)")
                    }
                }
            }
            if (failures.isNotEmpty()) {
                FileLogger.w(TAG, "sendFile atomic validation failed: ${failures.joinToString("; ")}")
                return ToolResult.Error(failures.joinToString("; "), "INVALID_FILE")
            }

            val files = paths.mapIndexed { index, path ->
                val rawName = path.substringAfterLast('/').ifBlank { path }
                // The display name allows customization; the MIME type must be inferred from the original file name, and the lack of suffix/prefix in the custom name will not affect type recognition.
                val displayName = names.getOrNull(index)?.takeIf { it.isNotBlank() } ?: rawName
                JsonObject(
                    mapOf(
                        "path" to JsonPrimitive(fileAccess.toDisplayPath(path)),
                        "local_path" to JsonPrimitive(fileAccess.copyToLocal(path).absolutePath),
                        "name" to JsonPrimitive(displayName),
                        "mime_type" to JsonPrimitive(guessMimeType(rawName)),
                        "size_bytes" to JsonPrimitive(fileAccess.fileSize(path)),
                        "is_image" to JsonPrimitive(guessMimeType(rawName).startsWith("image/"))
                    )
                )
            }

            FileLogger.i(TAG, "sendFile successful: ${paths.size} files \${paths.joinToString(", ") { fileAccess.toDisplayPath(it) }}")
            ToolResult.Success(
                JsonObject(
                    mapOf(
                        "content" to JsonPrimitive(
                            buildString {
                                append("Sent ${files.size} file(s):")
                                files.forEach { file ->
                                    append('\n')
                                    append("- ")
                                    append(file["name"]?.jsonPrimitive?.contentOrNull)
                                    append(": ")
                                    append(file["path"]?.jsonPrimitive?.contentOrNull)
                                }
                            }
                        ),
                        "files" to JsonArray(files),
                        "file_count" to JsonPrimitive(files.size)
                    )
                )
            )
        } catch (e: Exception) {
            FileLogger.e(TAG, "sendFile exception", e)
            ToolResult.Error(e.message ?: "Failed to send file", "SEND_FILE_ERROR")
        }
    }

    private fun guessMimeType(fileName: String): String {
        val extMime = when (fileName.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "txt", "md", "kt", "java", "js", "ts", "json", "xml", "html", "css", "py", "sh", "gradle", "kts" -> "text/plain"
            "apk" -> "application/vnd.android.package-archive"
            else -> null
        }
        return extMime ?: URLConnection.guessContentTypeFromName(fileName) ?: "application/octet-stream"
    }

    private companion object {
        const val TAG = "SendFileTool"
        const val MAX_FILES = 10
        /** Set the fallback value before it is ready, which is consistent with the default value in the preference settings. */
        const val DEFAULT_MAX_FILE_SIZE_MB = 100
    }
}
