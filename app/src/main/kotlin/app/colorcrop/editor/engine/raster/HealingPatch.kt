package app.colorcrop.editor.engine.raster

import android.graphics.Bitmap
import app.colorcrop.editor.engine.math.Inpaint
import app.colorcrop.editor.engine.model.BrushStroke

/**
 * On-device Healing patch generator.
 *
 * 1. Rasterizes the healing strokes with [MaskRaster] into a soft hole mask.
 * 2. Fills the hole pixels with [Inpaint] (distance-ordered onion-peel +
 *    diffusion; no NDK, no network).
 * 3. Returns a same-size ARGB patch bitmap whose RGB is the inpainted content
 *    and whose alpha is the original soft stroke mask, so the GPU
 *    `overlayAlpha`-style pass feathers the patch into the photo.
 *
 * The patch is produced at the current render resolution (preview while
 * scrubbing, full resolution on export). Large holes come out soft — a
 * documented Telea-style approximation, not a generative fill.
 */
object HealingPatch {
    fun render(source: Bitmap, strokes: List<BrushStroke>): Bitmap {
        val w = source.width
        val h = source.height
        val mask = MaskRaster.renderBrushMaskBitmap(w, h, strokes)
        val srcPixels = IntArray(w * h)
        source.getPixels(srcPixels, 0, w, 0, 0, w, h)
        val maskPixels = IntArray(w * h)
        mask.getPixels(maskPixels, 0, w, 0, 0, w, h)

        val hole = BooleanArray(w * h) { ((maskPixels[it] ushr 24) and 0xFF) > 8 }
        val filled = Inpaint.inpaintArgb(w, h, srcPixels, hole)

        val patch = IntArray(w * h) { idx ->
            val alpha = (maskPixels[idx] ushr 24) and 0xFF
            if (alpha == 0) 0 else (alpha shl 24) or (filled[idx] and 0x00FFFFFF)
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(patch, 0, w, 0, 0, w, h)
        return out
    }
}
