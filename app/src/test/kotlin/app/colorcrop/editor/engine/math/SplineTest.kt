package app.colorcrop.editor.engine.math

import app.colorcrop.editor.engine.model.CurvePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SplineTest {
    @Test
    fun normalizeClampsSortsDedupesAndHandlesSinglePoint() {
        val raw = listOf(
            CurvePoint(1.2, 0.95),
            CurvePoint(-0.2, 0.05),
            CurvePoint(0.5, 0.7),
            CurvePoint(0.50004, 0.75), // within 1e-4 => replaces previous
            CurvePoint(0.50003, 0.76), // replaces again
        )
        val norm = Spline.normalize(raw)
        assertEquals(3, norm.size)
        assertEquals(CurvePoint(0.0, 0.05), norm[0])
        // Reference dedupe keeps the last point within each 1e-4 x-cluster
        assertEquals(CurvePoint(0.50004, 0.75), norm[1])
        assertEquals(CurvePoint(1.0, 0.95), norm[2])

        val single = Spline.normalize(listOf(CurvePoint(0.3, 0.8)))
        assertEquals(listOf(CurvePoint(0.0, 0.8), CurvePoint(1.0, 0.8)), single)

        assertEquals(
            listOf(CurvePoint(0.0, 0.0), CurvePoint(1.0, 1.0)),
            Spline.normalize(emptyList()),
        )
    }

    @Test
    fun identityAndLinearInterpolation() {
        val fn = Spline.createMonotoneSpline(listOf(CurvePoint(0.0, 0.0), CurvePoint(1.0, 1.0)))
        for (i in 0..10) {
            val x = i / 10.0
            assertEquals(x, fn(x), 1e-9)
        }
        assertEquals(0.0, fn(-5.0), 1e-9)
        assertEquals(1.0, fn(5.0), 1e-9)
    }

    @Test
    fun passesThroughControlPointsAndIsMonotone() {
        val pts = listOf(
            CurvePoint(0.0, 0.0),
            CurvePoint(0.25, 0.2),
            CurvePoint(0.75, 0.8),
            CurvePoint(1.0, 1.0),
        )
        val fn = Spline.createMonotoneSpline(pts)
        for (p in pts) assertEquals("control (${p.x},${p.y})", p.y, fn(p.x), 1e-9)

        var prev = fn(0.0)
        for (i in 1..500) {
            val cur = fn(i / 500.0)
            assertTrue("monotone increase at $i: $prev -> $cur", cur >= prev - 1e-9)
            assertTrue(cur in 0.0..1.0)
            prev = cur
        }
        // S-curve shape between knots: below diagonal at 0.4, above at 0.6
        assertTrue(fn(0.4) < 0.4)
        assertTrue(fn(0.6) > 0.6)
        assertEquals(0.2, fn(0.25), 1e-9)
        assertEquals(0.8, fn(0.75), 1e-9)
    }

    @Test
    fun nonMonotonePointsAreClampedAndDoNotOvershoot() {
        val pts = listOf(
            CurvePoint(0.0, 0.3),
            CurvePoint(0.3, 0.9),
            CurvePoint(0.6, 0.2),
            CurvePoint(1.0, 0.7),
        )
        val fn = Spline.createMonotoneSpline(pts)
        for (i in 0..200) {
            val v = fn(i / 200.0)
            assertTrue("value $v clamped [0,1]", v in 0.0..1.0)
        }
        assertEquals(0.9, fn(0.3), 1e-9)
        assertEquals(0.2, fn(0.6), 1e-9)
        // Flat segment gets zero tangents (no overshoot around extrema)
        assertEquals(0.9, fn(0.3 + 1e-4), 1e-3)
        assertTrue(abs(fn(0.31) - 0.9) < 0.02)
    }

    @Test
    fun zeroSlopeSegmentIsFlat() {
        val fn = Spline.createMonotoneSpline(
            listOf(CurvePoint(0.0, 0.0), CurvePoint(0.2, 0.5), CurvePoint(0.8, 0.5), CurvePoint(1.0, 1.0)),
        )
        for (i in 0..10) {
            assertEquals(0.5, fn(0.2 + 0.6 * i / 10.0), 1e-9)
        }
    }

    @Test
    fun combinedLutComposesChannelOverMaster() {
        // Master raises midtones, R channel leaves identity, G inverts-ish (clamped monotone), B reduces
        val rgb = listOf(CurvePoint(0.0, 0.0), CurvePoint(0.5, 0.7), CurvePoint(1.0, 1.0))
        val identity = listOf(CurvePoint(0.0, 0.0), CurvePoint(1.0, 1.0))
        val r = listOf(CurvePoint(0.0, 0.0), CurvePoint(0.5, 0.8), CurvePoint(1.0, 1.0))
        val b = listOf(CurvePoint(0.0, 0.0), CurvePoint(0.5, 0.25), CurvePoint(1.0, 1.0))
        val lut = Spline.buildCombinedCurveLutRgba8(rgb, r, identity, b)
        assertEquals(1024, lut.size)

        fun rgbAt(x: Int): Triple<Int, Int, Int> = Triple(
            lut[x * 4].toInt() and 0xFF,
            lut[x * 4 + 1].toInt() and 0xFF,
            lut[x * 4 + 2].toInt() and 0xFF,
        )
        // Endpoints
        assertEquals(Triple(0, 0, 0), rgbAt(0))
        assertEquals(Triple(255, 255, 255), rgbAt(255))

        // At x=128 master(0.502) ~ 0.703, then r(.703) ~ 0.92, g(.703) = .703, b(.703) ~ 0.566
        val mid = rgbAt(128)
        val m = Spline.createMonotoneSpline(rgb)(128 / 255.0)
        assertEquals(
            (Spline.createMonotoneSpline(r)(m) * 255).toInt().toDouble(),
            mid.first.toDouble(),
            1.0,
        )
        assertEquals((m * 255).toInt().toDouble(), mid.second.toDouble(), 1.0)
        assertEquals(
            (Spline.createMonotoneSpline(b)(m) * 255).toInt().toDouble(),
            mid.third.toDouble(),
            1.0,
        )
        assertTrue("red emphasized over green at midtone", mid.first > mid.second)
        assertTrue("blue suppressed under green at midtone", mid.third < mid.second)
    }

    @Test
    fun combinedLutAlphaIsOpaqueAndHandlesUnsortedInput() {
        val pts = listOf(CurvePoint(1.0, 1.0), CurvePoint(0.0, 0.0), CurvePoint(0.5, 0.6))
        val lut = Spline.buildCombinedCurveLutRgba8(pts, pts, pts, pts)
        for (i in 0 until 256) assertEquals(255, lut[i * 4 + 3].toInt() and 0xFF)
        // Monotone increasing overall
        for (i in 1 until 256) {
            assertTrue((lut[i * 4].toInt() and 0xFF) >= (lut[(i - 1) * 4].toInt() and 0xFF))
        }
        assertFalse(lut.all { it == 0.toByte() })
    }
}
