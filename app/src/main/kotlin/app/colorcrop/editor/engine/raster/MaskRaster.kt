package app.colorcrop.editor.engine.raster

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import app.colorcrop.editor.engine.gpu.AuxFrame
import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.LayerMask
import app.colorcrop.editor.engine.model.LayerMaskSupport
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Rasterizes normalized brush strokes into an RGBA bitmap mask, mirroring the
 * web `renderBrushMaskCanvas` and the native reference: soft radial dabs
 * along polylines with optional hard core (`hardness`), and CLEAR blending for
 * eraser strokes.
 */
object MaskRaster {
    /**
     * Rasterizes a [LayerMask] with its normalized offset and optional tile
     * [auxFrame] mapping applied in full-frame UV space. When
     * [LayerMask.hasSecondaryBlend] is true, cross-blends primary and secondary
     * effective alpha (`mix(effA, effB, blendT)`) row-by-row with minimal heap
     * usage and recycles the temporary secondary bitmap immediately.
     */
    fun renderLayerMaskBitmap(
        width: Int,
        height: Int,
        mask: LayerMask,
        auxFrame: AuxFrame? = null,
    ): Bitmap {
        val w = max(1, width)
        val h = max(1, height)
        val primary = renderShiftedMask(w, h, mask.strokes, mask.offsetX, mask.offsetY, auxFrame)
        val secondaryStrokes = mask.secondaryStrokes
        if (!mask.hasSecondaryBlend || secondaryStrokes == null) {
            return primary
        }
        val secondary = renderShiftedMask(w, h, secondaryStrokes, mask.secondaryOffsetX, mask.secondaryOffsetY, auxFrame)
        try {
            val ti = (mask.blendT.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val invT = 255 - ti
            val rowA = IntArray(w)
            val rowB = IntArray(w)
            val invA = mask.inverted
            val invB = mask.secondaryInverted
            for (y in 0 until h) {
                primary.getPixels(rowA, 0, w, 0, y, w, 1)
                secondary.getPixels(rowB, 0, w, 0, y, w, 1)
                for (x in 0 until w) {
                    val rawA = rowA[x] ushr 24
                    val rawB = rowB[x] ushr 24
                    val effA = if (invA) 255 - rawA else rawA
                    val effB = if (invB) 255 - rawB else rawB
                    val mixed = (effA * invT + effB * ti + 127) / 255
                    rowA[x] = (mixed shl 24) or 0x00FFFFFF
                }
                primary.setPixels(rowA, 0, w, 0, y, w, 1)
            }
            return primary
        } catch (t: Throwable) {
            if (!primary.isRecycled) primary.recycle()
            throw t
        } finally {
            if (!secondary.isRecycled) secondary.recycle()
        }
    }

    private fun renderShiftedMask(
        width: Int,
        height: Int,
        strokes: List<BrushStroke>,
        offsetX: Double,
        offsetY: Double,
        auxFrame: AuxFrame?,
    ): Bitmap {
        val shifted = LayerMaskSupport.offsetStrokes(strokes, offsetX, offsetY)
        val mapped = if (auxFrame != null) auxFrame.transformStrokes(shifted) else shifted
        return renderBrushMaskBitmap(width, height, mapped)
    }

    fun renderBrushMaskBitmap(width: Int, height: Int, strokes: List<BrushStroke>): Bitmap {
        val w = max(1, width)
        val h = max(1, height)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (strokes.isEmpty()) return bitmap
        val canvas = Canvas(bitmap)
        val minDim = max(1, min(w, h)).toFloat()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        for (stroke in strokes) {
            if (stroke.points.isEmpty() || stroke.flow <= 0.0) continue
            val radiusPx = max(2f, (stroke.size * minDim * 0.5).toFloat())
            val hardness = stroke.hardness.toFloat().coerceIn(0f, 1f)
            val flow = stroke.flow.toFloat().coerceIn(0.01f, 1f)
            paint.blendMode = if (stroke.eraser) BlendMode.CLEAR else BlendMode.SRC_OVER
            val stepDist = max(1.5f, radiusPx * 0.25f)

            fun stampAt(px: Float, py: Float) {
                val innerR = radiusPx * hardness * 0.85f
                val alpha = (flow * 255).toInt().coerceIn(0, 255)
                paint.shader = RadialGradient(
                    px, py, radiusPx,
                    intArrayOf(
                        Color.argb(alpha, 255, 255, 255),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf((innerR / radiusPx).coerceIn(0f, 1f), 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(px, py, radiusPx, paint)
            }

            val first = stroke.points.first()
            stampAt((first.x * w).toFloat(), (first.y * h).toFloat())
            for (i in 1 until stroke.points.size) {
                val a = stroke.points[i - 1]
                val b = stroke.points[i]
                val ax = a.x * w
                val ay = a.y * h
                val bx = b.x * w
                val by = b.y * h
                val dist = hypot(bx - ax, by - ay)
                val steps = max(1, ceil(dist / stepDist).toInt())
                for (s in 1..steps) {
                    val t = s.toFloat() / steps
                    stampAt((ax + (bx - ax) * t).toFloat(), (ay + (by - ay) * t).toFloat())
                }
            }
            paint.shader = null
            paint.blendMode = null
        }
        return bitmap
    }
}
