package app.colorcrop.editor.engine.io

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Imports an image shared into colorCrop (ACTION_SEND / ACTION_EDIT) into the
 * app cache so the temporary read grant from the sending app (for example a
 * chat app) is not needed later for full-resolution export.
 */
object SharedImageImporter {
    const val SHARED_DIR = "shared"
    private const val MAX_BYTES = 96L * 1024 * 1024

    /**
     * Builds a safe cache file name from an incoming display name. Pure JVM so
     * it is unit tested without Android.
     */
    fun cacheFileName(original: String?, nowMs: Long): String {
        val raw = original
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
            .orEmpty()
        val cleaned = raw
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_')
            .take(80)
        val name = if (cleaned.isEmpty()) "shared_image" else cleaned
        return "shared_${nowMs}_$name"
    }

    /**
     * Copies [uri]'s bytes into `cacheDir/shared/` (replacing older shared
     * imports) and returns a FileProvider URI that stays readable for export.
     * Returns null on any failure.
     */
    suspend fun importToCache(context: Context, uri: Uri): ImageSource.ContentUri? =
        withContext(Dispatchers.IO) {
            try {
                val appContext = context.applicationContext
                val resolver = appContext.contentResolver
                val displayName = queryDisplayName(appContext, uri)
                val dir = File(appContext.cacheDir, SHARED_DIR).apply { mkdirs() }
                dir.listFiles()?.forEach { if (it.isFile) it.delete() }
                val file = File(dir, cacheFileName(displayName, System.currentTimeMillis()))
                val input = resolver.openInputStream(uri) ?: return@withContext null
                input.use { source ->
                    file.outputStream().use { output -> source.copyTo(output) }
                }
                if (file.length() <= 0L || file.length() > MAX_BYTES) {
                    file.delete()
                    return@withContext null
                }
                val contentUri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    file,
                )
                ImageSource.ContentUri(contentUri)
            } catch (_: Throwable) {
                null
            }
        }

    private fun queryDisplayName(context: Context, uri: Uri): String? = try {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
    } catch (_: Throwable) {
        null
    }
}
