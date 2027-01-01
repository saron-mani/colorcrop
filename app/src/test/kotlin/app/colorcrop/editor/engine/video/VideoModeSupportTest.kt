package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.SelectivePoint
import app.colorcrop.editor.engine.model.selectivePoints
import app.colorcrop.editor.engine.model.withSelectivePoints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoModeSupportTest {

    private fun layer(id: String = "L1", tool: String = "tuneImage", params: Map<String, Any?> = mapOf("brightness" to 0.0)) =
        EditLayer(id = id, tool = tool, params = LinkedHashMap(params), enabled = true)

    private fun state(
        layers: List<EditLayer>,
        tracks: List<KeyframeTrack> = emptyList(),
        playheadMs: Long = 1000L,
        auto: Boolean = false,
    ) = VideoEditState(layers = layers, keyframeTracks = tracks, playheadMs = playheadMs, autoKeyframeEnabled = auto)

    @Test
    fun paramChangeWithoutAutoOrTrack_updatesBaseOnly() {
        val start = state(listOf(layer()))
        val next = VideoModeSupport.applyVideoParamChange(start, "L1", "brightness", 40.0)
        assertEquals(40.0, (next.layers[0].params["brightness"] as Number).toDouble(), 0.0)
        assertTrue(next.keyframeTracks.isEmpty())
    }

    @Test
    fun paramChangeWithAutoKeyframe_upsertsKeyframeAtPlayhead() {
        val start = state(listOf(layer()), auto = true, playheadMs = 1500L)
        val next = VideoModeSupport.applyVideoParamChange(start, "L1", "brightness", 40.0)
        assertEquals(1, next.keyframeTracks.size)
        val track = next.keyframeTracks[0]
        assertEquals("L1", track.layerId)
        assertEquals("brightness", track.paramKey)
        assertEquals(1, track.keyframes.size)
        assertEquals(1500L, track.keyframes[0].timeMs)
        assertEquals(40.0, track.keyframes[0].value, 0.0)
    }

    @Test
    fun paramChangeWithExistingTrackAndAutoOff_stillUpserts() {
        val track = KeyframeTrack("L1", "brightness", listOf(Keyframe(0L, 0.0), Keyframe(2000L, 60.0)))
        val start = state(listOf(layer()), tracks = listOf(track), auto = false, playheadMs = 1000L)
        val next = VideoModeSupport.applyVideoParamChange(start, "L1", "brightness", 25.0)
        val updated = next.keyframeTracks.single()
        assertEquals(listOf(0L, 1000L, 2000L), updated.keyframes.map { it.timeMs })
        // Evaluated mid-segment at the new keyframe equals the new value.
        assertEquals(25.0, KeyframeEvaluator.evaluate(updated, 1000L)!!, 1e-9)
    }

    @Test
    fun selectivePointKey_updatesPointAndKeyframesWhenAutoOn() {
        val point = SelectivePoint(x = 0.4, y = 0.6, radius = 0.28)
        val sel = layer(
            id = "S1",
            tool = "selective",
            params = linkedMapOf("points" to listOf(point), "activePoint" to 0.0),
        )
        val start = state(listOf(sel), auto = true, playheadMs = 500L)
        val next = VideoModeSupport.applyVideoParamChange(start, "S1", "point.0.x", 0.7)
        val moved = next.layers[0].params.selectivePoints()[0]
        assertEquals(0.7, moved.x, 0.0)
        val track = next.keyframeTracks.single()
        assertEquals("point.0.x", track.paramKey)
        assertEquals(0.7, KeyframeEvaluator.evaluate(track, 500L)!!, 0.0)
    }

    @Test
    fun outOfRangePointIndex_isIgnored() {
        val sel = layer(id = "S1", tool = "selective", params = linkedMapOf("points" to emptyList<SelectivePoint>()))
        val start = state(listOf(sel), auto = true)
        val next = VideoModeSupport.applyVideoParamChange(start, "S1", "point.3.brightness", 50.0)
        assertEquals(start, next)
    }

    @Test
    fun addAndRemoveKeyframe_roundTrip() {
        val start = state(listOf(layer()))
        val added = VideoModeSupport.addVideoKeyframe(start, "L1", "contrast", 800L, 30.0)
        assertTrue(KeyframeEvaluator.hasKeyframeAt(added.keyframeTracks, "L1", 800L))
        val removed = VideoModeSupport.removeVideoKeyframe(added, "L1", "contrast", 800L)
        assertFalse(KeyframeEvaluator.hasKeyframeAt(removed.keyframeTracks, "L1", 800L))
        assertTrue(removed.keyframeTracks.isEmpty())
    }

    @Test
    fun allTimestampsForLayer_sortedDistinctAcrossParams() {
        val tracks = listOf(
            KeyframeTrack("L1", "brightness", listOf(Keyframe(200L, 1.0), Keyframe(900L, 2.0))),
            KeyframeTrack("L1", "contrast", listOf(Keyframe(200L, 1.0))),
            KeyframeTrack("L2", "brightness", listOf(Keyframe(50L, 1.0))),
        )
        val st = state(listOf(layer()), tracks = tracks)
        assertEquals(listOf(200L, 900L), VideoModeSupport.allTimestampsForLayer(st, "L1"))
        assertEquals(listOf(50L, 200L, 900L), VideoModeSupport.allTimestampsForLayer(st, null))
    }

    @Test
    fun withSelectivePoints_roundTripsTypedPoints() {
        val params = linkedMapOf<String, Any?>("points" to emptyList<SelectivePoint>())
        val point = SelectivePoint(x = 0.2, y = 0.3, radius = 0.4, brightness = 10.0)
        val updated = params.withSelectivePoints(listOf(point))
        val decoded = updated.selectivePoints()
        assertEquals(1, decoded.size)
        assertEquals(0.2, decoded[0].x, 0.0)
        assertEquals(10.0, decoded[0].brightness, 0.0)
    }

    @Test
    fun formatTimecode_isTabularMinutesSecondsTenths() {
        assertEquals("00:00.0", VideoModeSupport.formatVideoTimecode(0L))
        assertEquals("00:01.5", VideoModeSupport.formatVideoTimecode(1500L))
        assertEquals("01:02.3", VideoModeSupport.formatVideoTimecode(62349L))
        assertEquals("00:00.0", VideoModeSupport.formatVideoTimecode(-50L))
    }

    @Test
    fun formatClock_isMinutesSeconds() {
        assertEquals("00:00", VideoModeSupport.formatVideoClock(0L))
        assertEquals("00:01", VideoModeSupport.formatVideoClock(1999L))
        assertEquals("01:02", VideoModeSupport.formatVideoClock(62349L))
        assertEquals("00:00", VideoModeSupport.formatVideoClock(-50L))
    }

    @Test
    fun formatResolutionFps_formatsCommonAndEdgeValues() {
        assertEquals("1080×1920 · 30 fps", VideoModeSupport.formatResolutionFps(1080, 1920, 30f))
        assertEquals("1920×1080 · 29.97 fps", VideoModeSupport.formatResolutionFps(1920, 1080, 29.97f))
        assertEquals("1280×720 · 60 fps", VideoModeSupport.formatResolutionFps(1280, 720, 59.998f))
        assertEquals("1280×720 · 59.94 fps", VideoModeSupport.formatResolutionFps(1280, 720, 59.94f))
        assertEquals("1280×720", VideoModeSupport.formatResolutionFps(1280, 720, 0f))
        assertEquals("24 fps", VideoModeSupport.formatResolutionFps(0, 0, 24f))
        assertEquals("", VideoModeSupport.formatResolutionFps(0, 0, Float.NaN))
    }

    @Test
    fun videoSessionMeta_computesUprightDimsAndRoundTripsMediaInfo() {
        val info = VideoMediaInfo(
            uri = "content://v/1",
            displayName = "clip.mp4",
            durationMs = 5000L,
            width = 1920,
            height = 1080,
            frameRate = 30f,
            rotationDegrees = 90,
        )
        val meta = VideoSessionMeta.fromMediaInfo(info, selectedFrameMs = 9999L)
        assertEquals(5000L, meta.selectedFrameMs)
        assertEquals(1080, meta.displayWidth)
        assertEquals(1920, meta.displayHeight)
        assertEquals(info, meta.toMediaInfo())
    }

    @Test
    fun defaultVideoState_autoKeyframeIsOn() {
        assertTrue(VideoEditState().autoKeyframeEnabled)
    }

    @Test
    fun supportedVideoTools_matchShaderSource() {
        for (tool in listOf("selective", "vignette", "tuneImage", "whiteBalance", "details", "blackAndWhite", "grainyFilm", "drama", "noir", "vintage", "curves")) {
            assertTrue(tool, VideoModeSupport.isVideoTool(tool))
        }
        assertFalse(VideoModeSupport.isVideoTool("crop"))
    }
}
