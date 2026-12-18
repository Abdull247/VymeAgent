package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import vyme.ai.agent.R
import vyme.ai.agent.core.ui.LocalImageViewer
import vyme.ai.agent.core.ui.MARKDOWN_MAX_EDGE
import vyme.ai.agent.core.ui.decodeSampledBitmap
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import com.mikepenz.markdown.model.ImageData
import com.mikepenz.markdown.model.ImageTransformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * CompositionLocal for Markdown image transformer.
 * The default empty implementation (returns null) does not render image nodes, which is consistent with the behavior before this feature was introduced.
 */
internal val LocalMarkdownImageTransformer = staticCompositionLocalOf<ImageTransformer> { NoOpImageTransformer }

private object NoOpImageTransformer : ImageTransformer {
    @Composable
    override fun transform(link: String): ImageData? = null
}

/**
 * A markdown image renderer that only loads local images.
 *
 * supports local paths (`~/workspace/...`, container absolute path, relative path) and `file://` from the AI container perspective,
 * falls to the host file via [FileAccessProvider.copyToLocal] (remote mode automatically downloads to a temporary file);
 * Network protocols (http/https/data/content, etc.) will not be rendered.
 *
 * Press [MARKDOWN_MAX_EDGE] in the text to sample and height-limit proportional scaling (GIF only displays the first frame); click to pull up the full-screen viewer
 * Look at the original image, and it will be re-decoded according to the screen size to make it clearer.
 */
internal class MarkdownImageTransformer(
    private val fileAccess: FileAccessProvider
) : ImageTransformer {

    @Composable
    override fun transform(link: String): ImageData? {
        if (!isLocalPath(link)) return null
        val painter by produceState<Painter?>(initialValue = null, key1 = link) {
            value = withContext(Dispatchers.IO) { decode(link) }
        }
        val p = painter ?: return null
        val viewer = LocalImageViewer.current
        val clickLabel = stringResource(R.string.common_image_preview)
        // Remember modifier: ImageData is a data class, changing a new Modifier instance every frame will make it
        // equals is always not established, triggering downstream reorganization in vain.
        val modifier = remember(link, viewer, clickLabel) {
            Modifier
                .fillMaxWidth()
                .heightIn(max = MAX_HEIGHT_DP)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = clickLabel) { viewer.show(markdownViewerRequest(link)) }
        }
        return ImageData(painter = p, modifier = modifier, contentScale = ContentScale.Fit)
    }

    private fun decode(url: String): Painter? {
        return try {
            val file = fileAccess.copyToLocal(url)
            if (!file.isFile || file.length() <= 0L) return null
            decodeSampledBitmap(file.absolutePath, MARKDOWN_MAX_EDGE)?.let { BitmapPainter(it) }
        } catch (e: Exception) {
            FileLogger.w(TAG, "markdown local image decoding failed: $url", e)
            null
        }
    }

    private fun isLocalPath(url: String): Boolean {
        val u = url.trim()
        if (u.isEmpty()) return false
        if (u.startsWith("file://")) return true
        // Other protocols with :// (http/https/data/content/ftp...) will be regarded as non-local
        return !u.contains("://")
    }

    private companion object {
        const val TAG = "MarkdownImage"
        /** Display the maximum height (dp) and scale the super long image proportionally. */
        val MAX_HEIGHT_DP = 320.dp
    }
}
