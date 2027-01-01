package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.selectivePointFromAny
import app.colorcrop.editor.engine.model.toJsonMap

/**
 * Pure-Kotlin keyframe evaluation engine shared by the live preview scrubber
 * and the hardware MP4 exporter.
 *
 * Supported parameter keys:
 * - plain numeric tool params, e.g. `brightness`, `temperature`, `centerX`,
 *   `outerBrightness`, `feather`;
 * - Selective per-point values: `point.<index>.<field>` where field is one of
 *   `x`, `y`, `radius`, `brightness`, `contrast`, `structure`, `saturation`,
 *   `temperature`, `tint`.
 *
 * Segment interpolation is clamped before the first and after the last
 * keyframe and eased with the outgoing keyframe's [EasingType] using cubic
 * easing curves.
 */
object KeyframeEvaluator {
    /** Microseconds per millisecond; MediaCodec/MediaExtractor timestamps are always microseconds. */
    const val US_PER_MS: Long = 1000L

    /**
     * Converts a `presentationTimeUs` value to the clip timeline in
     * milliseconds. When the exported clip is trimmed, presentation time starts
     * at 0 for the trim start, so [trimOffsetMs] shifts it back onto the source
     * timeline that keyframes and the preview playhead use.
     */
    fun frameTimeMs(presentationTimeUs: Long, trimOffsetMs: Long = 0L): Long =
        Math.floorDiv(presentationTimeUs.coerceAtLeast(0L), US_PER_MS) + trimOffsetMs

    private val POINT_KEY = Regex("""^point\.(\d+)\.([A-Za-z][A-Za-z0-9_]*)$""")

    const val SELECTIVE_X = "x"
    const val SELECTIVE_Y = "y"
    const val SELECTIVE_RADIUS = "radius"
    const val SELECTIVE_BRIGHTNESS = "brightness"
    const val SELECTIVE_CONTRAST = "contrast"
    const val SELECTIVE_STRUCTURE = "structure"
    const val SELECTIVE_SATURATION = "saturation"
    const val SELECTIVE_TEMPERATURE = "temperature"
    const val SELECTIVE_TINT = "tint"

    /** Build the structured keyframe key for a Selective point field. */
    fun selectivePointKey(index: Int, field: String): String = "point.$index.$field"

    /** Parses `point.<index>.<field>` into (index, field), or null. */
    fun parseSelectivePointKey(key: String): Pair<Int, String>? {
        val m = POINT_KEY.matchEntire(key) ?: return null
        val index = m.groupValues[1].toIntOrNull() ?: return null
        return index to m.groupValues[2]
    }

    /** Cubic easing applied to a normalized segment position [u] in [0, 1]. */
    fun ease(u: Double, easing: EasingType): Double {
        val t = u.coerceIn(0.0, 1.0)
        return when (easing) {
            EasingType.LINEAR -> t
            EasingType.EASE_IN -> t * t * t
            EasingType.EASE_OUT -> {
                val inv = 1.0 - t
                1.0 - inv * inv * inv
            }
            EasingType.EASE_IN_OUT -> if (t < 0.5) {
                4.0 * t * t * t
            } else {
                val inv = -2.0 * t + 2.0
                1.0 - (inv * inv * inv) / 2.0
            }
        }
    }

    /**
     * Evaluates a single track at [timeMs]. Returns null when the track has no
     * keyframes (the base parameter should be left untouched).
     */
    fun evaluate(track: KeyframeTrack, timeMs: Long): Double? {
        val frames = sortedFrames(track)
        if (frames.isEmpty()) return null
        val first = frames.first()
        if (timeMs <= first.timeMs) return first.value
        val last = frames.last()
        if (timeMs >= last.timeMs) return last.value
        var idx = 0
        while (idx < frames.size - 2 && frames[idx + 1].timeMs <= timeMs) idx++
        val a = frames[idx]
        val b = frames[idx + 1]
        val span = (b.timeMs - a.timeMs).toDouble()
        if (span <= 0.0) return b.value
        val u = (timeMs - a.timeMs) / span
        val eased = ease(u, a.easing)
        return a.value + (b.value - a.value) * eased
    }

