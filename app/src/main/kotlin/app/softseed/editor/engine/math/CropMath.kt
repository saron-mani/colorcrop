package app.softseed.editor.engine.math

import app.softseed.editor.engine.model.Point2D
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sin

data class CropRect(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top

    companion object {
        val FULL = CropRect(0.0, 0.0, 1.0, 1.0)
    }
}

data class SizeI(val width: Int, val height: Int)

/**
 * Pure crop math shared by the overlay, the AGSL crop uniform setup and tests.
 * Mirrors `web/src/ui/ToolPanel.tsx` aspect presets and `crop.frag.glsl` UV mapping.
 */
object CropMath {
    fun normalizeRotate90(rot: Int): Int = ((rot % 4) + 4) % 4

    fun nextRotate90(rot: Int): Int = (normalizeRotate90(rot) + 1) % 4

    /** Dimensions of the source after the 90° clockwise rotation. */
    fun rotatedSize(width: Int, height: Int, rotate90: Int): SizeI {
        val rot = normalizeRotate90(rotate90)
        return if (rot % 2 == 1) SizeI(height, width) else SizeI(width, height)
    }

    /** Clamp a rect to [0, 1] keeping at least [minSize] in each axis. */
    fun clampRect(rect: CropRect, minSize: Double = 0.05): CropRect {
        val minSpan = minSize.coerceIn(0.0, 1.0)
        val left = rect.left.coerceIn(0.0, 1.0 - minSpan)
        val right = rect.right.coerceIn(left + minSpan, 1.0)
        val top = rect.top.coerceIn(0.0, 1.0 - minSpan)
        val bottom = rect.bottom.coerceIn(top + minSpan, 1.0)
        return CropRect(left, top, right, bottom)
    }

    /** Output pixel size for the crop pass (same formula as NativePipeline/WebGL). */
    fun cropOutputSize(width: Int, height: Int, rotate90: Int, rect: CropRect): SizeI {
        val base = rotatedSize(width, height, rotate90)
        val outW = max(1, round(base.width * max(0.05, rect.right - rect.left)).toInt())
        val outH = max(1, round(base.height * max(0.05, rect.bottom - rect.top)).toInt())
        return SizeI(outW, outH)
    }

    fun targetAspect(aspect: String): Double? = when (aspect) {
        "1:1" -> 1.0
        "4:3" -> 4.0 / 3.0
        "3:2" -> 3.0 / 2.0
        "16:9" -> 16.0 / 9.0
        "4:5" -> 4.0 / 5.0
        else -> null // "free"
    }

    /**
     * Largest centered crop rect for an aspect preset, computed in the
     * post-rotate90 frame exactly like `web/src/ui/ToolPanel.tsx`.
     */
    fun rectForAspect(imageWidth: Int, imageHeight: Int, rotate90: Int, aspect: String): CropRect {
        val base = rotatedSize(imageWidth, imageHeight, rotate90)
        val imgRatio = base.width.toDouble() / max(1, base.height).toDouble()
        val targetRatio = targetAspect(aspect) ?: return CropRect.FULL
        var w = 1.0
        var h = 1.0
        if (targetRatio > imgRatio) h = imgRatio / targetRatio else w = targetRatio / imgRatio
        val left = (1.0 - w) / 2.0
        val top = (1.0 - h) / 2.0
        return CropRect(left, top, left + w, top + h)
    }

    /** Flips a normalized top-down point. */
    fun flipPoint(p: Point2D, flipH: Boolean, flipV: Boolean): Point2D = Point2D(
        x = if (flipH) 1.0 - p.x else p.x,
        y = if (flipV) 1.0 - p.y else p.y,
    )

    /** Rotates a normalized top-down point 90° clockwise once. */
    fun rotatePoint90Cw(p: Point2D): Point2D = Point2D(1.0 - p.y, p.x)

    fun rotatePoint90Cw(p: Point2D, rotate90: Int): Point2D {
        var out = p
        repeat(normalizeRotate90(rotate90)) { out = rotatePoint90Cw(out) }
        return out
    }

    /**
     * Maps a top-down normalized output coordinate of the crop pass back to the
     * top-down normalized source coordinate (matches `crop.frag.glsl`, minus the
     * GL Y-flip which the GPU layer applies at texture sample time).
     */
    fun cropTopDownUv(
        output: Point2D,
        rect: CropRect,
        rotate90: Int,
        flipH: Boolean,
        flipV: Boolean,
        straightenDeg: Double,
        srcWidth: Int,
        srcHeight: Int,
    ): Point2D {
        val rot = normalizeRotate90(rotate90)
        var x = output.x
        var y = output.y
        if (flipH) x = 1.0 - x
        if (flipV) y = 1.0 - y

        var rotUv = Point2D(
            x = rect.left + (rect.right - rect.left) * x,
            y = rect.top + (rect.bottom - rect.top) * y,
        )

        val straightenRad = straightenDeg * PI / 180.0
        if (abs(straightenRad) > 1e-4) {
            val rotAspect = if (rot == 1 || rot == 3) {
                srcHeight.toDouble() / max(1, srcWidth).toDouble()
            } else {
                srcWidth.toDouble() / max(1, srcHeight).toDouble()
            }
            var cx = (rotUv.x - 0.5) * rotAspect
            var cy = rotUv.y - 0.5
            val c = cos(-straightenRad)
            val s = sin(-straightenRad)
            val scale = 1.0 / max(abs(c) + abs(s) / rotAspect, abs(c) + abs(s) * rotAspect)
            val spunX = (cx * c - cy * s) * scale
            val spunY = (cx * s + cy * c) * scale
            cx = spunX / rotAspect
            cy = spunY
            rotUv = Point2D(cx + 0.5, cy + 0.5)
        }

        val srcTopDown = when (rot) {
            1 -> Point2D(rotUv.y, 1.0 - rotUv.x)
            2 -> Point2D(1.0 - rotUv.x, 1.0 - rotUv.y)
            3 -> Point2D(1.0 - rotUv.y, rotUv.x)
            else -> rotUv
        }
        return srcTopDown
    }
}
