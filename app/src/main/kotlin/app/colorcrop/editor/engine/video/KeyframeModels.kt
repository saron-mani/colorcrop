package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.BrushStroke
import org.json.JSONArray
import org.json.JSONObject

/** Interpolation curve applied on the segment that starts at a keyframe. */
enum class EasingType {
    LINEAR,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT,
}

/** One animated value at a point in time. */
data class Keyframe(
    val timeMs: Long,
    val value: Double,
    val easing: EasingType = EasingType.EASE_IN_OUT,
)

/**
 * A sorted collection of keyframes for one parameter of one layer.
 * [keyframes] is kept sorted by `timeMs` with unique timestamps; use
 * [normalized] / the operations in [KeyframeEvaluator] to build new tracks.
 */
data class KeyframeTrack(
    val layerId: String,
    val paramKey: String,
    val keyframes: List<Keyframe>,
) {
    /** Sorted-by-time copy with duplicate timestamps collapsed (last wins). */
    fun normalized(): KeyframeTrack {
        if (keyframes.isEmpty()) return this
        val byTime = LinkedHashMap<Long, Keyframe>()
        for (k in keyframes) byTime[k.timeMs] = k
        val sorted = byTime.values.sortedBy { it.timeMs }
        return if (sorted == keyframes) this else copy(keyframes = sorted)
    }
}

/** One animated layer-mask snapshot at a video timeline timestamp. */
data class MaskStrokeKeyframe(
    val timeMs: Long,
    val strokes: List<BrushStroke>,
    val offsetX: Double = 0.0,
    val offsetY: Double = 0.0,
    val inverted: Boolean = false,
)

/** Metadata of the imported video clip. */
data class VideoMediaInfo(
    val uri: String,
    val displayName: String,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val frameRate: Float,
    val rotationDegrees: Int,
) {
    /** Width of the upright (display) frame after applying rotation metadata. */
    val displayWidth: Int
        get() = VideoExportMath.displayWidth(width, height, rotationDegrees)

    /** Height of the upright (display) frame after applying rotation metadata. */
    val displayHeight: Int
        get() = VideoExportMath.displayHeight(width, height, rotationDegrees)
}

/**
 * Session metadata kept alongside the active photo editor when grading a
 * video frame directly inside [app.colorcrop.editor.ui.EditorScreen].
 * Keeps source clip details, the chosen reference frame timestamp, and
 * keyframe tracks so all 33 photo tools work identically and export routes
 * to the hardware AGSL video exporter.
 */
data class VideoSessionMeta(
    val uri: String,
    val durationMs: Long,
    val fps: Float,
    val width: Int,
    val height: Int,
    val rotation: Int = 0,
    val selectedFrameMs: Long = 0L,
    val keyframes: List<KeyframeTrack> = emptyList(),
    /** Per-layer animated mask stroke/offset snapshots keyed by `layerId`. */
    val maskKeyframes: Map<String, List<MaskStrokeKeyframe>> = emptyMap(),
    /** Optional attached/extracted music track mixed or losslessly muxed on export. */
    val audioTrack: VideoAudioTrack? = null,
    val displayName: String = "video.mp4",
    /** Multi-clip timeline clips; empty for single-video and photo sessions. */
    val clips: List<VideoClip> = emptyList(),
    /** Active clip id while grading a multi-clip project, or null. */
    val activeClipId: String? = null,
) {
    /** Width of the upright (display) frame after applying rotation metadata. */
    val displayWidth: Int
        get() = VideoExportMath.displayWidth(width, height, rotation)

    /** Height of the upright (display) frame after applying rotation metadata. */
    val displayHeight: Int
        get() = VideoExportMath.displayHeight(width, height, rotation)

    fun toMediaInfo(): VideoMediaInfo = VideoMediaInfo(
        uri = uri,
        displayName = displayName,
        durationMs = durationMs,
        width = width,
        height = height,
        frameRate = fps,
        rotationDegrees = rotation,
    )

    companion object {
        fun fromMediaInfo(
            info: VideoMediaInfo,
            selectedFrameMs: Long = 0L,
            keyframes: List<KeyframeTrack> = emptyList(),
        ): VideoSessionMeta = VideoSessionMeta(
            uri = info.uri,
            durationMs = info.durationMs,
            fps = info.frameRate,
            width = info.width,
            height = info.height,
            rotation = info.rotationDegrees,
            selectedFrameMs = selectedFrameMs.coerceIn(0L, info.durationMs.coerceAtLeast(0L)),
            keyframes = keyframes,
            displayName = info.displayName,
        )
    }
}

/** JSON round-trip serialization for keyframe tracks. */
object VideoEditJson {
    fun encodeTracks(tracks: List<KeyframeTrack>): String =
        encodeTracksArray(tracks).toString()

    fun decodeTracks(raw: String): List<KeyframeTrack> = try {
        decodeTracksArray(JSONArray(raw))
    } catch (_: Exception) {
        emptyList()
    }

    private fun encodeTracksArray(tracks: List<KeyframeTrack>): JSONArray {
        val arr = JSONArray()
        for (track in tracks) {
            val t = JSONObject()
            t.put("layerId", track.layerId)
            t.put("paramKey", track.paramKey)
            val ks = JSONArray()
            for (k in track.normalized().keyframes) {
                val ko = JSONObject()
                ko.put("timeMs", k.timeMs)
                ko.put("value", k.value)
                ko.put("easing", k.easing.name)
                ks.put(ko)
            }
            t.put("keyframes", ks)
            arr.put(t)
        }
        return arr
    }

    private fun decodeTracksArray(arr: JSONArray): List<KeyframeTrack> {
        val out = ArrayList<KeyframeTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            val layerId = t.optString("layerId", "")
            val paramKey = t.optString("paramKey", "")
            if (layerId.isEmpty() || paramKey.isEmpty()) continue
            val ksArr = t.optJSONArray("keyframes") ?: continue
            val ks = ArrayList<Keyframe>(ksArr.length())
            for (j in 0 until ksArr.length()) {
                val ko = ksArr.optJSONObject(j) ?: continue
                val easing = runCatching {
                    EasingType.valueOf(ko.optString("easing", EasingType.EASE_IN_OUT.name))
                }.getOrDefault(EasingType.EASE_IN_OUT)
                ks.add(
                    Keyframe(
                        timeMs = ko.optLong("timeMs", 0L),
                        value = ko.optDouble("value", 0.0),
                        easing = easing,
                    ),
                )
            }
            if (ks.isNotEmpty()) {
                out.add(KeyframeTrack(layerId, paramKey, ks).normalized())
            }
        }
        return out
    }
}
