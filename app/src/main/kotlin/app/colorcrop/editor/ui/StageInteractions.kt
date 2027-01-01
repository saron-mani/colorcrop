package app.colorcrop.editor.ui

import app.colorcrop.editor.engine.model.Point2D
import app.colorcrop.editor.engine.model.SelectivePoint
import app.colorcrop.editor.engine.model.snapWithMagnet
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Axis decided by the stage drag gesture once it passes touch slop. */
enum class DragAxis { UNDECIDED, HORIZONTAL, VERTICAL }

/**
 * Pure gesture/overlay math shared by the Compose stage, ViewModel helpers and
 * JVM unit tests. All pixel inputs are canvas pixels; density converts the
 * dp-based constants so the feel is identical on every screen.
 */
object StageInteractions {
    /** Axis lock slop (18 dp) so slight jitters never lock prematurely. */
    const val TOUCH_SLOP_DP = 18f

    /** Clear directional bias (1.6x) required before locking horizontal vs vertical. */
    const val AXIS_BIAS_RATIO = 1.6f

    /** Strict movement slop (< 8 dp) for idle canvas hold-to-compare. */
    const val HOLD_SLOP_DP = 8f

    /** Horizontal system-gesture safe inset (20 dp) for full-width sliders. */
    const val SLIDER_SAFE_MARGIN_DP = 20f

    /** Gentle magnetic zero-detent radius (±1.5 units) on bipolar sliders. */
    const val ZERO_DETENT_RADIUS = 1.5

    /** One vertical parameter-menu row per ~44 dp of finger travel. */
    const val PARAM_ROW_DP = 44f

    /** Full parameter range spans ~280 dp regardless of screen size/density. */
    const val SCRUB_FULL_RANGE_DP = 280f

    const val SELECTIVE_MIN_UV = 0.02
    const val SELECTIVE_MAX_UV = 0.98

    /** 48 dp minimum diameter touch target for selective points and the radius handle. */
    const val SELECTIVE_HIT_ZONE_DP = 48f
    const val SELECTIVE_HIT_RADIUS_DP = SELECTIVE_HIT_ZONE_DP * 0.5f

    /** Loupe is centred this many dp above the finger so the point stays visible. */
    const val SELECTIVE_LOUPE_OFFSET_DP = 84f
    const val FOCUS_MIN_UV = 0.05
    const val FOCUS_MAX_UV = 0.95

    const val LENS_RADIUS_MIN = 5.0
    const val LENS_RADIUS_MAX = 80.0

    /** Tools whose stage overlay consumes presses for drawing/handles: no hold-compare. */
    val NO_HOLD_COMPARE_TOOLS: Set<String> = setOf(
        "crop", "selective", "brush", "healing", "text", "doubleExposure", "overlay",
    )

    /**
     * Whether pressing and holding on the photo canvas may show the original
     * photo. Idle mode ONLY (never during split compare or active tools;
     * active tools use the dedicated top-bar Compare button).
     */
    fun allowCanvasHold(toolId: String?, eyedropperActive: Boolean, splitEnabled: Boolean): Boolean {
        if (splitEnabled) return false
        if (eyedropperActive) return false
        return toolId == null
    }

    /** True when a held finger stayed strictly inside [slopPx] (no drag/pinch). */
    fun withinHoldSlop(
        startX: Float,
        startY: Float,
        x: Float,
        y: Float,
        slopPx: Float,
    ): Boolean = hypot(x - startX, y - startY) < slopPx

    /**
     * Locks the drag axis after [slopPx] of travel only when one axis exceeds
     * the other by [AXIS_BIAS_RATIO] (1.6x). Slightly diagonal drags stay
     * [DragAxis.UNDECIDED] so accidental vertical slips never pop the param menu.
     */
    fun lockAxis(dxPx: Float, dyPx: Float, slopPx: Float): DragAxis {
        val ax = abs(dxPx)
        val ay = abs(dyPx)
        if (max(ax, ay) < slopPx) return DragAxis.UNDECIDED
        return when {
            ax >= ay * AXIS_BIAS_RATIO -> DragAxis.HORIZONTAL
            ay >= ax * AXIS_BIAS_RATIO -> DragAxis.VERTICAL
            else -> DragAxis.UNDECIDED
        }
    }

