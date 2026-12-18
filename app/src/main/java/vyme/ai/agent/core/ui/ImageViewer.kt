package vyme.ai.agent.core.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image as ComposeImage
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Spacing
import compose.icons.FeatherIcons
import compose.icons.feathericons.Image
import compose.icons.feathericons.X
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Image source.
 *
 * Deliberately made into a value type instead of "each call point comes with a suspend loading lambda": the value type equals is stable and can be directly
 * When the key of [produceState] is written, the lambda method will keep the base64 string of the attachment to be sent up to 5MB in hand.
 * The attachments have been sent, the memory has been cleared, and the viewer is still renewing its life.
 */
sealed interface ImageSource {
    /** The absolute path of the host’s local file can be decoded directly. */
    data class LocalFile(val path: String) : ImageSource

    /** The container/remote path from the AI ​​perspective needs to first fall to the host file through file access abstraction. */
    data class ContainerPath(val path: String) : ImageSource

    /** Base64 image data in memory. */
    data class Base64(val data: String) : ImageSource
}

/**
 * One viewing request.
 *
 * [sources] Try in order, if you can't get the previous one, go to the next one - the attachment has been sent in remote SSH mode
 * `localPath` are temporary files of `createTempFile` + `deleteOnExit`. They will disappear after the process is restarted or the cache is cleared.
 * You must be able to return to the container path and pull it again.
 */
@Immutable
data class ImageViewerRequest(
    val sources: List<ImageSource>,
    /** Used for accessibility descriptions and failure prompts, usually the file name; leaving it blank will return to "Picture Preview". */
    val title: String = ""
)

/** Open the handle of the full-screen viewer: the caller only cares about show and does not care about loading and gestures. */
@Stable
fun interface ImageViewer {
    fun show(request: ImageViewerRequest)
}

/**
 * The default is an empty implementation: clicking the image in the combination tree of [ImageViewerHost] will be silent and unresponsive, and will not crash.
 *
 * The same routine as `LocalMarkdownImageTransformer` - use CompositionLocal instead of adding callback parameters all the way.
 * Otherwise, `AgentMessageItem` / `ChatInputBar` these middle layers have to change the signature in order to forward a lambda.
 */
val LocalImageViewer = staticCompositionLocalOf<ImageViewer> { ImageViewer { } }

@Stable
class ImageViewerState : ImageViewer {
    var request by mutableStateOf<ImageViewerRequest?>(null)
        private set

    override fun show(request: ImageViewerRequest) {
        this.request = request
    }

    fun dismiss() {
        request = null
    }
}

@Composable
fun rememberImageViewerState(): ImageViewerState = remember { ImageViewerState() }

private sealed interface ViewerLoad {
    object Loading : ViewerLoad
    object Failed : ViewerLoad
    data class Ready(val bitmap: ImageBitmap) : ViewerLoad
}

/**
 * Full-screen image viewer host. Just hang it anywhere in the combination tree - [Dialog] is an independent window and does not occupy the size of the parent layout.
 *
 * Use Dialog instead of overlay Box in the combination, three hard reasons:
 * 1. `MainActivity` Draw the global background watermark **after** `AppNavigation()`, and the overlay will be superimposed on the large image by that watermark;
 * 2. The chat panel under the dual-column tablet only occupies half of the screen, and the overlay can only cover the chat bar, not the entire screen;
 * 3. Dialog has its own back key to close, and the window has focus, so its priority is naturally higher than the existing "Close side column/Close right column" BackHandler.
 *    There is no need to scrutinize their relative order.
 *
 * @param load Decodes [ImageSource] into a bitmap; the implementation side cuts the IO thread by itself, and returns null to indicate that the source cannot be obtained.
 */
