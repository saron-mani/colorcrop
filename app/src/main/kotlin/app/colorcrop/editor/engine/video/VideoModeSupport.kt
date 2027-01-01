package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.SelectivePoint
import app.colorcrop.editor.engine.model.toJsonMap
import java.util.Locale
import kotlin.math.abs

/**
 * Pure-Kotlin helpers shared by the unified video session, contextual
 * keyframe timeline bar, frame picker, and export sheet.
 */
object VideoModeSupport {

    /** Tools that expose the contextual keyframe timeline inside the unified editor. */
    val KEYFRAME_TIMELINE_TOOLS: Set<String> = setOf("selective", "vignette")

    /** Whether [toolId] shows the contextual keyframe timeline in video mode. */
    fun isKeyframeTimelineTool(toolId: String?): Boolean = toolId in KEYFRAME_TIMELINE_TOOLS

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

    /** Writes Selective points in canonical JSON-map form onto a params map. */
    fun withSelectivePointMaps(params: JsonMap, points: List<SelectivePoint>): JsonMap =
        LinkedHashMap(params).apply { put("points", points.map { it.toJsonMap() }) }

    /** Formats [ms] as `MM:SS.d` (minutes:seconds.tenths). */
    fun formatVideoTimecode(ms: Long): String {
        val totalMs = ms.coerceAtLeast(0L)
        val totalSec = totalMs / 1000L
        val minutes = totalSec / 60L
        val seconds = totalSec % 60L
        val tenths = (totalMs % 1000L) / 100L
        return "%02d:%02d.%d".format(Locale.US, minutes, seconds, tenths)
    }

    /** Formats [ms] as compact tabular `MM:SS` (minutes:seconds) for scrub strips. */
    fun formatVideoClock(ms: Long): String {
        val totalSec = ms.coerceAtLeast(0L) / 1000L
        val minutes = totalSec / 60L
        val seconds = totalSec % 60L
        return "%02d:%02d".format(Locale.US, minutes, seconds)
    }

    /** Formats upright video dimensions and frame rate, e.g. `1080×1920 · 30 fps`. */
    fun formatResolutionFps(width: Int, height: Int, fps: Float): String {
        val res = if (width > 0 && height > 0) "${width}×${height}" else null
        val rate = if (fps > 0f && fps.isFinite()) {
            val rounded = Math.round(fps)
            if (abs(fps - rounded) < 0.01f) "$rounded fps"
            else "%.2f fps".format(Locale.US, fps)
        } else {
            null
        }
        return listOfNotNull(res, rate).joinToString(" · ")
    }
}