    /**
     * Snaps a slider value to step increments with a gentle magnetic zero
     * detent (±[zeroRadius], default `1.5` units) on bipolar ranges (`min < 0 < max`).
     * Returns `(value, snappedToZero)`.
     */
    fun snapWithZeroDetent(
        raw: Double,
        min: Double,
        max: Double,
        step: Double,
        zeroRadius: Double = ZERO_DETENT_RADIUS,
    ): Pair<Double, Boolean> {
        val clamped = raw.coerceIn(min, max)
        if (min < 0.0 && max > 0.0 && abs(clamped) <= zeroRadius) {
            return 0.0 to true
        }
        val safeStep = if (step > 0.0) step else 1.0
        val stepped = Math.round((clamped - min) / safeStep) * safeStep + min
        val rounded = Math.round(stepped * 1000.0) / 1000.0
        val finalVal = (if (rounded == 0.0) 0.0 else rounded).coerceIn(min, max)
        return finalVal to (min < 0.0 && max > 0.0 && finalVal == 0.0)
    }

    /** True when [timeMs] is within [toleranceMs] of any keyframe timestamp in [markers]. */
    fun isNearKeyframe(timeMs: Long, markers: List<Long>, toleranceMs: Long = 80L): Boolean =
        markers.any { abs(it - timeMs) <= toleranceMs }

    /** Maps a canvas touch delta to a raw parameter value from a captured start value. */
    fun scrubRaw(
        startValue: Double,
        dxPx: Float,
        density: Float,
        min: Double,
        max: Double,
    ): Double {
        val safeDensity = if (density > 0.01f) density else 1f
        val trackPx = SCRUB_FULL_RANGE_DP * safeDensity
        val span = max - min
        return startValue + (dxPx / trackPx) * span
    }

    /**
     * Parameter row selected by continuous vertical travel from the row active
     * when the drag locked. Clamped (never wraps) so hitting an end is not jarring.
     */
    fun verticalParamIndex(
        startIndex: Int,
        dyPx: Float,
        density: Float,
        paramCount: Int,
    ): Int {
        if (paramCount <= 0) return 0
        val safeDensity = if (density > 0.01f) density else 1f
        val rowPx = PARAM_ROW_DP * safeDensity
        val start = startIndex.coerceIn(0, paramCount - 1)
        val delta = (dyPx / rowPx).roundToInt()
        return (start + delta).coerceIn(0, paramCount - 1)
    }

    /** Canvas touch → normalized image UV clamped to [minUv, maxUv]. */
    fun canvasToUv(
        xPx: Float,
        yPx: Float,
        widthPx: Float,
        heightPx: Float,
        minUv: Double = 0.0,
        maxUv: Double = 1.0,
    ): Point2D {
        val w = if (widthPx > 0f) widthPx else 1f
        val h = if (heightPx > 0f) heightPx else 1f
        return Point2D(
            x = (xPx / w).toDouble().coerceIn(minUv, maxUv),
            y = (yPx / h).toDouble().coerceIn(minUv, maxUv),
        )
    }

    /** Normalized sample coordinate → bitmap pixel index `floor(uv * size)`. */
    fun pixelCoord(uv: Double, size: Int): Int {
        if (size <= 1) return 0
        val clamped = uv.coerceIn(0.0, 1.0)
        return floor(clamped * size).toInt().coerceIn(0, size - 1)
    }