@Composable
fun ImageViewerHost(
    state: ImageViewerState,
    load: suspend (ImageSource) -> ImageBitmap?
) {
    val request = state.request ?: return
    val loadState by produceState<ViewerLoad>(ViewerLoad.Loading, request, load) {
        value = request.sources.firstNotNullOfOrNull { load(it) }
            ?.let { ViewerLoad.Ready(it) }
            ?: ViewerLoad.Failed
    }

    Dialog(
        onDismissRequest = state::dismiss,
        properties = DialogProperties(
            // If not set, the dialog window will be WRAP_CONTENT and the content will not fill the screen.
            usePlatformDefaultWidth = false,
            // If not set, the content will be inset by the system bar and squeezed into the safe area. The black background will be disconnected at the status bar, revealing the chat interface behind it.
            decorFitsSystemWindows = false
        )
    ) {
        // Under the light theme, the system bar icons are dark and invisible when pressed against a black background. The dialog has its own window, and its icon color can be adjusted individually.
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            dialogWindow?.let { window ->
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                // The back panel of the media viewer deliberately does not follow the theme: it should be nearly black in light mode, but it is wrong to make it a semantic color.
                .background(Color.Black.copy(alpha = BACKDROP_ALPHA))
        ) {
            when (val loaded = loadState) {
                ViewerLoad.Loading -> CircularProgressIndicator(
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center)
                )

                ViewerLoad.Failed -> LoadFailedPlaceholder(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clickable(onClick = state::dismiss)
                        .padding(Spacing.lg)
                )

                is ViewerLoad.Ready -> ZoomableImage(
                    bitmap = loaded.bitmap,
                    contentDescription = request.title.ifBlank { stringResource(R.string.common_image_preview) },
                    onTap = state::dismiss,
                    modifier = Modifier.fillMaxSize()
                )
            }

            IconButton(
                onClick = state::dismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    // After decorFitsSystemWindows = false, you have to get rid of the system bar yourself.
                    .systemBarsPadding()
                    .padding(Spacing.sm)
            ) {
                Icon(
                    imageVector = FeatherIcons.X,
                    contentDescription = stringResource(R.string.common_close),
                    tint = Color.White
                )
            }
        }
    }
}

@Composable
private fun LoadFailedPlaceholder(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Icon(
            imageVector = FeatherIcons.Image,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.6f),
            modifier = Modifier.size(40.dp)
        )
        Text(
            text = stringResource(R.string.common_image_load_failed),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.8f)
        )
    }
}

/** Backplate opacity. Compose's Dialog itself will also add a layer of dim to the window, which does not need to be full here. */
private const val BACKDROP_ALPHA = 0.92f

private const val MIN_SCALE = 1f

/**
 * The lower bound of the upper scaling limit. The ultra-long image is already very small after pressing Fit and is displayed on the screen. It is difficult to see the details at 5 times.
 * Therefore, the actual upper limit is another value that can be enlarged to 1:1 decoding pixels. See maxScale in [ZoomableImage].
 */
private const val MAX_SCALE_FLOOR = 5f

private const val DOUBLE_TAP_SCALE = 2.5f
private const val ZOOM_ANIM_MS = 220

/** Floating point comparison tolerance: Determine "whether it is still at the original size". */
private const val SCALE_EPS = 0.01f

/**
 * The actual drawing size after the image is put into the container according to [ContentScale.Fit].
 *
 * The clamp displacement boundary must be calculated based on this size rather than the container size, otherwise the image can be dragged into the black edges on both sides.
 */
fun fitInside(image: IntSize, container: IntSize): Size {
    if (image.width <= 0 || image.height <= 0 || container.width <= 0 || container.height <= 0) {
        return Size.Zero
    }
    val ratio = minOf(
        container.width.toFloat() / image.width,
        container.height.toFloat() / image.height
    )
    return Size(image.width * ratio, image.height * ratio)
}

/** Maximum single-axis displacement: the part beyond the container is divided into half after enlargement. If it does not exceed, it will be 0, and the thumbtack will be stuck in the center to prevent drift. */
fun maxPan(contentPx: Float, containerPx: Float, scale: Float): Float =
    ((contentPx * scale - containerPx) / 2f).coerceAtLeast(0f)

/** Clamp the displacement back into the visible range. */
fun clampPan(offset: Offset, content: Size, container: IntSize, scale: Float): Offset {
    val limitX = maxPan(content.width, container.width.toFloat(), scale)
    val limitY = maxPan(content.height, container.height.toFloat(), scale)
    return Offset(offset.x.coerceIn(-limitX, limitX), offset.y.coerceIn(-limitY, limitY))
}

/**
 * New displacement after scaling with [centroid] (coordinates within the container) as the anchor point: the pixel under the finger remains stationary when pinching.
 *
 * The transformOrigin of [graphicsLayer] defaults to the center, so everything takes the container center [containerCenter] as the origin.
 * Note v = centroid − containerCenter, the screen position of content point p is `p·scale + offset`;
 * To make the content point at v fall to v + pan after the gesture, the solution is
 * `newOffset = v + pan − (v − oldOffset)·(newScale / oldScale)`。
 *
 * Two degenerate situations can be verified: pure translation (newScale == oldScale) gets `oldOffset + pan`;
 * Using pure center scaling (v = 0, pan = 0) yields `oldOffset · k`.
 */
