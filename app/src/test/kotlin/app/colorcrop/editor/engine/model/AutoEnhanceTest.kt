package app.colorcrop.editor.engine.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoEnhanceTest {
    @Test
    fun autoWandHonoursOnlySupportedTools() {
        assertEquals(
            mapOf(
                "brightness" to 6.0, "contrast" to 12.0, "ambiance" to 18.0,
                "shadows" to 14.0, "highlights" to -10.0,
            ),
            AutoEnhance.paramsFor("tuneImage"),
        )
        assertEquals(
            mapOf("temperature" to 4.0, "tint" to -2.0),
            AutoEnhance.paramsFor("whiteBalance"),
        )
        assertNull(AutoEnhance.paramsFor("details"))
        assertNull(AutoEnhance.paramsFor("curves"))
    }

    @Test
    fun autoWandValuesAreDeclaredAndInRange() {
        val catalog = TestFixtures.catalog()
        for (tool in listOf("tuneImage", "whiteBalance")) {
            val spec = catalog.requireTool(tool)
            val defaults = spec.createDefaultParams()
            val params = AutoEnhance.paramsFor(tool)!!
            for ((key, value) in params) {
                val n = (value as Number).toDouble()
                val p = spec.param(key) ?: error("$tool missing param $key")
                assertEquals("$tool hidden param $key", true, defaults.containsKey(key))
                assertEquals("$tool.$key in range", true, n in p.min..p.max)
            }
        }
    }
}