    /** Evaluates a single track, falling back to [fallback] when empty. */
    fun evaluate(track: KeyframeTrack, timeMs: Long, fallback: Double): Double =
        evaluate(track, timeMs) ?: fallback

    /**
     * Allocation-free lookup used on the GL thread: evaluates the track for
     * [layerId] + [paramKey] at [timeMs], or returns [fallback] when there is
     * no track.
     */
    fun evaluateValue(
        tracks: List<KeyframeTrack>,
        layerId: String,
        paramKey: String,
        timeMs: Long,
        fallback: Double,
    ): Double {
        for (track in tracks) {
            if (track.layerId == layerId && track.paramKey == paramKey) {
                return evaluate(track, timeMs) ?: fallback
            }
        }
        return fallback
    }

    /** Looks up and evaluates the track for one layer + param key. */
    fun evaluateTracks(
        tracks: List<KeyframeTrack>,
        layerId: String,
        paramKey: String,
        timeMs: Long,
        fallback: Double,
    ): Double {
        val track = tracks.firstOrNull { it.layerId == layerId && it.paramKey == paramKey }
            ?: return fallback
        return evaluate(track, timeMs) ?: fallback
    }

    /** Evaluates all tracks that target [layerId] onto [layer], returning a new layer. */
    fun evaluateLayer(layer: EditLayer, tracks: List<KeyframeTrack>, timeMs: Long): EditLayer {
        val layerTracks = tracks.filter { it.layerId == layer.id }
        if (layerTracks.isEmpty()) return layer
        val nextParams = evaluateParams(layer.params, layerTracks, timeMs)
        return if (nextParams === layer.params) layer else layer.copy(params = nextParams)
    }

    /** Evaluates every layer in the stack at [timeMs], preserving order. */
    fun evaluateLayers(layers: List<EditLayer>, tracks: List<KeyframeTrack>, timeMs: Long): List<EditLayer> {
        if (tracks.isEmpty()) return layers
        return layers.map { layer -> evaluateLayer(layer, tracks, timeMs) }
    }

    /** Applies already layer-filtered [layerTracks] to a params map. */
    fun evaluateParams(params: JsonMap, layerTracks: List<KeyframeTrack>, timeMs: Long): JsonMap {
        if (layerTracks.isEmpty()) return params
        val out = LinkedHashMap<String, Any?>(params)
        val pointTracks = ArrayList<Pair<Pair<Int, String>, KeyframeTrack>>()
        var changed = false
        for (track in layerTracks) {
            val pointKey = parseSelectivePointKey(track.paramKey)
            if (pointKey != null) {
                pointTracks.add(pointKey to track)
                continue
            }
            val value = evaluate(track, timeMs) ?: continue
            out[track.paramKey] = value
            changed = true
        }
        if (pointTracks.isNotEmpty()) {
            val basePoints = (out["points"] as? List<*>)
                ?.mapNotNull { selectivePointFromAny(it)?.toJsonMap() }
                ?.map { LinkedHashMap<String, Any?>(it) }
                ?.toMutableList()
                ?: mutableListOf()
            var pointsChanged = false
            for ((key, track) in pointTracks) {
                val (index, field) = key
                if (index !in basePoints.indices) continue
                val value = evaluate(track, timeMs) ?: continue
                basePoints[index][field] = value
                pointsChanged = true
            }
            if (pointsChanged) {
                out["points"] = basePoints
                changed = true
            }
        }
        return if (changed) out else params
    }

    /**
     * Inserts or replaces the keyframe at the same timestamp (same layer,
     * param and timeMs) and keeps the track sorted.
     */
    fun upsertKeyframe(
        tracks: List<KeyframeTrack>,
        layerId: String,
        paramKey: String,
        keyframe: Keyframe,
    ): List<KeyframeTrack> {
        val idx = tracks.indexOfFirst { it.layerId == layerId && it.paramKey == paramKey }
        if (idx < 0) {
            val track = KeyframeTrack(layerId, paramKey, listOf(keyframe)).normalized()
            return tracks + track
        }
        val existing = tracks[idx]
        val frames = existing.keyframes.filterNot { it.timeMs == keyframe.timeMs } + keyframe
        val updated = existing.copy(keyframes = frames).normalized()
        return tracks.toMutableList().also { it[idx] = updated }
    }

