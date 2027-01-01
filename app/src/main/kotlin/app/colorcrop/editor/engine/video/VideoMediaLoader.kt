package app.colorcrop.editor.engine.video

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.IOException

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
            val frame = runCatching {
                retriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    960,
                    960,
                )
            }.getOrNull() ?: retriever.getFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST,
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
