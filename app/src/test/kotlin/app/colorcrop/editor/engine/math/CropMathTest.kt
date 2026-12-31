package app.colorcrop.editor.engine.math

import app.colorcrop.editor.engine.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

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

    @Test
    fun straighten_rectAwareInscribeAndDirection() {
        val rect = CropRect(0.2, 0.15, 0.8, 0.85)
        // The centre of the crop output maps to the centre of the crop rect and
        // is a fixed point of the straighten rotation.
        val center = Point2D((rect.left + rect.right) / 2.0, (rect.top + rect.bottom) / 2.0)
        assertEquals(center, CropMath.cropTopDownUv(Point2D(0.5, 0.5), rect, 0, false, false, 0.0, 400, 300))
        val mapped = CropMath.cropTopDownUv(Point2D(0.5, 0.5), rect, 0, false, false, 17.0, 400, 300)
        assertEquals(center.x, mapped.x, 1e-9)
        assertEquals(center.y, mapped.y, 1e-9)

        // Positive angle maps an output point right of the centre to a sample
        // above it, so source content that was above appears on the right: the
        // image is rotated clockwise on screen. Negative is the mirror.
        val right = Point2D(0.6, 0.5)
        val pos = CropMath.cropTopDownUv(right, rect, 0, false, false, 12.0, 400, 300)
        val neg = CropMath.cropTopDownUv(right, rect, 0, false, false, -12.0, 400, 300)
        assertTrue("positive straighten samples above", pos.y < center.y - 1e-4)
        assertTrue("negative straighten samples below", neg.y > center.y + 1e-4)
        assertEquals(center.y - (pos.y - center.y), neg.y, 1e-9)

        // Rect-aware auto-inscribe: every corner of the crop output stays inside
        // the source frame (no black corners) for all rotations, flips and
        // angles, including non-centred and non-Free rects.
        val rects = listOf(
            CropRect.FULL,
            rect,
            CropRect(0.0, 0.0, 0.6, 0.5),
            CropRect(0.4, 0.5, 1.0, 1.0),
            CropRect(0.0, 0.125, 1.0, 0.875),
        )
        val angles = listOf(-45.0, -22.5, -0.5, 0.5, 22.5, 45.0)
        for (r in rects) for (rot in 0..3) for (fh in listOf(false, true)) for (fv in listOf(false, true)) for (deg in angles) {
            for (corner in listOf(
                Point2D(0.0, 0.0), Point2D(1.0, 0.0), Point2D(0.0, 1.0), Point2D(1.0, 1.0),
                Point2D(0.5, 0.5),
            )) {
                val uv = CropMath.cropTopDownUv(corner, r, rot, fh, fv, deg, 400, 300)
                val msg = "rect=$r rot=$rot fh=$fh fv=$fv deg=$deg corner=$corner -> $uv"
                assertTrue("$msg finite", uv.x.isFinite() && uv.y.isFinite())
                assertTrue("$msg in frame", uv.x >= -1e-9 && uv.x <= 1.0 + 1e-9 && uv.y >= -1e-9 && uv.y <= 1.0 + 1e-9)
            }
        }

        // A single mirror reverses the visible rotation direction, so the
        // angle is negated for flipH XOR flipV: on a full-frame crop the
        // flipped sample map is the horizontal mirror of the unflipped one
        // with the same positive angle (clockwise in both cases). With both
        // flips the unflipped map is unchanged.
        for (uv in listOf(Point2D(0.2, 0.3), Point2D(0.8, 0.7), Point2D(0.65, 0.4))) {
            val plain = CropMath.cropTopDownUv(uv, CropRect.FULL, 0, false, false, 12.0, 400, 300)
            val flipH = CropMath.cropTopDownUv(uv, CropRect.FULL, 0, true, false, 12.0, 400, 300)
            assertEquals("flipH mirror x $uv", 1.0 - plain.x, flipH.x, 1e-9)
            assertEquals("flipH mirror y $uv", plain.y, flipH.y, 1e-9)
            val flipV = CropMath.cropTopDownUv(uv, CropRect.FULL, 0, false, true, 12.0, 400, 300)
            assertEquals("flipV mirror x $uv", plain.x, flipV.x, 1e-9)
            assertEquals("flipV mirror y $uv", 1.0 - plain.y, flipV.y, 1e-9)
            // Both flips: the angle sign stays positive and both axes mirror
            // (an 180° output rotation), so the map is (1 - x, 1 - y).
            val both = CropMath.cropTopDownUv(uv, CropRect.FULL, 0, true, true, 12.0, 400, 300)
            assertEquals("both x $uv", 1.0 - plain.x, both.x, 1e-9)
            assertEquals("both y $uv", 1.0 - plain.y, both.y, 1e-9)
        }
        // Positive straighten keeps the same clockwise sense after a single
        // flip: a flipped output point right of centre still samples above it.
        val flipRight = CropMath.cropTopDownUv(Point2D(0.75, 0.5), CropRect.FULL, 0, true, false, 10.0, 400, 300)
        assertTrue("flipped positive straighten samples above", flipRight.y < 0.5 - 1e-4)

        // Full-frame crop preview maps over the whole [0,1] frame and inscribes
        // the full frame, independent of the stored crop rect (so a tiny or
        // offset stored rect cannot cause runaway zoom).
        val preview = CropMath.cropTopDownUv(Point2D(0.3, 0.6), rect, 1, false, false, 9.0, 400, 300, fullFrame = true)
        val full = CropMath.cropTopDownUv(Point2D(0.3, 0.6), CropRect.FULL, 1, false, false, 9.0, 400, 300)
        assertEquals(full.x, preview.x, 1e-9)
        assertEquals(full.y, preview.y, 1e-9)
        assertEquals(
            CropMath.straightenInscribeScale(9.0, CropRect.FULL, 400, 300, 1),
            CropMath.straightenInscribeScale(9.0, CropRect(0.0, 0.0, 0.05, 0.05), 400, 300, 1, fullFrame = true),
            1e-9,
        )

        // Output rect aspect helper.
        assertEquals(4.0 / 3.0, CropMath.cropRectAspect(4000, 3000, 0, CropRect.FULL), 1e-9)
        assertEquals(1.0, CropMath.cropRectAspect(4000, 3000, 0, CropRect(0.125, 0.0, 0.875, 1.0)), 1e-9)
        assertEquals(0.75, CropMath.cropRectAspect(4000, 3000, 1, CropRect.FULL), 1e-9)
    }

    @Test
    fun straightenInscribeScale_exactFullFrameValuesAndSingularityFree() {
        // Full-frame 4:3: 1.0 at 0°, ~1.31 at 15°, ~1.65 at 45°.
        assertEquals(1.0, CropMath.straightenInscribeScale(0.0, CropRect.FULL, 4000, 3000), 1e-12)
        assertEquals(1.31, CropMath.straightenInscribeScale(15.0, CropRect.FULL, 4000, 3000), 0.01)
        assertEquals(1.65, CropMath.straightenInscribeScale(45.0, CropRect.FULL, 4000, 3000), 0.01)
        // Full-frame 16:9 must stay bounded at 45°.
        val wide45 = CropMath.straightenInscribeScale(45.0, CropRect.FULL, 1600, 900)
        assertTrue("16:9 45° scale $wide45 <= 2.5", wide45 <= 2.5)

        // Angles are clamped to ±45° and symmetric in sign.
        for ((w, h) in listOf(1000 to 1000, 4000 to 3000, 3000 to 4000, 1600 to 900, 900 to 1600)) {
            for (rect in listOf(CropRect.FULL, CropRect(0.1, 0.1, 0.7, 0.7), CropRect(0.05, 0.2, 0.55, 0.8))) {
                val pos45 = CropMath.straightenInscribeScale(45.0, rect, w, h)
                assertEquals("negative symmetry", pos45, CropMath.straightenInscribeScale(-45.0, rect, w, h), 1e-12)
                assertEquals("clamp above", pos45, CropMath.straightenInscribeScale(90.0, rect, w, h), 1e-12)
                assertEquals("clamp below", pos45, CropMath.straightenInscribeScale(-90.0, rect, w, h), 1e-12)
                assertTrue("finite", pos45.isFinite() && pos45 >= 1.0 && pos45 <= 2.5)
            }
        }

        // Tiny/degenerate crop rects must never blow up the scale or divide by zero.
        for (rect in listOf(
            CropRect(0.5, 0.5, 0.5001, 0.5001),
            CropRect(0.0, 0.0, 0.05, 0.05),
            CropRect(0.95, 0.95, 1.0, 1.0),
            CropRect(0.5, 0.5, 0.5, 0.5),
        )) {
            for (deg in -45..45 step 5) {
                val s = CropMath.straightenInscribeScale(deg.toDouble(), rect, 4000, 3000)
                assertTrue("rect=$rect deg=$deg finite=$s", s.isFinite())
                assertTrue("rect=$rect deg=$deg bounded=$s", s >= 1.0 && s <= 2.5)
                val uv = CropMath.cropTopDownUv(
                    Point2D(0.0, 0.0), rect, 0, false, false, deg.toDouble(), 4000, 3000,
                )
                assertTrue("tiny rect corner $uv", uv.x.isFinite() && uv.y.isFinite())
                assertTrue("tiny rect in frame $uv", uv.x in -1e-9..1.0 + 1e-9 && uv.y in -1e-9..1.0 + 1e-9)
            }
        }
    }

    @Test
    fun straightenInscribeScale_allAspectsAnglesAndRects_monotonicAndCornerSafe() {
        val aspects = listOf(
            "1:1" to (1000 to 1000),
            "4:3" to (4000 to 3000),
            "3:4" to (3000 to 4000),
            "16:9" to (1600 to 900),
            "9:16" to (900 to 1600),
        )
        val rects = listOf(
            "full" to CropRect.FULL,
            "offsetD" to CropRect(0.1, 0.1, 0.7, 0.7),
            "offsetF" to CropRect(0.15, 0.15, 0.75, 0.65),
            "offsetH" to CropRect(0.1, 0.15, 0.6, 0.75),
        )
        val corners = listOf(
            Point2D(0.0, 0.0), Point2D(1.0, 0.0), Point2D(0.0, 1.0), Point2D(1.0, 1.0),
        )
        for ((aspectName, dims) in aspects) {
            val (w, h) = dims
            for ((rectName, rect) in rects) {
                var prevScale = 0.0
                for (degAbs in 0..45 step 5) {
                    val deg = degAbs.toDouble()
                    val scalePos = CropMath.straightenInscribeScale(deg, rect, w, h)
                    val scaleNeg = CropMath.straightenInscribeScale(-deg, rect, w, h)
                    val msg = "aspect=$aspectName rect=$rectName deg=$deg"
                    assertTrue("$msg scalePos finite/bounded=$scalePos", scalePos.isFinite() && scalePos >= 1.0 && scalePos <= 2.5)
                    assertTrue("$msg scaleNeg finite/bounded=$scaleNeg", scaleNeg.isFinite() && scaleNeg >= 1.0 && scaleNeg <= 2.5)
                    assertEquals("$msg symmetric", scalePos, scaleNeg, 1e-12)
                    if (degAbs == 0) {
                        assertEquals("$msg identity at 0°", 1.0, scalePos, 1e-12)
                    } else {
                        assertTrue("$msg monotonic in |angle| ($prevScale -> $scalePos)", scalePos >= prevScale - 1e-12)
                    }
                    prevScale = scalePos
                    for (degSigned in listOf(-deg, deg)) {
                        for (rot in 0..3) {
                            for (flipH in listOf(false, true)) for (flipV in listOf(false, true)) {
                                for (corner in corners) {
                                    val uv = CropMath.cropTopDownUv(
                                        corner, rect, rot, flipH, flipV, degSigned, w, h,
                                    )
                                    val m = "$aspectName $rectName rot=$rot fh=$flipH fv=$flipV deg=$degSigned corner=$corner -> $uv"
                                    assertTrue("$m finite", uv.x.isFinite() && uv.y.isFinite())
                                    assertTrue("$m inside source frame", uv.x >= -1e-9 && uv.x <= 1.0 + 1e-9 &&
                                        uv.y >= -1e-9 && uv.y <= 1.0 + 1e-9)
                                }
                            }
                        }
                        // Full-frame preview maps the whole frame and must also
                        // keep all four frame corners inside the source.
                        for (corner in corners) {
                            val uv = CropMath.cropTopDownUv(
                                corner, rect, 0, false, false, degSigned, w, h, fullFrame = true,
                            )
                            val m = "$aspectName fullFrame $rectName deg=$degSigned corner=$corner -> $uv"
                            assertTrue("$m finite", uv.x.isFinite() && uv.y.isFinite())
                            assertTrue("$m inside source frame", uv.x >= -1e-9 && uv.x <= 1.0 + 1e-9 &&
                                uv.y >= -1e-9 && uv.y <= 1.0 + 1e-9)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun allAspectPresetsCoverElevenLabels() {
        assertEquals(
            listOf("free", "original", "1:1", "4:3", "3:4", "3:2", "2:3", "16:9", "9:16", "4:5", "5:4"),
            app.colorcrop.editor.engine.model.CanonicalSpecs.CROP_ASPECTS,
        )
        assertEquals(3.0 / 4.0, CropMath.targetAspect("3:4")!!, eps)
        assertEquals(2.0 / 3.0, CropMath.targetAspect("2:3")!!, eps)
        assertEquals(9.0 / 16.0, CropMath.targetAspect("9:16")!!, eps)
        assertEquals(5.0 / 4.0, CropMath.targetAspect("5:4")!!, eps)
        assertEquals(null, CropMath.targetAspect("original"))
        assertEquals(null, CropMath.targetAspect("bogus"))
    }

    @Test
    fun rectForAspectMatchesPhysicalRatioForAllPresetsAndRotations() {
        val aspects = app.colorcrop.editor.engine.model.CanonicalSpecs.CROP_ASPECTS
        for ((srcW, srcH) in listOf(4000 to 3000, 3000 to 4000, 1080 to 2400)) {
            for (rot in 0..3) {
                val base = CropMath.rotatedSize(srcW, srcH, rot)
                val frameRatio = base.width.toDouble() / base.height.toDouble()
                for (aspect in aspects) {
                    val rect = CropMath.rectForAspect(srcW, srcH, rot, aspect)
                    val msg = "aspect=$aspect src=${srcW}x$srcH rot=$rot"
                    assertTrue("$msg bounds", rect.left >= -eps && rect.top >= -eps &&
                        rect.right <= 1.0 + eps && rect.bottom <= 1.0 + eps)
                    assertTrue("$msg ordered", rect.left <= rect.right && rect.top <= rect.bottom)
                    assertEquals("$msg centerX", 0.5, (rect.left + rect.right) / 2.0, 1e-9)
                    assertEquals("$msg centerY", 0.5, (rect.top + rect.bottom) / 2.0, 1e-9)
                    if (aspect == "free" || aspect == "original") {
                        assertEquals(CropRect.FULL, rect)
                    }
                    val expectedRatio = if (aspect == "free" || aspect == "original") {
                        frameRatio
                    } else {
                        CropMath.targetAspect(aspect)!!
                    }
                    val physical = (rect.width * base.width) / (rect.height * base.height)
                    assertEquals("$msg ratio", expectedRatio, physical, 1e-9)

                    // Export geometry agrees with CropMath's own output size formula.
                    val layer = app.colorcrop.editor.engine.model.EditLayer(
                        id = "crop",
                        tool = "crop",
                        params = linkedMapOf(
                            "left" to rect.left,
                            "top" to rect.top,
                            "right" to rect.right,
                            "bottom" to rect.bottom,
                            "rotate90" to rot.toDouble(),
                        ),
                    )
                    val stackDims = app.colorcrop.editor.engine.gpu.StackGeometry
                        .computeOutputDimensions(srcW, srcH, listOf(layer))
                    assertEquals(
                        "$msg output size",
                        CropMath.cropOutputSize(srcW, srcH, rot, rect),
                        stackDims,
                    )
                }
            }
        }
    }

    @Test
    fun lockedAspectAndSwapAspect() {
        assertEquals(null, CropMath.lockedAspect("free", 4000, 3000, 0))
        assertEquals(4.0 / 3.0, CropMath.lockedAspect("original", 4000, 3000, 0)!!, eps)
        assertEquals(3.0 / 4.0, CropMath.lockedAspect("original", 4000, 3000, 1)!!, eps)
        assertEquals(16.0 / 9.0, CropMath.lockedAspect("16:9", 4000, 3000, 1)!!, eps)
        assertEquals(9.0 / 16.0, CropMath.lockedAspect("9:16", 4000, 3000, 0)!!, eps)

        assertEquals("3:4", CropMath.swapAspect("4:3"))
        assertEquals("4:3", CropMath.swapAspect("3:4"))
        assertEquals("2:3", CropMath.swapAspect("3:2"))
        assertEquals("3:2", CropMath.swapAspect("2:3"))
        assertEquals("9:16", CropMath.swapAspect("16:9"))
        assertEquals("16:9", CropMath.swapAspect("9:16"))
        assertEquals("5:4", CropMath.swapAspect("4:5"))
        assertEquals("4:5", CropMath.swapAspect("5:4"))
        assertEquals("1:1", CropMath.swapAspect("1:1"))
        assertEquals("free", CropMath.swapAspect("free"))
        assertEquals("original", CropMath.swapAspect("original"))
    }

    @Test
    fun panRectClampsInsideFrameAndPreservesSize() {
        val start = CropRect(0.2, 0.3, 0.5, 0.5)
        val moved = CropMath.panRect(start, 0.4, 0.2)
        assertEquals(0.6, moved.left, eps)
        assertEquals(0.5, moved.top, eps)
        assertEquals(0.9, moved.right, eps)
        assertEquals(0.7, moved.bottom, eps)
        assertEquals(start.width, moved.width, eps)
        assertEquals(start.height, moved.height, eps)

        val clampedRight = CropMath.panRect(start, 5.0, 5.0)
        assertEquals(0.7, clampedRight.left, eps)
        assertEquals(0.8, clampedRight.top, eps)
        assertEquals(1.0, clampedRight.right, eps)
        assertEquals(1.0, clampedRight.bottom, eps)

        val clampedLeft = CropMath.panRect(start, -5.0, -5.0)
        assertEquals(0.0, clampedLeft.left, eps)
        assertEquals(0.0, clampedLeft.top, eps)
        assertEquals(0.3, clampedLeft.right, eps)
        assertEquals(0.2, clampedLeft.bottom, eps)
    }

    @Test
    fun hitTestUses40dpZonesWithCornerPriority() {
        assertEquals(40f, CropMath.HANDLE_HIT_DP, 0f)
        val rect = CropRect(0.2, 0.2, 0.8, 0.8)
        val w = 1000f
        val h = 800f
        val hit = CropMath.HANDLE_HIT_DP * 0.5f
        assertEquals(CropHandle.MOVE, CropMath.hitTest(rect, 500f, 400f, w, h, hit))
        assertEquals(CropHandle.TOP_LEFT, CropMath.hitTest(rect, 215f, 175f, w, h, hit))
        assertEquals(CropHandle.TOP_LEFT, CropMath.hitTest(rect, 181f, 141f, w, h, hit))
        assertEquals(CropHandle.TOP_RIGHT, CropMath.hitTest(rect, 819f, 141f, w, h, hit))
        assertEquals(CropHandle.BOTTOM_LEFT, CropMath.hitTest(rect, 181f, 659f, w, h, hit))
        assertEquals(CropHandle.BOTTOM_RIGHT, CropMath.hitTest(rect, 819f, 659f, w, h, hit))
        assertEquals(CropHandle.TOP, CropMath.hitTest(rect, 500f, 175f, w, h, hit))
        assertEquals(CropHandle.BOTTOM, CropMath.hitTest(rect, 500f, 625f, w, h, hit))
        assertEquals(CropHandle.LEFT, CropMath.hitTest(rect, 215f, 400f, w, h, hit))
        assertEquals(CropHandle.RIGHT, CropMath.hitTest(rect, 785f, 400f, w, h, hit))
        // Corner wins over adjacent edge.
        assertEquals(CropHandle.TOP_LEFT, CropMath.hitTest(rect, 205f, 165f, w, h, hit))
        // Scrim outside the frame is inert.
        assertEquals(CropHandle.NONE, CropMath.hitTest(rect, 80f, 80f, w, h, hit))
    }

    @Test
    fun resizeRectFreeHandlesAndClamping() {
        val start = CropRect(0.2, 0.2, 0.6, 0.6)
        val br = CropMath.resizeRect(start, CropHandle.BOTTOM_RIGHT, 0.1, 0.2, null, 1.0)
        assertEquals(CropRect(0.2, 0.2, 0.7, 0.8), br)

        val tl = CropMath.resizeRect(start, CropHandle.TOP_LEFT, -0.1, -0.1, null, 1.0)
        assertEquals(CropRect(0.1, 0.1, 0.6, 0.6), tl)

        val brClamp = CropMath.resizeRect(start, CropHandle.BOTTOM_RIGHT, 5.0, 5.0, null, 1.0)
        assertEquals(1.0, brClamp.right, eps)
        assertEquals(1.0, brClamp.bottom, eps)
        assertEquals(0.2, brClamp.left, eps)
        assertEquals(0.2, brClamp.top, eps)

        val tlClamp = CropMath.resizeRect(start, CropHandle.TOP_LEFT, -5.0, -5.0, null, 1.0)
        assertEquals(0.0, tlClamp.left, eps)
        assertEquals(0.0, tlClamp.top, eps)
        assertEquals(0.6, tlClamp.right, eps)
        assertEquals(0.6, tlClamp.bottom, eps)

        val tlMin = CropMath.resizeRect(start, CropHandle.TOP_LEFT, 5.0, 5.0, null, 1.0)
        assertEquals(0.55, tlMin.left, eps)
        assertEquals(0.55, tlMin.top, eps)
        assertEquals(0.6, tlMin.right, eps)
        assertEquals(0.6, tlMin.bottom, eps)

        val right = CropMath.resizeRect(start, CropHandle.RIGHT, -5.0, 0.0, null, 1.0)
        assertEquals(0.25, right.right, eps)
        assertEquals(0.2, right.top, eps)
        assertEquals(0.6, right.bottom, eps)
        val left = CropMath.resizeRect(start, CropHandle.LEFT, -5.0, 0.0, null, 1.0)
        assertEquals(0.0, left.left, eps)
        val top = CropMath.resizeRect(start, CropHandle.TOP, 0.0, -5.0, null, 1.0)
        assertEquals(0.0, top.top, eps)
        val bottom = CropMath.resizeRect(start, CropHandle.BOTTOM, 0.0, -5.0, null, 1.0)
        assertEquals(0.25, bottom.bottom, eps)

        // MOVE delegates to pan.
        assertEquals(
            CropMath.panRect(start, 0.1, -0.1),
            CropMath.resizeRect(start, CropHandle.MOVE, 0.1, -0.1, null, 1.0),
        )
    }

    @Test
    fun resizeRectLockedAspectCornersAndEdges() {
        val frameAspect = 4.0 / 3.0 // 4000x3000 source
        val squareNormRatio = 1.0 / frameAspect // physical 1:1 on a 4:3 frame
        val start = CropRect(0.2, 0.25, 0.6, 0.7) // .4 x .45

        fun assertLocked(rect: CropRect, lockedPhysical: Double, msg: String) {
            assertTrue("$msg bounds: $rect", rect.left >= -eps && rect.top >= -eps &&
                rect.right <= 1.0 + eps && rect.bottom <= 1.0 + eps)
            assertTrue("$msg ordered: $rect", rect.right > rect.left && rect.bottom > rect.top)
            val physical = (rect.width * 4000.0) / (rect.height * 3000.0)
            assertEquals("$msg aspect: $rect", lockedPhysical, physical, 1e-9)
        }

        // 1:1 lock on 4:3 frame => normalized ratio .75.
        val lockedSquare = CropMath.lockedAspect("1:1", 4000, 3000, 0)!!
        val br = CropMath.resizeRect(start, CropHandle.BOTTOM_RIGHT, 0.1, 0.05, lockedSquare, frameAspect)
        assertLocked(br, 1.0, "bottom-right")
        assertEquals(0.2, br.left, eps)
        assertEquals(0.25, br.top, eps)

        val tl = CropMath.resizeRect(start, CropHandle.TOP_LEFT, -0.1, -0.05, lockedSquare, frameAspect)
        assertLocked(tl, 1.0, "top-left")
        assertEquals(0.6, tl.right, eps)
        assertEquals(0.7, tl.bottom, eps)

        // 4:3 lock on 4:3 frame => normalized ratio 1.0 for easy exact checks.
        val locked43 = CropMath.lockedAspect("4:3", 4000, 3000, 0)!!
        assertEquals(1.0, locked43 / frameAspect, eps)
        val br43 = CropMath.resizeRect(start, CropHandle.BOTTOM_RIGHT, 0.1, 0.05, locked43, frameAspect)
        assertEquals(CropRect(0.2, 0.25, 0.7, 0.75), br43)
        val tl43 = CropMath.resizeRect(start, CropHandle.TOP_LEFT, -0.1, -0.05, locked43, frameAspect)
        assertEquals(0.1, tl43.left, eps)
        assertEquals(0.2, tl43.top, eps)
        assertEquals(0.6, tl43.right, eps)
        assertEquals(0.7, tl43.bottom, eps)

        val leftEdge = CropMath.resizeRect(start, CropHandle.LEFT, -0.1, 0.0, locked43, frameAspect)
        assertEquals(0.1, leftEdge.left, eps)
        assertEquals(0.6, leftEdge.right, eps)
        assertEquals(0.5, leftEdge.width, eps)
        assertEquals(0.5, leftEdge.height, eps)
        assertEquals(0.225, leftEdge.top, eps)
        assertEquals(0.725, leftEdge.bottom, eps)

        val topEdge = CropMath.resizeRect(start, CropHandle.TOP, 0.0, -0.05, locked43, frameAspect)
        assertEquals(0.15, topEdge.left, eps)
        assertEquals(0.65, topEdge.right, eps)
        assertEquals(0.2, topEdge.top, eps)
        assertEquals(0.7, topEdge.bottom, eps)

        val rightEdge = CropMath.resizeRect(start, CropHandle.RIGHT, 0.1, 0.0, locked43, frameAspect)
        assertEquals(0.2, rightEdge.left, eps)
        assertEquals(0.7, rightEdge.right, eps)
        assertEquals(0.225, rightEdge.top, eps)
        assertEquals(0.725, rightEdge.bottom, eps)

        val bottomEdge = CropMath.resizeRect(start, CropHandle.BOTTOM, 0.0, 0.05, locked43, frameAspect)
        assertEquals(0.25, bottomEdge.top, eps)
        assertEquals(0.75, bottomEdge.bottom, eps)
        assertEquals(0.5, bottomEdge.width, eps)

        // 16:9 lock stays exact and clamps inside the frame.
        val locked169 = CropMath.lockedAspect("16:9", 4000, 3000, 0)!!
        val wide = CropMath.resizeRect(start, CropHandle.BOTTOM_RIGHT, 5.0, 5.0, locked169, frameAspect)
        assertLocked(wide, 16.0 / 9.0, "16:9 clamped")
        assertEquals(0.2, wide.left, eps)
        assertEquals(0.25, wide.top, eps)
        assertTrue(wide.right <= 1.0 + eps && wide.bottom <= 1.0 + eps)

        // Min span enforcement (both axes >= 0.05).
        val tiny = CropMath.resizeRect(start, CropHandle.BOTTOM_RIGHT, -5.0, -5.0, locked43, frameAspect)
        assertEquals(0.25, tiny.right, eps)
        assertEquals(0.3, tiny.bottom, eps)
        assertLocked(tiny, 4.0 / 3.0, "min span")

        // Left edge on a full-height rect centers vertically inside the frame.
        val tallStart = CropRect(0.2, 0.0, 0.4, 1.0)
        val centered = CropMath.resizeRect(tallStart, CropHandle.LEFT, -5.0, 0.0, locked43, frameAspect)
        assertEquals(0.0, centered.left, eps)
        assertEquals(0.4, centered.right, eps)
        assertEquals(0.4, centered.height, eps)
        assertEquals(0.3, centered.top, eps)
        assertEquals(0.7, centered.bottom, eps)
        assertTrue(squareNormRatio > 0.0)
    }

    @Test
    fun rotateMirrorSwapRectAndUncroppedParams() {
        val rect = CropRect(0.1, 0.2, 0.4, 0.7)
        val rotated = CropMath.rotateRect90Cw(rect)
        assertEquals(0.3, rotated.left, eps)
        assertEquals(0.1, rotated.top, eps)
        assertEquals(0.8, rotated.right, eps)
        assertEquals(0.4, rotated.bottom, eps)
        var four = rect
        repeat(4) { four = CropMath.rotateRect90Cw(four) }
        assertEquals(rect.left, four.left, eps)
        assertEquals(rect.top, four.top, eps)
        assertEquals(rect.right, four.right, eps)
        assertEquals(rect.bottom, four.bottom, eps)

        val flipH = CropMath.mirrorRect(rect, true, false)
        assertEquals(0.6, flipH.left, eps)
        assertEquals(0.9, flipH.right, eps)
        assertEquals(0.2, flipH.top, eps)
        assertEquals(0.7, flipH.bottom, eps)
        val flipV = CropMath.mirrorRect(rect, false, true)
        assertEquals(0.1, flipV.left, eps)
        assertEquals(0.3, flipV.top, eps)
        assertEquals(0.8, flipV.bottom, eps)
        val both = CropMath.mirrorRect(rect, true, true)
        assertEquals(0.6, both.left, eps)
        assertEquals(0.3, both.top, eps)
        val backH = CropMath.mirrorRect(flipH, true, false)
        assertEquals(rect.left, backH.left, eps)
        assertEquals(rect.top, backH.top, eps)
        assertEquals(rect.right, backH.right, eps)
        assertEquals(rect.bottom, backH.bottom, eps)
        val backBoth = CropMath.mirrorRect(both, true, true)
        assertEquals(rect.left, backBoth.left, eps)
        assertEquals(rect.top, backBoth.top, eps)
        assertEquals(rect.right, backBoth.right, eps)
        assertEquals(rect.bottom, backBoth.bottom, eps)

        val swapped = CropMath.swapRectRatio(CropRect(0.1, 0.2, 0.5, 0.4), 4.0 / 3.0)
        assertEquals(0.15, swapped.width, 1e-9)
        assertEquals(0.4 * 4.0 / 3.0, swapped.height, 1e-9)
        assertEquals(0.3, (swapped.left + swapped.right) / 2.0, 1e-9)
        assertEquals(0.3, (swapped.top + swapped.bottom) / 2.0, 1e-9)
        assertTrue(swapped.left >= 0.0 && swapped.top >= 0.0 && swapped.right <= 1.0 && swapped.bottom <= 1.0)

        val params = linkedMapOf<String, Any?>(
            "left" to 0.1,
            "top" to 0.2,
            "right" to 0.8,
            "bottom" to 0.9,
            "aspect" to "16:9",
            "rotate90" to 3.0,
            "straighten" to -4.0,
            "flipH" to true,
            "flipV" to false,
        )
        val uncropped = CropMath.uncroppedParams(params)
        // Preview keeps the stored rect and marks the layer fullFrame so the
        // straighten transform stays rect-aware and the output stays full-size.
        assertEquals(0.1, (uncropped["left"] as Number).toDouble(), eps)
        assertEquals(0.2, (uncropped["top"] as Number).toDouble(), eps)
        assertEquals(0.8, (uncropped["right"] as Number).toDouble(), eps)
        assertEquals(0.9, (uncropped["bottom"] as Number).toDouble(), eps)
        assertEquals(true, uncropped["fullFrame"])
        assertEquals("16:9", uncropped["aspect"])
        assertEquals(3.0, (uncropped["rotate90"] as Number).toDouble(), eps)
        assertEquals(-4.0, (uncropped["straighten"] as Number).toDouble(), eps)
        assertEquals(true, uncropped["flipH"])
        assertEquals(false, uncropped["flipV"])
        // Input map is untouched.
        assertEquals(0.1, (params["left"] as Number).toDouble(), eps)

        val roundTrip = CropMath.rectFromParams(CropMath.rectPatch(CropRect(0.15, 0.25, 0.65, 0.85)))
        assertEquals(CropRect(0.15, 0.25, 0.65, 0.85), roundTrip)
        assertEquals(CropRect.FULL, CropMath.rectFromParams(emptyMap()))
    }
}
