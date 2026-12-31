package app.colorcrop.editor.ui

import android.content.Context
import app.colorcrop.editor.engine.export.ExportFormat
import app.colorcrop.editor.engine.export.ExportService
import app.colorcrop.editor.engine.export.ExportShare
import app.colorcrop.editor.engine.model.EditLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Export sheet action; Save and Save a copy both write to Pictures/colorCrop. */
enum class ExportAction { SAVE, SAVE_COPY, SHARE }

/**
 * Boundary between the ViewModel and the full-resolution export service so
 * unit tests can drive export state without Android MediaStore / Context.
 */
interface ExportRunner {
  suspend fun saveToGallery(
    photo: LoadedPhoto,
    layers: List<EditLayer>,
    format: ExportFormat.Format,
    quality: Int,
    copy: Boolean,
  ): String

  suspend fun share(
    photo: LoadedPhoto,
    layers: List<EditLayer>,
    format: ExportFormat.Format,
    quality: Int,
  ): String
}

/** Production runner backed by [ExportService] (full-resolution GPU export). */
class AndroidExportRunner(context: Context) : ExportRunner {
  private val appContext = context.applicationContext

  override suspend fun saveToGallery(
    photo: LoadedPhoto,
    layers: List<EditLayer>,
    format: ExportFormat.Format,
    quality: Int,
    copy: Boolean,
  ): String = withContext(Dispatchers.IO) {
    ExportService.saveToGallery(
      context = appContext,
      request = buildRequest(photo, layers, format, quality),
    )
    if (copy) "Saved a copy to your library." else "Photo saved to your library."
  }

  override suspend fun share(
    photo: LoadedPhoto,
    layers: List<EditLayer>,
    format: ExportFormat.Format,
    quality: Int,
  ): String = withContext(Dispatchers.IO) {
    val payload = ExportService.createShareFile(
      context = appContext,
      request = buildRequest(photo, layers, format, quality),
    )
    withContext(Dispatchers.Main.immediate) {
      ExportShare.share(appContext, payload, photo.displayName)
    }
    "Share sheet opened."
  }

  private fun buildRequest(
    photo: LoadedPhoto,
    layers: List<EditLayer>,
    format: ExportFormat.Format,
    quality: Int,
  ): ExportService.Request = ExportService.Request(
    source = photo.source,
    sourceWidth = photo.sourceWidth,
    sourceHeight = photo.sourceHeight,
    displayName = photo.displayName,
    layers = layers,
    format = format,
    quality = quality,
  )
}
