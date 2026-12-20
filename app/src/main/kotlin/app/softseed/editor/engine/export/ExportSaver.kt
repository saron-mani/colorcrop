package app.softseed.editor.engine.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.ZoneId

/**
 * Encodes an exported bitmap and stores it via `MediaStore` in
 * `Pictures/Softseed` (JPEG / PNG / WebP at quality 80 / 92 / 100).
 *
 * Encoding happens in a temporary cache file under `cacheDir/shared` so EXIF
 * attributes can be written with `ExifInterface` before the bytes are streamed
 * into MediaStore (JPEG/WebP only; PNG carries no EXIF). The temporary file is
 * removed after a gallery save; [writeShareFile] keeps the file in the same
 * cache directory for `FileProvider` sharing.
 */
object ExportSaver {

    /** Subdirectory of `cacheDir` exposed through `res/xml/file_paths.xml`. */
    const val SHARED_CACHE_DIR = "shared"

    /** MediaStore relative album path. */
    val ALBUM_PATH: String = Environment.DIRECTORY_PICTURES + "/Softseed"

    data class SavedExport(
        val uri: Uri,
        val fileName: String,
        val mimeType: String,
        val format: ExportFormat.Format,
        val quality: Int,
        val width: Int,
        val height: Int,
    )

    data class SharePayload(
        val uri: Uri,
        val file: File,
        val fileName: String,
        val mimeType: String,
        val format: ExportFormat.Format,
        val quality: Int,
    )

    /**
     * Encodes [bitmap] to [format] at effective [quality], writes EXIF
     * attributes for JPEG/WebP (orientation forced NORMAL, Software =
     * "Softseed"), then copies the file into MediaStore `Pictures/Softseed`.
     */
    fun saveToGallery(
        context: Context,
        bitmap: Bitmap,
        format: ExportFormat.Format,
        quality: Int,
        sourceDisplayName: String,
        exifAttributes: Map<String, String> = emptyMap(),
        existingNames: Set<String> = emptySet(),
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): SavedExport {
        val effectiveQuality = ExportFormat.effectiveQuality(format, quality)
        val fileName = ExportNaming.generate(
            displayName = sourceDisplayName,
            format = format,
            existing = existingNames,
            nowMillis = nowMillis,
            zone = zone,
        )
        val appContext = context.applicationContext
        val temp = encodeCacheFile(appContext, bitmap, format, effectiveQuality, fileName, exifAttributes)
        try {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, format.mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, ALBUM_PATH)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val uri = resolver.insert(collection, values)
                ?: throw IOException("Unable to create MediaStore entry for $fileName")
            try {
                val output = resolver.openOutputStream(uri)
                    ?: throw IOException("Unable to open MediaStore output for $fileName")
                output.use { out ->
                    temp.inputStream().use { input -> input.copyTo(out) }
                }
                val done = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
                return SavedExport(
                    uri = uri,
                    fileName = fileName,
                    mimeType = format.mime,
                    format = format,
                    quality = effectiveQuality,
                    width = bitmap.width,
                    height = bitmap.height,
                )
            } catch (t: Throwable) {
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Throwable) {
                    // Best-effort cleanup of the pending row.
                }
                throw t
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /**
     * Encodes [bitmap] into the `cacheDir/shared` FileProvider directory and
     * returns the `content://` URI plus file info for [ExportShare].
     */
    fun writeShareFile(
        context: Context,
        bitmap: Bitmap,
        format: ExportFormat.Format,
        quality: Int,
        sourceDisplayName: String,
        exifAttributes: Map<String, String> = emptyMap(),
        existingNames: Set<String> = emptySet(),
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): SharePayload {
        val effectiveQuality = ExportFormat.effectiveQuality(format, quality)
        val fileName = ExportNaming.generate(
            displayName = sourceDisplayName,
            format = format,
            existing = existingNames,
            nowMillis = nowMillis,
            zone = zone,
        )
        val appContext = context.applicationContext
        val file = encodeCacheFile(appContext, bitmap, format, effectiveQuality, fileName, exifAttributes)
        val uri = ExportShare.contentUriFor(appContext, file)
        return SharePayload(
            uri = uri,
            file = file,
            fileName = fileName,
            mimeType = format.mime,
            format = format,
            quality = effectiveQuality,
        )
    }

    /** Encodes to `cacheDir/shared/<fileName>` and writes EXIF when supported. */
    fun encodeCacheFile(
        context: Context,
        bitmap: Bitmap,
        format: ExportFormat.Format,
        quality: Int,
        fileName: String,
        exifAttributes: Map<String, String>,
    ): File {
        val dir = File(context.cacheDir, SHARED_CACHE_DIR)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Unable to create export cache directory ${dir.absolutePath}")
        }
        val file = File(dir, fileName)
        try {
            FileOutputStream(file).use { out ->
                val ok = bitmap.compress(format.compressFormat, quality, out)
                if (!ok) throw IOException("Failed to encode $fileName as ${format.name}")
            }
            if (ExportFormat.supportsExif(format)) {
                ExportExif.writeExifAttributes(file.absolutePath, exifAttributes)
            }
            return file
        } catch (t: Throwable) {
            if (file.exists()) file.delete()
            if (t is IOException) throw t
            throw IOException("Failed to encode $fileName as ${format.name}", t)
        }
    }
}
