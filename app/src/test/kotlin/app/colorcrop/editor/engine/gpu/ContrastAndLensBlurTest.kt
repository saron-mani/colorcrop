package app.colorcrop.editor.engine.gpu

import app.colorcrop.editor.ui.LensBlurGuides
import app.colorcrop.editor.ui.StageInteractions
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for P1 contrast S-curve math and aspect-corrected Lens Blur
 * radial/linear geometry + rotation sign/wrapping.
 */
class ContrastAndLensBlurTest {

    @Test
    fun contrastCurve_identityPivotAndBounds() {
        for (i in 0..100) {
            val x = i / 100.0
            assertEquals(x, ContrastMath.scalar(x, 0.0), 1e-9)
            val (r, g, b) = ContrastMath.rgb(x, x * 0.6, (1.0 - x) * 0.8, 0.0)
            assertEquals(x, r, 1e-9)
            assertEquals(x * 0.6, g, 1e-9)
            assertEquals((1.0 - x) * 0.8, b, 1e-9)
        }
        // Neutral gray 0.5 stays anchored for every contrast setting.
        for (k in listOf(-1.0, -0.5, 0.0, 0.5, 1.0)) {
            assertEquals(0.5, ContrastMath.scalar(0.5, k), 1e-9)
        }
    }

    @Test
    fun contrastCurve_strictlyMonotonicAndSoftShoulders() {
        for (k in listOf(-1.0, -0.6, -0.25, 0.25, 0.6, 1.0)) {
            var prev = -1.0
            for (i in 0..200) {
                val x = i / 200.0
                val y = ContrastMath.scalar(x, k)
                assertTrue("in range for k=$k x=$x: $y", y in 0.0..1.0)
                assertTrue("monotonic for k=$k x=$x: $y > $prev", y > prev)
                prev = y
            }
        }
        // Negative contrast unmistakably flattens [0..1] to [0.36..0.64].
        assertEquals(0.36, ContrastMath.scalar(0.0, -1.0), 1e-6)
        assertEquals(0.64, ContrastMath.scalar(1.0, -1.0), 1e-6)

        // Positive contrast delivers strong midtone slope (>2.0) without clipping at 0.90/0.10.
        val slopeMid = (ContrastMath.scalar(0.52, 1.0) - ContrastMath.scalar(0.48, 1.0)) / 0.04
        assertTrue("midtone slope should exceed 2.0, got $slopeMid", slopeMid > 2.0)
        val shadow = ContrastMath.scalar(0.10, 1.0)
        val highlight = ContrastMath.scalar(0.90, 1.0)
        assertTrue("soft shadow toe: $shadow", shadow > 0.0 && shadow < 0.05)
        assertTrue("soft highlight shoulder: $highlight", highlight < 1.0 && highlight > 0.95)
    }

    @Test
    fun contrastRgb_staysInGamutWithoutHardClipping() {
        val (r, g, b) = ContrastMath.rgb(0.9, 0.6, 0.3, 1.0)
        assertTrue(r in 0.0..1.0 && g in 0.0..1.0 && b in 0.0..1.0)
        assertTrue("bright channel pushed up smoothly: $r", r > 0.9)
        assertTrue("dark channel pulled down smoothly: $b", b < 0.3)
        // Hue ordering preserved.
        assertTrue(r > g && g > b)
    }

    @Test
    fun lensBlurGuides_radialIsTrueCircleOnPortraitAndLandscape() {
        for ((w, h) in listOf(1080f to 1920f, 1920f to 1080f, 1000f to 1000f)) {
            val g = LensBlurGuides.geometry(
                centerX = 0.5,
                centerY = 0.5,
                rawRadius = 25.0,
                transitionRaw = 40.0,
                angleDeg = 0.0,
                linear = false,
                widthPx = w,
                heightPx = h,
            )
            val dRight = LensBlurGuides.distancePx(g.centerPxX + g.innerRadiusPx, g.centerPxY, g)
            val dDown = LensBlurGuides.distancePx(g.centerPxX, g.centerPxY + g.innerRadiusPx, g)
            assertEquals("circle X vs innerRadius on ${w}x$h", g.innerRadiusPx, dRight, 1e-3f)
            assertEquals("circle Y vs innerRadius on ${w}x$h", g.innerRadiusPx, dDown, 1e-3f)

            // Compare directly with the AGSL formula length(vec2(dx * aspect, dy)) * h.
            val aspect = w / h
            val testX = g.centerPxX + 120f
            val testY = g.centerPxY - 90f
            val shaderDx = (testX - g.centerPxX) / w
            val shaderDy = (testY - g.centerPxY) / h
            val shaderDistPx = kotlin.math.hypot(shaderDx * aspect, shaderDy) * h
            assertEquals(shaderDistPx, LensBlurGuides.distancePx(testX, testY, g), 1e-3f)
        }
    }

    @Test
    fun lensBlurGuides_linearMatchesShaderAndTwoFingerSignTracksClockwise() {
        val g = LensBlurGuides.geometry(
            centerX = 0.5,
            centerY = 0.5,
            rawRadius = 20.0,
            transitionRaw = 35.0,
            angleDeg = -30.0,
            linear = true,
            widthPx = 1080f,
            heightPx = 1920f,
        )
        // At -30°, tangent (cos a, -sin a) tilts clockwise (+X, +Y in screen space).
        val lines = LensBlurGuides.linearLines(g)
        assertEquals(4, lines.size)
        val innerLine = lines.first { !it.dashed }
        val dx = innerLine.endX - innerLine.startX
        val dy = innerLine.endY - innerLine.startY
        assertTrue("clockwise tilt expects positive dy/dx on screen, got dx=$dx dy=$dy", dx > 0f && dy > 0f)
        // Every point on the inner line has perpendicular distance == innerRadiusPx.
        val midX = (innerLine.startX + innerLine.endX) / 2f
        val midY = (innerLine.startY + innerLine.endY) / 2f
        assertEquals(g.innerRadiusPx, LensBlurGuides.distancePx(midX, midY, g), 1e-2f)
        // Matches AGSL normal = (sin a, cos a).
        val rad = Math.toRadians(-30.0)
        assertEquals(sin(rad).toFloat(), g.normalX, 1e-6f)
        assertEquals(cos(rad).toFloat(), g.normalY, 1e-6f)
    }

    @Test
    fun wrapLensAngleDeg_wrapsSeamlesslyAcrossNinety() {
        assertEquals(0.0, StageInteractions.wrapLensAngleDeg(0.0), 1e-9)
        assertEquals(-80.0, StageInteractions.wrapLensAngleDeg(100.0), 1e-9)
        assertEquals(80.0, StageInteractions.wrapLensAngleDeg(-100.0), 1e-9)
        assertEquals(90.0, StageInteractions.wrapLensAngleDeg(90.0), 1e-9)
        assertEquals(-90.0, StageInteractions.wrapLensAngleDeg(-90.0), 1e-9)
        assertEquals(10.0, StageInteractions.wrapLensAngleDeg(190.0), 1e-9)
        assertTrue(abs(StageInteractions.wrapLensAngleDeg(270.0)) == 90.0)
    }
}
