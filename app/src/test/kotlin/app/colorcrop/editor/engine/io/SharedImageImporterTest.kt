package app.colorcrop.editor.engine.io

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class SharedImageImporterTest {
    @Test
    fun cacheFileName_keepsCleanNamesAndStripsPaths() {
        assertEquals("shared_1000_photo.jpg", SharedImageImporter.cacheFileName("photo.jpg", 1000L))
        assertEquals("shared_1000_photo.jpg", SharedImageImporter.cacheFileName("dir/photo.jpg", 1000L))
        assertEquals("shared_1000_photo.png", SharedImageImporter.cacheFileName("C:\\tmp\\photo.png", 1000L))
    }

    @Test
    fun cacheFileName_sanitizesUnsafeCharactersAndFallsBack() {
        val unsafe = SharedImageImporter.cacheFileName("my photo (1)?.jpg", 42L)
        assertEquals("shared_42_my_photo__1__.jpg", unsafe)
        assertFalse(unsafe.contains(" "))
        assertFalse(unsafe.contains("/"))
        assertFalse(unsafe.contains("?"))

        assertEquals("shared_7_shared_image", SharedImageImporter.cacheFileName(null, 7L))
        assertEquals("shared_7_shared_image", SharedImageImporter.cacheFileName("   ", 7L))
        assertEquals("shared_7_shared_image", SharedImageImporter.cacheFileName("...", 7L))
    }

    @Test
    fun cacheFileName_isBoundedInLength() {
        val long = "a".repeat(300) + ".jpg"
        val name = SharedImageImporter.cacheFileName(long, 5L)
        assertTrue(name.length <= "shared_5_".length + 80)
        assertTrue(name.startsWith("shared_5_"))
    }

    @Test
    fun cacheFileName_differsByTimestamp() {
        assertTrue(
            SharedImageImporter.cacheFileName("a.jpg", 1L) !=
                SharedImageImporter.cacheFileName("a.jpg", 2L),
        )
    }

    @Test
    fun copyWithLimit_copiesExactAndUnderLimit() {
        val exact = ByteArray(8) { it.toByte() }
        val out = ByteArrayOutputStream()
        assertTrue(SharedImageImporter.copyWithLimit(ByteArrayInputStream(exact), out, 8L, 3))
        assertArrayEquals(exact, out.toByteArray())

        val small = ByteArrayOutputStream()
        assertTrue(SharedImageImporter.copyWithLimit(ByteArrayInputStream(byteArrayOf(1, 2)), small, 8L))
        assertArrayEquals(byteArrayOf(1, 2), small.toByteArray())
    }

    @Test
    fun copyWithLimit_rejectsStreamsOverLimit() {
        val over = ByteArray(9) { 7 }
        val out = ByteArrayOutputStream()
        assertFalse(SharedImageImporter.copyWithLimit(ByteArrayInputStream(over), out, 8L, 4))
        assertTrue(out.size() <= 8)
    }
}
