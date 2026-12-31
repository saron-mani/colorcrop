package app.colorcrop.editor.engine.export

import androidx.exifinterface.media.ExifInterface
import java.io.InputStream

/**
 * EXIF metadata handling for full-resolution export.
 *
 * Source tags are copied for JPEG/WEBP (never PNG), orientation is forced to
 * `ORIENTATION_NORMAL` because the exported pixels are already EXIF-upright,
 * and the Software tag is always `colorCrop` (overwriting any source value).
 * The tag list/preparation logic is pure and JVM-tested; file I/O runs only in
 * the runtime saver.
 */
object ExportExif {

    /** Software tag value written on export. */
    const val SOFTWARE_VALUE = "colorCrop"

    /** Tag to force to NORMAL (1) on export — never preserve original orientation. */
    const val FORCE_ORIENTATION = ExifInterface.ORIENTATION_NORMAL

    /**
     * EXIF tags copied from the source to exported JPEG/WEBP (excludes
     * orientation; Software is overwritten with [SOFTWARE_VALUE]).
     */
    val COPY_TAGS: List<String> = listOf(
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_METERING_MODE,
        ExifInterface.TAG_LIGHT_SOURCE,
        ExifInterface.TAG_SCENE_CAPTURE_TYPE,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_MAKER_NOTE,
    )

    /**
     * Sanitises source attributes for export: drops orientation and forces
     * Software = [SOFTWARE_VALUE] (even if the source had its own value).
     */
    fun prepareAttributes(sourceAttrs: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((tag, value) in sourceAttrs) {
            if (tag == ExifInterface.TAG_ORIENTATION) continue
            out[tag] = value
        }
        out[ExifInterface.TAG_SOFTWARE] = SOFTWARE_VALUE
        return out
    }

    /**
     * Reads copyable EXIF attributes from an input stream.
     * Returns a map of tag -> value for tags present in the source.
     * Caller must close the stream.
     */
    fun readExifAttributes(stream: InputStream): Map<String, String> {
        val exif = ExifInterface(stream)
        val attrs = LinkedHashMap<String, String>()
        for (tag in COPY_TAGS) {
            val value = exif.getAttribute(tag)
            if (value != null) attrs[tag] = value
        }
        return attrs
    }

    /**
     * Writes EXIF attributes to a JPEG/WEBP file, forces orientation NORMAL and
     * Software = colorCrop. Caller must skip this for PNG.
     */
    fun writeExifAttributes(filePath: String, attrs: Map<String, String>) {
        val exif = ExifInterface(filePath)
        for ((tag, value) in prepareAttributes(attrs)) {
            exif.setAttribute(tag, value)
        }
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, FORCE_ORIENTATION.toString())
        exif.saveAttributes()
    }
}
