package app.colorcrop.editor.engine.math

import android.graphics.Bitmap
import java.util.ArrayDeque

/**
 * On-device inpainting for Healing + Expand "smart fill" (pure Kotlin, no NDK).
 *
 * Multi-source BFS onion-peel fill ordered by distance from known pixels, then
 * three diffusion smoothing passes over the filled region. This is a
 * Telea-style approximation; large holes stay soft — documented limitation.
 */
object Inpaint {
    /**
     * Pure ARGB pixel implementation (JVM-testable).
     *
     * @param source ARGB pixels (width * height), not mutated
     * @param holeMask true marks pixels to fill
     * @return new ARGB pixel array with holes filled
     */
    fun inpaintArgb(
        width: Int,
        height: Int,
        source: IntArray,
        holeMask: BooleanArray,
    ): IntArray {
        require(width > 0 && height > 0) { "inpaint dimensions must be positive" }
        require(source.size == width * height && holeMask.size == width * height) {
            "inpaint array sizes must match width * height"
        }
        val w = width
        val h = height
        val src = source.copyOf()
        val mask = BooleanArray(w * h) { holeMask[it] }
        val holeCount = mask.count { it }
        if (holeCount == 0) return src

        val filled = BooleanArray(w * h) { !mask[it] }
        val dist = FloatArray(w * h) { Float.POSITIVE_INFINITY }
        val queue = ArrayDeque<Int>()
        // BFS layers from the hole boundary inward.
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                if (!mask[idx]) continue
                val border = x == 0 || y == 0 || x == w - 1 || y == h - 1 ||
                    !mask[idx - 1] || !mask[idx + 1] || !mask[idx - w] || !mask[idx + w]
                if (border) {
                    dist[idx] = 0f
                    queue.addLast(idx)
                }
            }
        }
        val order = ArrayList<Int>(holeCount)
        while (queue.isNotEmpty()) {
            val idx = queue.removeFirst()
            order.add(idx)
            val x = idx % w
            val y = idx / w
            val d = dist[idx]
            if (x > 0 && mask[idx - 1] && dist[idx - 1].isInfinite()) {
                dist[idx - 1] = d + 1f
                queue.addLast(idx - 1)
            }
            if (x < w - 1 && mask[idx + 1] && dist[idx + 1].isInfinite()) {
                dist[idx + 1] = d + 1f
                queue.addLast(idx + 1)
            }
            if (y > 0 && mask[idx - w] && dist[idx - w].isInfinite()) {
                dist[idx - w] = d + 1f
                queue.addLast(idx - w)
            }
            if (y < h - 1 && mask[idx + w] && dist[idx + w].isInfinite()) {
                dist[idx + w] = d + 1f
                queue.addLast(idx + w)
            }
        }
        // Any unreachable holes (mask covering everything) fall back to index order.
        if (order.size < holeCount) {
            for (idx in mask.indices) {
                if (mask[idx] && dist[idx].isInfinite()) order.add(idx)
            }
        }

        val neighbourIdx = IntArray(8)
        val neighbourX = IntArray(8)
        val neighbourY = IntArray(8)
        // Fill in distance order using already-known neighbours (inverse-distance weighted).
        for (idx in order) {
            val x = idx % w
            val y = idx / w
            neighbourIdx[0] = idx - 1; neighbourX[0] = x - 1; neighbourY[0] = y
            neighbourIdx[1] = idx + 1; neighbourX[1] = x + 1; neighbourY[1] = y
            neighbourIdx[2] = idx - w; neighbourX[2] = x; neighbourY[2] = y - 1
            neighbourIdx[3] = idx + w; neighbourX[3] = x; neighbourY[3] = y + 1
            neighbourIdx[4] = idx - w - 1; neighbourX[4] = x - 1; neighbourY[4] = y - 1
            neighbourIdx[5] = idx - w + 1; neighbourX[5] = x + 1; neighbourY[5] = y - 1
            neighbourIdx[6] = idx + w - 1; neighbourX[6] = x - 1; neighbourY[6] = y + 1
            neighbourIdx[7] = idx + w + 1; neighbourX[7] = x + 1; neighbourY[7] = y + 1

            var weightSum = 0f
            var rSum = 0f
            var gSum = 0f
            var bSum = 0f
            var aSum = 0f
            val weight = 1f / (1f + dist[idx].coerceAtMost(64f) * 0.15f)
            for (k in 0 until 8) {
                val nx = neighbourX[k]
                val ny = neighbourY[k]
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                val nidx = neighbourIdx[k]
                if (!filled[nidx]) continue
                val px = src[nidx]
                rSum += ((px ushr 16) and 0xFF) * weight
                gSum += ((px ushr 8) and 0xFF) * weight
                bSum += (px and 0xFF) * weight
                aSum += ((px ushr 24) and 0xFF) * weight
                weightSum += weight
            }
            src[idx] = if (weightSum > 0f) {
                val inv = 1f / weightSum
                ((aSum * inv).toInt().coerceIn(0, 255) shl 24) or
                    ((rSum * inv).toInt().coerceIn(0, 255) shl 16) or
                    ((gSum * inv).toInt().coerceIn(0, 255) shl 8) or
                    (bSum * inv).toInt().coerceIn(0, 255)
            } else {
                0xFF000000.toInt()
            }
            filled[idx] = true
        }

        // Diffusion smoothing inside the filled region to hide seams.
        repeat(3) {
            val snapshot = src.copyOf()
            for (idx in order) {
                val x = idx % w
                val y = idx / w
                var count = 0
                var rSum = 0
                var gSum = 0
                var bSum = 0
                if (x > 0) {
                    val px = snapshot[idx - 1]
                    rSum += (px ushr 16) and 0xFF; gSum += (px ushr 8) and 0xFF; bSum += px and 0xFF; count++
                }
                if (x < w - 1) {
                    val px = snapshot[idx + 1]
                    rSum += (px ushr 16) and 0xFF; gSum += (px ushr 8) and 0xFF; bSum += px and 0xFF; count++
                }
                if (y > 0) {
                    val px = snapshot[idx - w]
                    rSum += (px ushr 16) and 0xFF; gSum += (px ushr 8) and 0xFF; bSum += px and 0xFF; count++
                }
                if (y < h - 1) {
                    val px = snapshot[idx + w]
                    rSum += (px ushr 16) and 0xFF; gSum += (px ushr 8) and 0xFF; bSum += px and 0xFF; count++
                }
                if (count > 0) {
                    val cur = snapshot[idx]
                    val a = cur ushr 24
                    val mixedR = ((cur ushr 16) and 0xFF) / 2 + (rSum / count) / 2
                    val mixedG = ((cur ushr 8) and 0xFF) / 2 + (gSum / count) / 2
                    val mixedB = (cur and 0xFF) / 2 + (bSum / count) / 2
                    src[idx] = (a shl 24) or (mixedR shl 16) or (mixedG shl 8) or mixedB
                }
            }
        }
        return src
    }

    /**
     * @param source source bitmap
     * @param holeMask same-size bitmap; alpha > 0 marks pixels to fill
     * @return new bitmap with holes filled (source unchanged)
     */
    fun inpaint(source: Bitmap, holeMask: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        require(holeMask.width == w && holeMask.height == h) {
            "inpaint mask size must match source"
        }
        val srcPixels = IntArray(w * h)
        source.getPixels(srcPixels, 0, w, 0, 0, w, h)
        val maskPixels = IntArray(w * h)
        holeMask.getPixels(maskPixels, 0, w, 0, 0, w, h)
        val hole = BooleanArray(w * h) { ((maskPixels[it] ushr 24) and 0xFF) > 0 }
        val outPixels = inpaintArgb(w, h, srcPixels, hole)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(outPixels, 0, w, 0, 0, w, h)
        return out
    }
}
