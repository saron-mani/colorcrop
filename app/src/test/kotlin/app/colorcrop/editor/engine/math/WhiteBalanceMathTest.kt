package app.colorcrop.editor.engine.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WhiteBalanceMathTest {

    @Test
    fun wbFromRgbNeutral_warmCastGetsCooled_andGrayscaleIsZero() {
        // Orange/warm pixel: red > blue -> negative temperature, neutral tint.
        val warm = WhiteBalanceMath.wbFromRgbNeutral(0.70, 0.50, 0.30)
        assertTrue("warm cast must cool down, got ${warm.temperature}", warm.temperature < 0)
        assertEquals(0, warm.tint)

        // Cool/blue pixel -> positive temperature (warms the image).
        val cool = WhiteBalanceMath.wbFromRgbNeutral(0.30, 0.50, 0.70)
        assertTrue("cool cast must warm up, got ${cool.temperature}", cool.temperature > 0)

        // Pure gray is already neutral.
        val gray = WhiteBalanceMath.wbFromRgbNeutral(0.5, 0.5, 0.5)
        assertEquals(0, gray.temperature)
        assertEquals(0, gray.tint)
    }

    @Test
    fun wbFromRgbNeutral_extremeRatiosClampToRange() {
        val extremeCool = WhiteBalanceMath.wbFromRgbNeutral(0.0, 1.0, 1.0)
        assertEquals(100, extremeCool.temperature)
        val extremeWarm = WhiteBalanceMath.wbFromRgbNeutral(1.0, 1.0, 0.0)
        assertEquals(-100, extremeWarm.temperature)
        val greenCast = WhiteBalanceMath.wbFromRgbNeutral(0.3, 0.8, 0.3)
        assertTrue(greenCast.tint in -100..100)
        assertEquals(-100, greenCast.tint)
    }

    @Test
    fun computeAutoWhiteBalance_blueCastYieldsPositiveTemperature() {
        // 200 pixels of moderate blue-gray (above black threshold, below white).
        val pixels = IntArray(200) { 0xFF6A8CC8.toInt() }
        val result = WhiteBalanceMath.computeAutoWhiteBalance(pixels)
        assertTrue("blue-cast frame should get positive temperature, got $result", result.temperature > 0)
    }

    @Test
    fun computeAutoWhiteBalance_warmCastYieldsNegativeTemperature() {
        val pixels = IntArray(200) { 0xFFC89A6A.toInt() }
        val result = WhiteBalanceMath.computeAutoWhiteBalance(pixels)
        assertTrue("warm-cast frame should get negative temperature, got $result", result.temperature < 0)
    }

    @Test
    fun computeAutoWhiteBalance_clippedAndSaturatedFramesFallbackToZero() {
        // All clipped white/black pixels are skipped -> no observable samples.
        val clipped = IntArray(50) { if (it % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() }
        assertEquals(WhiteBalanceMath.WbResult(0, 0), WhiteBalanceMath.computeAutoWhiteBalance(clipped))
        assertEquals(WhiteBalanceMath.WbResult(0, 0), WhiteBalanceMath.computeAutoWhiteBalance(IntArray(0)))
    }
}
