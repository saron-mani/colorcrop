package app.colorcrop.editor.engine.export

import android.graphics.Bitmap
import app.colorcrop.editor.engine.model.CanonicalSpecs

/**
 * Export format constants and mappings (JPEG, PNG, WEBP).
 *
 * The format/quality/naming logic is pure Kotlin. The Android
 * `Bitmap.CompressFormat` mapping is a lazy getter so the enum can be
 * exercised by local JVM tests without touching Android framework stubs.
 */
object ExportFormat {
    enum class Format(val mime: String, val extension: String) {
        JPEG("image/jpeg", "jpg"),
        PNG("image/png", "png"),
        WEBP("image/webp", "webp");

        /** Android encoder format; only evaluated by the runtime encoder. */
        val compressFormat: Bitmap.CompressFormat
            get() = when (this) {
                JPEG -> Bitmap.CompressFormat.JPEG
                PNG -> Bitmap.CompressFormat.PNG
                WEBP -> Bitmap.CompressFormat.WEBP_LOSSY
            }
    }

    /** Quality levels exposed to the user (80, 92, 100). PNG ignores quality. */
    val QUALITIES: List<Int> = CanonicalSpecs.EXPORT_QUALITIES
    const val DEFAULT_QUALITY: Int = CanonicalSpecs.DEFAULT_EXPORT_QUALITY

    /** Whether [format] writes EXIF metadata (PNG has no EXIF support). */
    fun supportsExif(format: Format): Boolean = format != Format.PNG

    /** Whether the user can pick a lossy quality for [format]. */
    fun supportsQuality(format: Format): Boolean = format != Format.PNG

    /** Effective quality for [format] at [requested] (PNG always 100). */
    fun effectiveQuality(format: Format, requested: Int = DEFAULT_QUALITY): Int =
        if (format == Format.PNG) 100 else requested.coerceIn(QUALITIES.first(), QUALITIES.last())

    /** Format from user string (case-insensitive, accepts mime or extension). Defaults to JPEG. */
    fun parse(format: String?): Format {
        val value = format?.trim()?.lowercase() ?: return DEFAULT_FORMAT
        return Format.values().firstOrNull {
            it.name.equals(value, true) || it.mime == value || it.extension == value
        } ?: DEFAULT_FORMAT
    }

    /** Default format if none specified. */
    val DEFAULT_FORMAT: Format = Format.JPEG
}
