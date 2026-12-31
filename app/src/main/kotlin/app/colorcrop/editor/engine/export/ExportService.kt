package app.colorcrop.editor.engine.export

import android.content.Context
import app.colorcrop.editor.engine.io.FullResDecoder
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.model.EditLayer
import java.time.ZoneId

/**
 * High-level export orchestration used by the Export sheet.
 *
 * Ties together full-resolution rendering ([ExportPipeline]), source EXIF copy
 * ([FullResDecoder.readExifAttributes] + [ExportSaver]), MediaStore gallery
 * save and `FileProvider` sharing. Runs synchronously; call from a background
 * thread (for example `Dispatchers.IO` in the ViewModel).
 */
object ExportService {

    data class Request(
        val source: ImageSource,
        val sourceWidth: Int,
        val sourceHeight: Int,
        val displayName: String,
        val layers: List<EditLayer>,
        val format: ExportFormat.Format = ExportFormat.DEFAULT_FORMAT,
        val quality: Int = ExportFormat.DEFAULT_QUALITY,
    )

    /** Renders the stack at full resolution and saves it to `Pictures/colorCrop`. */
    fun saveToGallery(
        context: Context,
        request: Request,
        existingNames: Set<String> = emptySet(),
        deviceMaxTextureSize: Int = ExportPlanner.MAX_SAFE_TEXTURE,
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): ExportSaver.SavedExport {
        val appContext = context.applicationContext
        val rendered = ExportPipeline.render(
            context = appContext,
            source = request.source,
            sourceWidth = request.sourceWidth,
            sourceHeight = request.sourceHeight,
            layers = request.layers,
            deviceMaxTextureSize = deviceMaxTextureSize,
        )
        try {
            val exif = FullResDecoder.readExifAttributes(appContext, request.source)
            return ExportSaver.saveToGallery(
                context = appContext,
                bitmap = rendered.bitmap,
                format = request.format,
                quality = request.quality,
                sourceDisplayName = request.displayName,
                exifAttributes = exif,
                existingNames = existingNames,
                nowMillis = nowMillis,
                zone = zone,
            )
        } finally {
            if (!rendered.bitmap.isRecycled) rendered.bitmap.recycle()
        }
    }

    /**
     * Renders the stack at full resolution and encodes it to the shared cache
     * directory for sharing ([ExportShare.share]).
     */
    fun createShareFile(
        context: Context,
        request: Request,
        existingNames: Set<String> = emptySet(),
        deviceMaxTextureSize: Int = ExportPlanner.MAX_SAFE_TEXTURE,
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): ExportSaver.SharePayload {
        val appContext = context.applicationContext
        val rendered = ExportPipeline.render(
            context = appContext,
            source = request.source,
            sourceWidth = request.sourceWidth,
            sourceHeight = request.sourceHeight,
            layers = request.layers,
            deviceMaxTextureSize = deviceMaxTextureSize,
        )
        try {
            val exif = FullResDecoder.readExifAttributes(appContext, request.source)
            return ExportSaver.writeShareFile(
                context = appContext,
                bitmap = rendered.bitmap,
                format = request.format,
                quality = request.quality,
                sourceDisplayName = request.displayName,
                exifAttributes = exif,
                existingNames = existingNames,
                nowMillis = nowMillis,
                zone = zone,
            )
        } finally {
            if (!rendered.bitmap.isRecycled) rendered.bitmap.recycle()
        }
    }

    /** Renders, writes the share file and launches the system share chooser. */
    fun share(
        context: Context,
        request: Request,
        existingNames: Set<String> = emptySet(),
        deviceMaxTextureSize: Int = ExportPlanner.MAX_SAFE_TEXTURE,
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): ExportSaver.SharePayload {
        val payload = createShareFile(
            context = context,
            request = request,
            existingNames = existingNames,
            deviceMaxTextureSize = deviceMaxTextureSize,
            nowMillis = nowMillis,
            zone = zone,
        )
        ExportShare.share(context, payload, request.displayName)
        return payload
    }
}
