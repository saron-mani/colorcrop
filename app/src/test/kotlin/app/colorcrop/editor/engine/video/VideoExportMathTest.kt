package app.colorcrop.editor.engine.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Export sizing/aspect correctness for portrait, landscape and square video. */
class VideoExportMathTest {

    private fun assertAspect(expectedW: Int, expectedH: Int, actualW: Int, actualH: Int) {
        val expectedRatio = expectedW.toDouble() / expectedH.toDouble()
        val actualRatio = actualW.toDouble() / actualH.toDouble()
        assertTrue(
            "aspect drifted: expected $expectedW x $expectedH, got $actualW x $actualH",
            abs(expectedRatio - actualRatio) <= 0.01 * expectedRatio,
        )
    }

    @Test
    fun displayDimensions_applyRotationMetadata() {
        val portrait = VideoMediaInfo("content://v/1", "p.mp4", 5000, 1920, 1080, 30f, 90)
        assertEquals(1080, portrait.displayWidth)
        assertEquals(1920, portrait.displayHeight)

        val portrait270 = portrait.copy(rotationDegrees = 270)
        assertEquals(1080, portrait270.displayWidth)
        assertEquals(1920, portrait270.displayHeight)

        val landscape = portrait.copy(rotationDegrees = 0)
        assertEquals(1920, landscape.displayWidth)
        assertEquals(1080, landscape.displayHeight)

        val square = VideoMediaInfo("content://v/2", "s.mp4", 5000, 1080, 1080, 30f, 90)
        assertEquals(1080, square.displayWidth)
        assertEquals(1080, square.displayHeight)

        assertEquals(1080, VideoExportMath.displayWidth(1920, 1080, 90))
        assertEquals(1920, VideoExportMath.displayHeight(1920, 1080, 90))
        assertEquals(1280, VideoExportMath.displayWidth(1280, 720, 0))
        assertEquals(720, VideoExportMath.displayHeight(1280, 720, 0))
    }

    @Test
    fun portrait_neverStretchedToLandscape() {
        // 1080x1920 portrait clip.
        assertEquals(1080 to 1920, VideoExportMath.outputSize(1080, 1920, VideoResolutionPreset.ORIGINAL))
        assertEquals(608 to 1080, VideoExportMath.outputSize(1080, 1920, VideoResolutionPreset.P1080))
        assertEquals(405 to 720, VideoExportMath.outputSize(1080, 1920, VideoResolutionPreset.P720))
        assertAspect(1080, 1920, 608, 1080)
        assertAspect(1080, 1920, 405, 720)
        assertTrue("portrait must stay portrait at 1080p", 608 < 1080)
        assertTrue("portrait must stay portrait at 720p", 405 < 720)

        // 4K portrait 2160x3840 downscales with the same aspect.
        val (w1080, h1080) = VideoExportMath.outputSize(2160, 3840, VideoResolutionPreset.P1080)
        assertEquals(1080, h1080)
        assertEquals(608, w1080)
        val (w720, h720) = VideoExportMath.outputSize(2160, 3840, VideoResolutionPreset.P720)
        assertEquals(720, h720)
        assertEquals(405, w720)
    }

    @Test
    fun landscape_staysLandscapeAtEveryPreset() {
        assertEquals(1920 to 1080, VideoExportMath.outputSize(1920, 1080, VideoResolutionPreset.ORIGINAL))
        assertEquals(1920 to 1080, VideoExportMath.outputSize(1920, 1080, VideoResolutionPreset.P1080))
        assertEquals(1280 to 720, VideoExportMath.outputSize(1920, 1080, VideoResolutionPreset.P720))
        assertAspect(1920, 1080, 1280, 720)

        val (w, h) = VideoExportMath.outputSize(3840, 2160, VideoResolutionPreset.P1080)
        assertEquals(1920 to 1080, w to h)
    }

    @Test
    fun square_staysSquareAtEveryPreset() {
        assertEquals(1080 to 1080, VideoExportMath.outputSize(1080, 1080, VideoResolutionPreset.ORIGINAL))
        assertEquals(1080 to 1080, VideoExportMath.outputSize(1080, 1080, VideoResolutionPreset.P1080))
        assertEquals(720 to 720, VideoExportMath.outputSize(1080, 1080, VideoResolutionPreset.P720))
        assertEquals(720 to 720, VideoExportMath.outputSize(1440, 1440, VideoResolutionPreset.P720))
    }

