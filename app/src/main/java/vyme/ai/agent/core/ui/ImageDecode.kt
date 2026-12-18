package vyme.ai.agent.core.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import vyme.ai.agent.core.util.FileLogger

/**
 * Globally unified bitmap sampling decoding.
 *
 * The project does not introduce Coil/Glide (F-Droid deliberately keeps dependencies streamlined under reproducible construction), and all pictures are handwritten
 * [BitmapFactory] decoding. Here, the sampling and OOM logic are converged to avoid writing one copy for each place and bringing one bug for each.
 */
private const val TAG = "ImageDecode"

/** Thumbnail scale: The chat attachment preview card is only 76dp, and there is room for sampling to 180. */
const val THUMBNAIL_MAX_EDGE = 180

/** Markdown text embedded image file format: upper limit of display height is 320dp. */
const val MARKDOWN_MAX_EDGE = 1024

/** Total pixel cap for full-screen viewer: peak at ~16MB at ARGB_8888. */
private const val VIEWER_MAX_PIXELS = 4_000_000L

/** Number of downsampling retries after decoding OOM. */
private const val OOM_RETRIES = 3

/** inSampleSize upper limit, to prevent the pocket bottom cycle from getting out of control at abnormal sizes. */
private const val MAX_SAMPLE = 32

/**
 * Calculate [BitmapFactory.Options.inSampleSize] by **largest edge**.
 *
 * uses `||` instead of `&&`: `&&`. The actual constraint is the short side. Long screenshots such as 4000×300 will completely escape sampling.
 * Decoded at full size (about 4.8MB) - The long web page screenshots and terminal output screenshots produced by AI are exactly in this shape.
 */
fun calculateInSampleSize(width: Int, height: Int, maxEdge: Int): Int {
    if (width <= 0 || height <= 0 || maxEdge <= 0) return 1
    var sample = 1
    while (sample < MAX_SAMPLE && (width / (sample * 2) >= maxEdge || height / (sample * 2) >= maxEdge)) {
        sample *= 2
    }
    return sample
}

/**
 * Based on the maximum edge constraint and then total pixels: `maxPixels × 4` bytes under ARGB_8888 is the peak decoding memory.
 * Pictures with extreme aspect ratios (the largest side does not exceed the limit but the total pixels are huge) are blocked by this layer.
 */
fun calculateInSampleSize(width: Int, height: Int, maxEdge: Int, maxPixels: Long): Int {
    var sample = calculateInSampleSize(width, height, maxEdge)
    if (width <= 0 || height <= 0 || maxPixels <= 0) return sample
    while (sample < MAX_SAMPLE && (width / sample).toLong() * (height / sample) > maxPixels) {
        sample *= 2
    }
    return sample
}

/** Sampling and decoding local files. If the file does not exist, is not an image, or decoding fails, null will be returned. */
fun decodeSampledBitmap(path: String, maxEdge: Int, maxPixels: Long = Long.MAX_VALUE): ImageBitmap? {
    val bounds = decodeBounds(path) { BitmapFactory.decodeFile(path, it) } ?: return null
    return decodeWithOomRetry(path, bounds, maxEdge, maxPixels) { BitmapFactory.decodeFile(path, it) }
}

/** Sample and decode image bytes in memory. */
fun decodeSampledBitmap(bytes: ByteArray, maxEdge: Int, maxPixels: Long = Long.MAX_VALUE): ImageBitmap? {
    val what = "byte[${bytes.size}]"
    val decode: (BitmapFactory.Options) -> Bitmap? = { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
    val bounds = decodeBounds(what, decode) ?: return null
    return decodeWithOomRetry(what, bounds, maxEdge, maxPixels, decode)
}

/** Only reads the image width and height, and does not actually allocate pixel memory. */
private fun decodeBounds(what: String, decode: (BitmapFactory.Options) -> Bitmap?): Pair<Int, Int>? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    try {
        decode(options)
    } catch (e: Exception) {
        FileLogger.w(TAG, "Failed to read image boundary: $what", e)
        return null
    }
    return if (options.outWidth > 0 && options.outHeight > 0) options.outWidth to options.outHeight else null
}

/**
 * Decode according to the sampling gear, and try again when OOM occurs.
 *
 * [OutOfMemoryError] is `Error` not `Exception`, `runCatching {}` and `catch (e: Exception)` are all
 * Can’t be caught – If you don’t explicitly catch it, a very large picture will crash the app.
 */
private fun decodeWithOomRetry(
    what: String,
    bounds: Pair<Int, Int>,
    maxEdge: Int,
    maxPixels: Long,
    decode: (BitmapFactory.Options) -> Bitmap?
): ImageBitmap? {
    var sample = calculateInSampleSize(bounds.first, bounds.second, maxEdge, maxPixels)
    repeat(OOM_RETRIES) {
        try {
            return decode(BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        } catch (e: OutOfMemoryError) {
            FileLogger.w(TAG, "Decoding OOM, inSampleSize $sample -> ${sample * 2}: $what")
            sample *= 2
        } catch (e: Exception) {
            FileLogger.w(TAG, "Decoding failed: $what", e)
            return null
        }
    }
    FileLogger.w(TAG, "Decoding continuous OOM, giving up: $what")
    return null
}

/** Decoding gear: maximum side (pixel) + total pixel limit. */
data class ImageDecodeSpec(val maxEdge: Int, val maxPixels: Long)

/**
 * The decoding gear of the full-screen viewer follows the current window without being hardcoded. The
 *
 * viewer allows you to zoom in to see details, so take 1.5 times the long side of the window and clamp it at 1024..2048. Written to Death 2048 on mobile in 1080p
 * is a pure waste (the screen is only 2.6MP), and it is a real OOM risk on a 720p low-end machine.
 */
@Composable
fun rememberViewerDecodeSpec(): ImageDecodeSpec {
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    return remember(config.screenWidthDp, config.screenHeightDp, density.density) {
        val longEdgeDp = maxOf(config.screenWidthDp, config.screenHeightDp)
        val longEdgePx = with(density) { longEdgeDp.dp.toPx() }.toInt()
        ImageDecodeSpec(
            maxEdge = (longEdgePx * 3 / 2).coerceIn(1024, 2048),
            maxPixels = VIEWER_MAX_PIXELS
        )
    }
}
