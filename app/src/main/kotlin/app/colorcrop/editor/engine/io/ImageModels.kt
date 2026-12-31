package app.colorcrop.editor.engine.io

import android.graphics.Bitmap
import android.net.Uri

/** Where an image comes from; retained so full-res export can re-decode the source. */
sealed interface ImageSource {
    /** A photo selected through the system photo picker (`content://`). */
    data class ContentUri(val uri: Uri) : ImageSource

    /** One of the 4 bundled sample photos in `assets/samples/`. */
    data class Asset(val assetPath: String) : ImageSource
}

/**
 * A decoded, EXIF-upright preview bitmap (ARGB_8888, software memory, long edge
 * capped at the requested preview size) plus the full-resolution metadata.
 */
data class DecodedImage(
    val bitmap: Bitmap,
    val source: ImageSource,
    /** Full-resolution oriented width of the original image (after EXIF rotation). */
    val sourceWidth: Int,
    /** Full-resolution oriented height of the original image (after EXIF rotation). */
    val sourceHeight: Int,
    /** Display file name, fallback `photo.jpg`. */
    val displayName: String,
    /** Sample id for bundled samples (`portrait`, `landscape`, `lowlight`, `sky`), else null. */
    val sampleId: String? = null,
) {
    val isSample: Boolean get() = sampleId != null
}

/** One of the 4 bundled sample photos shown on the EMPTY screen (order matches legacy app). */
data class SamplePhoto(
    val id: String,
    val label: String,
    val assetPath: String,
    val displayName: String,
)

object SamplePhotos {
    val PORTRAIT = SamplePhoto("portrait", "Portrait", "samples/portrait.jpg", "portrait.jpg")
    val LANDSCAPE = SamplePhoto("landscape", "Landscape", "samples/landscape.jpg", "landscape.jpg")
    val LOWLIGHT = SamplePhoto("lowlight", "Low-light", "samples/lowlight.jpg", "lowlight.jpg")
    val SKY = SamplePhoto("sky", "High-Contrast Sky", "samples/sky.jpg", "sky.jpg")

    val ALL: List<SamplePhoto> = listOf(PORTRAIT, LANDSCAPE, LOWLIGHT, SKY)

    fun byId(id: String): SamplePhoto? = ALL.firstOrNull { it.id == id }
}
