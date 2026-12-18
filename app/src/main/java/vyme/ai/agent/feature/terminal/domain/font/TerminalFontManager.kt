package vyme.ai.agent.feature.terminal.domain.font

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.res.ResourcesCompat
import vyme.ai.agent.R
import vyme.ai.agent.core.util.FileLogger
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** An available terminal font: absolute file path + display name (filename minus extension). */
data class TerminalFont(
    val path: String,
    val displayName: String
)

/**
 * Terminal custom font management: The imported ttf/otf is stored in the App private directory, and Typeface is loaded and cached according to the path.
 * Without using Hilt, both the settings panel and terminal rendering are directly called using Context.
 */
object TerminalFontManager {

    /** Pseudo path for built-in fonts. It is not a real file path. Any place that checks whether fontPath exists must first release it. */
    const val BUILTIN_PATH = "builtin:jetbrains-mono-nl"

    private const val DIR_NAME = "terminal_fonts"
    private val SUPPORTED_EXTENSIONS = setOf("ttf", "otf", "ttc")

    private val typefaceCache = ConcurrentHashMap<String, Typeface>()

    fun fontsDir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    fun listFonts(context: Context): List<TerminalFont> =
        fontsDir(context).listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in SUPPORTED_EXTENSIONS }
            ?.sortedBy { it.name.lowercase() }
            ?.map { TerminalFont(path = it.absolutePath, displayName = it.nameWithoutExtension) }
            ?: emptyList()

    /** Copy the font file to the private directory and verify that it can be parsed; return null on failure. */
    fun importFont(context: Context, uri: Uri): TerminalFont? {
        val fileName = queryDisplayName(context, uri) ?: return null
        if (File(fileName).extension.lowercase() !in SUPPORTED_EXTENSIONS) return null

        val target = File(fontsDir(context), fileName)
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return null

            // Invalid font files will throw an exception here to avoid leaving bad files in the directory.
            Typeface.createFromFile(target)
            typefaceCache.remove(target.absolutePath)
            TerminalFont(path = target.absolutePath, displayName = target.nameWithoutExtension)
        } catch (e: Exception) {
            FileLogger.e("TerminalFont", "Failed to import font: $fileName", e)
            target.delete()
            null
        }
    }

    fun deleteFont(path: String): Boolean {
        typefaceCache.remove(path)
        return File(path).delete()
    }

    /** Load fonts; returns null when the path is empty or the file is damaged, and the caller will fall back to the system fixed-width font. */
    fun loadTypeface(context: Context, path: String): Typeface? {
        if (path.isBlank()) return null
        if (path == BUILTIN_PATH) {
            typefaceCache[BUILTIN_PATH]?.let { return it }
            return runCatching { ResourcesCompat.getFont(context, R.font.jetbrains_mono_nl) }
                .onFailure { FileLogger.e("TerminalFont", "Failed to load built-in fonts", it) }
                .getOrNull()
                ?.also { typefaceCache[BUILTIN_PATH] = it }
        }
        typefaceCache[path]?.let { return it }
        val file = File(path)
        if (!file.isFile) return null
        return try {
            Typeface.createFromFile(file).also { typefaceCache[path] = it }
        } catch (e: Exception) {
            FileLogger.e("TerminalFont", "Failed to load font: $path", e)
            null
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    if (!name.isNullOrBlank()) return sanitize(name)
                }
            }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { sanitize(it) }
    }

    private fun sanitize(name: String): String = name.replace(Regex("[/\\\\:\\s]+"), "_")
}
