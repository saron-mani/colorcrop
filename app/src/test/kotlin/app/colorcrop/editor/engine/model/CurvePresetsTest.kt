package app.colorcrop.editor.engine.model

import app.colorcrop.editor.engine.math.Spline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CurvePresetsTest {
    private val identity = listOf(CurvePoint(0.0, 0.0), CurvePoint(1.0, 1.0))

    @Test
    fun sevenCanonicalPresetsInExactOrder() {
        assertEquals(
            listOf("Linear", "Medium S", "Strong S", "Matte Fade", "Warm Film", "Cool Shadow", "Cross Process"),
            CurvePresets.all.map { it.name },
        )
        assertEquals(CanonicalSpecs.CURVE_PRESET_COUNT, CurvePresets.all.size)

        // Linear is identity on all four channels
        val linear = CurvePresets.all[0]
        assertEquals(identity, linear.rgb)
        assertEquals(identity, linear.r)
        assertEquals(identity, linear.g)
        assertEquals(identity, linear.b)

        // Preset coordinates match web/src/ui/CurvesEditor.tsx exactly
        assertEquals(
            listOf(
                CurvePoint(0.0, 0.0), CurvePoint(0.25, 0.2),
                CurvePoint(0.75, 0.8), CurvePoint(1.0, 1.0),
            ),
            CurvePresets.all[1].rgb,
        )
        assertEquals(
            listOf(
                CurvePoint(0.0, 0.0), CurvePoint(0.22, 0.14),
                CurvePoint(0.78, 0.86), CurvePoint(1.0, 1.0),
            ),
            CurvePresets.all[2].rgb,
        )
        assertEquals(
            listOf(
                CurvePoint(0.0, 0.11), CurvePoint(0.25, 0.24),
                CurvePoint(0.75, 0.78), CurvePoint(1.0, 0.94),
            ),
            CurvePresets.all[3].rgb,
        )

        val warm = CurvePresets.all[4]
        assertEquals(
            listOf(CurvePoint(0.0, 0.04), CurvePoint(0.5, 0.52), CurvePoint(1.0, 0.97)),
            warm.rgb,
        )
        assertEquals(
            listOf(CurvePoint(0.0, 0.0), CurvePoint(0.5, 0.54), CurvePoint(1.0, 1.0)),
            warm.r,
        )
        assertEquals(identity, warm.g)
        assertEquals(
            listOf(CurvePoint(0.0, 0.04), CurvePoint(0.5, 0.45), CurvePoint(1.0, 0.92)),
            warm.b,
        )

        val cool = CurvePresets.all[5]
        assertEquals(listOf(CurvePoint(0.0, 0.02), CurvePoint(1.0, 1.0)), cool.rgb)
        assertEquals(
            listOf(CurvePoint(0.0, 0.0), CurvePoint(0.35, 0.31), CurvePoint(1.0, 1.0)),
            cool.r,
        )
        assertEquals(identity, cool.g)
        assertEquals(
            listOf(CurvePoint(0.0, 0.06), CurvePoint(0.35, 0.4), CurvePoint(1.0, 0.98)),
            cool.b,
        )

        val cross = CurvePresets.all[6]
        assertEquals(
            listOf(
                CurvePoint(0.0, 0.0), CurvePoint(0.3, 0.24),
                CurvePoint(0.7, 0.78), CurvePoint(1.0, 1.0),
            ),
            cross.rgb,
        )
        assertEquals(
            listOf(CurvePoint(0.0, 0.0), CurvePoint(0.5, 0.56), CurvePoint(1.0, 1.0)),
            cross.r,
        )
        assertEquals(
            listOf(CurvePoint(0.0, 0.03), CurvePoint(0.5, 0.5), CurvePoint(1.0, 0.96)),
            cross.g,
        )
        assertEquals(
            listOf(CurvePoint(0.0, 0.08), CurvePoint(0.5, 0.44), CurvePoint(1.0, 0.88)),
            cross.b,
        )
    }

    @Test
    fun applyToParamsRewritesAllFourPointArrays() {
        val catalog = TestFixtures.catalog()
        val curves = catalog.requireTool("curves")
        val base = curves.createDefaultParams()

        val patched = CurvePresets.applyToParams(base, 4)
        assertEquals(4.0, patched.num("preset"), 0.0)
        assertEquals("rgb", patched.str("channel"))
        val rgb = CurvePresets.parseCurvePoints(patched["rgbPoints"])
        assertEquals(CurvePresets.all[4].rgb, rgb)
        assertEquals(CurvePresets.all[4].r, CurvePresets.parseCurvePoints(patched["rPoints"]))
        assertEquals(CurvePresets.all[4].g, CurvePresets.parseCurvePoints(patched["gPoints"]))
        assertEquals(CurvePresets.all[4].b, CurvePresets.parseCurvePoints(patched["bPoints"]))
        // Base params untouched
        assertEquals(CurvePresets.all[0].rgb, CurvePresets.parseCurvePoints(base["rgbPoints"]))

        // Out-of-range clamps to the last preset
        assertEquals(6.0, CurvePresets.applyToParams(base, 99).num("preset"), 0.0)
        assertEquals(0.0, CurvePresets.applyToParams(base, -3).num("preset"), 0.0)
    }

    @Test
    fun buildLutIs256RgbaEntries() {
        val lut = CurvePresets.buildLutRgba8(TestFixtures.catalog().createDefaultParams("curves"))
        assertEquals(256 * 4, lut.size)
        // Identity LUT: byte i maps to i in R, G, B; alpha 255
        for (i in 0 until 256) {
            assertEquals("r[$i]", i, lut[i * 4].toInt() and 0xFF)
            assertEquals("g[$i]", i, lut[i * 4 + 1].toInt() and 0xFF)
            assertEquals("b[$i]", i, lut[i * 4 + 2].toInt() and 0xFF)
            assertEquals(255, lut[i * 4 + 3].toInt() and 0xFF)
        }
    }

    @Test
    fun presetLutsDifferFromEachOther() {
        val catalog = TestFixtures.catalog()
        val base = catalog.createDefaultParams("curves")
        val luts = (0..6).map { idx ->
            val p = CurvePresets.applyToParams(base, idx)
            CurvePresets.buildLutRgba8(p)
        }
        // Linear (0) and every other preset must differ at some input level
        for (idx in 1..6) {
            assertNotEquals("preset $idx must alter pixels vs linear", luts[0].toList(), luts[idx].toList())
        }
        // Matte Fade lifts blacks (y(0) = 0.11) and compresses whites (y(1) = 0.94)
        assertEquals((0.11 * 255).toInt().toDouble(), (luts[3][0].toInt() and 0xFF).toDouble(), 1.0)
        assertEquals((0.94 * 255).toInt().toDouble(), (luts[3][255 * 4].toInt() and 0xFF).toDouble(), 1.0)
        // Medium S darkens lower-mids and brightens upper-mids
        assertTrue((luts[1][64 * 4].toInt() and 0xFF) < 64)
        assertTrue((luts[1][192 * 4].toInt() and 0xFF) > 192)
    }

    @Test
    fun buildsFloatLutForCurveEditorWithIdentityFallback() {
        val lut = Spline.buildCurveLutFloat(identity, 64)
        assertEquals(64, lut.size)
        for (i in 0 until 64) {
            assertEquals(i / 63.0, lut[i].toDouble(), 1e-6)
        }
        val flat = Spline.buildCurveLutFloat(emptyList(), 16)
        assertEquals(16, flat.size)
        assertEquals(0.0, flat[0].toDouble(), 0.0)
        assertEquals(1.0, flat[15].toDouble(), 0.0)
        assertTrue(abs(lut[10] - 10.0 / 63.0) < 1e-5)
    }
}