    @Test
    fun presetsNeverUpscaleOrChangeUnknownSources() {
        assertEquals(480 to 270, VideoExportMath.outputSize(480, 270, VideoResolutionPreset.P720))
        assertEquals(480 to 270, VideoExportMath.outputSize(480, 270, VideoResolutionPreset.P1080))
        assertEquals(720 to 720, VideoExportMath.outputSize(720, 720, VideoResolutionPreset.P1080))
        assertEquals(0 to 0, VideoExportMath.outputSize(0, 0, VideoResolutionPreset.P1080))
        assertNull(VideoExportMath.outputHeight(VideoResolutionPreset.ORIGINAL, 1080))
        assertEquals(1080, VideoExportMath.outputHeight(VideoResolutionPreset.P1080, 0))
        assertEquals(720, VideoExportMath.outputHeight(VideoResolutionPreset.P720, 1920))
        assertNull(VideoExportMath.outputHeight(VideoResolutionPreset.P720, 720))
    }

    @Test
    fun exportConfigUsesDisplayHeightForPresetSelection() {
        // Portrait phone clip: encoded 1920x1080 with rotation 90 -> display 1080x1920.
        val portrait = VideoExportConfig(
            "content://v/1",
            resolution = VideoResolutionPreset.P1080,
            sourceHeight = 1920,
        )
        assertEquals(1080, portrait.effectiveOutputHeight)
        val portrait720 = portrait.copy(resolution = VideoResolutionPreset.P720)
        assertEquals(720, portrait720.effectiveOutputHeight)

        // Landscape 1080p source at 1080p preset is not re-encoded.
        val landscape = VideoExportConfig(
            "content://v/1",
            resolution = VideoResolutionPreset.P1080,
            sourceHeight = 1080,
        )
        assertNull(landscape.effectiveOutputHeight)

        val square = VideoExportConfig(
            "content://v/1",
            resolution = VideoResolutionPreset.P720,
            sourceHeight = 1080,
        )
        assertEquals(720, square.effectiveOutputHeight)
        assertFalse(square.outputFileName.isEmpty())
    }

    @Test
    fun trimmedExportEvaluatesKeyframesOnSourceTimeline() {
        val config = VideoExportConfig(
            "content://v/1",
            durationMs = 10_000,
            trimStartMs = 2500,
            trimEndMs = 7500,
        )
        assertTrue(config.hasTrim)
        assertEquals(2500L, config.effectiveTrimStartMs)
        // Presentation time 0 in the trimmed clip maps to trimStart on the source timeline.
        assertEquals(2500L, KeyframeEvaluator.frameTimeMs(0L, config.effectiveTrimStartMs))
        assertEquals(4000L, KeyframeEvaluator.frameTimeMs(1_500_000L, config.effectiveTrimStartMs))
        assertEquals(7500L, KeyframeEvaluator.frameTimeMs(5_000_000L, config.effectiveTrimStartMs))
        // Untrimmed clip keeps a direct microsecond -> millisecond conversion.
        assertEquals(1500L, KeyframeEvaluator.frameTimeMs(1_500_000L, 0L))
        assertEquals(1000L, KeyframeEvaluator.US_PER_MS)
    }

    @Test
    fun memoryTrimPolicyThresholds() {
        assertFalse(VideoMemoryTrim.shouldTrimCaches(0))
        assertFalse(VideoMemoryTrim.shouldTrimCaches(5))
        assertTrue(VideoMemoryTrim.shouldTrimCaches(VideoMemoryTrim.LEVEL_RUNNING_LOW))
        assertFalse(VideoMemoryTrim.shouldTrimShareCache(VideoMemoryTrim.LEVEL_RUNNING_LOW))
        assertTrue(VideoMemoryTrim.shouldTrimShareCache(VideoMemoryTrim.LEVEL_UI_HIDDEN))
        assertTrue(VideoMemoryTrim.shouldTrimCaches(80))
        assertTrue(VideoMemoryTrim.shouldTrimShareCache(80))
    }
}
