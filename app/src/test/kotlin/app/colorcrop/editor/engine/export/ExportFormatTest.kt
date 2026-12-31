package app.colorcrop.editor.engine.export

import app.colorcrop.editor.engine.model.CanonicalSpecs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportFormatTest {

    @Test
    fun formatsHaveCanonicalMimeAndExtension() {
        assertEquals("image/jpeg", ExportFormat.Format.JPEG.mime)
        assertEquals("jpg", ExportFormat.Format.JPEG.extension)
        assertEquals("image/png", ExportFormat.Format.PNG.mime)
        assertEquals("png", ExportFormat.Format.PNG.extension)
        assertEquals("image/webp", ExportFormat.Format.WEBP.mime)
        assertEquals("webp", ExportFormat.Format.WEBP.extension)
    }

    @Test
    fun canonicalFormatsMatchSpec() {
        assertEquals(CanonicalSpecs.EXPORT_FORMATS, ExportFormat.Format.values().map { it.name })
        assertEquals(listOf(80, 92, 100), ExportFormat.QUALITIES)
        assertEquals(92, ExportFormat.DEFAULT_QUALITY)
        assertEquals(ExportFormat.Format.JPEG, ExportFormat.DEFAULT_FORMAT)
    }

    @Test
    fun parseAcceptsNameMimeExtensionAndDefaults() {
        assertEquals(ExportFormat.Format.PNG, ExportFormat.parse("png"))
        assertEquals(ExportFormat.Format.PNG, ExportFormat.parse("PNG"))
        assertEquals(ExportFormat.Format.WEBP, ExportFormat.parse("image/webp"))
        assertEquals(ExportFormat.Format.JPEG, ExportFormat.parse("image/jpeg"))
        assertEquals(ExportFormat.Format.JPEG, ExportFormat.parse("jpg"))
        assertEquals(ExportFormat.Format.JPEG, ExportFormat.parse(" jpeg "))
        assertEquals(ExportFormat.Format.JPEG, ExportFormat.parse(null))
        assertEquals(ExportFormat.Format.JPEG, ExportFormat.parse(""))
        assertEquals(ExportFormat.Format.JPEG, ExportFormat.parse("bmp"))
    }

    @Test
    fun qualityRules() {
        assertTrue(ExportFormat.supportsQuality(ExportFormat.Format.JPEG))
        assertTrue(ExportFormat.supportsQuality(ExportFormat.Format.WEBP))
        assertFalse(ExportFormat.supportsQuality(ExportFormat.Format.PNG))
        assertEquals(80, ExportFormat.effectiveQuality(ExportFormat.Format.JPEG, 80))
        assertEquals(100, ExportFormat.effectiveQuality(ExportFormat.Format.WEBP, 100))
        assertEquals(100, ExportFormat.effectiveQuality(ExportFormat.Format.PNG, 80))
        // Out-of-range requests clamp to the exposed quality range.
        assertEquals(80, ExportFormat.effectiveQuality(ExportFormat.Format.JPEG, 10))
        assertEquals(100, ExportFormat.effectiveQuality(ExportFormat.Format.WEBP, 250))
        assertEquals(ExportFormat.DEFAULT_QUALITY, ExportFormat.effectiveQuality(ExportFormat.Format.JPEG))
    }

    @Test
    fun exifSupportSkipsPng() {
        assertTrue(ExportFormat.supportsExif(ExportFormat.Format.JPEG))
        assertTrue(ExportFormat.supportsExif(ExportFormat.Format.WEBP))
        assertFalse(ExportFormat.supportsExif(ExportFormat.Format.PNG))
    }
}
