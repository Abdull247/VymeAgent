package vyme.ai.agent.feature.editor.presentation

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.WebResourceResponse
import androidx.lifecycle.ViewModel
import androidx.webkit.WebViewAssetLoader
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.nio.file.Paths
import javax.inject.Inject

/**
 * The backend of Markdown preview page (WebView rendering): assembles and renders HTML and provides image resources for it.
 *
 * Preview page resources are loaded through [WebViewAssetLoader] in two ways:
 * - `/assets/` The JS/CSS required for rendering is provided by the built-in [WebViewAssetLoader.AssetsPathHandler];
 * - `/local/` is read from [FileAccessProvider] by [LocalAssetPathHandler] (local mode direct reading, remote mode SFTP download),
 *   Allow relative path images in documents such as README to be displayed in both execution modes. The path after
 *
 * `/local/` is the path "relative to the workspace root" (spelled out by [baseUrl] based on the directory where the previewed file is located),
 * does not put `~` into the URL - `~` will be treated as a character that requires special processing in some WebView versions, causing relative resource parsing exceptions. Default virtual host for
 */
@HiltViewModel
class MarkdownPreviewViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fileAccess: FileAccessProvider
) : ViewModel() {

    companion object {
        /** [WebViewAssetLoader]. */
        const val ASSET_HOST = "appassets.androidplatform.net"

        private const val ASSET_BASE = "https://$ASSET_HOST/assets/markdown/"
        private const val LOCAL_PREFIX = "/local/"
        private const val TAG = "MarkdownPreview"

        /** The root path of the workspace in the container is consistent with [vyme.ai.agent.feature.workspace.domain.WorkspacePathMapper.CONTAINER_ROOT]. */
        private const val WS_ROOT = "~/workspace"

        /** The page background color in dark mode is consistent with the dark theme of github-markdown-css. */
        private const val BG_DARK = "#0d1117"
        private const val BG_LIGHT = "#ffffff"
    }

    private val template: String by lazy {
        context.assets.open("markdown/preview.html").bufferedReader().use { it.readText() }
    }

    /** The dark and light colors used in the latest rendering are used by [LocalAssetPathHandler] when rendering the Markdown that jumps to. */
    @Volatile
    private var currentDark: Boolean = false

    val assetLoader: WebViewAssetLoader = WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
        .addPathHandler(LOCAL_PREFIX, LocalAssetPathHandler())
        .build()

    /** Inject the original markdown text into the template to generate preview HTML; [dark] decided to apply two sets of GitHub styles: light/dark. */
    suspend fun buildHtml(text: String, dark: Boolean): String = withContext(Dispatchers.IO) {
        buildHtmlInternal(text, dark)
    }

    private fun buildHtmlInternal(text: String, dark: Boolean): String {
        currentDark = dark
        val b64 = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return template
            .replace("__ASSET_BASE__", ASSET_BASE)
            .replace("__MD_CSS__", if (dark) "github-markdown-dark.css" else "github-markdown-light.css")
            .replace("__HL_CSS__", if (dark) "highlight-github-dark.min.css" else "highlight-github.min.css")
            .replace("__BG__", if (dark) BG_DARK else BG_LIGHT)
            .replace("__MD_B64__", b64)
    }

    /**
     * Preview page baseUrl: Based on the directory where the previewed file is located, the relative image path in markdown (such as `docs/a.png`)
     * will be parsed to `/local/<Directory relative to workspace root>/docs/a.png` and restored to the container path for reading by [containerPathOf]. The relative path (relative to the workspace root) after
     */
    fun baseUrl(path: String): String {
        val dir = relativeDirOf(path)
        val encoded = Uri.encode(dir, "/")
        return if (encoded.isEmpty()) {
            "https://$ASSET_HOST$LOCAL_PREFIX"
        } else {
            "https://$ASSET_HOST$LOCAL_PREFIX$encoded/"
        }
    }

    /**
     * `/local/` is restored to the container path; null is returned when the content cannot be parsed.
     * is passed in the suffix path of WebViewAssetLoader after removing the registration prefix, without `/local/`.
     * Normalizes `..` into the root to avoid requests jumping out of the workspace.
     */
    fun containerPathOf(relativePath: String): String? {
        val decoded = runCatching { URLDecoder.decode(relativePath, "UTF-8") }.getOrNull() ?: return null
        if (decoded.isEmpty()) return null
        val normalized = runCatching { Paths.get("/$decoded").normalize().toString() }.getOrNull() ?: return null
        val trimmed = normalized.trimStart('/')
        if (trimmed.isEmpty()) return null
        return "$WS_ROOT/$trimmed"
    }

    /** When a URL in the preview page points to a workspace file, its container path is returned; non-local URL returns null. */
    fun containerPathForUrl(url: Uri): String? {
        if (url.host != ASSET_HOST) return null
        val path = url.path ?: return null
        if (!path.startsWith(LOCAL_PREFIX)) return null
        return containerPathOf(path.removePrefix(LOCAL_PREFIX))
    }

    /** The path of the directory where the previewed file is located relative to the workspace root (without leading and trailing slashes); if it is not in the workspace, it returns to the workspace root. */
    private fun relativeDirOf(path: String): String {
        val parent = fileAccess.parentPath(path)?.trimEnd('/') ?: return ""
        return when {
            parent == WS_ROOT -> ""
            parent.startsWith("$WS_ROOT/") -> parent.removePrefix("$WS_ROOT/")
            else -> ""
        }
    }

    private inner class LocalAssetPathHandler : WebViewAssetLoader.PathHandler {
        override fun handle(path: String): WebResourceResponse? {
            val containerPath = containerPathOf(path)
            FileLogger.v(TAG, "Preview local resources: $path -> ${containerPath ?: "null"}")
            if (containerPath == null) {
                FileLogger.w(TAG, "Preview resource path cannot be parsed: $path")
                return notFound()
            }
            val bytes = runCatching { fileAccess.readBytes(containerPath) }
                .onFailure { FileLogger.w(TAG, "Failed to read preview resource: $containerPath", it) }
                .getOrNull()
            if (bytes == null) return notFound()
            // When clicking a local Markdown link in the preview page, the target file is directly rendered into the preview page (browser-style navigation)
            if (isMarkdown(containerPath)) {
                val html = buildHtmlInternal(bytes.toString(Charsets.UTF_8), currentDark)
                return WebResourceResponse(
                    "text/html", "utf-8", 200, "OK", emptyMap(),
                    ByteArrayInputStream(html.toByteArray(Charsets.UTF_8))
                )
            }
            return WebResourceResponse(mimeOf(containerPath), null, ByteArrayInputStream(bytes))
        }
    }

    private fun isMarkdown(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in setOf("md", "markdown")

    /** has hit `/local/` but cannot get the content: return 404 instead of null to prevent WebView from falling back to access the network as if it has not been intercepted. */
    private fun notFound(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun mimeOf(path: String): String = when (val ext = path.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "svg" -> "image/svg+xml"
        "ico" -> "image/x-icon"
        // Text classes (including LICENSE / README without extension, etc.) are returned as plain text and can be displayed directly in the preview page without being regarded as downloads
        "txt", "text", "log", "json", "jsonc", "yml", "yaml", "toml", "ini", "conf", "cfg", "properties",
        "xml", "html", "htm", "css", "js", "mjs", "ts", "tsx", "jsx", "kt", "kts", "java", "py", "rb",
        "go", "rs", "c", "h", "cpp", "hpp", "cs", "php", "swift", "sh", "bash", "zsh", "sql", "gradle",
        "gitignore", "env", "csv" -> "text/plain"
        else -> if (ext.isEmpty()) "text/plain" else "application/octet-stream"
    }
}
