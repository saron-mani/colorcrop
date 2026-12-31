package app.colorcrop.editor.engine.video

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri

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
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(uri)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: -1L
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: -1
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: -1
            val frameRate = run {
                val frameCount = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLong() ?: -1L
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: -1L
                if (frameCount > 0 && durationMs > 0) frameCount.toFloat() / (durationMs / 1000.0f) else 0f
            }
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            val displayName = Uri.parse(uri).lastPathSegment?.takeIf { it.isNotBlank() } ?: "video"
            return VideoMediaInfo(
                uri = uri,
                displayName = displayName,
                durationMs = if (duration > 0) duration else 0L,
                width = if (width > 0) width else 0,
                height = if (height > 0) height else 0,
                frameRate = if (frameRate > 0f) frameRate else 30f,
                rotationDegrees = rotation,
            )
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
            retriever.setDataSource(uri)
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
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
