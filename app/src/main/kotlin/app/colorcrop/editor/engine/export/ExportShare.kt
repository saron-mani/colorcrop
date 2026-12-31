package app.colorcrop.editor.engine.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * `FileProvider` share sheet integration for exported images.
 *
 * Shared files live in `cacheDir/shared` (exposed by `res/xml/file_paths.xml`).
 * The share intent carries the exported image stream and the canonical caption
 * `Edited with colorCrop (<name>)`.
 */
object ExportShare {

    /** Authority suffix declared in AndroidManifest.xml. */
    const val AUTHORITY_SUFFIX = ".fileprovider"

    /** Share caption matching the legacy app, with the photo's source name. */
    fun message(displayName: String): String = "Edited with colorCrop ($displayName)"

    /** FileProvider content URI for a file inside `cacheDir/shared`. */
    fun contentUriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)

    /**
     * Builds the `ACTION_SEND` chooser intent for an encoded [ExportSaver.SharePayload].
     * The caller launches it from an Activity context (or with
     * `Intent.FLAG_ACTIVITY_NEW_TASK` when using an application context).
     */
    fun buildShareIntent(context: Context, payload: ExportSaver.SharePayload, sourceDisplayName: String): Intent {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = payload.mimeType
            putExtra(Intent.EXTRA_STREAM, payload.uri)
            putExtra(Intent.EXTRA_TEXT, message(sourceDisplayName))
            clipData = ClipData.newRawUri(payload.fileName, payload.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, null).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /** Builds and launches the share chooser. */
    fun share(context: Context, payload: ExportSaver.SharePayload, sourceDisplayName: String) {
        context.startActivity(buildShareIntent(context, payload, sourceDisplayName))
    }
}
