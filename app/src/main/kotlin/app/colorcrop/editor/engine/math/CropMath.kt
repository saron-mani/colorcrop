package app.colorcrop.editor.engine.math

import app.colorcrop.editor.engine.model.Point2D
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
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

/** Handle hit by a stage touch on the crop overlay. */
enum class CropHandle {
    NONE,
    MOVE,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    LEFT,
    RIGHT,
    TOP,
    BOTTOM,
}

data class SizeI(val width: Int, val height: Int)

/**
 * Pure crop math shared by the overlay, the AGSL crop uniform setup and tests.
 * Mirrors `web/src/ui/ToolPanel.tsx` aspect presets and `crop.frag.glsl` UV mapping.
 */
object CropMath {
    /** Smallest allowed normalized crop span (matches the shader/StackGeometry floor). */
    const val MIN_SPAN = 0.05

    /** Total touch target size (dp) for crop corner/edge handles. */
    const val HANDLE_HIT_DP = 40f

    fun normalizeRotate90(rot: Int): Int = ((rot % 4) + 4) % 4

    fun nextRotate90(rot: Int): Int = (normalizeRotate90(rot) + 1) % 4

    /** Dimensions of the source after the 90° clockwise rotation. */
    fun rotatedSize(width: Int, height: Int, rotate90: Int): SizeI {
        val rot = normalizeRotate90(rotate90)
        return if (rot % 2 == 1) SizeI(height, width) else SizeI(width, height)
    }

    /** Physical width/height aspect of the post-rotate90 frame. */
    fun frameAspect(imageWidth: Int, imageHeight: Int, rotate90: Int): Double {
        val base = rotatedSize(imageWidth, imageHeight, rotate90)
        return base.width.toDouble() / max(1, base.height).toDouble()
    }

    /** Clamp a rect to [0, 1] keeping at least [minSize] in each axis. */
    fun clampRect(rect: CropRect, minSize: Double = MIN_SPAN): CropRect {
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
        val outW = max(1, round(base.width * max(MIN_SPAN, rect.right - rect.left)).toInt())
        val outH = max(1, round(base.height * max(MIN_SPAN, rect.bottom - rect.top)).toInt())
        return SizeI(outW, outH)
    }

    /** Reads left/top/right/bottom out of a crop layer/draft params map. */
    fun rectFromParams(params: Map<String, Any?>): CropRect = CropRect(
        left = (params["left"] as? Number)?.toDouble() ?: 0.0,
        top = (params["top"] as? Number)?.toDouble() ?: 0.0,
        right = (params["right"] as? Number)?.toDouble() ?: 1.0,
        bottom = (params["bottom"] as? Number)?.toDouble() ?: 1.0,
    )

    /** Patch for the four rect params (doubles, JSON-round-trippable). */
    fun rectPatch(rect: CropRect): LinkedHashMap<String, Any?> = linkedMapOf(
        "left" to rect.left,
        "top" to rect.top,
        "right" to rect.right,
        "bottom" to rect.bottom,
    )

    /**
     * Pixel width/height ratio for the numeric presets. `free` and `original`
     * are source dependent and resolve to `null` here; see [lockedAspect].
     */
    fun targetAspect(aspect: String): Double? = when (aspect) {
        "1:1" -> 1.0
        "4:3" -> 4.0 / 3.0
        "3:4" -> 3.0 / 4.0
        "3:2" -> 3.0 / 2.0
        "2:3" -> 2.0 / 3.0
        "16:9" -> 16.0 / 9.0
        "9:16" -> 9.0 / 16.0
        "4:5" -> 4.0 / 5.0
        "5:4" -> 5.0 / 4.0
        else -> null // "free" / "original"
    }

    /**
     * Aspect ratio that locks resize gestures, or `null` for `free`.
     * `original` locks to the post-rotate90 source aspect.
     */
    fun lockedAspect(aspect: String, imageWidth: Int, imageHeight: Int, rotate90: Int): Double? =
        when (aspect) {
            "free" -> null
            "original" -> frameAspect(imageWidth, imageHeight, rotate90)
            else -> targetAspect(aspect)
        }

    /** Horizontal/vertical counterpart of a ratio preset (no-op when unpaired). */
    fun swapAspect(aspect: String): String = when (aspect) {
        "4:3" -> "3:4"
        "3:4" -> "4:3"
        "3:2" -> "2:3"
        "2:3" -> "3:2"
        "16:9" -> "9:16"
        "9:16" -> "16:9"
        "4:5" -> "5:4"
        "5:4" -> "4:5"
        else -> aspect
    }

