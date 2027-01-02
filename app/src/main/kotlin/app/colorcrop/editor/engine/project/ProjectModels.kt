package app.colorcrop.editor.engine.project

import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.JsonSupport
import app.colorcrop.editor.engine.model.LayerMask
import app.colorcrop.editor.engine.model.StackSerializer
import app.colorcrop.editor.engine.model.createLayerId
import app.colorcrop.editor.engine.video.KeyframeTrack
import app.colorcrop.editor.engine.video.MaskStrokeKeyframe
import app.colorcrop.editor.engine.video.VideoAudioTrack
import app.colorcrop.editor.engine.video.VideoClip
import app.colorcrop.editor.engine.video.VideoEditJson
import app.colorcrop.editor.engine.video.VideoSessionMeta
import org.json.JSONArray
import org.json.JSONObject

/** Media kind owned by a saved project. */
enum class ProjectMediaType { PHOTO, VIDEO }

/**
 * Where the original photo bytes live for a saved project:
 * - [ASSET]: a bundled sample, [ProjectPhotoSource.ref] is the asset path.
 * - [FILE]: an app-private copy inside the project directory (`source.<ext>`).
 * - [URI]: a content URI kept as a fallback when copying failed.
 */
data class ProjectPhotoSource(val kind: String, val ref: String) {
    companion object {
        const val ASSET = "asset"
        const val FILE = "file"
        const val URI = "uri"
    }
}

/** Lightweight metadata used by the Home Gallery grid. */
data class ProjectSummary(
    val projectId: String,
    val mediaType: ProjectMediaType,
    val displayName: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val editCount: Int,
    val videoDurationMs: Long,
    val videoSourceAvailable: Boolean,
    val hasThumbnail: Boolean,
    val hasAudioTrack: Boolean = false,
)

/**
 * Complete non-destructive project document: the whole edit stack (layers,
 * masks, LUT/overlay/text params), video keyframes, mask keyframes and the
 * attached audio track.
 */
data class ProjectDocument(
    val projectId: String,
    val mediaType: ProjectMediaType,
    val displayName: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val layers: List<EditLayer> = emptyList(),
    val photoSource: ProjectPhotoSource? = null,
    val video: VideoSessionMeta? = null,
    val videoSourceAvailable: Boolean = true,
    /** Copied clip file name inside the project folder (e.g. `source.mp4`). */
    val videoSourceFile: String? = null,
    /** Original content URI kept as a reference/fallback. */
    val videoSourceUri: String? = null,
    /** Saved reference JPEG when the video could not be copied (`ref_frame.jpg`). */
    val refFrameFile: String? = null,
    val activeLookId: String? = null,
    val activeLookLayerIds: Set<String> = emptySet(),
) {
    val editCount: Int get() = layers.size
    val videoDurationMs: Long get() = video?.durationMs ?: 0L

    fun toSummary(hasThumbnail: Boolean): ProjectSummary = ProjectSummary(
        projectId = projectId,
        mediaType = mediaType,
        displayName = displayName,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
        editCount = editCount,
        videoDurationMs = videoDurationMs,
        videoSourceAvailable = videoSourceAvailable,
        hasThumbnail = hasThumbnail,
        hasAudioTrack = video?.audioTrack != null,
    )
}

/**
 * Lossless JSON encoding for [ProjectDocument]. Layer ids (and therefore
 * keyframe/mask keyframe layer references) are preserved across the round trip,
 * and every [LayerMask] field (including video secondary cross-blend state) is
 * serialized.
 */
object ProjectJson {
    const val SCHEMA_VERSION = 1

