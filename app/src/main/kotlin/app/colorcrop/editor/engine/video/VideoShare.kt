package app.colorcrop.editor.engine.video

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File

/**
 * `FileProvider` share sheet integration for exported videos.
 *
 * The published MediaStore MP4 is copied into `cacheDir/shared` (exposed by
 * `res/xml/file_paths.xml`) and shared with the canonical caption
 * `Edited with colorCrop (<name>)`. No storage or internet permission is used.
 */
object VideoShare {

    /** Authority suffix declared in AndroidManifest.xml. */
    const val AUTHORITY_SUFFIX = ".fileprovider"

    /** Share caption matching the photo export, with the output file name. */
    fun message(name: String): String = "Edited with colorCrop ($name)"

    /** Deterministic destination path in `cacheDir/shared` for a share copy. */
    fun shareFile(context: Context, name: String): File {
        val dir = File(context.cacheDir, "shared")
        if (!dir.exists()) dir.mkdirs()
        val safe = name.map { ch ->
            if (ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == '.') ch else '_'
        }.joinToString("").ifEmpty { "video.mp4" }
        return File(dir, "video_share_$safe")
    }

    private fun pruneOldShareFiles(dir: File, keep: File) {
        runCatching {
            dir.listFiles()?.forEach { f ->
                if (f.name.startsWith("video_share_") && f.absolutePath != keep.absolutePath) {
                    f.delete()
                }
            }
        }
    }

    /** Builds the `ACTION_SEND` chooser for an exported MP4 file. */
    fun buildShareIntent(context: Context, file: File, name: String): Intent {
        val uri: Uri = FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = VideoExportConfig.SHARE_INTENT_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, message(name))
            clipData = ClipData.newRawUri(name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, null).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Copies the exported MediaStore video into `cacheDir/shared` off the main
     * thread, then launches the share chooser on the main thread.
     */
    fun shareExportedVideo(context: Context, exportedUri: Uri, name: String) {
        val appContext = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        Thread({
            var target: File? = null
            try {
                val file = shareFile(appContext, name)
                target = file
                val input = appContext.contentResolver.openInputStream(exportedUri)
                    ?: throw IllegalStateException("Cannot open exported video")
                input.use { source ->
                    file.outputStream().use { out -> source.copyTo(out) }
                }
                file.parentFile?.let { pruneOldShareFiles(it, file) }
                mainHandler.post {
                    runCatching {
                        appContext.startActivity(buildShareIntent(appContext, file, name))
                    }
                }
            } catch (_: Throwable) {
                target?.let { runCatching { if (it.exists()) it.delete() } }
                // Sharing is best-effort; the export itself already succeeded.
            }
        }, "colorcrop-video-share").apply { isDaemon = true }.start()
    }
}
