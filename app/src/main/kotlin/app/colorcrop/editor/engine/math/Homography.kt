package app.colorcrop.editor.engine.math

import app.colorcrop.editor.engine.model.Point2D
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.mapList
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.model.str
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Perspective homography math for the Perspective tool.
 * Exact port of canonical `web/src/math/homography.ts`
 * (8×8 Gaussian elimination, DLT with h22 = 1, inverse via adjugate).
 * Matrices are row-major 3×3 DoubleArray(9).
 */
object Homography {
    val UNIT_CORNERS: List<Point2D> = listOf(
        Point2D(0.0, 0.0),
        Point2D(1.0, 0.0),
        Point2D(1.0, 1.0),
        Point2D(0.0, 1.0),
    )

    val IDENTITY: DoubleArray = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    private fun solveLinear8(aIn: Array<DoubleArray>, bIn: DoubleArray): DoubleArray {
        val n = 8
        val m = Array(n) { row ->
            DoubleArray(n + 1) { col -> if (col < n) aIn[row][col] else bIn[row] }
        }
        for (col in 0 until n) {
            var pivotRow = col
            var maxVal = abs(m[col][col])
            for (r in col + 1 until n) {
                val v = abs(m[r][col])
                if (v > maxVal) {
                    maxVal = v
                    pivotRow = r
                }
            }
            if (maxVal < 1e-12) throw IllegalArgumentException("Degenerate homography point configuration")
            if (pivotRow != col) {
                val tmp = m[col]
                m[col] = m[pivotRow]
                m[pivotRow] = tmp
            }
            val pivot = m[col][col]
            for (c in col..n) m[col][c] /= pivot
            for (r in 0 until n) {
                if (r == col) continue
                val factor = m[r][col]
                for (c in col..n) m[r][c] -= factor * m[col][c]
            }
        }
        return DoubleArray(n) { m[it][n] }
    }

    /** Row-major 3×3 homography mapping src[i] -> dst[i] for i = 0..3. */
    fun solveHomography(src: List<Point2D>, dst: List<Point2D>): DoubleArray {
        require(src.size == 4 && dst.size == 4) {
            "solveHomography requires exactly 4 source and 4 destination points"
        }
        val a = Array(8) { DoubleArray(8) }
        val b = DoubleArray(8)
        for (i in 0 until 4) {
            val (x, y) = src[i]
            val (u, v) = dst[i]
            a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y)
            b[2 * i] = u
            a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y)
            b[2 * i + 1] = v
        }
        val h = solveLinear8(a, b)
        return doubleArrayOf(h[0], h[1], h[2], h[3], h[4], h[5], h[6], h[7], 1.0)
    }

    fun applyHomography(h: DoubleArray, p: Point2D): Point2D {
        val denom = h[6] * p.x + h[7] * p.y + h[8]
        val safeDenom = if (abs(denom) < 1e-8) (if (denom >= 0) 1e-8 else -1e-8) else denom
        return Point2D(
            x = (h[0] * p.x + h[1] * p.y + h[2]) / safeDenom,
            y = (h[3] * p.x + h[4] * p.y + h[5]) / safeDenom,
        )
    }

    fun invert3x3(m: DoubleArray): DoubleArray {
        val a00 = m[0]; val a01 = m[1]; val a02 = m[2]
        val a10 = m[3]; val a11 = m[4]; val a12 = m[5]
        val a20 = m[6]; val a21 = m[7]; val a22 = m[8]

        val b01 = a22 * a11 - a12 * a21
        val b11 = -a22 * a10 + a12 * a20
        val b21 = a21 * a10 - a11 * a20

        val det = a00 * b01 + a01 * b11 + a02 * b21
        if (abs(det) < 1e-12) return IDENTITY.copyOf()
        val invDet = 1.0 / det

        return doubleArrayOf(
            b01 * invDet,
            (-a22 * a01 + a02 * a21) * invDet,
            (a12 * a01 - a02 * a11) * invDet,
            b11 * invDet,
            (a22 * a00 - a02 * a20) * invDet,
            (-a12 * a00 + a02 * a10) * invDet,
            b21 * invDet,
            (-a21 * a00 + a01 * a20) * invDet,
            (a11 * a00 - a01 * a10) * invDet,
        )
    }

    /** Row-major -> column-major for GLSL/AGSL mat3 uniform upload. */
    fun toColumnMajor3x3(m: DoubleArray): FloatArray = floatArrayOf(
        m[0].toFloat(), m[3].toFloat(), m[6].toFloat(),
        m[1].toFloat(), m[4].toFloat(), m[7].toFloat(),
        m[2].toFloat(), m[5].toFloat(), m[8].toFloat(),
    )

    data class PerspectiveParams(
        val mode: String, // tilt | rotate | scale | free
        val tiltX: Double = 0.0,
        val tiltY: Double = 0.0,
        val rotate: Double = 0.0,
        val scale: Double = 0.0,
        val corners: List<Point2D> = UNIT_CORNERS,
    )

    fun paramsFrom(params: JsonMap): PerspectiveParams {
        val corners = params.mapList("corners")
            .map { Point2D(it.num("x", 0.0), it.num("y", 0.0)) }
            .takeIf { it.size == 4 } ?: UNIT_CORNERS
        return PerspectiveParams(
            mode = params.str("mode", "tilt"),
            tiltX = params.num("tiltX", 0.0),
            tiltY = params.num("tiltY", 0.0),
            rotate = params.num("rotate", 0.0),
            scale = params.num("scale", 0.0),
            corners = corners,
        )
    }

    /**
     * Inverse homography (destination UV -> source UV in [0, 1]) for the
     * Perspective tool, combining tilt, rotate, scale and free 4-corner offsets.
     * [aspect] is image width / height.
     */
    fun buildPerspectiveInverseHomography(params: PerspectiveParams, aspect: Double): DoubleArray {
        val unit = UNIT_CORNERS
        if (params.mode == "free") {
            return try {
                val fwd = solveHomography(unit, params.corners)
                invert3x3(fwd)
            } catch (_: Exception) {
                IDENTITY.copyOf()
            }
        }

        val rx = params.tiltY * PI / 180.0
        val ry = params.tiltX * PI / 180.0
        val rz = params.rotate * PI / 180.0
        val zoom = 2.0.pow(params.scale / 50.0)
        val f = 1.8 // virtual focal length

        val cx = cos(rx); val sx = sin(rx)
        val cy = cos(ry); val sy = sin(ry)
        val cz = cos(rz); val sz = sin(rz)

        val dst = unit.map { p ->
            var x = (p.x - 0.5) * aspect * zoom
            var y = (p.y - 0.5) * zoom
            var z = 0.0

            // Rotate Z
            val x1 = x * cz - y * sz
            val y1 = x * sz + y * cz
            x = x1
            y = y1

            // Rotate Y (horizontal tilt)
            val x2 = x * cy + z * sy
            val z2 = -x * sy + z * cy
            x = x2
            z = z2

            // Rotate X (vertical tilt)
            val y3 = y * cx - z * sx
            val z3 = y * sx + z * cx
            y = y3
            z = z3

            val persp = f / maxOf(0.25, f - z)
            Point2D(
                x = (x * persp) / aspect + 0.5,
                y = y * persp + 0.5,
            )
        }

        return try {
            val fwd = solveHomography(unit, dst)
            invert3x3(fwd)
        } catch (_: Exception) {
            IDENTITY.copyOf()
        }
    }
}
