package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.SelectivePoint
import app.colorcrop.editor.engine.model.selectivePoints
import app.colorcrop.editor.engine.model.withSelectivePoints
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoModeSupportTest {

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
}
