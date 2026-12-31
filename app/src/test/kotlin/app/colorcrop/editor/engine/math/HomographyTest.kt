package app.colorcrop.editor.engine.math

import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomographyTest {
    private fun assertMatEquals(expected: DoubleArray, actual: DoubleArray, eps: Double = 1e-8) {
        assertEquals(9, actual.size)
        for (i in 0 until 9) {
            assertEquals("h[$i]", expected[i], actual[i], eps)
        }
    }

    private fun apply(m: DoubleArray, x: Double, y: Double): Point2D =
        Homography.applyHomography(m, Point2D(x, y))

    @Test
    fun solvesIdentityAndInverseIsIdentity() {
        val h = Homography.solveHomography(Homography.UNIT_CORNERS, Homography.UNIT_CORNERS)
        assertMatEquals(Homography.IDENTITY, h, 1e-9)
        assertMatEquals(Homography.IDENTITY, Homography.invert3x3(h), 1e-9)

        val p = Point2D(0.37, 0.62)
        val q = Homography.applyHomography(h, p)
        assertEquals(p.x, q.x, 1e-12)
        assertEquals(p.y, q.y, 1e-12)
    }

    @Test
    fun solvesGeneralQuadAndApplyMapsCorners() {
        val src = Homography.UNIT_CORNERS
        val dst = listOf(
            Point2D(0.1, 0.05),
            Point2D(0.9, 0.15),
            Point2D(1.05, 0.9),
            Point2D(-0.05, 1.1),
        )
        val h = Homography.solveHomography(src, dst)
        for (i in 0 until 4) {
            val out = Homography.applyHomography(h, src[i])
            assertEquals("corner $i x", dst[i].x, out.x, 1e-9)
            assertEquals("corner $i y", dst[i].y, out.y, 1e-9)
        }

        val inv = Homography.invert3x3(h)
        for (i in 0 until 4) {
            val back = Homography.applyHomography(inv, dst[i])
            assertEquals(src[i].x, back.x, 1e-9)
            assertEquals(src[i].y, back.y, 1e-9)
        }

        // h * h^-1 ~= Identity (row-major multiply)
        val prod = DoubleArray(9)
        for (r in 0 until 3) for (c in 0 until 3) {
            var sum = 0.0
            for (k in 0 until 3) sum += h[r * 3 + k] * inv[k * 3 + c]
            prod[r * 3 + c] = sum
        }
        assertMatEquals(Homography.IDENTITY, prod, 1e-9)
    }

    @Test
    fun degeneratePointsThrow() {
        try {
            Homography.solveHomography(
                Homography.UNIT_CORNERS,
                List(4) { Point2D(0.5, 0.5) },
            )
            throw AssertionError("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("Degenerate"))
        }
        try {
            Homography.solveHomography(listOf(Point2D(0.0, 0.0)), Homography.UNIT_CORNERS)
            throw AssertionError("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("exactly 4"))
        }
    }

    @Test
    fun singularMatrixInvertFallsBackToIdentity() {
        val singular = doubleArrayOf(1.0, 2.0, 3.0, 2.0, 4.0, 6.0, 0.0, 0.0, 1.0)
        assertMatEquals(Homography.IDENTITY, Homography.invert3x3(singular), 0.0)
    }

    @Test
    fun applyGuardsTinyDenominator() {
        // w = 0 on the line y = -x + ... -> clamped to +-1e-8, finite output
        val h = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0)
        val out = Homography.applyHomography(h, Point2D(0.0, 0.0))
        assertTrue(out.x.isFinite() && out.y.isFinite())
        assertEquals(0.0, out.x, 1e-12)
    }

    @Test
    fun columnMajorConversionTransposes() {
        val m = doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0)
        val col = Homography.toColumnMajor3x3(m)
        assertEquals(listOf(1f, 4f, 7f, 2f, 5f, 8f, 3f, 6f, 9f), col.toList())
    }

    @Test
    fun defaultPerspectiveParamsGiveIdentityInverse() {
        val params = Homography.paramsFrom(
            mapOf(
                "mode" to "tilt", "tiltX" to 0.0, "tiltY" to 0.0, "rotate" to 0.0, "scale" to 0.0,
                "corners" to listOf(
                    mapOf("x" to 0.0, "y" to 0.0), mapOf("x" to 1.0, "y" to 0.0),
                    mapOf("x" to 1.0, "y" to 1.0), mapOf("x" to 0.0, "y" to 1.0),
                ),
            ),
        )
        val h = Homography.buildPerspectiveInverseHomography(params, 4.0 / 3.0)
        assertMatEquals(Homography.IDENTITY, h, 1e-7)
    }

    @Test
    fun tiltRotateAndScaleProduceNonIdentityFiniteInverses() {
        fun inv(p: Homography.PerspectiveParams, aspect: Double = 1.5): DoubleArray =
            Homography.buildPerspectiveInverseHomography(p, aspect)

        val base = Homography.PerspectiveParams(mode = "tilt")
        val tiltX = inv(base.copy(tiltX = 20.0))
        assertTrue(tiltX.indices.any { kotlin.math.abs(tiltX[it] - Homography.IDENTITY[it]) > 1e-3 })
        assertTrue(tiltX.all { it.isFinite() })

        val tiltY = inv(base.copy(tiltY = -15.0))
        assertTrue(tiltY.indices.any { kotlin.math.abs(tiltY[it] - Homography.IDENTITY[it]) > 1e-3 })

        val rotate = inv(base.copy(rotate = 15.0), aspect = 1.0)
        // 90° rotate about the center maps uv (x,y) -> (1-y, x)-ish; check center fixed and corner moved
        val c = apply(rotate, 0.5, 0.5)
        assertEquals(0.5, c.x, 1e-6)
        assertEquals(0.5, c.y, 1e-6)
        val corner = apply(rotate, 0.0, 0.0)
        assertTrue(kotlin.math.abs(corner.x - 0.5) > 0.1)
        assertTrue(kotlin.math.abs(corner.y - 0.5) > 0.1)

        val scale = inv(base.copy(scale = 50.0))
        // zoom = 2^(50/50) = 2; zoom in => source UV moves half as far from center
        val s = apply(scale, 0.75, 0.75)
        assertEquals(0.625, s.x, 1e-6)
        assertEquals(0.625, s.y, 1e-6)

        val scaleOut = inv(base.copy(scale = -50.0))
        // zoom = 2^(-50/50) = 0.5; inverse zooms out by 2x around center: 0.5 + (0.75-0.5)/0.5 = 1.0
        val so = apply(scaleOut, 0.75, 0.75)
        assertEquals(1.0, so.x, 1e-6)
        assertEquals(1.0, so.y, 1e-6)

        val combined = inv(base.copy(tiltX = 12.0, tiltY = -8.0, rotate = 5.0, scale = 10.0))
        assertTrue(combined.all { it.isFinite() })
        assertTrue(combined.indices.any { kotlin.math.abs(combined[it] - Homography.IDENTITY[it]) > 1e-2 })
    }

    @Test
    fun freeModeInvertsUserCorners() {
        val corners = listOf(
            Point2D(0.1, 0.05),
            Point2D(0.9, 0.1),
            Point2D(0.95, 0.9),
            Point2D(0.05, 0.95),
        )
        // Corners equal to the unit corners => identity mapping
        val identityFree = Homography.buildPerspectiveInverseHomography(
            Homography.PerspectiveParams(mode = "free", corners = Homography.UNIT_CORNERS),
            1.0,
        )
        assertMatEquals(Homography.IDENTITY, identityFree, 1e-9)

        // Free mode moves the image: applying inverse to a user corner returns the unit corner
        val params = Homography.paramsFrom(
            mapOf(
                "mode" to "free",
                "corners" to corners.map { mapOf("x" to it.x, "y" to it.y) },
            ),
        )
        assertEquals("free", params.mode)
        assertEquals(corners, params.corners)
        val inv = Homography.buildPerspectiveInverseHomography(params, 1.0)
        for (i in 0 until 4) {
            val back = apply(inv, corners[i].x, corners[i].y)
            assertEquals("corner $i x", Homography.UNIT_CORNERS[i].x, back.x, 1e-8)
            assertEquals("corner $i y", Homography.UNIT_CORNERS[i].y, back.y, 1e-8)
        }
    }

    @Test
    fun paramsFromSuppliesDefaultsAndIgnoresBadCorners() {
        val defaults = Homography.paramsFrom(emptyMap())
        assertEquals("tilt", defaults.mode)
        assertEquals(Homography.UNIT_CORNERS, defaults.corners)
        assertEquals(0.0, defaults.tiltX, 0.0)

        val badCorners: JsonMap = mapOf("corners" to listOf(mapOf("x" to 0.1, "y" to 0.2)))
        assertEquals(Homography.UNIT_CORNERS, Homography.paramsFrom(badCorners).corners)
    }
}
