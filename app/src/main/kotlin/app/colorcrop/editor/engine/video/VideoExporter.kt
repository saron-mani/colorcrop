package app.colorcrop.editor.engine.video

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Hardware MP4 exporter built on Media3 `Transformer`.
 *
 * Applies the exact same [ColorCropVideoGlEffect] as live preview (100% WYSIWYG
 * parity), preserves the source audio track, encodes H.264/AVC MP4 into a temp
 * file under `cacheDir/video_export`, then atomically publishes it into
 * `MediaStore.Video` under `Movies/colorCrop` with `IS_PENDING` — requiring zero
 * storage permissions on API 33+. Temp files are removed on completion,
 * cancellation and error.
 */
@OptIn(UnstableApi::class)
class VideoExporter(private val context: Context) {

    @Volatile
    private var activeTransformer: Transformer? = null

    /** Cancels an in-flight export; safe to call from any thread. */
    fun cancel() {
        runCatching { activeTransformer?.cancel() }
    }

    /**
     * Runs the export and returns the published MediaStore `content://` URI.
     * [onProgress] receives 0..1 updates on the main thread. Cancelling the
     * calling coroutine (or calling [cancel]) aborts the transformer and
     * removes the temp file.
     */
    suspend fun export(
        config: VideoExportConfig,
        snapshotProvider: () -> VideoFrameSnapshot,
        onProgress: (Float) -> Unit = {},
    ): Uri {
        val tempDir = File(context.cacheDir, "video_export")
        if (!tempDir.exists() && !tempDir.mkdirs()) {
            throw IOException("Could not create video export cache directory")
        }
        val tempFile = File(tempDir, "export_${System.nanoTime()}.mp4")
        try {
            withContext(Dispatchers.Main.immediate) {
                runTransformer(config, snapshotProvider, tempFile, onProgress)
            }
            return withContext(Dispatchers.IO) {
                publishToMediaStore(tempFile, config)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
            }
        }
    }

    private suspend fun runTransformer(
        config: VideoExportConfig,
        snapshotProvider: () -> VideoFrameSnapshot,
        tempFile: File,
        onProgress: (Float) -> Unit,
    ) {
        suspendCancellableCoroutine { cont ->
            val handler = Handler(Looper.getMainLooper())
            var finished = false
            var ticker: Runnable? = null

            fun stopTicker() {
                ticker?.let { handler.removeCallbacks(it) }
                ticker = null
            }

            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (finished) return
                    finished = true
                    stopTicker()
                    activeTransformer = null
                    onProgress(1f)
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException,
                ) {
                    if (finished) return
                    finished = true
                    stopTicker()
                    activeTransformer = null
                    if (cont.isActive) cont.resumeWithException(exportException)
                }
            }

            val transformer = buildTransformer(snapshotProvider, listener)
            activeTransformer = transformer

            cont.invokeOnCancellation {
                handler.post {
                    if (!finished) {
                        finished = true
                        stopTicker()
                        runCatching { transformer.cancel() }
                        activeTransformer = null
                    }
                }
            }

            try {
                transformer.start(
                    buildEditedMediaItem(config, snapshotProvider),
                    tempFile.absolutePath,
                )
            } catch (t: Throwable) {
                if (!finished) {
                    finished = true
                    activeTransformer = null
                    if (cont.isActive) cont.resumeWithException(t)
                }
                return@suspendCancellableCoroutine
            }

            val holder = ProgressHolder()
            val runnable = object : Runnable {
                override fun run() {
                    if (finished) return
                    val state = transformer.getProgress(holder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        val fraction = (holder.progress / 100f).coerceIn(0f, 1f)
                        onProgress(fraction)
                    }
                    handler.postDelayed(this, 100L)
                }
            }
            ticker = runnable
            handler.postDelayed(runnable, 100L)
        }
    }

    internal fun buildEditedMediaItem(
        config: VideoExportConfig,
        snapshotProvider: () -> VideoFrameSnapshot,
    ): EditedMediaItem {
        val mediaBuilder = MediaItem.Builder().setUri(Uri.parse(config.inputUri))
        if (config.hasTrim) {
            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(config.effectiveTrimStartMs)
                .setEndPositionMs(config.effectiveTrimEndMs)
                .build()
            mediaBuilder.setClippingConfiguration(clipping)
        }
        val videoEffects = ArrayList<Effect>(2)
        val outputHeight = config.effectiveOutputHeight
        if (outputHeight != null) {
            videoEffects.add(Presentation.createForHeight(outputHeight))
        }
        // Trimmed clips restart presentation time at 0; the effect shifts it back
        // onto the source timeline so keyframes stay aligned with the preview.
        videoEffects.add(
            ColorCropVideoGlEffect(
                snapshotProvider,
                timeOffsetMs = config.effectiveTrimStartMs,
            ),
        )
        return EditedMediaItem.Builder(mediaBuilder.build())
            .setEffects(Effects(emptyList(), videoEffects))
            .build()
    }

    internal fun buildTransformer(
        snapshotProvider: () -> VideoFrameSnapshot,
        listener: Transformer.Listener,
    ): Transformer =
        Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .addListener(listener)
            .build()

    private fun publishToMediaStore(tempFile: File, config: VideoExportConfig): Uri {
        if (!tempFile.exists() || tempFile.length() <= 0L) {
            throw IOException("Export produced an empty file")
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, config.outputFileName)
            put(MediaStore.Video.Media.MIME_TYPE, VideoExportConfig.MIME_TYPE)
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/colorCrop")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values)
            ?: throw IOException("Could not create MediaStore entry")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                tempFile.inputStream().use { input -> input.copyTo(out) }
            } ?: throw IOException("Could not open MediaStore output stream")
            val done = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }
}
