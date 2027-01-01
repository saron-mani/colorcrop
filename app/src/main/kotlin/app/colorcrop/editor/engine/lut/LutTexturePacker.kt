package app.colorcrop.editor.engine.lut

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 2D tiled blue-slice grid geometry for a 3D LUT of edge [size]. */
data class LutGridLayout(
    val size: Int,
    val cols: Int,
    val rows: Int,
    val width: Int,
    val height: Int,
)

/**
 * Packs a parsed 3D [CubeLut] into a compact 2D tiled `ARGB_8888` texture:
 * `cols = ceil(sqrt(N))`, `rows = ceil(N / cols)`, size `(cols * N) x (rows * N)`.
 *
 * Each `N x N` blue slice occupies its own disjoint tile, so even `N = 65`
 * fits in `585 x 520` pixels (well under GPU 4096 limits) with zero slice
 * bleeding under exact texel-center sampling.
 */
object LutTexturePacker {

    fun layoutFor(size: Int): LutGridLayout {
        val n = size.coerceIn(CubeLutParser.MIN_SIZE, CubeLutParser.MAX_SIZE)
        val cols = max(1, ceil(sqrt(n.toDouble())).toInt())
        val rows = max(1, ceil(n.toDouble() / cols.toDouble()).toInt())
        return LutGridLayout(
            size = n,
            cols = cols,
            rows = rows,
            width = cols * n,
            height = rows * n,
        )
    }

    /** Packs [lut] into row-major `ARGB_8888` pixel ints (pure Kotlin, JVM-testable). */
    fun packToArgbPixels(lut: CubeLut): IntArray {
        val layout = layoutFor(lut.size)
        val n = layout.size
        val cols = layout.cols
        val w = layout.width
        val pixels = IntArray(w * layout.height)
        val data = lut.data
        for (b in 0 until n) {
            val col = b % cols
            val row = b / cols
            val tileX = col * n
            val tileY = row * n
            for (g in 0 until n) {
                val py = tileY + g
                val dstRow = py * w + tileX
                val srcRow = (b * n + g) * n * 3
                for (r in 0 until n) {
                    val s = srcRow + r * 3
                    val ri = (data[s].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val gi = (data[s + 1].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val bi = (data[s + 2].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
                    pixels[dstRow + r] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                }
            }
        }
        return pixels
    }

    /** Packs [lut] into an uploadable `ARGB_8888` [Bitmap]. */
    fun packToBitmap(lut: CubeLut): Bitmap {
        val layout = layoutFor(lut.size)
        val pixels = packToArgbPixels(lut)
        return Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888).also { bmp ->
            bmp.setPixels(pixels, 0, layout.width, 0, 0, layout.width, layout.height)
        }
    }

    /**
     * Pure-Kotlin 8-corner trilinear lookup mirroring the AGSL shader exactly
     * over the 2D tiled slice grid (respecting `DOMAIN_MIN` / `DOMAIN_MAX` and
     * clamping strictly inside each `N x N` slice).
     */
    fun sampleTrilinearPacked(
        pixels: IntArray,
        layout: LutGridLayout,
        domainMin: FloatArray,
        domainMax: FloatArray,
        r: Float,
        g: Float,
        b: Float,
    ): Triple<Float, Float, Float> {
        val n = layout.size
        val nMax = (n - 1).toFloat()
        val spanR = max(domainMax[0] - domainMin[0], 1e-5f)
        val spanG = max(domainMax[1] - domainMin[1], 1e-5f)
        val spanB = max(domainMax[2] - domainMin[2], 1e-5f)
        val tr = ((r - domainMin[0]) / spanR).coerceIn(0f, 1f) * nMax
        val tg = ((g - domainMin[1]) / spanG).coerceIn(0f, 1f) * nMax
        val tb = ((b - domainMin[2]) / spanB).coerceIn(0f, 1f) * nMax

        val r0 = floor(tr).toInt().coerceIn(0, n - 1)
        val g0 = floor(tg).toInt().coerceIn(0, n - 1)
        val b0 = floor(tb).toInt().coerceIn(0, n - 1)
        val r1 = min(r0 + 1, n - 1)
        val g1 = min(g0 + 1, n - 1)
        val b1 = min(b0 + 1, n - 1)

        val fr = tr - r0
        val fg = tg - g0
        val fb = tb - b0

        fun fetch(ri: Int, gi: Int, bi: Int): FloatArray {
            val col = bi % layout.cols
            val row = bi / layout.cols
            val px = col * n + ri.coerceIn(0, n - 1)
            val py = row * n + gi.coerceIn(0, n - 1)
            val argb = pixels[py * layout.width + px]
            return floatArrayOf(
                ((argb ushr 16) and 0xFF) / 255f,
                ((argb ushr 8) and 0xFF) / 255f,
                (argb and 0xFF) / 255f,
            )
        }

        fun lerp3(a: FloatArray, c: FloatArray, t: Float): FloatArray = floatArrayOf(
            a[0] + (c[0] - a[0]) * t,
            a[1] + (c[1] - a[1]) * t,
            a[2] + (c[2] - a[2]) * t,
        )

        val c000 = fetch(r0, g0, b0)
        val c100 = fetch(r1, g0, b0)
        val c010 = fetch(r0, g1, b0)
        val c110 = fetch(r1, g1, b0)
        val c001 = fetch(r0, g0, b1)
        val c101 = fetch(r1, g0, b1)
        val c011 = fetch(r0, g1, b1)
        val c111 = fetch(r1, g1, b1)

        val c00 = lerp3(c000, c100, fr)
        val c10 = lerp3(c010, c110, fr)
        val c01 = lerp3(c001, c101, fr)
        val c11 = lerp3(c011, c111, fr)
        val c0 = lerp3(c00, c10, fg)
        val c1 = lerp3(c01, c11, fg)
        val out = lerp3(c0, c1, fb)
        return Triple(out[0], out[1], out[2])
    }

    /** Convenience trilinear lookup directly on an unpacked [CubeLut]. */
    fun sampleTrilinear(lut: CubeLut, r: Float, g: Float, b: Float): Triple<Float, Float, Float> =
        sampleTrilinearPacked(
            pixels = packToArgbPixels(lut),
            layout = layoutFor(lut.size),
            domainMin = lut.domainMin,
            domainMax = lut.domainMax,
            r = r,
            g = g,
            b = b,
        )
}
