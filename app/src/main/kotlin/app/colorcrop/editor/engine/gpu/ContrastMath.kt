package app.colorcrop.editor.engine.gpu

import kotlin.math.abs

/**
 * Pure-Kotlin mirror of the shared AGSL contrast S-curve (`contrastCurveScalar`
 * and `applyContrastCurve` in [AgslSource]), kept in sync for deterministic JVM
 * testing of range, neutral pivot, monotonicity, and highlight/shadow safety.
 */
object ContrastMath {
    const val POSITIVE_BLEND = 0.95
    const val NEGATIVE_BLEND = 0.72
    const val PER_CHANNEL_MIX = 0.5

    /** Double-smoothstep S-curve (0..1 -> 0..1, fixed at 0, 0.5, 1; midtone slope 2.25). */
    fun doubleSmoothstep(x: Double): Double {
        val cx = x.coerceIn(0.0, 1.0)
        val s1 = cx * cx * (3.0 - 2.0 * cx)
        return s1 * s1 * (3.0 - 2.0 * s1)
    }

    /** Applies perceptual contrast in `amount` (-1..1) to a scalar channel in 0..1. */
    fun scalar(x: Double, amount: Double): Double {
        val cx = x.coerceIn(0.0, 1.0)
        val k = amount.coerceIn(-1.0, 1.0)
        if (abs(k) <= 1e-6) return cx
        return if (k >= 0.0) {
            val s2 = doubleSmoothstep(cx)
            cx + (s2 - cx) * (k * POSITIVE_BLEND)
        } else {
            cx + (0.5 - cx) * ((-k) * NEGATIVE_BLEND)
        }
    }

    /** Applies chroma-safe contrast in `amount` (-1..1) to an RGB triplet in 0..1. */
    fun rgb(r: Double, g: Double, b: Double, amount: Double): Triple<Double, Double, Double> {
        val cr = r.coerceIn(0.0, 1.0)
        val cg = g.coerceIn(0.0, 1.0)
        val cb = b.coerceIn(0.0, 1.0)
        val k = amount.coerceIn(-1.0, 1.0)
        if (abs(k) <= 1e-6) return Triple(cr, cg, cb)
        val pr = scalar(cr, k)
        val pg = scalar(cg, k)
        val pb = scalar(cb, k)
        if (k < 0.0) return Triple(pr, pg, pb)
        val lum = (0.2126 * cr + 0.7152 * cg + 0.0722 * cb).coerceIn(0.0, 1.0)
        val lumDelta = scalar(lum, k) - lum
        val lr = (cr + lumDelta).coerceIn(0.0, 1.0)
        val lg = (cg + lumDelta).coerceIn(0.0, 1.0)
        val lb = (cb + lumDelta).coerceIn(0.0, 1.0)
        return Triple(
            lr + (pr - lr) * PER_CHANNEL_MIX,
            lg + (pg - lg) * PER_CHANNEL_MIX,
            lb + (pb - lb) * PER_CHANNEL_MIX,
        )
    }
}
