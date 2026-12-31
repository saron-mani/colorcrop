package app.colorcrop.editor.engine.raster

import android.graphics.Bitmap
import app.colorcrop.editor.engine.math.ExpandPads
import app.colorcrop.editor.engine.math.Inpaint

/**
 * On-device Expand "smart fill".
 *
 * Builds the padded frame with the source centered at `(left, top)`, marks the
 * new border region as a hole and fills it with [Inpaint] so the added margins
 * continue the photo's edge colours and gradients instead of a flat clamp
 * stretch. The GPU `tool:expand` pass samples the result through the existing
 * passthrough/overlay path; when the smart-fill bitmap is not ready the
 * shader falls back to its clamped-stretch branch.
 *
 * Limitation: diffusion continuations are soft further from the edge — this
 * is a deterministic on-device fill, not a generative outpainting model.
 */
object ExpandSmartFill {
    fun render(source: Bitmap, pads: ExpandPads): Bitmap {
        if (pads.isEmpty) return source.copy(Bitmap.Config.ARGB_8888, false)
        val srcW = source.width
        val srcH = source.height
        val outW = pads.outputWidth(srcW)
        val outH = pads.outputHeight(srcH)

        val padded = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(padded)
        canvas.drawBitmap(source, pads.left.toFloat(), pads.top.toFloat(), null)

        val holeMask = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val holePixels = IntArray(outW * outH)
        for (y in 0 until outH) {
            val insideY = y >= pads.top && y < pads.top + srcH
            for (x in 0 until outW) {
                val inside = insideY && x >= pads.left && x < pads.left + srcW
                holePixels[y * outW + x] = if (inside) 0 else 0xFFFFFFFF.toInt()
            }
        }
        holeMask.setPixels(holePixels, 0, outW, 0, 0, outW, outH)
        return Inpaint.inpaint(padded, holeMask)
    }
}
