package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.LayerMask

/**
 * Pure-Kotlin evaluator and timeline helper for keyframed Layer Masks
 * (video mode only).
 *
 * Between two adjacent keyframes on the same layer:
 * - if strokes and `inverted` match, `(offsetX, offsetY)` interpolates smoothly
 *   with cubic ease-in-out on a single mask (zero extra blend pass);
 * - if strokes or `inverted` differ, emits a cross-blend pair
 *   (`secondaryStrokes` + `blendT`) so [app.colorcrop.editor.engine.raster.MaskRaster]
 *   blends effective alpha linearly (`mix(maskA, maskB, t)`) with no popping.
 */
object MaskKeyframeEvaluator {

    /** Inserts or replaces a mask keyframe at `keyframe.timeMs`, keeping sorted order. */
    fun upsertKeyframe(
        map: Map<String, List<MaskStrokeKeyframe>>,
        layerId: String,
        keyframe: MaskStrokeKeyframe,
    ): Map<String, List<MaskStrokeKeyframe>> {
        val current = map[layerId].orEmpty()
        val updated = (current.filterNot { it.timeMs == keyframe.timeMs } + keyframe)
            .sortedBy { it.timeMs }
        return LinkedHashMap(map).apply { put(layerId, updated) }
    }

    /** Removes the mask keyframe at [timeMs] for [layerId]; drops empty layer entries. */
    fun removeKeyframeAt(
        map: Map<String, List<MaskStrokeKeyframe>>,
        layerId: String,
        timeMs: Long,
    ): Map<String, List<MaskStrokeKeyframe>> {
        val current = map[layerId] ?: return map
        val remaining = current.filterNot { it.timeMs == timeMs }
        if (remaining.size == current.size) return map
        return LinkedHashMap(map).apply {
            if (remaining.isEmpty()) remove(layerId) else put(layerId, remaining)
        }
    }

    /** Removes all mask keyframes owned by [layerId] (called on layer deletion). */
    fun removeLayer(
        map: Map<String, List<MaskStrokeKeyframe>>,
        layerId: String,
    ): Map<String, List<MaskStrokeKeyframe>> {
        if (layerId !in map) return map
        return LinkedHashMap(map).apply { remove(layerId) }
    }

    fun hasKeyframeAt(
        map: Map<String, List<MaskStrokeKeyframe>>,
        layerId: String,
        timeMs: Long,
    ): Boolean = map[layerId]?.any { it.timeMs == timeMs } == true

    fun timestampsForLayer(
        map: Map<String, List<MaskStrokeKeyframe>>,
        layerId: String,
    ): List<Long> = map[layerId]?.map { it.timeMs }?.distinct()?.sorted().orEmpty()

    fun prevKeyframeMs(
        map: Map<String, List<MaskStrokeKeyframe>>,
        layerId: String,
        timeMs: Long,
    ): Long? = timestampsForLayer(map, layerId).filter { it < timeMs }.maxOrNull()

    fun nextKeyframeMs(
        map: Map<String, List<MaskStrokeKeyframe>>,
        layerId: String,
        timeMs: Long,
    ): Long? = timestampsForLayer(map, layerId).filter { it > timeMs }.minOrNull()

    /** Evaluates one layer's mask at [timeMs] from its sorted keyframe snapshots. */
    fun evaluateMask(
        baseMask: LayerMask?,
        keyframes: List<MaskStrokeKeyframe>,
        timeMs: Long,
    ): LayerMask? {
        if (keyframes.isEmpty()) return baseMask
        val sorted = if (keyframes.zipWithNext().all { (a, b) -> a.timeMs <= b.timeMs }) {
            keyframes
        } else {
            keyframes.sortedBy { it.timeMs }
        }
        val first = sorted.first()
        if (timeMs <= first.timeMs) {
            return LayerMask(
                strokes = first.strokes,
                inverted = first.inverted,
                offsetX = first.offsetX,
                offsetY = first.offsetY,
            )
        }
        val last = sorted.last()
        if (timeMs >= last.timeMs) {
            return LayerMask(
                strokes = last.strokes,
                inverted = last.inverted,
                offsetX = last.offsetX,
                offsetY = last.offsetY,
            )
        }
        var idx = 0
        while (idx < sorted.size - 2 && sorted[idx + 1].timeMs <= timeMs) idx++
        val a = sorted[idx]
        val b = sorted[idx + 1]
        if (timeMs == a.timeMs || b.timeMs <= a.timeMs) {
            return LayerMask(
                strokes = a.strokes,
                inverted = a.inverted,
                offsetX = a.offsetX,
                offsetY = a.offsetY,
            )
        }
        if (timeMs == b.timeMs) {
            return LayerMask(
                strokes = b.strokes,
                inverted = b.inverted,
                offsetX = b.offsetX,
                offsetY = b.offsetY,
            )
        }
        val u = ((timeMs - a.timeMs).toDouble() / (b.timeMs - a.timeMs).toDouble()).coerceIn(0.0, 1.0)
        val t = KeyframeEvaluator.ease(u, EasingType.EASE_IN_OUT)
        return if (a.strokes == b.strokes && a.inverted == b.inverted) {
            LayerMask(
                strokes = a.strokes,
                inverted = a.inverted,
                offsetX = a.offsetX + (b.offsetX - a.offsetX) * t,
                offsetY = a.offsetY + (b.offsetY - a.offsetY) * t,
            )
        } else {
            LayerMask(
                strokes = a.strokes,
                inverted = a.inverted,
                offsetX = a.offsetX,
                offsetY = a.offsetY,
                secondaryStrokes = b.strokes,
                secondaryOffsetX = b.offsetX,
                secondaryOffsetY = b.offsetY,
                secondaryInverted = b.inverted,
                blendT = t.toFloat().coerceIn(0f, 1f),
            )
        }
    }

    /** Evaluates keyframed layer masks across [layers] at [timeMs], preserving order. */
    fun evaluateLayers(
        layers: List<EditLayer>,
        maskKeyframes: Map<String, List<MaskStrokeKeyframe>>,
        timeMs: Long,
    ): List<EditLayer> {
        if (maskKeyframes.isEmpty()) return layers
        var anyChanged = false
        val out = layers.map { layer ->
            val kfs = maskKeyframes[layer.id]
            if (kfs.isNullOrEmpty()) {
                layer
            } else {
                val evaluated = evaluateMask(layer.mask, kfs, timeMs)
                if (evaluated == layer.mask) {
                    layer
                } else {
                    anyChanged = true
                    layer.copy(mask = evaluated)
                }
            }
        }
        return if (anyChanged) out else layers
    }
}
