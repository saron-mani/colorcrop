package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.SelectivePoint
import app.colorcrop.editor.engine.model.selectivePoints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPipelineTest {

    // ------------------------------------------------------------------
    // VideoExportConfig
    // ------------------------------------------------------------------

    @Test
    fun resolutionPresets_labelsAndLookup() {
        assertEquals(listOf("Original", "1080p", "720p"), VideoResolutionPreset.labels)
        assertEquals(VideoResolutionPreset.ORIGINAL, VideoResolutionPreset.fromLabel("Original"))
        assertEquals(VideoResolutionPreset.P1080, VideoResolutionPreset.fromLabel("1080p"))
        assertEquals(VideoResolutionPreset.P720, VideoResolutionPreset.fromLabel("720p"))
        assertEquals(VideoResolutionPreset.ORIGINAL, VideoResolutionPreset.fromLabel("4k"))
    }

    @Test
    fun effectiveOutputHeight_neverUpscales() {
        val original = VideoExportConfig("content://v/1", sourceHeight = 2160)
        assertNull(original.effectiveOutputHeight)

        val hd = original.copy(resolution = VideoResolutionPreset.P1080)
        assertEquals(1080, hd.effectiveOutputHeight)

        val small = original.copy(resolution = VideoResolutionPreset.P1080, sourceHeight = 720)
        assertNull(small.effectiveOutputHeight)

        val sd = original.copy(resolution = VideoResolutionPreset.P720, sourceHeight = 1080)
        assertEquals(720, sd.effectiveOutputHeight)

        val unknownSource = original.copy(resolution = VideoResolutionPreset.P1080, sourceHeight = 0)
        assertEquals(1080, unknownSource.effectiveOutputHeight)
    }

    @Test
    fun trimRange_clampsAndDetectsRealTrim() {
        val full = VideoExportConfig("content://v/1", durationMs = 5000)
        assertEquals(0L, full.effectiveTrimStartMs)
        assertEquals(5000L, full.effectiveTrimEndMs)
        assertFalse(full.hasTrim)

        val trimmed = full.copy(trimStartMs = 1000, trimEndMs = 4000)
        assertEquals(1000L, trimmed.effectiveTrimStartMs)
        assertEquals(4000L, trimmed.effectiveTrimEndMs)
        assertTrue(trimmed.hasTrim)

        val openEnd = full.copy(trimStartMs = 1200)
        assertEquals(5000L, openEnd.effectiveTrimEndMs)
        assertTrue(openEnd.hasTrim)

        val clampedEnd = full.copy(trimStartMs = 500, trimEndMs = 9000)
        assertEquals(5000L, clampedEnd.effectiveTrimEndMs)
        assertTrue(clampedEnd.hasTrim)

        val pastEnd = full.copy(trimStartMs = 9000, trimEndMs = 12000)
        assertEquals(5000L, pastEnd.effectiveTrimStartMs)
        assertEquals(5000L, pastEnd.effectiveTrimEndMs)
        assertFalse(pastEnd.hasTrim)

        val negativeStart = full.copy(trimStartMs = -250, trimEndMs = 3000)
        assertEquals(0L, negativeStart.effectiveTrimStartMs)
        assertEquals(3000L, negativeStart.effectiveTrimEndMs)
        assertTrue(negativeStart.hasTrim)
    }

    @Test
    fun namingAndShareCaption_areDeterministic() {
        val config = VideoExportConfig("content://v/1", displayName = "My Trip (1).mov")
        assertEquals("My Trip _1", config.baseName)
        assertEquals("My Trip _1_colorCrop.mp4", config.outputFileName)
        assertEquals(
            "Edited with colorCrop (My Trip _1_colorCrop.mp4)",
            config.shareCaption(),
        )
        assertEquals("Edited with colorCrop (clip.mp4)", config.shareCaption("clip.mp4"))

        val fallback = config.copy(displayName = "....mp4")
        assertEquals("video", fallback.baseName)
        assertEquals("video_colorCrop.mp4", fallback.outputFileName)

        assertEquals("Movies/colorCrop", VideoExportConfig.RELATIVE_PATH)
        assertEquals("video/mp4", VideoExportConfig.MIME_TYPE)
        assertEquals("video/mp4", VideoExportConfig.SHARE_INTENT_TYPE)
    }

    // ------------------------------------------------------------------
    // R3: VideoExportMath (FPS detection, even dimensions, rotation, crop/expand)
    // ------------------------------------------------------------------

    @Test
    fun detectFps_prefersFormat_fallsBackToSampleCount_clampsBounds() {
        assertEquals(29.97f, VideoExportMath.detectFps(formatFps = 29.97f, sampleCount = 120, durationUs = 2_000_000L), 1e-4f)
        assertEquals(60f, VideoExportMath.detectFps(formatFps = null, sampleCount = 300, durationUs = 5_000_000L), 1e-4f)
        assertEquals(24f, VideoExportMath.detectFps(formatFps = 0f, sampleCount = 120, durationUs = 5_000_000L), 1e-4f)
        // Clamped to 15..120
        assertEquals(15f, VideoExportMath.detectFps(formatFps = 5f), 1e-4f)
        assertEquals(120f, VideoExportMath.detectFps(formatFps = 240f), 1e-4f)
        assertEquals(15f, VideoExportMath.detectFps(formatFps = null, sampleCount = 10, durationUs = 5_000_000L), 1e-4f)
        // Invalid format/duration falls back cleanly
        assertEquals(25f, VideoExportMath.detectFps(formatFps = Float.NaN, sampleCount = 0, durationUs = 0, fallbackFps = 25f), 1e-4f)
        assertEquals(30f, VideoExportMath.detectFps(formatFps = Float.POSITIVE_INFINITY, sampleCount = 0, durationUs = 0, fallbackFps = 0f), 1e-4f)
    }

    @Test
    fun toEvenDim_roundsDownAndEnforcesMinimums() {
        assertEquals(2, VideoExportMath.toEvenDim(0))
        assertEquals(2, VideoExportMath.toEvenDim(1))
        assertEquals(2, VideoExportMath.toEvenDim(3))
        assertEquals(14, VideoExportMath.toEvenDim(15))
        assertEquals(16, VideoExportMath.toEvenDim(16))
        assertEquals(16, VideoExportMath.toEvenDim(17))
        assertEquals(1080, VideoExportMath.toEvenDim(1080))
        assertEquals(1080, VideoExportMath.toEvenDim(1081))
        assertEquals(720, VideoExportMath.toEvenDim(721))
    }

    @Test
    fun exportOutputSize_handlesRotationPresetsCropExpandAndNeverUpscales() {
        // Landscape 1920x1080 -> 720p stays landscape and even.
        assertEquals(1280 to 720, VideoExportMath.exportOutputSize(1920, 1080, emptyList(), VideoResolutionPreset.P720))
        assertEquals(1920 to 1080, VideoExportMath.exportOutputSize(1920, 1080, emptyList(), VideoResolutionPreset.ORIGINAL))

        // 90° rotated 1920x1080 -> upright 1080x1920 portrait.
        val dispW = VideoExportMath.displayWidth(1920, 1080, 90)
        val dispH = VideoExportMath.displayHeight(1920, 1080, 90)
        assertEquals(1080 to 1920, dispW to dispH)
        assertEquals(1080 to 1920, VideoExportMath.exportOutputSize(dispW, dispH, emptyList(), VideoResolutionPreset.ORIGINAL))
        // 1080p preset scales portrait height to 1080 -> 608x1080 (both even).
        assertEquals(608 to 1080, VideoExportMath.exportOutputSize(dispW, dispH, emptyList(), VideoResolutionPreset.P1080))
        // 720p preset on 1080x1920 -> 404x720 (round(720*1080/1920)=405 -> even 404).
        val (p720W, p720H) = VideoExportMath.exportOutputSize(dispW, dispH, emptyList(), VideoResolutionPreset.P720)
        assertEquals(404 to 720, p720W to p720H)
        assertEquals(0, p720W % 2)
        assertEquals(0, p720H % 2)

        // Never upscales smaller clip.
        assertEquals(640 to 480, VideoExportMath.exportOutputSize(640, 480, emptyList(), VideoResolutionPreset.P1080))
        assertEquals(640 to 480, VideoExportMath.exportOutputSize(640, 480, emptyList(), VideoResolutionPreset.P720))

        // Odd source dimensions round down to even.
        assertEquals(1000 to 1000, VideoExportMath.exportOutputSize(1001, 1001, emptyList(), VideoResolutionPreset.ORIGINAL))

        // Crop layer + rotate90 swaps dimensions and crops to half width/height.
        val cropLayer = EditLayer(
            id = "c1",
            tool = "crop",
            params = mapOf(
                "rotate90" to 1.0,
                "left" to 0.0,
                "top" to 0.0,
                "right" to 0.5,
                "bottom" to 0.5,
            ),
            enabled = true,
        )
        // 1920x1080 rotated 90 -> 1080x1920, cropped 0.5x0.5 -> 540x960.
        assertEquals(540 to 960, VideoExportMath.exportOutputSize(1920, 1080, listOf(cropLayer), VideoResolutionPreset.ORIGINAL))
        // Disabled crop layer is ignored.
        assertEquals(1920 to 1080, VideoExportMath.exportOutputSize(1920, 1080, listOf(cropLayer.copy(enabled = false)), VideoResolutionPreset.ORIGINAL))

        // Expand layer grows frame by left+right and top+bottom %.
        val expandLayer = EditLayer(
            id = "e1",
            tool = "expand",
            params = mapOf("left" to 10.0, "right" to 10.0, "top" to 25.0, "bottom" to 25.0),
            enabled = true,
        )
        // 1000x1000 expanded +20% W, +50% H -> 1200x1500.
        assertEquals(1200 to 1500, VideoExportMath.exportOutputSize(1000, 1000, listOf(expandLayer), VideoResolutionPreset.ORIGINAL))
        // 4K -> 1080p decode target matches preset downscale ratio and stays even.
        val (decW, decH) = VideoExportMath.decodeTargetSize(3840, 2160, emptyList(), VideoResolutionPreset.P1080)
        assertEquals(1920 to 1080, decW to decH)
        assertEquals(0, decW % 2)
        assertEquals(0, decH % 2)
    }

    @Test
    fun bitrateBps_matchesResolutionTiersAndBounds() {
        assertEquals(6_000_000, VideoExportMath.bitrateBps(1280, 720, 30f))
        assertEquals(12_000_000, VideoExportMath.bitrateBps(1920, 1080, 30f))
        assertEquals(25_000_000, VideoExportMath.bitrateBps(3840, 2160, 30f))
        assertEquals(2_000_000, VideoExportMath.bitrateBps(320, 240, 30f))
        assertEquals(18_000_000, VideoExportMath.bitrateBps(1920, 1080, 60f))
    }

    @Test
    fun decoderBakedRotation_detectsSwappedOrientationWithoutDoubleRotating() {
        // 90° metadata: display is portrait 1080x1920; if decoder outputs 1920x1080, NOT baked.
        assertFalse(VideoExportMath.decoderBakedRotation(90, 1080, 1920, 1920, 1080))
        // If decoder outputs 1080x1920 already, decoder baked rotation!
        assertTrue(VideoExportMath.decoderBakedRotation(90, 1080, 1920, 1080, 1920))
        assertTrue(VideoExportMath.decoderBakedRotation(270, 1920, 1080, 1920, 1080))
        // 0° / 180° / square never swap.
        assertFalse(VideoExportMath.decoderBakedRotation(0, 1080, 1920, 1080, 1920))
        assertFalse(VideoExportMath.decoderBakedRotation(180, 1080, 1920, 1080, 1920))
        assertFalse(VideoExportMath.decoderBakedRotation(90, 1080, 1080, 1080, 1080))
    }

    // ------------------------------------------------------------------
    // Per-frame keyframe evaluation at presentationTimeUs (exporter path)
    // ------------------------------------------------------------------

    @Test
    fun evaluateLayers_atPresentationTimeUs_animatesVignetteAndSelective() {
        val vignette = EditLayer(
            id = "v1",
            tool = "vignette",
            params = mapOf("outerBrightness" to -35.0, "centerX" to 0.5),
        )
        val selective = EditLayer(
            id = "s1",
            tool = "selective",
            params = mapOf("points" to listOf(SelectivePoint(x = 0.2, y = 0.5, radius = 0.2, brightness = 0.0))),
        )
        val tracks = listOf(
            KeyframeTrack(
                "v1",
                "outerBrightness",
                listOf(Keyframe(0L, -40.0, EasingType.LINEAR), Keyframe(1000L, 0.0, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "v1",
                "centerX",
                listOf(Keyframe(0L, 0.2, EasingType.LINEAR), Keyframe(1000L, 0.8, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "s1",
                KeyframeEvaluator.selectivePointKey(0, KeyframeEvaluator.SELECTIVE_X),
                listOf(Keyframe(0L, 0.2, EasingType.LINEAR), Keyframe(1000L, 0.6, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "s1",
                KeyframeEvaluator.selectivePointKey(0, KeyframeEvaluator.SELECTIVE_BRIGHTNESS),
                listOf(Keyframe(0L, -20.0, EasingType.LINEAR), Keyframe(1000L, 60.0, EasingType.LINEAR)),
            ),
        )

        val midMs = KeyframeEvaluator.frameTimeMs(presentationTimeUs = 500_000L, trimOffsetMs = 0L)
        assertEquals(500L, midMs)
        val midLayers = KeyframeEvaluator.evaluateLayers(listOf(vignette, selective), tracks, midMs)
        val midVig = midLayers.single { it.id == "v1" }
        assertEquals(-20.0, (midVig.params["outerBrightness"] as Number).toDouble(), 1e-6)
        assertEquals(0.5, (midVig.params["centerX"] as Number).toDouble(), 1e-6)
        val midPt = midLayers.single { it.id == "s1" }.params.selectivePoints().single()
        assertEquals(0.4, midPt.x, 1e-6)
        assertEquals(20.0, midPt.brightness, 1e-6)

        // Past final keyframe clamps cleanly.
        val endMs = KeyframeEvaluator.frameTimeMs(presentationTimeUs = 2_500_000L, trimOffsetMs = 0L)
        val endLayers = KeyframeEvaluator.evaluateLayers(listOf(vignette, selective), tracks, endMs)
        assertEquals(0.0, (endLayers.single { it.id == "v1" }.params["outerBrightness"] as Number).toDouble(), 1e-6)
        assertEquals(0.6, endLayers.single { it.id == "s1" }.params.selectivePoints().single().x, 1e-6)
    }

    @Test
    fun evaluateValue_shortCircuitsMissingTrackAndPointKeys() {
        val tracks = listOf(
            KeyframeTrack("L", "brightness", listOf(Keyframe(0, 0.0), Keyframe(1000, 100.0))),
            KeyframeTrack(
                "L",
                KeyframeEvaluator.selectivePointKey(0, "brightness"),
                listOf(Keyframe(0, -20.0), Keyframe(1000, 80.0)),
            ),
        )
        assertEquals(5.0, KeyframeEvaluator.evaluateValue(tracks, "L", "missing", 500, 5.0), 1e-6)
        assertEquals(5.0, KeyframeEvaluator.evaluateValue(tracks, "other", "brightness", 500, 5.0), 1e-6)
        assertEquals(50.0, KeyframeEvaluator.evaluateValue(tracks, "L", "brightness", 500, 0.0), 1e-6)
        assertEquals(30.0, KeyframeEvaluator.evaluateValue(tracks, "L", "point.0.brightness", 500, 0.0), 1e-6)
    }
}
