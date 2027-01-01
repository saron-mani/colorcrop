package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.SelectivePoint
import app.colorcrop.editor.engine.model.selectivePoints
import app.colorcrop.editor.engine.model.toJsonMap

/**
 * Pure-Kotlin glue between the editor's active tool drafts (UI state) and the
 * video edit state (layers + keyframe tracks). Keeps the keyframe
 * auto-upsert rule testable on the JVM:
 *
 * A param/point-field change from an active video tool draft upserts a
 * keyframe at the current playhead when auto-keyframe is on OR the layer
 * already has a keyframe track for that param key.
 */
object VideoModeSupport {

    /** Tools that expose the contextual keyframe timeline inside the unified editor. */
    val KEYFRAME_TIMELINE_TOOLS: Set<String> = setOf("selective", "vignette")

    /** Whether [toolId] shows the contextual keyframe timeline in video mode. */
    fun isKeyframeTimelineTool(toolId: String?): Boolean = toolId in KEYFRAME_TIMELINE_TOOLS

    /** Whether [toolId] is one of the video GLSL pipeline tools. */
    fun isVideoTool(toolId: String): Boolean = VideoShaderSource.isSupported(toolId)

    /** Layer id of the first layer with [toolId], or null. */
    fun layerIdForTool(layers: List<EditLayer>, toolId: String): String? =
        layers.firstOrNull { it.tool == toolId }?.id

    private fun findLayer(
        layers: List<EditLayer>,
        layerId: String?,
    ): EditLayer? {
        val layer = layers.firstOrNull { layerId == null || it.id == layerId } ?: return null
        return if (layerId != null && layer.id != layerId) null else layer
    }

    /**
     * Applies a param value change (from an active tool draft) onto the
     * matching video layer: plain param keys update the layer params map;
     * `point.<index>.<field>` keys update the selective layer's points.
     * Returns the new [VideoEditState] (immutable copy) or the same state
     * when there is no matching layer or the param cannot be applied.
     */
    fun applyVideoParamChange(
        state: VideoEditState,
        layerId: String?,
        paramKey: String,
        value: Any?,
    ): VideoEditState {
        val layer = findLayer(state.layers, layerId) ?: return state
        if (paramKey.startsWith("point.")) {
            val parsed = KeyframeEvaluator.parseSelectivePointKey(paramKey) ?: return state
            val index = parsed.first
            if (index !in layer.params.selectivePoints().indices) return state
            val valueDouble = (value as? Number)?.toDouble() ?: return state
            val points = layer.params.selectivePoints().toMutableList()
            points[index] = setPointField(points[index], parsed.second, valueDouble)
            val nextLayer = layer.copy(params = withSelectivePointMaps(layer.params, points))
            return applyParamChange(state, layer.id, paramKey, value, nextLayer)
        }
        val nextLayer = layer.copy(params = layer.params + (paramKey to value))
        return applyParamChange(state, layer.id, paramKey, value, nextLayer)
    }

    /**
     * Applies [nextLayer] to [state] and, when the keyframe rule fires
     * (auto-keyframe on or a track already exists for [paramKey]),
     * upserts a keyframe at the current playhead.
     */
    private fun applyParamChange(
        state: VideoEditState,
        layerId: String,
        paramKey: String,
        value: Any?,
        nextLayer: EditLayer,
    ): VideoEditState {
        val layer = findLayer(state.layers, layerId) ?: return state
        val trackExists = KeyframeEvaluator.hasKeyframeTrack(state.keyframeTracks, layer.id, paramKey)
        if (!(state.autoKeyframeEnabled || trackExists) || !(value is Number)) {
            return state.copy(layers = state.layers.map { if (it.id == layerId) nextLayer else it })
        }
        val valueDouble = value.toDouble()
        val tracks = KeyframeEvaluator.upsertKeyframe(
            state.keyframeTracks,
            layer.id,
            paramKey,
            Keyframe(timeMs = state.playheadMs, value = valueDouble),
        )
        return state.copy(
            layers = state.layers.map { if (it.id == layerId) nextLayer else it },
            keyframeTracks = tracks,
        )
    }

    /** Adds (or replaces) a keyframe for [layerId]/[paramKey] at [timeMs]. */
    fun addVideoKeyframe(
        state: VideoEditState,
        layerId: String?,
        paramKey: String,
        timeMs: Long,
        value: Double,
    ): VideoEditState {
        val layer = findLayer(state.layers, layerId) ?: return state
        val tracks = KeyframeEvaluator.upsertKeyframe(
            state.keyframeTracks,
            layer.id,
            paramKey,
            Keyframe(timeMs = timeMs, value = value),
        )
        return state.copy(keyframeTracks = tracks)
    }

    /** Removes the keyframe at [timeMs] for [layerId]/[paramKey]. */
    fun removeVideoKeyframe(
        state: VideoEditState,
        layerId: String?,
        paramKey: String,
        timeMs: Long,
    ): VideoEditState {
        val layer = findLayer(state.layers, layerId) ?: return state
        val tracks = KeyframeEvaluator.removeKeyframeAt(state.keyframeTracks, layer.id, paramKey, timeMs)
        return state.copy(keyframeTracks = tracks)
    }

