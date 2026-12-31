package app.colorcrop.editor.engine.math

import kotlin.math.log2
import kotlin.math.max
import kotlin.math.round

/**
 * White Balance auto / neutral eyedropper math, ported 1:1 from the web
 * reference (`web/src/math/color.ts`: `computeAutoWhiteBalance` and
 * `wbFromRgbNeutral`). Pure Kotlin so it is testable on the JVM.
 */
object WhiteBalanceMath {
    data class WbResult(val temperature: Int, val tint: Int)

    /**
     * Gray-world / Retinex-weighted Auto White Balance over ARGB pixels
     * (alpha ignored). Excludes clipped blacks/whites and de-weights
     * saturated outliers before mapping the average RGB to temperature/tint.
     */
    fun computeAutoWhiteBalance(argbPixels: IntArray): WbResult {
        if (argbPixels.isEmpty()) return WbResult(0, 0)
        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0
        var weightSum = 0.0
        for (px in argbPixels) {
            val r = ((px shr 16) and 0xFF) / 255.0
            val g = ((px shr 8) and 0xFF) / 255.0
            val b = (px and 0xFF) / 255.0
            val lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
            if (lum < 0.06 || lum > 0.94) continue
            val mx = max(r, max(g, b))
            val mn = minOf(r, minOf(g, b))
            val sat = if (mx > 1e-4) (mx - mn) / mx else 0.0
            val w = 1.0 - sat * 0.7
            sumR += r * w
            sumG += g * w
            sumB += b * w
            weightSum += w
        }
        if (weightSum < 1e-4) return WbResult(0, 0)
        return wbFromRgbNeutral(sumR / weightSum, sumG / weightSum, sumB / weightSum)
    }

    /**
     * Computes Temperature (-100..100) and Tint (-100..100) to neutralize a
     * sampled RGB color (components 0..1).
     */
    fun wbFromRgbNeutral(r: Double, g: Double, b: Double): WbResult {
        val safeR = max(0.01, r)
        val safeG = max(0.01, g)
        val safeB = max(0.01, b)
        val rbDiff = log2(safeB / safeR)
        val gDiff = log2(((safeR + safeB) * 0.5) / safeG)
        val temperature = round((rbDiff * 95.0).coerceIn(-100.0, 100.0)).toInt()
        val tint = round((gDiff * 110.0).coerceIn(-100.0, 100.0)).toInt()
        return WbResult(temperature, tint)
    }
}
