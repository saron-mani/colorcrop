package app.colorcrop.editor.engine.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Loads video media metadata from a content URI on an IO dispatcher.
 * Production implementation uses [MediaMetadataRetriever]; JVM tests can
 * supply their own [VideoMediaLoader].
 */
interface VideoMediaLoader {
    /** Loads metadata for the video at [uri] (a content URI string). */
    suspend fun load(uri: String): VideoMediaInfo

    /**
     * Samples the normalized RGB colour at (x, y) on the frame near [timeMs].
     * Returns null when the frame cannot be decoded.
     */
    suspend fun sampleColor(uri: String, timeMs: Long, x: Double, y: Double): Triple<Double, Double, Double>? = null

    /**
     * Decodes the upright reference frame near [timeMs], capped to
     * [maxLongEdge]. Used when reopening a saved video project. Returns null
     * when the frame cannot be decoded.
     */
    suspend fun frameBitmap(uri: String, timeMs: Long, maxLongEdge: Int = 1280): Bitmap? = null
}

/** Production [VideoMediaLoader] backed by [MediaMetadataRetriever]. */
class AndroidVideoMediaLoader(private val context: Context) : VideoMediaLoader {
    override suspend fun load(uri: String): VideoMediaInfo {
        val parsed = Uri.parse(uri)
        val retriever = MediaMetadataRetriever()
        try {
            setVideoSource(retriever, parsed)
            val duration = retriever.metadataLong(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val width = retriever.metadataInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val height = retriever.metadataInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val frameCount = retriever.metadataLong(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
            val frameRate = if (frameCount > 0 && duration > 0) {
                frameCount.toFloat() / (duration / 1000.0f)
            } else {
                0f
            }
            val rotation = retriever.metadataInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                .let { if (it in 0..359) it else 0 }
            if (width <= 0 || height <= 0 || duration <= 0L) {
                val message = "Could not read video metadata (width=$width, height=$height, duration=$duration)"
                runCatching { Log.e(TAG, "$message for $uri") }
                throw IOException(message)
            }
            return VideoMediaInfo(
                uri = uri,
                displayName = displayName(parsed),
                durationMs = duration,
                width = width,
                height = height,
                frameRate = if (frameRate > 0f) frameRate else 30f,
                rotationDegrees = rotation,
            )
        } catch (t: Throwable) {
            runCatching { Log.e(TAG, "Failed to load video metadata for $uri", t) }
            throw t
        } finally {
            runCatching { retriever.release() }
        }
    }

    override suspend fun sampleColor(
        uri: String,
        timeMs: Long,
        x: Double,
        y: Double,
    ): Triple<Double, Double, Double>? {
        val retriever = MediaMetadataRetriever()
        try {
            setVideoSource(retriever, Uri.parse(uri))
            val timeUs = (timeMs * 1000L).coerceAtLeast(0L)
            // Decode the exact paused frame at a bounded resolution so a 4K
            // source never allocates a full-size bitmap just to read one pixel.
            val frame = decodeScaledVideoFrame(
                retriever = retriever,
                timeUs = timeUs,
                option = MediaMetadataRetriever.OPTION_CLOSEST,
                maxLongEdge = 960,
            ) ?: return null
            try {
                val w = frame.width
                val h = frame.height
                if (w <= 0 || h <= 0) return null
                val px = (x.coerceIn(0.0, 1.0) * (w - 1)).toInt().coerceIn(0, w - 1)
                val py = (y.coerceIn(0.0, 1.0) * (h - 1)).toInt().coerceIn(0, h - 1)
                val c = frame.getPixel(px, py)
                return Triple(
                    android.graphics.Color.red(c) / 255.0,
                    android.graphics.Color.green(c) / 255.0,
                    android.graphics.Color.blue(c) / 255.0,
                )
            } finally {
                if (!frame.isRecycled) runCatching { frame.recycle() }
            }
        } catch (t: Throwable) {
            runCatching { Log.e(TAG, "Failed to sample colour for $uri", t) }
            return null
        } finally {
            runCatching { retriever.release() }
        }
    }

    override suspend fun frameBitmap(uri: String, timeMs: Long, maxLongEdge: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            setVideoSource(retriever, Uri.parse(uri))
            val timeUs = (timeMs * 1000L).coerceAtLeast(0L)
            val raw = decodeScaledVideoFrame(
                retriever = retriever,
                timeUs = timeUs,
                option = MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                maxLongEdge = maxLongEdge,
            ) ?: return null
            val rotation = retriever.metadataInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                .let { if (it in 0..359) it else 0 }
            val width = retriever.metadataInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val height = retriever.metadataInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val displayW = if (width > 0 && height > 0) VideoExportMath.displayWidth(width, height, rotation) else 0
            val displayH = if (width > 0 && height > 0) VideoExportMath.displayHeight(width, height, rotation) else 0
            return normalizeVideoFrame(raw, displayW, displayH, rotation, maxLongEdge)
        } catch (t: Throwable) {
            runCatching { Log.e(TAG, "Failed to decode frame for $uri", t) }
            return null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun setVideoSource(retriever: MediaMetadataRetriever, parsed: Uri) {
        retriever.setVideoDataSource(context, parsed)
    }

    private fun displayName(uri: Uri): String {
        val queried = runCatching {
            context.applicationContext.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() } else null
                }
        }.getOrNull()
        return queried ?: uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "video"
    }

    private fun MediaMetadataRetriever.metadataLong(key: Int): Long =
        extractMetadata(key)?.trim()?.toLongOrNull() ?: -1L

    private fun MediaMetadataRetriever.metadataInt(key: Int): Int =
        extractMetadata(key)?.trim()?.toIntOrNull() ?: -1

    private companion object {
        const val TAG = "ColorCropVideo"
    }
}

/**
 * Binds [parsed] to this [MediaMetadataRetriever]. A `content://` picker URI
 * must go through `setDataSource(Context, Uri)`; the plain `setDataSource(String)`
 * overload treats the URI as a file path and fails with status 0x80000000. If the
 * content overload fails, fall back to a read-only file descriptor.
 */
internal fun MediaMetadataRetriever.setVideoDataSource(context: Context, parsed: Uri) {
    val appContext = context.applicationContext
    val contentError = runCatching {
        setDataSource(appContext, parsed)
        return
    }.exceptionOrNull()
    if (contentError != null) {
        runCatching {
            Log.e(
                "ColorCropVideo",
                "setDataSource(context, uri) failed for $parsed; trying file descriptor",
                contentError,
            )
        }
    }
    val pfd = appContext.contentResolver.openFileDescriptor(parsed, "r")
        ?: throw IOException("Cannot open video: $parsed", contentError)
    pfd.use { setDataSource(it.fileDescriptor) }
}

/**
 * Safely decodes a bounded video frame on API 33+ without allocating full 4K
 * bitmaps when `getScaledFrameAtTime` is supported. If exact scaling fails on
 * high-resolution/10-bit HEVC clips, retries `OPTION_CLOSEST_SYNC` scaled before
 * falling back to `getFrameAtTime` (and guards against `OutOfMemoryError`).
 */
internal fun decodeScaledVideoFrame(
    retriever: MediaMetadataRetriever,
    timeUs: Long,
    option: Int,
    maxLongEdge: Int,
): Bitmap? {
    val safeTimeUs = timeUs.coerceAtLeast(0L)
    val safeEdge = maxLongEdge.coerceAtLeast(64)
    val scaled = try {
        retriever.getScaledFrameAtTime(safeTimeUs, option, safeEdge, safeEdge)
    } catch (t: Throwable) {
        runCatching { Log.w("ColorCropVideo", "getScaledFrameAtTime failed (opt=$option, edge=$safeEdge)", t) }
        null
    }
    if (scaled != null) return scaled

    if (option != MediaMetadataRetriever.OPTION_CLOSEST_SYNC) {
        val syncScaled = try {
            retriever.getScaledFrameAtTime(
                safeTimeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                safeEdge,
                safeEdge,
            )
        } catch (_: Throwable) {
            null
        }
        if (syncScaled != null) return syncScaled
    }

    return try {
        retriever.getFrameAtTime(safeTimeUs, option)
    } catch (_: OutOfMemoryError) {
        runCatching {
            Log.w("ColorCropVideo", "OOM on full getFrameAtTime; retrying 960px sync decode")
            retriever.getScaledFrameAtTime(
                safeTimeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                minOf(safeEdge, 960),
                minOf(safeEdge, 960),
            )
        }.getOrNull()
    } catch (_: Throwable) {
        null
    }
}

/**
 * Ensures a frame decoded by [MediaMetadataRetriever] is oriented upright
 * (without double-rotating if the platform decoder already applied rotation),
 * capped to [maxLongEdge], and stored in software [Bitmap.Config.ARGB_8888].
 */
internal fun normalizeVideoFrame(
    raw: Bitmap,
    displayWidth: Int,
    displayHeight: Int,
    rotationDegrees: Int,
    maxLongEdge: Int,
): Bitmap {
    var current = raw
    val rotation = ((rotationDegrees % 360) + 360) % 360
    if ((rotation == 90 || rotation == 270) && displayWidth > 0 && displayHeight > 0) {
        val expectPortrait = displayHeight > displayWidth
        val expectLandscape = displayWidth > displayHeight
        val gotPortrait = current.height > current.width
        val gotLandscape = current.width > current.height
        if ((expectPortrait && gotLandscape) || (expectLandscape && gotPortrait)) {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            val rotated = Bitmap.createBitmap(current, 0, 0, current.width, current.height, matrix, true)
            if (rotated !== current) {
                if (!current.isRecycled) current.recycle()
                current = rotated
            }
        }
    }
    val longEdge = max(current.width, current.height)
    if (maxLongEdge > 0 && longEdge > maxLongEdge) {
        val scale = maxLongEdge.toFloat() / longEdge.toFloat()
        val dstW = (current.width * scale).roundToInt().coerceAtLeast(1)
        val dstH = (current.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(current, dstW, dstH, true)
        if (scaled !== current) {
            if (!current.isRecycled) current.recycle()
            current = scaled
        }
    }
    if (current.config != Bitmap.Config.ARGB_8888) {
        val converted = current.copy(Bitmap.Config.ARGB_8888, false)
        if (converted != null) {
            if (!current.isRecycled) current.recycle()
            current = converted
        }
    }
    return current
}