    /**
     * Largest centered crop rect for an aspect preset, computed in the
     * post-rotate90 frame exactly like `web/src/ui/ToolPanel.tsx`.
     * `original` keeps the whole rotated frame.
     */
    fun rectForAspect(imageWidth: Int, imageHeight: Int, rotate90: Int, aspect: String): CropRect {
        if (aspect == "free" || aspect == "original") return CropRect.FULL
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

    /** Rotates a normalized crop rect 90° clockwise in the rotated frame. */
    fun rotateRect90Cw(rect: CropRect): CropRect =
        CropRect(1.0 - rect.bottom, rect.left, 1.0 - rect.top, rect.right)

    /**
     * Swaps the physical width/height of a free-form rect around its center,
     * scaling down uniformly when the swapped rect would exceed the frame.
     */
    fun swapRectRatio(rect: CropRect, frameAspect: Double): CropRect {
        if (frameAspect <= 0.0) return rect
        var w = rect.height / frameAspect
        var h = rect.width * frameAspect
        if (w > 1.0) {
            val s = 1.0 / w
            w = 1.0
            h *= s
        }
        if (h > 1.0) {
            val s = 1.0 / h
            h = 1.0
            w *= s
        }
        val cx = (rect.left + rect.right) / 2.0
        val cy = (rect.top + rect.bottom) / 2.0
        val left = (cx - w / 2.0).coerceIn(0.0, (1.0 - w).coerceAtLeast(0.0))
        val top = (cy - h / 2.0).coerceIn(0.0, (1.0 - h).coerceAtLeast(0.0))
        return CropRect(left, top, left + w, top + h)
    }

    /**
     * Mirrors a rect for display when the preview is flipped. The crop shader
     * flips output coordinates before applying the rect, so the frame drawn on
     * the live (flipped) preview is the mirrored rect. Involutive.
     */
    fun mirrorRect(rect: CropRect, flipH: Boolean, flipV: Boolean): CropRect {
        var left = rect.left
        var right = rect.right
        var top = rect.top
        var bottom = rect.bottom
        if (flipH) {
            val nl = 1.0 - right
            val nr = 1.0 - left
            left = nl
            right = nr
        }
        if (flipV) {
            val nt = 1.0 - bottom
            val nb = 1.0 - top
            top = nt
            bottom = nb
        }
        return CropRect(left, top, right, bottom)
    }

    /** Translates a rect by a normalized delta, clamped inside [0, 1]. */
    fun panRect(start: CropRect, dxNorm: Double, dyNorm: Double): CropRect {
        val width = start.width.coerceIn(0.0, 1.0)
        val height = start.height.coerceIn(0.0, 1.0)
        val maxLeft = max(0.0, 1.0 - width)
        val maxTop = max(0.0, 1.0 - height)
        val left = (start.left + dxNorm).coerceIn(0.0, maxLeft)
        val top = (start.top + dyNorm).coerceIn(0.0, maxTop)
        return CropRect(left, top, left + width, top + height)
    }

    /**
     * Returns the crop handle at a canvas touch. Corners and edges get a
     * [hitPx] zone (40 dp on the stage) with corner priority; touches inside
     * the frame pan it and touches outside are ignored.
     */
    fun hitTest(
        rect: CropRect,
        touchX: Float,
        touchY: Float,
        widthPx: Float,
        heightPx: Float,
        hitPx: Float,
    ): CropHandle {
        val l = (rect.left * widthPx).toFloat()
        val r = (rect.right * widthPx).toFloat()
        val t = (rect.top * heightPx).toFloat()
        val b = (rect.bottom * heightPx).toFloat()

        var best = CropHandle.NONE
        var bestDist = Float.MAX_VALUE
        fun consider(handle: CropHandle, cx: Float, cy: Float) {
            if (abs(touchX - cx) <= hitPx && abs(touchY - cy) <= hitPx) {
                val d = hypot(touchX - cx, touchY - cy)
                if (d < bestDist) {
                    bestDist = d
                    best = handle
                }
            }
        }
        consider(CropHandle.TOP_LEFT, l, t)
        consider(CropHandle.TOP_RIGHT, r, t)
        consider(CropHandle.BOTTOM_LEFT, l, b)
        consider(CropHandle.BOTTOM_RIGHT, r, b)
        if (best != CropHandle.NONE) return best

        fun edge(handle: CropHandle, distance: Float, withinSpan: Boolean) {
            if (withinSpan && distance <= hitPx && distance < bestDist) {
                bestDist = distance
                best = handle
            }
        }
        edge(CropHandle.TOP, abs(touchY - t), touchX in l..r)
        edge(CropHandle.BOTTOM, abs(touchY - b), touchX in l..r)
        edge(CropHandle.LEFT, abs(touchX - l), touchY in t..b)
        edge(CropHandle.RIGHT, abs(touchX - r), touchY in t..b)
        if (best != CropHandle.NONE) return best

        if (touchX in l..r && touchY in t..b) return CropHandle.MOVE
        return CropHandle.NONE
    }

    /**
     * Resizes [start] by dragging [handle] a normalized delta. `lockedAspectPx`
     * is the desired physical width/height ratio, or `null` for free resize.
     * [frameAspect] is the displayed frame's physical width/height ratio.
     *
     * Free corner/edge drags move only the grabbed edge(s). With a locked
     * ratio, the opposite corner/edge stays anchored and the rect is clamped
     * inside the frame with at least [minSize] in both axes.
     */
    fun resizeRect(
        start: CropRect,
        handle: CropHandle,
        dxNorm: Double,
        dyNorm: Double,
        lockedAspectPx: Double?,
        frameAspect: Double,
        minSize: Double = MIN_SPAN,
    ): CropRect {
        if (handle == CropHandle.NONE) return start
        if (handle == CropHandle.MOVE) return panRect(start, dxNorm, dyNorm)
        val minSpan = minSize.coerceIn(0.0, 1.0)
        val ratio = if (lockedAspectPx != null && lockedAspectPx > 0.0 && frameAspect > 0.0) {
            lockedAspectPx / frameAspect
        } else {
            null
        }

        if (ratio == null) {
            var left = start.left
            var top = start.top
            var right = start.right
            var bottom = start.bottom
            when (handle) {
                CropHandle.TOP_LEFT -> {
                    left = (start.left + dxNorm).coerceIn(0.0, (start.right - minSpan).coerceAtLeast(0.0))
                    top = (start.top + dyNorm).coerceIn(0.0, (start.bottom - minSpan).coerceAtLeast(0.0))
                }
                CropHandle.TOP_RIGHT -> {
                    right = (start.right + dxNorm).coerceIn((start.left + minSpan).coerceAtMost(1.0), 1.0)
                    top = (start.top + dyNorm).coerceIn(0.0, (start.bottom - minSpan).coerceAtLeast(0.0))
                }
                CropHandle.BOTTOM_LEFT -> {
                    left = (start.left + dxNorm).coerceIn(0.0, (start.right - minSpan).coerceAtLeast(0.0))
                    bottom = (start.bottom + dyNorm).coerceIn((start.top + minSpan).coerceAtMost(1.0), 1.0)
                }
                CropHandle.BOTTOM_RIGHT -> {
                    right = (start.right + dxNorm).coerceIn((start.left + minSpan).coerceAtMost(1.0), 1.0)
                    bottom = (start.bottom + dyNorm).coerceIn((start.top + minSpan).coerceAtMost(1.0), 1.0)
                }
                CropHandle.LEFT -> {
                    left = (start.left + dxNorm).coerceIn(0.0, (start.right - minSpan).coerceAtLeast(0.0))
                }
                CropHandle.RIGHT -> {
                    right = (start.right + dxNorm).coerceIn((start.left + minSpan).coerceAtMost(1.0), 1.0)
                }
                CropHandle.TOP -> {
                    top = (start.top + dyNorm).coerceIn(0.0, (start.bottom - minSpan).coerceAtLeast(0.0))
                }
                CropHandle.BOTTOM -> {
                    bottom = (start.bottom + dyNorm).coerceIn((start.top + minSpan).coerceAtMost(1.0), 1.0)
                }
                else -> Unit
            }
            return CropRect(
                left.coerceIn(0.0, 1.0),
                top.coerceIn(0.0, 1.0),
                right.coerceIn(0.0, 1.0),
                bottom.coerceIn(0.0, 1.0),
            )
        }

        val minW = minSpan * max(1.0, ratio)
        val minH = minSpan * max(1.0, 1.0 / ratio)

        val corner = handle == CropHandle.TOP_LEFT || handle == CropHandle.TOP_RIGHT ||
            handle == CropHandle.BOTTOM_LEFT || handle == CropHandle.BOTTOM_RIGHT
        if (corner) {
            val leftEdge = handle == CropHandle.TOP_LEFT || handle == CropHandle.BOTTOM_LEFT
            val topEdge = handle == CropHandle.TOP_LEFT || handle == CropHandle.TOP_RIGHT
            val anchorX = if (leftEdge) start.right else start.left
            val anchorY = if (topEdge) start.bottom else start.top
            val availW = (if (leftEdge) anchorX else 1.0 - anchorX).coerceAtLeast(0.0)
            val availH = (if (topEdge) anchorY else 1.0 - anchorY).coerceAtLeast(0.0)
            val propW = if (leftEdge) start.width - dxNorm else start.width + dxNorm
            val propH = if (topEdge) start.height - dyNorm else start.height + dyNorm
            // Least-squares projection of the dragged corner onto w = ratio * h.
            val projectedH = (ratio * propW + propH) / (ratio * ratio + 1.0)
            val maxW = min(availW, availH * ratio)
            var w = projectedH * ratio
            w = if (maxW < minW) maxW else w.coerceIn(minW, maxW)
            w = w.coerceAtLeast(0.0)
            val h = (w / ratio).coerceAtLeast(0.0)
            val left = if (leftEdge) anchorX - w else anchorX
            val right = if (leftEdge) anchorX else anchorX + w
            val top = if (topEdge) anchorY - h else anchorY
            val bottom = if (topEdge) anchorY else anchorY + h
            return CropRect(
                left.coerceIn(0.0, 1.0),
                top.coerceIn(0.0, 1.0),
                right.coerceIn(0.0, 1.0),
                bottom.coerceIn(0.0, 1.0),
            )
        }

        if (handle == CropHandle.LEFT || handle == CropHandle.RIGHT) {
            val leftEdge = handle == CropHandle.LEFT
            val anchorX = if (leftEdge) start.right else start.left
            val availW = (if (leftEdge) anchorX else 1.0 - anchorX).coerceAtLeast(0.0)
            val propW = if (leftEdge) start.width - dxNorm else start.width + dxNorm
            val maxW = min(availW, ratio)
            var w = propW.coerceAtLeast(0.0)
            w = if (maxW < minW) maxW else w.coerceIn(minW, maxW)
            val h = (w / ratio).coerceIn(0.0, 1.0)
            val cy = (start.top + start.bottom) / 2.0
            val top = (cy - h / 2.0).coerceIn(0.0, (1.0 - h).coerceAtLeast(0.0))
            val bottom = (top + h).coerceIn(0.0, 1.0)
            val left = if (leftEdge) anchorX - w else anchorX
            val right = if (leftEdge) anchorX else anchorX + w
            return CropRect(
                left.coerceIn(0.0, 1.0),
                top.coerceIn(0.0, 1.0),
                right.coerceIn(0.0, 1.0),
                bottom.coerceIn(0.0, 1.0),
            )
        }

        // TOP / BOTTOM edge.
        val topEdge = handle == CropHandle.TOP
        val anchorY = if (topEdge) start.bottom else start.top
        val availH = (if (topEdge) anchorY else 1.0 - anchorY).coerceAtLeast(0.0)
        val propH = if (topEdge) start.height - dyNorm else start.height + dyNorm
        val maxH = min(availH, 1.0 / ratio)
        var h = propH.coerceAtLeast(0.0)
        h = if (maxH < minH) maxH else h.coerceIn(minH, maxH)
        val w = (h * ratio).coerceIn(0.0, 1.0)
        val cx = (start.left + start.right) / 2.0
        val left = (cx - w / 2.0).coerceIn(0.0, (1.0 - w).coerceAtLeast(0.0))
        val right = (left + w).coerceIn(0.0, 1.0)
        val top = if (topEdge) anchorY - h else anchorY
        val bottom = if (topEdge) anchorY else anchorY + h
        return CropRect(
            left.coerceIn(0.0, 1.0),
            top.coerceIn(0.0, 1.0),
            right.coerceIn(0.0, 1.0),
            bottom.coerceIn(0.0, 1.0),
        )
    }

    /**
     * Draft params adjusted so a live crop preview shows the full rotated frame
     * while keeping the stored crop rect. The `fullFrame` flag makes the crop
     * shader map the output over [0,1] and [StackGeometry] ignore the rect
     * spans; straighten then inscribes the full frame (never a tiny stored
     * crop rect), keeping the preview zoom smooth and bounded.
     */
    fun uncroppedParams(params: Map<String, Any?>): LinkedHashMap<String, Any?> =
        LinkedHashMap(params).apply {
            put("fullFrame", true)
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

    /** Physical width/height ratio of the cropped output (post-rotate90, rect applied). */
    fun cropRectAspect(srcWidth: Int, srcHeight: Int, rotate90: Int, rect: CropRect): Double {
        val a = frameAspect(srcWidth, srcHeight, rotate90)
        return a * rect.width / max(1e-9, rect.height)
    }

    /** Maximum straighten angle magnitude in degrees. */
    const val MAX_STRAIGHTEN_DEG = 45.0

    /**
     * Exact, singularity-free auto-inscribe zoom factor for a straighten by
     * [angleDeg] (clamped to ±45°).
     *
     * The target box is the full post-rotate90 frame when [fullFrame] is true
     * (active crop preview) or [rect] otherwise. Working in physical pixel
     * space around the box's pivot, the rotated half-extents of the box are
     * compared against the available pixel half-space to the nearest image
     * edge. The result is always `>= 1.0` (zoom in only), finite and continuous
     * — it can never divide by zero or explode for tiny/narrow crop rects.
     */
    fun straightenInscribeScale(
        angleDeg: Double,
        rect: CropRect,
        srcWidth: Int,
        srcHeight: Int,
        rotate90: Int = 0,
        fullFrame: Boolean = false,
    ): Double {
        val rot = normalizeRotate90(rotate90)
        val rotW = (if (rot == 1 || rot == 3) srcHeight else srcWidth).coerceAtLeast(1).toDouble()
        val rotH = (if (rot == 1 || rot == 3) srcWidth else srcHeight).coerceAtLeast(1).toDouble()
        val target = if (fullFrame) CropRect.FULL else rect
        val theta = angleDeg.coerceIn(-MAX_STRAIGHTEN_DEG, MAX_STRAIGHTEN_DEG) * PI / 180.0
        val absC = abs(cos(theta))
        val absS = abs(sin(theta))
        val pivotX = (target.left + target.right) * 0.5
        val pivotY = (target.top + target.bottom) * 0.5
        val halfW = 0.5 * target.width * rotW
        val halfH = 0.5 * target.height * rotH
        val rotHalfW = halfW * absC + halfH * absS
        val rotHalfH = halfW * absS + halfH * absC
        val availW = max(1.0, min(pivotX, 1.0 - pivotX) * rotW)
        val availH = max(1.0, min(pivotY, 1.0 - pivotY) * rotH)
        return max(1.0, max(rotHalfW / availW, rotHalfH / availH))
    }

    /**
     * Maps a top-down normalized output coordinate of the crop pass back to the
     * top-down normalized source coordinate (matches the crop AGSL shader, minus
     * the GL Y-flip which the GPU layer applies at texture sample time).
     *
     * Straighten rotates around the target box pivot in physical pixel space
     * and divides by [straightenInscribeScale], so every corner of the target
     * box stays inside `[0, 1] × [0, 1]` with zero black borders. When
     * [fullFrame] is true the coordinate is mapped over [0,1] and the whole
     * image is inscribed (active crop preview); otherwise [rect] is both the
     * output mapping and the inscribed crop box.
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
        fullFrame: Boolean = false,
    ): Point2D {
        val rot = normalizeRotate90(rotate90)
        var x = output.x
        var y = output.y
        if (flipH) x = 1.0 - x
        if (flipV) y = 1.0 - y

        val targetRect = if (fullFrame) CropRect.FULL else rect
        var rotUv = Point2D(
            x = targetRect.left + (targetRect.right - targetRect.left) * x,
            y = targetRect.top + (targetRect.bottom - targetRect.top) * y,
        )

        val angleDeg = straightenDeg.coerceIn(-MAX_STRAIGHTEN_DEG, MAX_STRAIGHTEN_DEG)
        // A single mirror (flipH XOR flipV) reverses the visible rotation
        // direction, so negate the angle to keep positive = clockwise on screen.
        val effectiveRad = if (flipH != flipV) -angleDeg * PI / 180.0 else angleDeg * PI / 180.0
        if (abs(effectiveRad) > 1e-4) {
            val rotW = (if (rot == 1 || rot == 3) srcHeight else srcWidth).coerceAtLeast(1).toDouble()
            val rotH = (if (rot == 1 || rot == 3) srcWidth else srcHeight).coerceAtLeast(1).toDouble()
            val zoom = straightenInscribeScale(angleDeg, rect, srcWidth, srcHeight, rot, fullFrame)
            val pivotX = (targetRect.left + targetRect.right) * 0.5
            val pivotY = (targetRect.top + targetRect.bottom) * 0.5
            val px = (rotUv.x - pivotX) * rotW
            val py = (rotUv.y - pivotY) * rotH
            val c = cos(-effectiveRad)
            val s = sin(-effectiveRad)
            val rotatedX = px * c - py * s
            val rotatedY = px * s + py * c
            rotUv = Point2D(
                pivotX + (rotatedX / zoom) / rotW,
                pivotY + (rotatedY / zoom) / rotH,
            )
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
