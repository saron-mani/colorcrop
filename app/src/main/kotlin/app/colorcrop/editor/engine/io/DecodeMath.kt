package app.colorcrop.editor.engine.io

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.round

data class DecodeSize(val width: Int, val height: Int)

/**
 * EXIF orientation (tag 0x0112) transform mapping raw stored pixel coordinates
 * to upright display coordinates. The affine coefficients in [affine] are
 * identical to the canvas matrices in canonical `web/src/math/exif.ts`
 * (`orientBitmapManually`), reordered for Android's `Matrix.setValues`.
 */
data class ExifTransform(val orientation: Int) {
    val swapsDimensions: Boolean get() = orientation in 5..8

    /** Orientations 1 and any unknown value are identity (no transform needed). */
    val isIdentity: Boolean get() = orientation !in 2..8

    fun outSize(width: Int, height: Int): DecodeSize =
        if (swapsDimensions) DecodeSize(height, width) else DecodeSize(width, height)

    /**
     * Forward affine in Android `Matrix` value order:
     * `[MSCALE_X, MSKEW_X, MTRANS_X, MSKEW_Y, MSCALE_Y, MTRANS_Y]`, mapping
     * `x' = a*x + c*y + e`, `y' = b*x + d*y + f` for a raw image of
     * [width]×[height]. Returns null when no transform is required.
     */
    fun affine(width: Int, height: Int): FloatArray? {
        val w = width.toFloat()
        val h = height.toFloat()
        return when (orientation) {
            2 -> floatArrayOf(-1f, 0f, w, 0f, 1f, 0f)   // flip horizontal
            3 -> floatArrayOf(-1f, 0f, w, 0f, -1f, h)   // rotate 180
            4 -> floatArrayOf(1f, 0f, 0f, 0f, -1f, h)   // flip vertical
            5 -> floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f)   // transpose (mirror + rotate 270 CW)
            6 -> floatArrayOf(0f, -1f, h, 1f, 0f, 0f)   // rotate 90 CW
            7 -> floatArrayOf(0f, -1f, h, -1f, 0f, w)   // transverse (mirror + rotate 90 CW)
            8 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, w)   // rotate 270 CW (90 CCW)
            else -> null
        }
    }
}

/** Pure decode sizing math (JVM unit-tested; no Android dependencies). */
object DecodeMath {
    /** Fits [width]×[height] inside a square [maxLongEdge] box, never upscaling. */
    fun fitLongEdge(width: Int, height: Int, maxLongEdge: Int): DecodeSize {
        val edge = maxLongEdge.coerceAtLeast(1)
        if (width <= 0 || height <= 0) {
            return DecodeSize(width.coerceAtLeast(1), height.coerceAtLeast(1))
        }
        val longEdge = max(width, height)
        if (longEdge <= edge) return DecodeSize(width, height)
        val scale = edge.toDouble() / longEdge.toDouble()
        val w = round(width * scale).toInt().coerceIn(1, edge)
        val h = round(height * scale).toInt().coerceIn(1, edge)
        return DecodeSize(w, h)
    }

    /**
     * Subsampling factor for `ImageDecoder.setTargetSampleSize`: floor of the
     * long-edge ratio, clamped to at least 1. Chosen so the decoded bitmap is
     * never smaller than [maxLongEdge] (then scaled down to the exact fit),
     * while bounding transient memory to at most one power-of-two step below 2×.
     */
    fun sampleSizeFor(width: Int, height: Int, maxLongEdge: Int): Int {
        val edge = maxLongEdge.coerceAtLeast(1)
        if (width <= 0 || height <= 0) return 1
        val longEdge = max(width, height)
        if (longEdge <= edge) return 1
        return floor(longEdge.toDouble() / edge.toDouble()).toInt().coerceAtLeast(1)
    }

    /**
     * Power-of-two `inSampleSize` for the `BitmapFactory` fallback: the largest
     * power of two that still decodes at or above [maxLongEdge].
     */
    fun powerOfTwoSampleFor(width: Int, height: Int, maxLongEdge: Int): Int {
        val edge = maxLongEdge.coerceAtLeast(1).toLong()
        if (width <= 0 || height <= 0) return 1
        val longEdge = max(width, height).toLong()
        if (longEdge <= edge) return 1
        var sample = 1
        while (longEdge / (sample.toLong() * 2L) >= edge) {
            sample *= 2
        }
        return sample
    }
}
