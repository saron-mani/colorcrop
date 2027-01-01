package app.colorcrop.editor.engine.video

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log

/**
 * Classifies a picked media URI as video or photo.
 *
 * Android 13 / ColorOS photo-picker URIs (`content://media/picker/...`) can
 * return a null or generic MIME type from `ContentResolver.getType`, so the
 * classifier falls back to the display-name extension and finally to a
 * `MediaMetadataRetriever` probe. The pure helpers are JVM-testable.
 */
object MediaUriClassifier {
    private const val TAG = "ColorCropVideo"

    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp", "3g2",
        "mpg", "mpeg", "mts", "m2ts", "ts", "flv", "wmv",
    )

    /** True when [mime] is a video MIME type (case-insensitive). */
    fun isVideoMime(mime: String?): Boolean =
        mime != null && mime.startsWith("video/", ignoreCase = true)

    /** True when [mime] is an image MIME type (case-insensitive). */
    fun isImageMime(mime: String?): Boolean =
        mime != null && mime.startsWith("image/", ignoreCase = true)

    /** True when [name] has a known video file extension. */
    fun isVideoFileName(name: String?): Boolean {
        val ext = extensionOf(name) ?: return false
        return ext in VIDEO_EXTENSIONS
    }

    /** Returns the lowercase extension of a file name or URI path, without the dot. */
    fun extensionOf(name: String?): String? {
        val clean = name?.substringBefore('?')?.substringBefore('#')?.trim() ?: return null
        if (clean.isEmpty()) return null
        val leaf = clean.substringAfterLast('/')
        val dot = leaf.lastIndexOf('.')
        if (dot <= 0 || dot == leaf.lastIndex) return null
        return leaf.substring(dot + 1).lowercase()
    }

    /**
     * Classifies [uri] as a video. Order:
     * 1. `ContentResolver.getType` (a `video/` MIME wins, an `image/` MIME wins for photos);
     * 2. `OpenableColumns.DISPLAY_NAME` (or the URI leaf) extension;
     * 3. `MediaMetadataRetriever` probe (video width/height/duration present).
     *
     * Any unexpected exception is logged and treated as "not a video" so the
     * photo path can still try and report its own visible error.
     */
    fun isVideo(context: Context, uri: Uri): Boolean {
        val resolver = context.applicationContext.contentResolver
        val mime = runCatching { resolver.getType(uri) }.getOrNull()
        if (isVideoMime(mime)) return true
        if (isImageMime(mime)) return false

        val name = displayName(context, uri)
        if (isVideoFileName(name)) return true
        // A known photo name with a null MIME is not worth a retriever probe.
        if (extensionOf(name) in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif", "avif")) {
            return false
        }

        return probeVideo(context, uri)
    }

    /** Queries `OpenableColumns.DISPLAY_NAME`, falling back to the URI segment. */
    private fun displayName(context: Context, uri: Uri): String? {
        val queried = runCatching {
            context.applicationContext.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() } else null
                }
        }.getOrNull()
        return queried ?: uri.lastPathSegment?.takeIf { it.isNotBlank() }
    }

    /** Probes metadata; a readable video stream reports positive video dimensions. */
    private fun probeVideo(context: Context, uri: Uri): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            val ok = runCatching {
                retriever.setDataSource(context.applicationContext, uri)
            }.isSuccess
            if (!ok) {
                runCatching {
                    context.applicationContext.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        retriever.setDataSource(pfd.fileDescriptor)
                    } ?: return@runCatching
                }.isSuccess
            }
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val hasVideo = width > 0 && height > 0
            hasVideo
        } catch (t: Throwable) {
            runCatching { Log.e(TAG, "Video probe failed for $uri", t) }
            false
        } finally {
            runCatching { retriever.release() }
        }
    }
}
