package app.colorcrop.editor.engine.math

import app.colorcrop.editor.engine.model.FacePose
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure portrait-mask maths: YCbCr skin gate, face-box estimation from skin
 * probability moments and the elliptical face/eye falloffs. No ML model and no
 * Android types, so the exact numbers are unit-testable on the JVM.
 *
 * The generated RGB mask matches `portrait.frag.glsl`:
 * `R = skin`, `G = face spotlight`, `B = eyes`.
 */
object PortraitMath {
    /** Gaussian YCbCr skin gate from `portrait.frag.glsl` (σ = 0.11). */
    fun skinProbability(r: Float, g: Float, b: Float): Float {
        val cb = 0.5f - 0.168736f * r - 0.331264f * g + 0.5f * b
        val cr = 0.5f + 0.5f * r - 0.418688f * g - 0.081312f * b
        val dCb = (cb - 0.38f) / 0.11f
        val dCr = (cr - 0.62f) / 0.11f
        val w = exp(-(dCb * dCb).toDouble()) * exp(-(dCr * dCr).toDouble())
        return w.toFloat().coerceIn(0f, 1f)
    }

    /**
     * Estimates the face box from the weighted first and second moments of the
     * skin probability map. Returns null when almost no skin is present.
     */
    fun estimateFacePose(
        width: Int,
        height: Int,
        probabilities: FloatArray,
        threshold: Float = 0.25f,
    ): FacePose? {
        require(width > 0 && height > 0) { "portrait dimensions must be positive" }
        require(probabilities.size == width * height) { "skin map must match width * height" }
        var weightSum = 0.0
        var sumX = 0.0
        var sumY = 0.0
        var sumXX = 0.0
        var sumYY = 0.0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val p = probabilities[y * width + x]
                if (p < threshold) continue
                val w = p.toDouble()
                weightSum += w
                sumX += x * w
                sumY += y * w
                sumXX += x.toDouble() * x * w
                sumYY += y.toDouble() * y * w
            }
        }
        if (weightSum < 1e-3) return null
        val meanX = sumX / weightSum
        val meanY = sumY / weightSum
        val varX = max(0.0, sumXX / weightSum - meanX * meanX)
        val varY = max(0.0, sumYY / weightSum - meanY * meanY)
        // Two standard deviations approximates the face ellipse half-extents.
        val rx = (2.0 * sqrt(varX) / width).coerceIn(0.08, 0.45)
        val ry = (2.0 * sqrt(varY) / height).coerceIn(0.08, 0.5)
        return FacePose(
            cx = (meanX / width).coerceIn(0.0, 1.0),
            cy = (meanY / height).coerceIn(0.0, 1.0),
            rx = rx,
            ry = ry,
        )
    }

    /** Smooth elliptical face weight: 1 at the centre, 0 outside the box. */
    fun ellipseWeight(x: Double, y: Double, face: FacePose): Float {
        val dx = (x - face.cx) / max(0.02, face.rx)
        val dy = (y - face.cy) / max(0.02, face.ry)
        val r2 = dx * dx + dy * dy
        val t = (1.0 - r2).coerceIn(0.0, 1.0)
        return (t * t * (3.0 - 2.0 * t)).toFloat()
    }

    /**
     * Two gaussian eye blobs placed at the classic one-third face height with
     * ±36% horizontal offsets, matching the heuristic used by
     * `PortraitMask.render`.
     */
    fun eyeWeight(x: Double, y: Double, face: FacePose): Float {
        val eyeY = face.cy - 0.18 * face.ry
        val eyeRx = max(0.01, 0.20 * face.rx)
        val eyeRy = max(0.01, 0.18 * face.ry)
        val leftDx = (x - (face.cx - 0.36 * face.rx)) / eyeRx
        val rightDx = (x - (face.cx + 0.36 * face.rx)) / eyeRx
        val dy = (y - eyeY) / eyeRy
        val left = exp(-(leftDx * leftDx + dy * dy) * 1.6)
        val right = exp(-(rightDx * rightDx + dy * dy) * 1.6)
        return min(1.0, left + right).toFloat()
    }
}
