package app.colorcrop.editor.engine.export

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportExifTest {

    @Test
    fun copyTagsCoverCameraGpsAndDeviceMetadataButNotOrientation() {
        val tags = ExportExif.COPY_TAGS
        for (required in listOf(
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_IMAGE_DESCRIPTION,
            ExifInterface.TAG_ARTIST,
            ExifInterface.TAG_COPYRIGHT,
            ExifInterface.TAG_SOFTWARE,
        )) {
            assertTrue("missing $required", tags.contains(required))
        }
        assertFalse("orientation is forced, never copied", tags.contains(ExifInterface.TAG_ORIENTATION))
        assertEquals(tags.size, tags.toSet().size)
        assertTrue(tags.contains(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY))
    }

    @Test
    fun prepareAttributesDropsOrientationAndForcesSoftware() {
        val source = linkedMapOf(
            ExifInterface.TAG_ORIENTATION to "6",
            ExifInterface.TAG_MAKE to "OPPO",
            ExifInterface.TAG_MODEL to "A74 5G",
            ExifInterface.TAG_F_NUMBER to "1.7",
            ExifInterface.TAG_GPS_LATITUDE to "52/1,31/1,1234/100",
            ExifInterface.TAG_SOFTWARE to "OldCameraApp",
            ExifInterface.TAG_IMAGE_DESCRIPTION to "Beach day",
        )
        val prepared = ExportExif.prepareAttributes(source)
        assertFalse(prepared.containsKey(ExifInterface.TAG_ORIENTATION))
        assertEquals("OPPO", prepared[ExifInterface.TAG_MAKE])
        assertEquals("A74 5G", prepared[ExifInterface.TAG_MODEL])
        assertEquals("1.7", prepared[ExifInterface.TAG_F_NUMBER])
        assertEquals("52/1,31/1,1234/100", prepared[ExifInterface.TAG_GPS_LATITUDE])
        assertEquals("Beach day", prepared[ExifInterface.TAG_IMAGE_DESCRIPTION])
        assertEquals(ExportExif.SOFTWARE_VALUE, prepared[ExifInterface.TAG_SOFTWARE])
        assertEquals("colorCrop", ExportExif.SOFTWARE_VALUE)
        assertEquals(ExifInterface.ORIENTATION_NORMAL, ExportExif.FORCE_ORIENTATION)
        // Source map is not mutated.
        assertEquals("OldCameraApp", source[ExifInterface.TAG_SOFTWARE])
        assertEquals("6", source[ExifInterface.TAG_ORIENTATION])
    }

    @Test
    fun prepareAttributesAddsSoftwareWhenAbsent() {
        val prepared = ExportExif.prepareAttributes(emptyMap())
        assertEquals(mapOf(ExifInterface.TAG_SOFTWARE to "colorCrop"), prepared)
    }
}
