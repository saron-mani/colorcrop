package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.JsonMap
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
        get() = if (rotationDegrees == 90 || rotationDegrees == 270) height else width

    /** Height of the upright (display) frame after applying rotation metadata. */
    val displayHeight: Int
        get() = if (rotationDegrees == 90 || rotationDegrees == 270) width else height

    fun toJsonMap(): JsonMap = linkedMapOf(
        "uri" to uri,
        "displayName" to displayName,
        "durationMs" to durationMs,
        "width" to width,
        "height" to height,
        "frameRate" to frameRate.toDouble(),
        "rotationDegrees" to rotationDegrees,
    )

    companion object {
        fun fromJsonMap(map: Map<*, *>): VideoMediaInfo? {
            val uri = map["uri"] as? String ?: return null
            return VideoMediaInfo(
                uri = uri,
                displayName = (map["displayName"] as? String) ?: "video.mp4",
                durationMs = (map["durationMs"] as? Number)?.toLong() ?: 0L,
                width = (map["width"] as? Number)?.toInt() ?: 0,
                height = (map["height"] as? Number)?.toInt() ?: 0,
                frameRate = (map["frameRate"] as? Number)?.toFloat() ?: 30f,
                rotationDegrees = (map["rotationDegrees"] as? Number)?.toInt() ?: 0,
            )
        }
    }
}

/**
 * Session metadata kept alongside the active photo editor when grading a
 * video frame directly inside [app.colorcrop.editor.ui.EditorScreen].
 * Keeps source clip details, the chosen reference frame timestamp, and
 * keyframe tracks so all 33 photo tools work identically and export can
 * route to the video export sheet.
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
    val displayName: String = "video.mp4",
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

/** Immutable snapshot of the video edit session. */
data class VideoEditState(
    val layers: List<EditLayer> = emptyList(),
    val keyframeTracks: List<KeyframeTrack> = emptyList(),
    val playheadMs: Long = 0L,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val isPlaying: Boolean = false,
    val autoKeyframeEnabled: Boolean = true,
    val video: VideoMediaInfo? = null,
) {
    val effectiveTrimStartMs: Long get() = trimStartMs.coerceAtLeast(0L)
    val effectiveTrimEndMs: Long
        get() {
            val duration = video?.durationMs ?: Long.MAX_VALUE
            return if (trimEndMs <= 0L) duration else trimEndMs.coerceAtMost(duration)
        }

    fun tracksForLayer(layerId: String): List<KeyframeTrack> =
        keyframeTracks.filter { it.layerId == layerId }
}

/** JSON round-trip serialization for the video edit state and tracks. */
object VideoEditJson {
    const val VERSION = 1

    fun encodeTracks(tracks: List<KeyframeTrack>): String =
        encodeTracksArray(tracks).toString()

    fun decodeTracks(raw: String): List<KeyframeTrack> = try {
        decodeTracksArray(JSONArray(raw))
    } catch (_: Exception) {
        emptyList()
    }

    fun encodeState(state: VideoEditState): String {
        val root = JSONObject()
        root.put("version", VERSION)
        state.video?.let { root.put("video", toJsonObject(it.toJsonMap())) }
        val layersArr = JSONArray()
        for (layer in state.layers) {
            val obj = JSONObject()
            obj.put("id", layer.id)
            obj.put("tool", layer.tool)
            obj.put("params", toJsonObject(layer.params))
            layer.mask?.let { mask ->
                obj.put(
                    "mask",
                    toJsonObject(
                        app.colorcrop.editor.engine.model.StackSerializer.maskToMap(mask),
                    ),
                )
            }
            obj.put("enabled", layer.enabled)
            layersArr.put(obj)
        }
        root.put("layers", layersArr)
        root.put("keyframeTracks", encodeTracksArray(state.keyframeTracks))
        root.put("playheadMs", state.playheadMs)
        root.put("trimStartMs", state.trimStartMs)
        root.put("trimEndMs", state.trimEndMs)
        root.put("isPlaying", state.isPlaying)
        root.put("autoKeyframeEnabled", state.autoKeyframeEnabled)
        return root.toString()
    }