    /** Removes the keyframe at [timeMs]; empty tracks are dropped. */
    fun removeKeyframeAt(
        tracks: List<KeyframeTrack>,
        layerId: String,
        paramKey: String,
        timeMs: Long,
    ): List<KeyframeTrack> {
        val out = ArrayList<KeyframeTrack>(tracks.size)
        for (track in tracks) {
            if (track.layerId != layerId || track.paramKey != paramKey) {
                out.add(track)
                continue
            }
            val remaining = track.keyframes.filterNot { it.timeMs == timeMs }
            if (remaining.isNotEmpty()) out.add(track.copy(keyframes = remaining).normalized())
        }
        return out
    }

    /** Removes every keyframe at [timeMs] for [layerId] across all parameters. */
    fun removeLayerKeyframesAt(
        tracks: List<KeyframeTrack>,
        layerId: String,
        timeMs: Long,
    ): List<KeyframeTrack> = tracks.mapNotNull { track ->
        if (track.layerId != layerId) return@mapNotNull track
        val remaining = track.keyframes.filterNot { it.timeMs == timeMs }
        if (remaining.isEmpty()) null else track.copy(keyframes = remaining).normalized()
    }

    /** Greatest keyframe timestamp strictly before [timeMs], or null. */
    fun prevKeyframeMs(
        tracks: List<KeyframeTrack>,
        timeMs: Long,
        layerId: String? = null,
        paramKey: String? = null,
    ): Long? = matchingTimes(tracks, layerId, paramKey)
        .filter { it < timeMs }
        .maxOrNull()

    /** Smallest keyframe timestamp strictly after [timeMs], or null. */
    fun nextKeyframeMs(
        tracks: List<KeyframeTrack>,
        timeMs: Long,
        layerId: String? = null,
        paramKey: String? = null,
    ): Long? = matchingTimes(tracks, layerId, paramKey)
        .filter { it > timeMs }
        .minOrNull()

    /** Sorted distinct keyframe timestamps for [layerId] across all params. */
    fun allKeyframeTimestampsForLayer(tracks: List<KeyframeTrack>, layerId: String): List<Long> =
        matchingTimes(tracks, layerId, null).distinct().sorted()

    /** Sorted distinct timestamps for one param (or all params when null). */
    fun keyframeTimestamps(
        tracks: List<KeyframeTrack>,
        layerId: String,
        paramKey: String? = null,
    ): List<Long> = matchingTimes(tracks, layerId, paramKey).distinct().sorted()

    fun hasKeyframeAt(
        tracks: List<KeyframeTrack>,
        layerId: String,
        timeMs: Long,
        paramKey: String? = null,
    ): Boolean = matchingTimes(tracks, layerId, paramKey).any { it == timeMs }

    fun hasKeyframeTrack(
        tracks: List<KeyframeTrack>,
        layerId: String,
        paramKey: String? = null,
    ): Boolean = tracks.any {
        it.layerId == layerId &&
            (paramKey == null || it.paramKey == paramKey) &&
            it.keyframes.isNotEmpty()
    }

    fun serializeTracks(tracks: List<KeyframeTrack>): String = VideoEditJson.encodeTracks(tracks)

    fun deserializeTracks(raw: String): List<KeyframeTrack> = VideoEditJson.decodeTracks(raw)

    private fun matchingTimes(
        tracks: List<KeyframeTrack>,
        layerId: String?,
        paramKey: String?,
    ): List<Long> {
        val out = ArrayList<Long>()
        for (track in tracks) {
            if (layerId != null && track.layerId != layerId) continue
            if (paramKey != null && track.paramKey != paramKey) continue
            for (k in track.keyframes) out.add(k.timeMs)
        }
        return out
    }

    private fun sortedFrames(track: KeyframeTrack): List<Keyframe> {
        val frames = track.keyframes
        if (frames.size <= 1) return frames
        var sorted = true
        for (i in 1 until frames.size) {
            if (frames[i].timeMs <= frames[i - 1].timeMs) {
                sorted = false
                break
            }
        }
        return if (sorted) frames else track.normalized().keyframes
    }
}
