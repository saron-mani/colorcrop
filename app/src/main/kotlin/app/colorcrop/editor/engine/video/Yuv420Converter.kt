package app.colorcrop.editor.engine.video

import java.nio.ByteBuffer

/**
 * Allocation-free ARGB -> YUV420 converter used by [AgslVideoExporter] when a
 * software encoder falls back from `COLOR_FormatSurface` to
 * `COLOR_FormatYUV420Flexible`.
 *
 * Uses BT.601 studio-range coefficients with fixed-point integer math (no
 * per-pixel allocations). Output dimensions are rounded down to even values
 * so 4:2:0 subsampling stays aligned.
 */
object Yuv420Converter {

    /**
     * Writes an ARGB `IntArray` into a contiguous NV12 [ByteBuffer] (Y plane,
     * then interleaved U/V plane). The buffer capacity must be at least
     * `width * height * 3 / 2`.
     */
    fun argbToNv12(
        argb: IntArray,
        width: Int,
        height: Int,
        out: ByteBuffer,
    ) {
        val evenW = width and -2
        val evenH = height and -2
        val ySize = evenW * evenH
        val needed = ySize + (ySize ushr 1)
        require(out.capacity() >= needed) { "NV12 buffer too small: ${out.capacity()} < $needed" }
        out.clear()

        // Y plane
        var yIdx = 0
        for (y in 0 until evenH) {
            val rowOff = y * width
            for (x in 0 until evenW) {
                val c = argb[rowOff + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val luma = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                out.put(yIdx++, luma.coerceIn(0, 255).toByte())
            }
        }

        // Interleaved UV plane (2x2 average chroma subsampling)
        var uvIdx = ySize
        for (y in 0 until evenH step 2) {
            val row0 = y * width
            val row1 = (y + 1) * width
            for (x in 0 until evenW step 2) {
                val c00 = argb[row0 + x]
                val c01 = argb[row0 + x + 1]
                val c10 = argb[row1 + x]
                val c11 = argb[row1 + x + 1]
                val r = (((c00 ushr 16) and 0xFF) + ((c01 ushr 16) and 0xFF) +
                    ((c10 ushr 16) and 0xFF) + ((c11 ushr 16) and 0xFF) + 2) ushr 2
                val g = (((c00 ushr 8) and 0xFF) + ((c01 ushr 8) and 0xFF) +
                    ((c10 ushr 8) and 0xFF) + ((c11 ushr 8) and 0xFF) + 2) ushr 2
                val b = ((c00 and 0xFF) + (c01 and 0xFF) +
                    (c10 and 0xFF) + (c11 and 0xFF) + 2) ushr 2
                val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                out.put(uvIdx++, u.coerceIn(0, 255).toByte())
                out.put(uvIdx++, v.coerceIn(0, 255).toByte())
            }
        }
        out.position(0)
        out.limit(needed)
    }

    /**
     * Writes an ARGB `IntArray` into three `android.media.Image` YUV420 planes
     * (handles arbitrary row/pixel strides for both planar I420 and semi-planar
     * NV12/NV21 `COLOR_FormatYUV420Flexible` buffers).
     */
    fun argbToYuv420Planes(
        argb: IntArray,
        width: Int,
        height: Int,
        yBuf: ByteBuffer,
        yRowStride: Int,
        yPixelStride: Int,
        uBuf: ByteBuffer,
        uRowStride: Int,
        uPixelStride: Int,
        vBuf: ByteBuffer,
        vRowStride: Int,
        vPixelStride: Int,
    ) {
        val evenW = width and -2
        val evenH = height and -2
        for (y in 0 until evenH) {
            val rowOff = y * width
            val yRowPos = y * yRowStride
            for (x in 0 until evenW) {
                val c = argb[rowOff + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val luma = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yBuf.put(yRowPos + x * yPixelStride, luma.coerceIn(0, 255).toByte())
            }
        }
        for (y in 0 until evenH step 2) {
            val row0 = y * width
            val row1 = (y + 1) * width
            val halfY = y ushr 1
            val uRowPos = halfY * uRowStride
            val vRowPos = halfY * vRowStride
            for (x in 0 until evenW step 2) {
                val halfX = x ushr 1
                val c00 = argb[row0 + x]
                val c01 = argb[row0 + x + 1]
                val c10 = argb[row1 + x]
                val c11 = argb[row1 + x + 1]
                val r = (((c00 ushr 16) and 0xFF) + ((c01 ushr 16) and 0xFF) +
                    ((c10 ushr 16) and 0xFF) + ((c11 ushr 16) and 0xFF) + 2) ushr 2
                val g = (((c00 ushr 8) and 0xFF) + ((c01 ushr 8) and 0xFF) +
                    ((c10 ushr 8) and 0xFF) + ((c11 ushr 8) and 0xFF) + 2) ushr 2
                val b = ((c00 and 0xFF) + (c01 and 0xFF) +
                    (c10 and 0xFF) + (c11 and 0xFF) + 2) ushr 2
                val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                uBuf.put(uRowPos + halfX * uPixelStride, u.coerceIn(0, 255).toByte())
                vBuf.put(vRowPos + halfX * vPixelStride, v.coerceIn(0, 255).toByte())
            }
        }
    }

    /**
     * Writes an ARGB `IntArray` into a contiguous planar I420 [ByteBuffer]
     * (Y, then U, then V). The buffer capacity must be at least
     * `width * height * 3 / 2`.
     */
    fun argbToI420(
        argb: IntArray,
        width: Int,
        height: Int,
        out: ByteBuffer,
    ) {
        val evenW = width and -2
        val evenH = height and -2
        val ySize = evenW * evenH
        val cSize = ySize ushr 2
        val needed = ySize + cSize * 2
        require(out.capacity() >= needed) { "I420 buffer too small: ${out.capacity()} < $needed" }
        out.clear()
        val uBase = ySize
        val vBase = ySize + cSize
        var yIdx = 0
        for (y in 0 until evenH) {
            val rowOff = y * width
            for (x in 0 until evenW) {
                val c = argb[rowOff + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                out.put(yIdx++, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255).toByte())
            }
        }
        var cIdx = 0
        for (y in 0 until evenH step 2) {
            val row0 = y * width
            val row1 = (y + 1) * width
            for (x in 0 until evenW step 2) {
                val c00 = argb[row0 + x]
                val c01 = argb[row0 + x + 1]
                val c10 = argb[row1 + x]
                val c11 = argb[row1 + x + 1]
                val r = (((c00 ushr 16) and 0xFF) + ((c01 ushr 16) and 0xFF) +
                    ((c10 ushr 16) and 0xFF) + ((c11 ushr 16) and 0xFF) + 2) ushr 2
                val g = (((c00 ushr 8) and 0xFF) + ((c01 ushr 8) and 0xFF) +
                    ((c10 ushr 8) and 0xFF) + ((c11 ushr 8) and 0xFF) + 2) ushr 2
                val b = ((c00 and 0xFF) + (c01 and 0xFF) +
                    (c10 and 0xFF) + (c11 and 0xFF) + 2) ushr 2
                out.put(uBase + cIdx, (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte())
                out.put(vBase + cIdx, (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte())
                cIdx++
            }
        }
        out.position(0)
        out.limit(needed)
    }
}