    fun decodeState(raw: String): VideoEditState? = try {
        val root = JSONObject(raw)
        val layers = ArrayList<EditLayer>()
        val layersArr = root.optJSONArray("layers")
        if (layersArr != null) {
            for (i in 0 until layersArr.length()) {
                val obj = layersArr.optJSONObject(i) ?: continue
                val tool = obj.optString("tool", "")
                if (tool.isEmpty()) continue
                val id = obj.optString("id", "").ifEmpty { "layer-$i" }
                val paramsObj = obj.optJSONObject("params")
                val params: JsonMap = paramsObj?.let { toJsonMap(it) } ?: emptyMap()
                val mask = obj.optJSONObject("mask")?.let { m ->
                    app.colorcrop.editor.engine.model.StackSerializer.maskFromMap(toJsonMap(m))
                }
                layers.add(
                    EditLayer(
                        id = id,
                        tool = tool,
                        params = params,
                        mask = mask,
                        enabled = obj.optBoolean("enabled", true),
                    ),
                )
            }
        }
        val videoObj = root.optJSONObject("video")
        val video = videoObj?.let { VideoMediaInfo.fromJsonMap(toJsonMap(it)) }
        val tracksArr = root.optJSONArray("keyframeTracks")
        val tracks = tracksArr?.let { decodeTracksArray(it) } ?: emptyList()
        VideoEditState(
            layers = layers,
            keyframeTracks = tracks,
            playheadMs = root.optLong("playheadMs", 0L),
            trimStartMs = root.optLong("trimStartMs", 0L),
            trimEndMs = root.optLong("trimEndMs", 0L),
            isPlaying = root.optBoolean("isPlaying", false),
            autoKeyframeEnabled = root.optBoolean("autoKeyframeEnabled", true),
            video = video,
        )
    } catch (_: Exception) {
        null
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

    private fun toJsonObject(map: Map<String, Any?>): JSONObject {
        val obj = JSONObject()
        for ((k, v) in map) putJsonValue(obj, k, v)
        return obj
    }

    private fun putJsonValue(target: JSONObject, key: String, value: Any?) {
        when (value) {
            null -> target.put(key, JSONObject.NULL)
            is Map<*, *> -> target.put(key, toJsonObject(value.entries.associate { it.key.toString() to it.value }))
            is List<*> -> {
                val arr = JSONArray()
                for (v in value) putArrayValue(arr, v)
                target.put(key, arr)
            }
            is Boolean, is String -> target.put(key, value)
            is Number -> target.put(key, value.toDouble())
            else -> target.put(key, value.toString())
        }
    }

    private fun putArrayValue(arr: JSONArray, value: Any?) {
        when (value) {
            null -> arr.put(JSONObject.NULL)
            is Map<*, *> -> arr.put(toJsonObject(value.entries.associate { it.key.toString() to it.value }))
            is List<*> -> {
                val inner = JSONArray()
                for (v in value) putArrayValue(inner, v)
                arr.put(inner)
            }
            is Boolean, is String -> arr.put(value)
            is Number -> arr.put(value.toDouble())
            else -> arr.put(value.toString())
        }
    }

    private fun toJsonMap(obj: JSONObject): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out[key] = when (val v = obj.opt(key)) {
                null, JSONObject.NULL -> null
                is JSONObject -> toJsonMap(v)
                is JSONArray -> (0 until v.length()).map { i -> fromJsonValue(v.opt(i)) }
                is Number -> v.toDouble()
                is Boolean, is String -> v
                else -> v.toString()
            }
        }
        return out
    }

    private fun fromJsonValue(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject -> toJsonMap(value)
        is JSONArray -> (0 until value.length()).map { i -> fromJsonValue(value.opt(i)) }
        is Number -> value.toDouble()
        is Boolean, is String -> value
        else -> value.toString()
    }
}

/** Convenience JSON round-trip extensions on the state. */
fun VideoEditState.toJson(): String = VideoEditJson.encodeState(this)

fun videoEditStateFromJson(raw: String): VideoEditState? = VideoEditJson.decodeState(raw)
