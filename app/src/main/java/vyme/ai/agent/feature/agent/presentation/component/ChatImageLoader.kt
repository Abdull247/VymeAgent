package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.ui.graphics.ImageBitmap
import vyme.ai.agent.core.ui.ImageSource
import vyme.ai.agent.core.ui.ImageViewerRequest
import vyme.ai.agent.core.ui.decodeSampledBitmap
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.presentation.AgentAttachment
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import java.io.File
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "ChatImageLoader"

/**
 * Chat area image loader: Handle the [ImageSource] completed bitmap to the full-screen viewer. There is only one decoding strategy for the whole project.
 *
 * [ImageSource.ContainerPath] falls to the host file via [FileAccessProvider.copyToLocal] - local PRoot mode
 * is only path mapping and does not produce a copy; the remote SSH mode will pull the base64 file back and write it into a temporary file.
 */
internal fun chatImageLoader(
    fileAccess: FileAccessProvider,
    maxEdge: Int,
    maxPixels: Long
): suspend (ImageSource) -> ImageBitmap? = { source ->
    withContext(Dispatchers.IO) {
        try {
            when (source) {
                is ImageSource.LocalFile ->
                    decodeExistingFile(File(source.path), maxEdge, maxPixels)

                is ImageSource.ContainerPath ->
                    decodeExistingFile(fileAccess.copyToLocal(source.path), maxEdge, maxPixels)

                is ImageSource.Base64 ->
                    decodeSampledBitmap(Base64.getDecoder().decode(source.data), maxEdge, maxPixels)
            }
        } catch (e: Exception) {
            FileLogger.w(TAG, "Image loading failed: $source", e)
            null
        }
    }
}

private fun decodeExistingFile(file: File, maxEdge: Int, maxPixels: Long): ImageBitmap? {
    if (!file.isFile || file.length() <= 0L) return null
    return decodeSampledBitmap(file.absolutePath, maxEdge, maxPixels)
}

/**
 * View request for image attachment to be sent.
 *
 * `localPath` Priority, base64 cover: `decodeByteArray` The complete byte[] must be resident, plus the byte originally stored in the memory
 * base64 string (UTF-16 actually takes up twice as much), a 5MB image will consume more than ten MB in an instant; decoding from disk does not have this overhead.
 */
internal fun PendingUploadAttachment.toViewerRequest(): ImageViewerRequest = ImageViewerRequest(
    sources = listOfNotNull(
        localPath.takeIf { it.isNotBlank() }?.let { ImageSource.LocalFile(it) },
        image?.base64Data?.takeIf { it.isNotBlank() }?.let { ImageSource.Base64(it) }
    ),
    title = fileName
)

/**
 * A viewing request for the attachment has been sent.
 *
 * Bring `containerPath` for safety: in remote mode `sendFile` recorded `localPath` from `createTempFile` +
 * `deleteOnExit`, the file will be gone after the process is restarted or the cache is cleared. At this time, you must be able to return to the container path and pull it again.
 */
internal fun AgentAttachment.toViewerRequest(): ImageViewerRequest = ImageViewerRequest(
    sources = listOfNotNull(
        localPath.takeIf { it.isNotBlank() }?.let { ImageSource.LocalFile(it) },
        containerPath.takeIf { it.isNotBlank() }?.let { ImageSource.ContainerPath(it) }
    ),
    title = fileName
)

/**
 * Markdown embedded image viewing request: link is the container path from the AI ​​perspective.
 *
 * The library directly gives alt to Image as contentDescription without going through the transformer, so it cannot be obtained here.
 * Fall back to the file name at the end of the path as the title.
 */
internal fun markdownViewerRequest(link: String): ImageViewerRequest = ImageViewerRequest(
    sources = listOf(ImageSource.ContainerPath(link)),
    title = link.trimEnd('/').substringAfterLast('/')
)