    /** Sets [layerId]'s param [paramKey] (no keyframe side effect). */
    fun setVideoParamValue(
        state: VideoEditState,
        layerId: String?,
        paramKey: String,
        value: Double,
    ): VideoEditState {
        val layer = findLayer(state.layers, layerId) ?: return state
        val nextLayer = layer.copy(params = layer.params + (paramKey to value))
        return state.copy(layers = state.layers.map { if (it.id == layer.id) nextLayer else it })
    }

    /** Sets a selective point field on [layerId]'s layer points. */
    fun setVideoPointField(
        state: VideoEditState,
        layerId: String?,
        paramKey: String,
        value: Double,
    ): VideoEditState {
        val layer = findLayer(state.layers, layerId) ?: return state
        val parsed = KeyframeEvaluator.parseSelectivePointKey(paramKey) ?: return state
        val index = parsed.first
        if (index !in layer.params.selectivePoints().indices) return state
        val points = layer.params.selectivePoints().toMutableList()
        points[index] = setPointField(points[index], parsed.second, value)
        val nextLayer = layer.copy(params = withSelectivePointMaps(layer.params, points))
        return state.copy(layers = state.layers.map { if (it.id == layer.id) nextLayer else it })
    }

    /**
     * Re-indexes or drops `point.<index>.<field>` keyframe tracks for [layerId]
     * after Selective points are deleted or reset.
     */
    fun reindexSelectivePointTracks(
        tracks: List<KeyframeTrack>,
        layerId: String,
        oldPoints: List<SelectivePoint>,
        newPoints: List<SelectivePoint>,
    ): List<KeyframeTrack> {
        if (tracks.isEmpty()) return tracks
        val idToNewIndex = HashMap<String, Int>(newPoints.size)
        for ((i, p) in newPoints.withIndex()) idToNewIndex[p.id] = i
        var changed = false
        val out = ArrayList<KeyframeTrack>(tracks.size)
        for (track in tracks) {
            if (track.layerId != layerId) {
                out.add(track)
                continue
            }
            val parsed = KeyframeEvaluator.parseSelectivePointKey(track.paramKey)
            if (parsed == null) {
                out.add(track)
                continue
            }
            val oldId = oldPoints.getOrNull(parsed.first)?.id
            val newIdx = if (oldId != null) idToNewIndex[oldId] else null
            if (newIdx == null) {
                changed = true
                continue
            }
            if (newIdx != parsed.first) {
                out.add(track.copy(paramKey = KeyframeEvaluator.selectivePointKey(newIdx, parsed.second)))
                changed = true
            } else {
                out.add(track)
            }
        }
        return if (changed) out else tracks
    }

    /**
     * Writes Selective points in canonical JSON-map form onto a video layer.
     * The GL binder reads `points` as maps on the render thread, so video layers
     * must never store typed [SelectivePoint] instances in their params.
     */
    fun withSelectivePointMaps(params: JsonMap, points: List<SelectivePoint>): JsonMap =
        LinkedHashMap(params).apply { put("points", points.map { it.toJsonMap() }) }

    private fun setPointField(point: SelectivePoint, field: String, value: Double): SelectivePoint = when (field) {
        "x" -> point.copy(x = value)
        "y" -> point.copy(y = value)
        "radius" -> point.copy(radius = value)
        "brightness" -> point.copy(brightness = value)
        "contrast" -> point.copy(contrast = value)
        "saturation" -> point.copy(saturation = value)
        "structure" -> point.copy(structure = value)
        "temperature" -> point.copy(temperature = value)
        "tint" -> point.copy(tint = value)
        else -> point
    }

    /** Formats [ms] as `MM:SS.d` (minutes:seconds.tenths). */
    fun formatVideoTimecode(ms: Long): String {
        val totalMs = ms.coerceAtLeast(0L)
        val totalSec = totalMs / 1000L
        val minutes = totalSec / 60L
        val seconds = totalSec % 60L
        val tenths = (totalMs % 1000L) / 100L
        return "%02d:%02d.%d".format(java.util.Locale.US, minutes, seconds, tenths)
    }

    /** Formats [ms] as compact tabular `MM:SS` (minutes:seconds) for scrub strips. */
    fun formatVideoClock(ms: Long): String {
        val totalSec = ms.coerceAtLeast(0L) / 1000L
        val minutes = totalSec / 60L
        val seconds = totalSec % 60L
        return "%02d:%02d".format(java.util.Locale.US, minutes, seconds)
    }

    /** Formats upright video dimensions and frame rate, e.g. `1080×1920 · 30 fps`. */
    fun formatResolutionFps(width: Int, height: Int, fps: Float): String {
        val res = if (width > 0 && height > 0) "${width}×${height}" else null
        val rate = if (fps > 0f && fps.isFinite()) {
            val rounded = Math.round(fps)
            if (kotlin.math.abs(fps - rounded) < 0.01f) "$rounded fps"
            else "%.2f fps".format(java.util.Locale.US, fps)
        } else {
            null
        }
        return listOfNotNull(res, rate).joinToString(" · ")
    }

    /** All keyframe timestamps for one layer across params, sorted. */
    fun allTimestampsForLayer(state: VideoEditState, layerId: String?): List<Long> {
        if (layerId == null) {
            val out = LinkedHashSet<Long>()
            for (track in state.keyframeTracks) {
                for (k in track.keyframes) out.add(k.timeMs)
            }
            return out.sorted()
        }
        return KeyframeEvaluator.allKeyframeTimestampsForLayer(state.keyframeTracks, layerId)
    }
}