    fun encode(document: ProjectDocument): String {
        val root = JSONObject()
        root.put("schema", SCHEMA_VERSION)
        root.put("projectId", document.projectId)
        root.put("mediaType", document.mediaType.name)
        root.put("displayName", document.displayName)
        root.put("createdAtMs", document.createdAtMs)
        root.put("updatedAtMs", document.updatedAtMs)
        root.put("editCount", document.layers.size)
        document.photoSource?.let { source ->
            root.put(
                "photoSource",
                JSONObject()
                    .put("kind", source.kind)
                    .put("ref", source.ref),
            )
        }
        root.put("videoSourceAvailable", document.videoSourceAvailable)
        document.videoSourceFile?.let { root.put("videoSourceFile", it) }
        document.videoSourceUri?.let { root.put("videoSourceUri", it) }
        document.refFrameFile?.let { root.put("refFrameFile", it) }
        document.activeLookId?.let { root.put("activeLookId", it) }
        if (document.activeLookLayerIds.isNotEmpty()) {
            val ids = JSONArray()
            for (id in document.activeLookLayerIds) ids.put(id)
            root.put("activeLookLayerIds", ids)
        }
        root.put("layers", layersToJson(document.layers))
        document.video?.let { root.put("video", videoToJson(it)) }
        return root.toString()
    }

    fun decode(raw: String): ProjectDocument? {
        return try {
            val root = JSONObject(raw)
            val projectId = optNonBlank(root, "projectId") ?: return null
            val mediaType = runCatching {
                ProjectMediaType.valueOf(root.optString("mediaType", ProjectMediaType.PHOTO.name))
            }.getOrDefault(ProjectMediaType.PHOTO)
            val photoSource = root.optJSONObject("photoSource")?.let { obj ->
                val kind = optNonBlank(obj, "kind")
                val ref = optNonBlank(obj, "ref")
                if (kind != null && ref != null) ProjectPhotoSource(kind, ref) else null
            }
            val lookIds = LinkedHashSet<String>()
            root.optJSONArray("activeLookLayerIds")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let(lookIds::add)
                }
            }
            ProjectDocument(
                projectId = projectId,
                mediaType = mediaType,
                displayName = optNonBlank(root, "displayName")
                    ?: if (mediaType == ProjectMediaType.PHOTO) "photo" else "video.mp4",
                createdAtMs = root.optLong("createdAtMs", 0L),
                updatedAtMs = root.optLong("updatedAtMs", 0L),
                layers = layersFromJson(root.optJSONArray("layers")),
                photoSource = photoSource,
                video = root.optJSONObject("video")?.let { videoFromJson(it) },
                videoSourceAvailable = root.optBoolean("videoSourceAvailable", true),
                videoSourceFile = optNonBlank(root, "videoSourceFile"),
                videoSourceUri = optNonBlank(root, "videoSourceUri"),
                refFrameFile = optNonBlank(root, "refFrameFile"),
                activeLookId = optNonBlank(root, "activeLookId"),
                activeLookLayerIds = lookIds,
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Reads only the gallery metadata from a `project.json` string. */
    fun decodeSummary(raw: String, hasThumbnail: Boolean): ProjectSummary? {
        return try {
            val root = JSONObject(raw)
            val projectId = optNonBlank(root, "projectId") ?: return null
            val mediaType = runCatching {
                ProjectMediaType.valueOf(root.optString("mediaType", ProjectMediaType.PHOTO.name))
            }.getOrDefault(ProjectMediaType.PHOTO)
            val video = root.optJSONObject("video")
            ProjectSummary(
                projectId = projectId,
                mediaType = mediaType,
                displayName = optNonBlank(root, "displayName")
                    ?: if (mediaType == ProjectMediaType.PHOTO) "photo" else "video.mp4",
                createdAtMs = root.optLong("createdAtMs", 0L),
                updatedAtMs = root.optLong("updatedAtMs", 0L),
                editCount = run {
                    var count = root.optJSONArray("layers")?.length() ?: 0
                    video?.optJSONArray("clips")?.let { clips ->
                        for (i in 0 until clips.length()) {
                            count += clips.optJSONObject(i)?.optJSONArray("layers")?.length() ?: 0
                        }
                    }
                    count
                },
                videoDurationMs = video?.optLong("durationMs", 0L) ?: 0L,
                videoSourceAvailable = root.optBoolean("videoSourceAvailable", true),
                hasThumbnail = hasThumbnail,
                hasAudioTrack = video?.optJSONObject("audioTrack") != null,
            )
        } catch (_: Exception) {
            null
        }
    }

    // -- Layers / masks ---------------------------------------------------

    private fun layersToJson(layers: List<EditLayer>): JSONArray {
        val arr = JSONArray()
        for (layer in layers) {
            val obj = JSONObject()
            obj.put("id", layer.id)
            obj.put("tool", layer.tool)
            obj.put("params", JsonSupport.toOrgJson(JsonSupport.deepCopyMap(layer.params)))
            layer.mask?.let { obj.put("mask", JsonSupport.toOrgJson(maskToMap(it))) }
            obj.put("enabled", layer.enabled)
            arr.put(obj)
        }
        return arr
    }

    private fun layersFromJson(arr: JSONArray?): List<EditLayer> {
        if (arr == null) return emptyList()
        val out = ArrayList<EditLayer>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val tool = obj.optString("tool", "")
            if (tool.isEmpty()) continue
            val params = JsonSupport.normalizeMap(obj.optJSONObject("params"))
            val mask = obj.optJSONObject("mask")?.let { maskFromJson(JsonSupport.normalizeMap(it)) }
            val enabled = if (obj.has("enabled") && !obj.isNull("enabled")) {
                obj.optBoolean("enabled", true)
            } else {
                true
            }
            out.add(
                EditLayer(
                    id = optNonBlank(obj, "id") ?: createLayerId(),
                    tool = tool,
                    params = params,
                    mask = mask,
                    enabled = enabled,
                ),
            )
        }
        return out
    }

