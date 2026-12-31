package app.colorcrop.editor.engine.math

import app.colorcrop.editor.engine.model.CurvePoint
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Fritsch-Carlson monotone cubic Hermite splines for the Curves tool.
 * Exact port of canonical `web/src/math/spline.ts` (identical math => identical LUTs).
 */
object Spline {
    fun normalize(points: List<CurvePoint>): List<CurvePoint> {
        if (points.isEmpty()) return listOf(CurvePoint(0.0, 0.0), CurvePoint(1.0, 1.0))
        val clamped = points
            .map { CurvePoint(it.x.coerceIn(0.0, 1.0), it.y.coerceIn(0.0, 1.0)) }
            .sortedBy { it.x }
        val deduped = ArrayList<CurvePoint>()
        for (p in clamped) {
            if (deduped.isEmpty() || p.x - deduped.last().x > 1e-4) {
                deduped.add(p)
            } else {
                deduped[deduped.lastIndex] = p
            }
        }
        if (deduped.size == 1) {
            val only = deduped[0]
            return listOf(CurvePoint(0.0, only.y), CurvePoint(1.0, only.y))
        }
        return deduped
    }

    fun createMonotoneSpline(rawPoints: List<CurvePoint>): (Double) -> Double {
        val pts = normalize(rawPoints)
        val n = pts.size
        val dx = DoubleArray(n - 1)
        val slopes = DoubleArray(n - 1)
        for (i in 0 until n - 1) {
            dx[i] = pts[i + 1].x - pts[i].x
            val dy = pts[i + 1].y - pts[i].y
            slopes[i] = if (dx[i] > 1e-9) dy / dx[i] else 0.0
        }
        val tangents = DoubleArray(n)
        tangents[0] = slopes[0]
        tangents[n - 1] = slopes[n - 2]
        for (i in 1 until n - 1) {
            val s0 = slopes[i - 1]
            val s1 = slopes[i]
            if (s0 * s1 <= 0.0) {
                tangents[i] = 0.0
            } else {
                val w1 = 2 * dx[i] + dx[i - 1]
                val w2 = dx[i] + 2 * dx[i - 1]
                tangents[i] = (w1 + w2) / (w1 / s0 + w2 / s1)
            }
        }
        for (i in 0 until n - 1) {
            if (abs(slopes[i]) < 1e-9) {
                tangents[i] = 0.0
                tangents[i + 1] = 0.0
            } else {
                val alpha = tangents[i] / slopes[i]
                val beta = tangents[i + 1] / slopes[i]
                val norm2 = alpha * alpha + beta * beta
                if (norm2 > 9.0) {
                    val tau = 3.0 / sqrt(norm2)
                    tangents[i] = tau * alpha * slopes[i]
                    tangents[i + 1] = tau * beta * slopes[i]
                }
            }
        }
        return { xRaw ->
            val x = xRaw.coerceIn(0.0, 1.0)
            when {
                x <= pts[0].x -> pts[0].y.coerceIn(0.0, 1.0)
                x >= pts[n - 1].x -> pts[n - 1].y.coerceIn(0.0, 1.0)
                else -> {
                    var lo = 0
                    var hi = n - 2
                    while (lo < hi) {
                        val mid = (lo + hi + 1) ushr 1
                        if (pts[mid].x <= x) lo = mid else hi = mid - 1
                    }
                    val h = dx[lo]
                    if (h <= 1e-9) {
                        pts[lo].y.coerceIn(0.0, 1.0)
                    } else {
                        val t = (x - pts[lo].x) / h
                        val t2 = t * t
                        val t3 = t2 * t
                        val h00 = 2 * t3 - 3 * t2 + 1
                        val h10 = t3 - 2 * t2 + t
                        val h01 = -2 * t3 + 3 * t2
                        val h11 = t3 - t2
                        val y = h00 * pts[lo].y + h10 * h * tangents[lo] +
                            h01 * pts[lo + 1].y + h11 * h * tangents[lo + 1]
                        y.coerceIn(0.0, 1.0)
                    }
                }
            }
        }
    }

    /** 256-entry (or [size] among) normalized [0, 1] float LUT for curve UI. */
    fun buildCurveLutFloat(points: List<CurvePoint>, size: Int = 256): FloatArray {
        val fn = createMonotoneSpline(points)
        val lut = FloatArray(size)
        val denom = maxOf(1, size - 1).toDouble()
        for (i in 0 until size) lut[i] = fn(i / denom).toFloat()
        return lut
    }

    /** Combined master + per-channel 256×1 RGBA8 LUT: channel(master(x)). */
    fun buildCombinedCurveLutRgba8(
        rgbPoints: List<CurvePoint>,
        rPoints: List<CurvePoint>,
        gPoints: List<CurvePoint>,
        bPoints: List<CurvePoint>,
    ): ByteArray {
        val master = createMonotoneSpline(rgbPoints)
        val rFn = createMonotoneSpline(rPoints)
        val gFn = createMonotoneSpline(gPoints)
        val bFn = createMonotoneSpline(bPoints)
        val out = ByteArray(256 * 4)
        for (i in 0 until 256) {
            val x = i / 255.0
            val m = master(x)
            out[i * 4] = (rFn(m) * 255.0).roundToInt().coerceIn(0, 255).toByte()
            out[i * 4 + 1] = (gFn(m) * 255.0).roundToInt().coerceIn(0, 255).toByte()
            out[i * 4 + 2] = (bFn(m) * 255.0).roundToInt().coerceIn(0, 255).toByte()
            out[i * 4 + 3] = 255.toByte()
        }
        return out
    }
}
