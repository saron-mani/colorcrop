package app.colorcrop.editor.engine.raster

import android.graphics.Bitmap
import app.colorcrop.editor.engine.math.PortraitMath
import app.colorcrop.editor.engine.model.FacePose

/**
 * On-device Portrait mask generator (no ML SDK):
 *
 * 1. Evaluates the YCbCr gaussian skin gate ([PortraitMath.skinProbability])
 *    for every pixel of the source.
 * 2. Estimates the face box from skin probability moments unless a face pose
 *    is supplied.
 * 3. Packs the RGB mask consumed by `tool:portrait`:
 *    `R = skin probability`, `G = elliptical face spotlight`,
 *    `B = two eye blobs`.
 *
 * Heuristic limitation: the ellipse is derived from skin-colour clustering,
 * so heavy occlusion, extreme lighting or non-skin-toned subjects can shift
 * the box; the spotlight and eye clarity still stay confined to the mask.
 */
object PortraitMask {
    fun render(source: Bitmap, facePose: FacePose? = null): Bitmap {
        val w = source.width
        val h = source.height
        val srcPixels = IntArray(w * h)
        source.getPixels(srcPixels, 0, w, 0, 0, w, h)

        val skin = FloatArray(w * h)
        for (i in srcPixels.indices) {
            val px = srcPixels[i]
            skin[i] = PortraitMath.skinProbability(
                ((px ushr 16) and 0xFF) / 255f,
                ((px ushr 8) and 0xFF) / 255f,
                (px and 0xFF) / 255f,
            )
        }
        val face = facePose
            ?: PortraitMath.estimateFacePose(w, h, skin)
            ?: FacePose(cx = 0.5, cy = 0.45, rx = 0.28, ry = 0.34)

        val outPixels = IntArray(w * h)
        for (y in 0 until h) {
            val ny = (y + 0.5) / h
            for (x in 0 until w) {
                val nx = (x + 0.5) / w
                val idx = y * w + x
                val r = (skin[idx] * 255f).toInt().coerceIn(0, 255)
                val g = (PortraitMath.ellipseWeight(nx, ny, face) * 255f).toInt().coerceIn(0, 255)
                val b = (PortraitMath.eyeWeight(nx, ny, face) * 255f).toInt().coerceIn(0, 255)
                outPixels[idx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(outPixels, 0, w, 0, 0, w, h)
        return out
    }
}