    /** Android ARGB int → normalized (r, g, b) channels in [0, 1]. */
    fun rgbFromArgb(argb: Int): Triple<Double, Double, Double> {
        val r = ((argb shr 16) and 0xFF) / 255.0
        val g = ((argb shr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        return Triple(r, g, b)
    }

    /** Hit test selective control points, returning the nearest index inside [hitRadiusPx]. */
    fun hitSelectivePoint(
        points: List<SelectivePoint>,
        touchX: Float,
        touchY: Float,
        widthPx: Float,
        heightPx: Float,
        hitRadiusPx: Float,
    ): Int? {
        var best: Int? = null
        var bestDist = Float.MAX_VALUE
        points.forEachIndexed { index, point ->
            val px = (point.x * widthPx).toFloat()
            val py = (point.y * heightPx).toFloat()
            val d = hypot(touchX - px, touchY - py)
            if (d <= hitRadiusPx && d < bestDist) {
                bestDist = d
                best = index
            }
        }
        return best
    }

    /** Normalizes a selective point radius matching the shader (raw > 1 is percent). */
    fun normalizeRadius(raw: Double): Double = if (raw > 1.0) raw / 100.0 else raw

    /** Radius persisted on a point (normalized min-dimension units, clamped 0.05..0.8). */
    fun normalizedRadius(raw: Double): Double = normalizeRadius(raw).coerceIn(0.05, 0.8)

    /** Applies a dial param key to a selective point. */
    fun withSelectiveParam(point: SelectivePoint, key: String, value: Double): SelectivePoint =
        when (key) {
            "brightness" -> point.copy(brightness = value.coerceIn(-100.0, 100.0))
            "contrast" -> point.copy(contrast = value.coerceIn(-100.0, 100.0))
            "saturation" -> point.copy(saturation = value.coerceIn(-100.0, 100.0))
            "structure" -> point.copy(structure = value.coerceIn(-100.0, 100.0))
            "temperature" -> point.copy(temperature = value.coerceIn(-100.0, 100.0))
            "tint" -> point.copy(tint = value.coerceIn(-100.0, 100.0))
            "radius" -> point.copy(radius = normalizedRadius(value))
            else -> point
        }

    /** Reads a dial parameter directly off a selective point (radius returned as 5..80). */
    fun selectiveParamValue(point: SelectivePoint, key: String, fallback: Double): Double =
        when (key) {
            "brightness" -> point.brightness
            "contrast" -> point.contrast
            "saturation" -> point.saturation
            "structure" -> point.structure
            "temperature" -> point.temperature
            "tint" -> point.tint
            "radius" -> normalizedRadius(point.radius) * 100.0
            else -> fallback
        }

    /** Top-level draft params mirroring a point's active values (web parity). */
    fun selectiveTopLevelPatch(point: SelectivePoint): LinkedHashMap<String, Any?> = linkedMapOf(
        "brightness" to point.brightness,
        "contrast" to point.contrast,
        "saturation" to point.saturation,
        "structure" to point.structure,
        "temperature" to point.temperature,
        "tint" to point.tint,
        "radius" to normalizedRadius(point.radius) * 100.0,
    )

    /** Pixel position of the lens-blur ring handle on the +normal boundary. */
    fun lensHandlePx(geometry: LensGuideGeometry): Pair<Float, Float> =
        (geometry.centerPxX + geometry.normalX * geometry.innerRadiusPx) to
            (geometry.centerPxY + geometry.normalY * geometry.innerRadiusPx)

    /**
     * Wraps a linear lens-blur band angle seamlessly into `[-90, 90]` degrees so
     * continuous two-finger rotation never hits a hard clamp wall.
     */
    fun wrapLensAngleDeg(angleDeg: Double): Double {
        var wrapped = ((angleDeg + 90.0) % 180.0 + 180.0) % 180.0 - 90.0
        if (wrapped == -90.0 && angleDeg > 0.0) wrapped = 90.0
        return wrapped.coerceIn(-90.0, 90.0)
    }

    /**
     * Angle in degrees (-90..90, magnet-snapped) that points the linear band's
     * normal at the touch, matching the AGSL shader's `(sin a, cos a)` normal.
     */
    fun lensAngleDegFromTouch(x: Float, y: Float, geometry: LensGuideGeometry): Double {
        val h = if (geometry.heightPx > 0f) geometry.heightPx.toDouble() else 1.0
        val dx = (x - geometry.centerPxX) / h
        val dy = (y - geometry.centerPxY) / h
        var deg = atan2(dx, dy) * 180.0 / PI
        if (deg > 90.0) deg -= 180.0 else if (deg < -90.0) deg += 180.0
        deg = deg.coerceIn(-90.0, 90.0)
        return snapWithMagnet(deg, -90.0, 90.0, 1.0, 0.0, 0.03).value
    }

    /** Selects the nearest focal/radius guide handles for lensBlur. */
    fun hitFocusCenter(x: Float, y: Float, geometry: LensGuideGeometry, tolerancePx: Float): Boolean =
        hypot(x - geometry.centerPxX, y - geometry.centerPxY) <= tolerancePx

    fun hitFocusRingHandle(x: Float, y: Float, geometry: LensGuideGeometry, tolerancePx: Float): Boolean {
        val (hx, hy) = lensHandlePx(geometry)
        return hypot(x - hx, y - hy) <= tolerancePx
    }

    fun hitFocusRadius(x: Float, y: Float, geometry: LensGuideGeometry, tolerancePx: Float): Boolean {
        val d = distanceFromCenterToBoundary(x, y, geometry)
        return abs(d - geometry.innerRadiusPx) <= tolerancePx ||
            abs(d - geometry.outerRadiusPx) <= tolerancePx
    }

    /** Pixel distance from the lens-blur guide center to the boundary measurement. */
    fun distanceFromCenterToBoundary(x: Float, y: Float, geometry: LensGuideGeometry): Float {
        val dx = x - geometry.centerPxX
        val dy = y - geometry.centerPxY
        return if (geometry.linear) {
            abs(dx * geometry.normalX + dy * geometry.normalY)
        } else {
            hypot(dx, dy)
        }
    }

    /** Raw radius (5..80) from a radius-handle drag, matching the shader metric. */
    fun lensRadiusRawFromTouch(x: Float, y: Float, geometry: LensGuideGeometry): Double {
        val h = if (geometry.heightPx > 0f) geometry.heightPx else 1f
        val dx = x - geometry.centerPxX
        val dy = y - geometry.centerPxY
        val norm = hypot(dx, dy) / h
        return (norm * 100.0).roundToInt().toDouble().coerceIn(LENS_RADIUS_MIN, LENS_RADIUS_MAX)
    }

    /** Short badge label for the active selective adjustment (B/C/D/S/T/Ti, R for radius). */
    fun selectiveParamBadge(paramId: String): String = when (paramId) {
        "brightness" -> "B"
        "contrast" -> "C"
        "structure" -> "D"
        "saturation" -> "S"
        "temperature" -> "T"
        "tint" -> "Ti"
        "radius" -> "R"
        else -> "B"
    }

    /** Label drawn in a point badge: active point shows its active param, others show index. */
    fun selectiveBadgeLabel(isActive: Boolean, index: Int, activeParamId: String): String =
        if (isActive) selectiveParamBadge(activeParamId) else (index + 1).toString()

    /** Two-finger pinch radius scaling, clamped to the param range. */
    fun pinchRadius(startRaw: Double, startDistPx: Float, distPx: Float): Double {
        if (startDistPx <= 0.01f) return startRaw.coerceIn(LENS_RADIUS_MIN, LENS_RADIUS_MAX)
        return (startRaw * (distPx / startDistPx)).roundToInt().toDouble()
            .coerceIn(LENS_RADIUS_MIN, LENS_RADIUS_MAX)
    }

    /** Two-finger pinch scaling for a selective point radius (raw 5..80, clamps). */
    fun pinchSelectiveRadius(startRaw: Double, startDistPx: Float, distPx: Float): Double =
        pinchRadius(startRaw, startDistPx, distPx)
}

/** Lens-blur guide geometry matching the AGSL shader math in image-height units. */
data class LensGuideGeometry(
    val centerPxX: Float,
    val centerPxY: Float,
    val innerRadiusPx: Float,
    val outerRadiusPx: Float,
    val angleRad: Float,
    val linear: Boolean,
    val widthPx: Float,
    val heightPx: Float,
    val normalX: Float = sin(angleRad),
    val normalY: Float = cos(angleRad),
)

/** One guide line segment in canvas pixels; [dashed] marks the outer transition line. */
data class LensGuideLine(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val dashed: Boolean,
)

object LensBlurGuides {
    /**
     * Pixel distance matching `ToolShadersBatchB.LensBlur` 1:1:
     * radial = Euclidean circle distance; linear = perpendicular distance to the
     * focus band line whose normal is `(sin(angle), cos(angle))`.
     */
    fun distancePx(x: Float, y: Float, geometry: LensGuideGeometry): Float =
        StageInteractions.distanceFromCenterToBoundary(x, y, geometry)

    /**
     * Mirrors `ToolShadersBatchB.LensBlur`:
     * radius normalized (`>1 → /100`) in image-height units;
     * transition width `mix(0.04, 0.52, transition%)`;
     * radial distance `length(vec2(dx*aspect, dy))` → pixel radius = norm * heightPx;
     * linear distance `abs(dot(vec2(dx*aspect, dy), (sin a, cos a)))`.
     */
    fun geometry(
        centerX: Double,
        centerY: Double,
        rawRadius: Double,
        transitionRaw: Double,
        angleDeg: Double,
        linear: Boolean,
        widthPx: Float,
        heightPx: Float,
    ): LensGuideGeometry {
        val radiusNorm = StageInteractions.normalizeRadius(rawRadius)
        val transitionNorm = (transitionRaw / 100.0).coerceIn(0.0, 1.0)
        val transitionWidth = 0.04 + transitionNorm * (0.52 - 0.04)
        val angleRad = (angleDeg * Math.PI / 180.0).toFloat()
        return LensGuideGeometry(
            centerPxX = (centerX * widthPx).toFloat(),
            centerPxY = (centerY * heightPx).toFloat(),
            innerRadiusPx = (radiusNorm * heightPx).toFloat(),
            outerRadiusPx = ((radiusNorm + transitionWidth) * heightPx).toFloat(),
            angleRad = angleRad,
            linear = linear,
            widthPx = widthPx,
            heightPx = heightPx,
        )
    }

    /**
     * Linear mode: two inner solid lines at ±radius and two outer dashed lines
     * at ±(radius + transitionWidth), all parallel and rotated by [angle].
     */
    fun linearLines(geometry: LensGuideGeometry): List<LensGuideLine> {
        val nx = geometry.normalX
        val ny = geometry.normalY
        // Perpendicular (along-line) unit vector: (cos a, -sin a).
        val tx = cos(geometry.angleRad)
        val ty = -sin(geometry.angleRad)
        val length = hypot(geometry.widthPx, geometry.heightPx) * 1.5f
        val out = ArrayList<LensGuideLine>(4)
        for (sign in intArrayOf(-1, 1)) {
            for (outer in booleanArrayOf(false, true)) {
                val r = if (outer) geometry.outerRadiusPx else geometry.innerRadiusPx
                val footX = geometry.centerPxX + nx * r * sign
                val footY = geometry.centerPxY + ny * r * sign
                out += LensGuideLine(
                    startX = footX - tx * length,
                    startY = footY - ty * length,
                    endX = footX + tx * length,
                    endY = footY + ty * length,
                    dashed = outer,
                )
            }
        }
        return out
    }
}
