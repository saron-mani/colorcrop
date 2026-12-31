package app.colorcrop.editor.engine.model

import kotlin.math.abs

data class SnapResult(val value: Double, val snappedToDefault: Boolean)

/**
 * Snaps a raw numeric value onto `step` increments relative to `min`, with a
 * magnetic detent pull towards `defaultValue` when the default is strictly
 * interior to the range. Mirrors `web/src/math/snap.ts` exactly:
 * clamp -> default detent -> round to step -> clamp -> toFixed(3).
 */
fun snapWithMagnet(
    raw: Double,
    min: Double,
    max: Double,
    step: Double,
    defaultValue: Double,
    magnetFraction: Double = 0.035,
): SnapResult {
    if (step <= 0.0 || max <= min) {
        val clamped = Math.max(min, Math.min(max, raw))
        return SnapResult(clamped, abs(clamped - defaultValue) < 1e-6)
    }
    val clamped = Math.max(min, Math.min(max, raw))
    val span = max - min
    val hasInteriorDefault = defaultValue > min + step * 0.5 && defaultValue < max - step * 0.5

    if (hasInteriorDefault && span > 0.0) {
        val magnetHalf = Math.max(step * 1.2, span * magnetFraction)
        if (abs(clamped - defaultValue) <= magnetHalf) {
            return SnapResult(defaultValue, true)
        }
    }

    val stepped = Math.round((clamped - min) / step) * step + min
    val rounded = Math.round(stepped * 1000.0) / 1000.0
    val finalVal = Math.max(min, Math.min(max, if (rounded == 0.0) 0.0 else rounded))
    return SnapResult(
        value = finalVal,
        snappedToDefault = abs(finalVal - defaultValue) < 1e-6,
    )
}