    fun maskToMap(mask: LayerMask): Map<String, Any?> = linkedMapOf<String, Any?>(
        "type" to mask.type,
        "strokes" to mask.strokes.map { StackSerializer.strokeToMap(it) },
        "inverted" to mask.inverted,
        "showOverlay" to mask.showOverlay,
        "offsetX" to mask.offsetX,
        "offsetY" to mask.offsetY,
        "secondaryOffsetX" to mask.secondaryOffsetX,
        "secondaryOffsetY" to mask.secondaryOffsetY,
        "secondaryInverted" to mask.secondaryInverted,
        "blendT" to mask.blendT.toDouble(),
    ).apply {
        mask.secondaryStrokes?.let { secondary ->
            put("secondaryStrokes", secondary.map { StackSerializer.strokeToMap(it) })
        }
    }

    fun maskFromJson(map: Map<String, Any?>): LayerMask {
        val secondary = (map["secondaryStrokes"] as? List<*>)?.mapNotNull { item ->
            asStringMap(item)?.let { StackSerializer.strokeFromMap(it) }
        }
        return LayerMask(
            type = map["type"] as? String ?: "brush",
            strokes = strokesFromList(map["strokes"] as? List<*>),
            inverted = map["inverted"] as? Boolean ?: false,
            showOverlay = map["showOverlay"] as? Boolean ?: false,
            offsetX = (map["offsetX"] as? Number)?.toDouble() ?: 0.0,
            offsetY = (map["offsetY"] as? Number)?.toDouble() ?: 0.0,
            secondaryStrokes = secondary,
            secondaryOffsetX = (map["secondaryOffsetX"] as? Number)?.toDouble() ?: 0.0,
            secondaryOffsetY = (map["secondaryOffsetY"] as? Number)?.toDouble() ?: 0.0,
            secondaryInverted = map["secondaryInverted"] as? Boolean ?: false,
            blendT = (map["blendT"] as? Number)?.toFloat() ?: 0f,
        )
    }

