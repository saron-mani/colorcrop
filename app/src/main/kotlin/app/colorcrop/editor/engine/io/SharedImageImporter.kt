package app.colorcrop.editor.engine.io

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.max

/**
 * Imports an image shared into colorCrop (ACTION_SEND / ACTION_EDIT) into the
 * app cache so the temporary read grant from the sending app (for example a
 * chat app) is not needed later for full-resolution export.
 */
object SharedImageImporter {
    const val SHARED_DIR = "shared"
    private const val IMPORT_FILE_PREFIX = "shared_"
    private const val MAX_BYTES = 96L * 1024 * 1024
    private const val COPY_BUFFER_BYTES = 64 * 1024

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
        return "$IMPORT_FILE_PREFIX${nowMs}_$name"
    }

    /**
     * Copies at most [maxBytes] from [source] to [output]. Returns false as
     * soon as the stream would exceed the cap (partial bytes may already have
     * been written; the caller deletes the file).
     */
    internal fun copyWithLimit(
        source: InputStream,
        output: OutputStream,
        maxBytes: Long,
        bufferSize: Int = COPY_BUFFER_BYTES,
    ): Boolean {
        val buffer = ByteArray(max(1, bufferSize))
        var total = 0L
        while (true) {
            val read = source.read(buffer)
            if (read < 0) return true
            if (read == 0) continue
            total += read
            if (total > maxBytes) return false
            output.write(buffer, 0, read)
        }
    }

    /**
     * Copies [uri]'s bytes into `cacheDir/shared/` (pruning older shared
     * imports) and returns a FileProvider URI that stays readable for export.
     * Returns null on any failure. The byte cap is enforced while streaming so
     * an oversized or endless stream can never fill the cache dir.
     */
    suspend fun importToCache(context: Context, uri: Uri): ImageSource.ContentUri? =
        withContext(Dispatchers.IO) {
            var file: File? = null
            try {
                val appContext = context.applicationContext
                val resolver = appContext.contentResolver
                val displayName = queryDisplayName(appContext, uri)
                val dir = File(appContext.cacheDir, SHARED_DIR).apply { mkdirs() }
                val target = File(dir, cacheFileName(displayName, System.currentTimeMillis()))
                file = target
                val input = resolver.openInputStream(uri) ?: return@withContext null
                val copied = input.use { source ->
                    target.outputStream().use { output ->
                        copyWithLimit(source, output, MAX_BYTES)
                    }
                }
                if (!copied || target.length() <= 0L || target.length() > MAX_BYTES) {
                    target.delete()
                    return@withContext null
                }
                // Prune older shared imports only after the new file is safely
                // in place, and never touch export share files in this dir.
                dir.listFiles()?.forEach { candidate ->
                    if (candidate.isFile && candidate != target &&
                        candidate.name.startsWith(IMPORT_FILE_PREFIX)
                    ) {
                        candidate.delete()
                    }
                }
                val contentUri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    target,
                )
                ImageSource.ContentUri(contentUri)
            } catch (_: Throwable) {
                if (file?.exists() == true) file.delete()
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
