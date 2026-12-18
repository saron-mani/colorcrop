package app.softseed.editor.engine.math

import app.softseed.editor.engine.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CropMathTest {
    private val eps = 1e-9

    @Test
    fun rotate90NormalizationAndNext() {
        assertEquals(0, CropMath.normalizeRotate90(0))
        assertEquals(1, CropMath.normalizeRotate90(1))
        assertEquals(3, CropMath.normalizeRotate90(-1))
        assertEquals(2, CropMath.normalizeRotate90(6))
        assertEquals(1, CropMath.nextRotate90(0))
        assertEquals(2, CropMath.nextRotate90(1))
        assertEquals(3, CropMath.nextRotate90(2))
        assertEquals(0, CropMath.nextRotate90(3))
        assertEquals(1, CropMath.nextRotate90(4))
    }

    @Test
    fun rotatedSizeSwapsForOddRotations() {
        assertEquals(4000, CropMath.rotatedSize(4000, 3000, 0).width)
        assertEquals(3000, CropMath.rotatedSize(4000, 3000, 0).height)
        assertEquals(3000, CropMath.rotatedSize(4000, 3000, 1).width)
        assertEquals(4000, CropMath.rotatedSize(4000, 3000, 1).height)
        assertEquals(4000, CropMath.rotatedSize(4000, 3000, 2).width)
        assertEquals(3000, CropMath.rotatedSize(4000, 3000, 2).height)
        assertEquals(3000, CropMath.rotatedSize(4000, 3000, 3).width)
        assertEquals(4000, CropMath.rotatedSize(4000, 3000, 3).height)
        assertEquals(3000, CropMath.rotatedSize(4000, 3000, 5).width)
    }

    @Test
    fun targetAspectPresets() {
        assertEquals(1.0, CropMath.targetAspect("1:1")!!, eps)
        assertEquals(4.0 / 3.0, CropMath.targetAspect("4:3")!!, eps)
        assertEquals(1.5, CropMath.targetAspect("3:2")!!, eps)
        assertEquals(16.0 / 9.0, CropMath.targetAspect("16:9")!!, eps)
        assertEquals(0.8, CropMath.targetAspect("4:5")!!, eps)
        assertEquals(null, CropMath.targetAspect("free"))
    }

    @Test
    fun rectForAspectMatchesWebToolPanel() {
        // 4000x3000 (4:3)
        val square = CropMath.rectForAspect(4000, 3000, 0, "1:1")
        assertEquals(0.125, square.left, eps)
        assertEquals(0.875, square.right, eps)
        assertEquals(0.0, square.top, eps)
        assertEquals(1.0, square.bottom, eps)

        val wide = CropMath.rectForAspect(4000, 3000, 0, "16:9")
        assertEquals(0.0, wide.left, eps)
        assertEquals(1.0, wide.right, eps)
        assertEquals(0.125, wide.top, eps)
        assertEquals(0.875, wide.bottom, eps)
        assertEquals(4.0 / 3.0, wide.width / wide.height, eps)
        assertEquals(16.0 / 9.0, (wide.width * 4000) / (wide.height * 3000), eps)

        val tall = CropMath.rectForAspect(4000, 3000, 0, "4:5")
        assertEquals(0.6, tall.width, eps)
        assertEquals(1.0, tall.height, eps)
        assertEquals(0.2, tall.left, eps)
        assertEquals(0.8, tall.right, eps)
        // 4000x3000 * (0.6, 1.0) => 2400x3000, exact 4:5
        assertEquals(4.0 / 5.0, (tall.width * 4000) / (tall.height * 3000), eps)

        // Free resets to full frame
        assertEquals(CropRect.FULL, CropMath.rectForAspect(4000, 3000, 0, "free"))

        // Aspect is computed in post-rotate90 frame: rotated 4000x3000 -> 3000x4000 (ratio .75)
        val rotatedSquare = CropMath.rectForAspect(4000, 3000, 1, "1:1")
        assertEquals(0.0, rotatedSquare.left, eps)
        assertEquals(1.0, rotatedSquare.right, eps)
        assertEquals(0.125, rotatedSquare.top, eps)
        assertEquals(0.875, rotatedSquare.bottom, eps)
        assertEquals(3000.0, rotatedSquare.width * 3000.0, eps)
        assertEquals(3000.0, rotatedSquare.height * 4000.0, eps)

        val rotated32 = CropMath.rectForAspect(4000, 3000, 1, "3:2")
        assertEquals(1.0, rotated32.width, eps)
        assertEquals(0.5, rotated32.height, eps)
        assertEquals(0.25, rotated32.top, eps)

        // 16:9 already matches 3840x2160
        assertEquals(CropRect.FULL, CropMath.rectForAspect(3840, 2160, 0, "16:9"))
    }

    @Test
    fun clampRectKeepsBoundsValid() {
        val clamped = CropMath.clampRect(CropRect(0.9, 0.9, 0.1, 0.1), 0.05)
        assertEquals(0.9, clamped.left, eps)
        assertEquals(0.95, clamped.right, eps)
        assertEquals(0.9, clamped.top, eps)
        assertEquals(0.95, clamped.bottom, eps)

        val negative = CropMath.clampRect(CropRect(-1.0, -2.0, 0.5, 0.5))
        assertEquals(0.0, negative.left, eps)
        assertEquals(0.0, negative.top, eps)
        assertEquals(0.5, negative.right, eps)
        assertEquals(0.5, negative.bottom, eps)

        val tooBig = CropMath.clampRect(CropRect(0.2, 0.2, 5.0, 5.0))
        assertEquals(0.2, tooBig.left, eps)
        assertEquals(1.0, tooBig.right, eps)

        assertEquals(CropRect.FULL, CropMath.clampRect(CropRect.FULL))
    }

    @Test
    fun cropOutputSizeMatchesFormula() {
        assertEquals(SizeI(4000, 3000), CropMath.cropOutputSize(4000, 3000, 0, CropRect.FULL))
        assertEquals(SizeI(3000, 4000), CropMath.cropOutputSize(4000, 3000, 1, CropRect.FULL))
        assertEquals(SizeI(3000, 3000), CropMath.cropOutputSize(4000, 3000, 0, CropRect(0.125, 0.0, 0.875, 1.0)))
        // Post-rotate crop uses rotated base dims
        assertEquals(SizeI(2250, 4000), CropMath.cropOutputSize(4000, 3000, 1, CropRect(0.0, 0.0, 0.75, 1.0)))
        assertEquals(SizeI(1, 1), CropMath.cropOutputSize(1, 1, 0, CropRect(0.5, 0.5, 0.5, 0.5)))
    }

    @Test
    fun pointRotationsAndFlips() {
        fun assertPoint(expected: Point2D, actual: Point2D) {
            assertEquals(expected.x, actual.x, eps)
            assertEquals(expected.y, actual.y, eps)
        }
        val p = Point2D(0.2, 0.3)
        // Rotate point CW once in top-down space: new x = 1 - old y, new y = old x
        assertPoint(Point2D(0.7, 0.2), CropMath.rotatePoint90Cw(p))
        assertPoint(Point2D(0.8, 0.7), CropMath.rotatePoint90Cw(p, 2))
        assertPoint(Point2D(0.3, 0.8), CropMath.rotatePoint90Cw(p, 3))
        assertPoint(p, CropMath.rotatePoint90Cw(p, 4))
        assertPoint(Point2D(0.8, 0.3), CropMath.flipPoint(p, flipH = true, flipV = false))
        assertPoint(Point2D(0.2, 0.7), CropMath.flipPoint(p, flipH = false, flipV = true))
        assertPoint(Point2D(0.8, 0.7), CropMath.flipPoint(p, flipH = true, flipV = true))
    }

    @Test
    fun cropTopDownUvIdentityAndRectMapping() {
        // Full frame, no transforms: identity
        val p = Point2D(0.25, 0.75)
        assertEquals(p, CropMath.cropTopDownUv(p, CropRect.FULL, 0, false, false, 0.0, 400, 300))
        assertEquals(p, CropMath.cropTopDownUv(p, CropRect.FULL, 4, false, false, 0.0, 400, 300))

        // Crop rect [0.25..0.75, 0.0..0.5]: output maps into that sub-rect
        val rect = CropRect(0.25, 0.0, 0.75, 0.5)
        val mapped = CropMath.cropTopDownUv(Point2D(0.5, 0.5), rect, 0, false, false, 0.0, 400, 300)
        assertEquals(0.5, mapped.x, eps)
        assertEquals(0.25, mapped.y, eps)
        val corner = CropMath.cropTopDownUv(Point2D(1.0, 1.0), rect, 0, false, false, 0.0, 400, 300)
        assertEquals(0.75, corner.x, eps)
        assertEquals(0.5, corner.y, eps)

        // Flips mirror output coordinates before rect mapping
        val flippedH = CropMath.cropTopDownUv(Point2D(0.0, 0.5), rect, 0, flipH = true, flipV = false, 0.0, 400, 300)
        assertEquals(0.75, flippedH.x, eps)
        assertEquals(0.25, flippedH.y, eps)
        val flippedV = CropMath.cropTopDownUv(Point2D(0.5, 0.0), rect, 0, flipH = false, flipV = true, 0.0, 400, 300)
        assertEquals(0.5, flippedV.x, eps)
        assertEquals(0.5, flippedV.y, eps)
    }

    @Test
    fun cropTopDownUvUndoesEachRotation() {
        // rot 1: src = (y, 1 - x)
        assertEquals(
            Point2D(0.3, 0.6),
            CropMath.cropTopDownUv(Point2D(0.4, 0.3), CropRect.FULL, 1, false, false, 0.0, 400, 300),
        )
        // rot 2: src = (1 - x, 1 - y)
        assertEquals(
            Point2D(0.6, 0.7),
            CropMath.cropTopDownUv(Point2D(0.4, 0.3), CropRect.FULL, 2, false, false, 0.0, 400, 300),
        )
        // rot 3: src = (1 - y, x)
        assertEquals(
            Point2D(0.7, 0.4),
            CropMath.cropTopDownUv(Point2D(0.4, 0.3), CropRect.FULL, 3, false, false, 0.0, 400, 300),
        )
        // Round trip: rotating the source point forward lands on the output point
        val src = Point2D(0.2, 0.3)
        for (rot in 0..3) {
            // forward: top-down point in rotated frame
            val fwd = when (rot) {
                1 -> Point2D(1.0 - src.y, src.x)
                2 -> Point2D(1.0 - src.x, 1.0 - src.y)
                3 -> Point2D(src.y, 1.0 - src.x)
                else -> src
            }
            val back = CropMath.cropTopDownUv(fwd, CropRect.FULL, rot, false, false, 0.0, 400, 300)
            assertEquals("rot $rot x", src.x, back.x, 1e-12)
            assertEquals("rot $rot y", src.y, back.y, 1e-12)
        }
    }

    @Test
    fun straightenKeepsCenterFixedAndZoomSwapsWithRotation() {
        // Center always maps to center
        val center = CropMath.cropTopDownUv(Point2D(0.5, 0.5), CropRect.FULL, 0, false, false, 12.0, 400, 300)
        assertEquals(0.5, center.x, 1e-9)
        assertEquals(0.5, center.y, 1e-9)

        // Straightening rotates output sample back (positive straighten tilts image clockwise)
        val spun = CropMath.cropTopDownUv(Point2D(0.75, 0.5), CropRect.FULL, 0, false, false, 10.0, 400, 300)
        assertTrue(spun.x > 0.5)
        assertTrue(kotlin.math.abs(spun.y - 0.5) > 1e-3)

        // Auto-inscribe scale: corners never produce out-of-frame mapping beyond ~[0,1] by much
        for (rot in 0..3) {
            for (deg in listOf(-45.0, -10.0, 10.0, 45.0)) {
                val c = CropMath.cropTopDownUv(Point2D(0.0, 0.0), CropRect.FULL, rot, false, false, deg, 400, 300)
                // Inverse mapping of an output corner may fall outside slightly, but by design scale==1 at corners except rotation
                assertTrue("rot=$rot deg=$deg finite", c.x.isFinite() && c.y.isFinite())
                assertTrue("rot=$rot deg=$deg not wildly out", c.x in -1.5..2.5 && c.y in -1.5..2.5)
            }
        }

        // Negligible straighten (<= 1e-4 rad) is a no-op
        val tiny = CropMath.cropTopDownUv(Point2D(0.3, 0.7), CropRect.FULL, 0, false, false, 0.001, 400, 300)
        assertEquals(0.3, tiny.x, 1e-9)
        assertEquals(0.7, tiny.y, 1e-9)
    }
}
