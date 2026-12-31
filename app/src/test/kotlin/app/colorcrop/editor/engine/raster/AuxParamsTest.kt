package app.colorcrop.editor.engine.raster

import org.junit.Assert.assertEquals
import org.junit.Test

class AuxParamsTest {

    @Test
    fun textParamsDefaultsMatchWebContract() {
        val defaults = TextParams()
        assertEquals("colorCrop", defaults.text)
        assertEquals("Inter", defaults.font)
        assertEquals(0, defaults.style)
        assertEquals("#ffffff", defaults.colorHex)
        assertEquals(0.5, defaults.x, 0.0)
        assertEquals(0.5, defaults.y, 0.0)
        assertEquals(100.0, defaults.scale, 0.0)
        assertEquals(0.0, defaults.rotationDeg, 0.0)

        val parsed = TextParams.fromJson(
            mapOf(
                "text" to "Hello\nWorld",
                "font" to "Playfair Display",
                "style" to 3,
                "color" to "#ff8800",
                "x" to 0.25,
                "y" to 0.75,
                "scale" to 140,
                "rotation" to -15.5,
            ),
        )
        assertEquals("Hello\nWorld", parsed.text)
        assertEquals("Playfair Display", parsed.font)
        assertEquals(3, parsed.style)
        assertEquals("#ff8800", parsed.colorHex)
        assertEquals(0.25, parsed.x, 0.0)
        assertEquals(0.75, parsed.y, 0.0)
        assertEquals(140.0, parsed.scale, 0.0)
        assertEquals(-15.5, parsed.rotationDeg, 0.0)
    }

    @Test
    fun textParamsFromEmptyJsonUsesDefaults() {
        val parsed = TextParams.fromJson(emptyMap())
        assertEquals(TextParams(), parsed)
    }
}
