package app.colorcrop.editor.ui

import android.content.Context
import android.graphics.Bitmap
import app.colorcrop.editor.engine.io.ImageLoader
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.io.SamplePhoto
import app.colorcrop.editor.engine.io.SamplePhotos

/**
 * Result of decoding one photo: metadata for UI/state plus the preview bitmap
 * handed to the renderer. The bitmap is nullable so pure JVM tests can drive
 * the ViewModel without Android graphics objects.
 */
data class LoadedPhotoData(
  val photo: LoadedPhoto,
  val bitmap: Bitmap?,
)

/** Loads a picked URI or bundled asset into an [LoadedPhotoData]. */
fun interface PhotoLoader {
  suspend fun load(source: ImageSource, sample: SamplePhoto?): LoadedPhotoData
}

/** Production photo loader backed by [ImageLoader] (smart decode + EXIF). */
class AndroidPhotoLoader(private val context: Context) : PhotoLoader {
  override suspend fun load(source: ImageSource, sample: SamplePhoto?): LoadedPhotoData {
    val decoded = if (source is ImageSource.Asset) {
      val resolved = sample ?: SamplePhotos.ALL.firstOrNull { it.assetPath == source.assetPath }
      if (resolved != null) {
        ImageLoader.decodeSample(context, resolved)
      } else {
        ImageLoader.decodePreview(context, source)
      }
    } else {
      ImageLoader.decodePreview(context, source)
    }
    return LoadedPhotoData(
      photo = LoadedPhoto.fromDecoded(decoded),
      bitmap = decoded.bitmap,
    )
  }
}