    private fun strokesFromJsonArray(arr: JSONArray?): List<BrushStroke> {
        if (arr == null) return emptyList()
        val out = ArrayList<BrushStroke>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            StackSerializer.strokeFromMap(JsonSupport.normalizeMap(obj))?.let(out::add)
        }
        return out
    }

    private fun strokesFromList(list: List<*>?): List<BrushStroke> {
        if (list == null) return emptyList()
        return list.mapNotNull { item -> asStringMap(item)?.let { StackSerializer.strokeFromMap(it) } }
    }

    private fun asStringMap(value: Any?): Map<String, Any?>? {
        val map = value as? Map<*, *> ?: return null
        val out = LinkedHashMap<String, Any?>()
        for ((k, v) in map) out[k.toString()] = v
        return out
    }

    // -- Video session ----------------------------------------------------

    private fun videoToJson(meta: VideoSessionMeta): JSONObject {
        val obj = JSONObject()
        obj.put("uri", meta.uri)
        obj.put("displayName", meta.displayName)
        obj.put("durationMs", meta.durationMs)
        obj.put("fps", meta.fps.toDouble())
        obj.put("width", meta.width)
        obj.put("height", meta.height)
        obj.put("rotation", meta.rotation)
        obj.put("selectedFrameMs", meta.selectedFrameMs)
        obj.put("keyframes", JSONArray(VideoEditJson.encodeTracks(meta.keyframes)))
        obj.put("maskKeyframes", maskKeyframesToJson(meta.maskKeyframes))
        meta.audioTrack?.let { track -> obj.put("audioTrack", audioToJson(track)) }
        meta.activeClipId?.let { obj.put("activeClipId", it) }
        if (meta.clips.isNotEmpty()) {
            val clipsArr = JSONArray()
            for (clip in meta.clips) clipsArr.put(clipToJson(clip))
            obj.put("clips", clipsArr)
        }
        return obj
    }

    private fun maskKeyframesToJson(map: Map<String, List<MaskStrokeKeyframe>>): JSONObject {
        val maskObj = JSONObject()
        for ((layerId, keyframes) in map) {
            val arr = JSONArray()
            for (kf in keyframes) {
                val item = JSONObject()
                item.put("timeMs", kf.timeMs)
                item.put("strokes", JsonSupport.toOrgJson(kf.strokes.map { StackSerializer.strokeToMap(it) }))
                item.put("offsetX", kf.offsetX)
                item.put("offsetY", kf.offsetY)
                item.put("inverted", kf.inverted)
                arr.put(item)
            }
            maskObj.put(layerId, arr)
        }
        return maskObj
    }

    private fun maskKeyframesFromJson(mapObj: JSONObject?): Map<String, List<MaskStrokeKeyframe>> {
        if (mapObj == null) return emptyMap()
        val maskKeyframes = LinkedHashMap<String, List<MaskStrokeKeyframe>>()
        val keys = mapObj.keys()
        while (keys.hasNext()) {
            val layerId = keys.next()
            val arr = mapObj.optJSONArray(layerId) ?: continue
            val list = ArrayList<MaskStrokeKeyframe>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                list.add(
                    MaskStrokeKeyframe(
                        timeMs = item.optLong("timeMs", 0L),
                        strokes = strokesFromJsonArray(item.optJSONArray("strokes")),
                        offsetX = item.optDouble("offsetX", 0.0),
                        offsetY = item.optDouble("offsetY", 0.0),
                        inverted = item.optBoolean("inverted", false),
                    ),
                )
            }
            if (list.isNotEmpty()) maskKeyframes[layerId] = list.sortedBy { it.timeMs }
        }
        return maskKeyframes
    }

    private fun clipToJson(clip: VideoClip): JSONObject {
        val obj = JSONObject()
        obj.put("clipId", clip.clipId)
        obj.put("uri", clip.uri)
        obj.put("displayName", clip.displayName)
        obj.put("sourceDurationMs", clip.sourceDurationMs)
        obj.put("trimStartMs", clip.trimStartMs)
        obj.put("trimEndMs", clip.trimEndMs)
        obj.put("fps", clip.fps.toDouble())
        obj.put("width", clip.width)
        obj.put("height", clip.height)
        obj.put("rotation", clip.rotation)
        obj.put("selectedFrameMs", clip.selectedFrameMs)
        obj.put("layers", layersToJson(clip.layers))
        obj.put("keyframes", JSONArray(VideoEditJson.encodeTracks(clip.keyframes)))
        obj.put("maskKeyframes", maskKeyframesToJson(clip.maskKeyframes))
        clip.thumbPath?.let { obj.put("thumbPath", it) }
        return obj
    }

    private fun clipFromJson(obj: JSONObject): VideoClip? {
        val clipId = optNonBlank(obj, "clipId") ?: return null
        val uri = obj.optString("uri", "")
        val keyframes: List<KeyframeTrack> = runCatching {
            VideoEditJson.decodeTracks(obj.optJSONArray("keyframes")?.toString() ?: "[]")
        }.getOrDefault(emptyList())
        return VideoClip(
            clipId = clipId,
            uri = uri,
            displayName = obj.optString("displayName", "video.mp4"),
            sourceDurationMs = obj.optLong("sourceDurationMs", 0L),
            trimStartMs = obj.optLong("trimStartMs", 0L),
            trimEndMs = obj.optLong("trimEndMs", 0L),
            fps = obj.optDouble("fps", 30.0).toFloat(),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            rotation = obj.optInt("rotation", 0),
            selectedFrameMs = obj.optLong("selectedFrameMs", 0L),
            layers = layersFromJson(obj.optJSONArray("layers")),
            keyframes = keyframes,
            maskKeyframes = maskKeyframesFromJson(obj.optJSONObject("maskKeyframes")),
            thumbPath = optNonBlank(obj, "thumbPath"),
        )
    }

    private fun videoFromJson(obj: JSONObject): VideoSessionMeta {
        val keyframes: List<KeyframeTrack> = runCatching {
            VideoEditJson.decodeTracks(obj.optJSONArray("keyframes")?.toString() ?: "[]")
        }.getOrDefault(emptyList())
        val maskKeyframes = maskKeyframesFromJson(obj.optJSONObject("maskKeyframes"))
        val clips = ArrayList<VideoClip>()
        obj.optJSONArray("clips")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { clipFromJson(it) }?.let(clips::add)
            }
        }
        return VideoSessionMeta(
            uri = obj.optString("uri", ""),
            durationMs = obj.optLong("durationMs", 0L),
            fps = obj.optDouble("fps", 30.0).toFloat(),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            rotation = obj.optInt("rotation", 0),
            selectedFrameMs = obj.optLong("selectedFrameMs", 0L),
            keyframes = keyframes,
            maskKeyframes = maskKeyframes,
            audioTrack = obj.optJSONObject("audioTrack")?.let { audioFromJson(it) },
            displayName = obj.optString("displayName", "video.mp4"),
            clips = clips,
            activeClipId = optNonBlank(obj, "activeClipId"),
        )
    }

    private fun audioToJson(track: VideoAudioTrack): JSONObject = JSONObject()
        .put("cachedFilePath", track.cachedFilePath)
        .put("displayName", track.displayName)
        .put("sourceDurationMs", track.sourceDurationMs)
        .put("trimStartMs", track.trimStartMs)
        .put("trimEndMs", track.trimEndMs)
        .put("musicVolume", track.musicVolume.toDouble())
        .put("originalVideoVolume", track.originalVideoVolume.toDouble())
        .put("fadeOutMs", track.fadeOutMs)
        .put("mimeType", track.mimeType)

    private fun audioFromJson(obj: JSONObject): VideoAudioTrack {
        val sourceDuration = obj.optLong("sourceDurationMs", 0L)
        return VideoAudioTrack(
            cachedFilePath = obj.optString("cachedFilePath", ""),
            displayName = obj.optString("displayName", "audio"),
            sourceDurationMs = sourceDuration,
            trimStartMs = obj.optLong("trimStartMs", 0L),
            trimEndMs = obj.optLong("trimEndMs", sourceDuration),
            musicVolume = obj.optDouble("musicVolume", 1.0).toFloat(),
            originalVideoVolume = obj.optDouble("originalVideoVolume", 0.0).toFloat(),
            fadeOutMs = obj.optInt("fadeOutMs", 0),
            mimeType = obj.optString("mimeType", ""),
        )
    }

    private fun optNonBlank(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.optString(key, "")
        return value.takeIf { it.isNotBlank() }
    }
}