fun zoomAround(
    centroid: Offset,
    containerCenter: Offset,
    oldScale: Float,
    newScale: Float,
    oldOffset: Offset,
    pan: Offset
): Offset {
    if (oldScale <= 0f) return oldOffset
    val v = centroid - containerCenter
    return v + pan - (v - oldOffset) * (newScale / oldScale)
}

/**
 * Pinch to zoom with two fingers + Drag with one finger after zooming in + Double-click the picture to switch between original size and enlargement.
 *
 * Scale and shift all [graphicsLayer] without triggering re-layout; the boundary is determined by the actual drawing size of [clampPan] after pressing Fit
 * Clamping, so it won’t drift when you let go, and it won’t be dragged into the black border.
 *
 * @param onTap click callback. Only triggers when not zoomed in - it's too easy to accidentally touch it and turn it off when zooming in to see details.
 */
@Composable
fun ZoomableImage(
    bitmap: ImageBitmap,
    contentDescription: String?,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    var container by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(MIN_SCALE) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var zoomAnim by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    val imageSize = remember(bitmap) { IntSize(bitmap.width, bitmap.height) }
    val content = remember(imageSize, container) { fitInside(imageSize, container) }
    val center = remember(container) { Offset(container.width / 2f, container.height / 2f) }
    // The upper limit is set to "return to 1:1 decoding pixels", otherwise long screenshots will be shrunk extremely small after Fit, and the text cannot be read even at 5 times.
    val maxScale = remember(imageSize, content) {
        if (content.width <= 0f) MAX_SCALE_FLOOR else maxOf(MAX_SCALE_FLOOR, imageSize.width / content.width)
    }

    // After rotating the screen or dragging the column on the tablet, the size of the container changes, and the old displacement may be out of bounds. configChanges of AndroidManifest
    // includes orientation, the Activity is not rebuilt, and all scale/offset are retained, so you must re-clip it here.
    // Deliberately not put scale into the key: that will cause a reorganization every time the zoom is scaled, wasting the benefits of graphicsLayer.
    LaunchedEffect(content, container) {
        offset = clampPan(offset, content, container, scale)
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged { container = it }
            // tap must be written before transform: the further back in the same modifier chain, the deeper it is, and the Main pass comes first.
            // Let transform be consumed first, and tap’s waitForUpOrCancellation will be visible only after pinching past touchSlop.
            // isConsumed and give up; if the order is reversed, the viewer will be closed with a pinch.
            //
            // The key must bring imageSize/container: pointerInput will not restart the running key if it remains unchanged.
            // For gesture coroutine, only the lambda reference is changed, so the content / center / maxScale captured by value in the callback will always be
            // Stuck at the old size - after rotating the screen, the wrong center point is used for scaling and the wrong bounding clip displacement is used.
            .pointerInput(imageSize, container) {
                detectTapGestures(
                    onTap = { if (scale <= MIN_SCALE + SCALE_EPS) onTap() },
                    onDoubleTap = { tap ->
                        val from = scale
                        val to = if (from > MIN_SCALE + SCALE_EPS) {
                            MIN_SCALE
                        } else {
                            minOf(DOUBLE_TAP_SCALE, maxScale)
                        }
                        val fromOffset = offset
                        val toOffset = if (to <= MIN_SCALE + SCALE_EPS) {
                            Offset.Zero
                        } else {
                            clampPan(
                                zoomAround(tap, center, from, to, fromOffset, Offset.Zero),
                                content,
                                container,
                                to
                            )
                        }
                        zoomAnim?.cancel()
                        zoomAnim = scope.launch {
                            animate(0f, 1f, animationSpec = tween(ZOOM_ANIM_MS)) { fraction, _ ->
                                scale = from + (to - from) * fraction
                                offset = lerp(fromOffset, toOffset, fraction)
                            }
                        }
                    }
                )
            }
            .pointerInput(imageSize, container) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    zoomAnim?.cancel()
                    val from = scale
                    val to = (from * zoom).coerceIn(MIN_SCALE, maxScale)
                    val moved = zoomAround(centroid, center, from, to, offset, pan)
                    scale = to
                    offset = clampPan(moved, content, container, to)
                }
            }
    ) {
        ComposeImage(
            bitmap = bitmap,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                }
        )
    }
}
