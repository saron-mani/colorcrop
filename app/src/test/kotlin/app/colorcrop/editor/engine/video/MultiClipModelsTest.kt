package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.ui.MultiClipTimelineLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiClipModelsTest {

  private fun clip(
    id: String,
    durationMs: Long = 5000L,
    trimStartMs: Long = 0L,
    trimEndMs: Long = 0L,
    layers: List<EditLayer> = emptyList(),
  ) = VideoClip(
    clipId = id,
    uri = "content://video/$id",
    displayName = "$id.mp4",
    sourceDurationMs = durationMs,
    trimStartMs = trimStartMs,
    trimEndMs = trimEndMs,
    layers = layers,
  )

  @Test
  fun effectiveDuration_clampsTrimAndMinimumLength() {
    val full = clip("a", durationMs = 5000L)
    assertEquals(0L, full.effectiveTrimStartMs)
    assertEquals(5000L, full.effectiveTrimEndMs)
    assertEquals(5000L, full.effectiveDurationMs)

    val trimmed = clip("b", durationMs = 5000L, trimStartMs = 1000L, trimEndMs = 4200L)
    assertEquals(1000L, trimmed.effectiveTrimStartMs)
    assertEquals(4200L, trimmed.effectiveTrimEndMs)
    assertEquals(3200L, trimmed.effectiveDurationMs)

    // Negative start clamps to 0; end past duration clamps to duration.
    val wild = clip("c", durationMs = 5000L, trimStartMs = -500L, trimEndMs = 90_000L)
    assertEquals(0L, wild.effectiveTrimStartMs)
    assertEquals(5000L, wild.effectiveTrimEndMs)

    // Start past duration clamps to duration - 100 ms (minimum clip length).
    val late = clip("d", durationMs = 5000L, trimStartMs = 9000L, trimEndMs = 12_000L)
    assertEquals(4900L, late.effectiveTrimStartMs)
    assertEquals(5000L, late.effectiveTrimEndMs)
    assertEquals(VideoClip.MIN_CLIP_DURATION_MS, late.effectiveDurationMs)

    // Tiny ranges always report at least 100 ms.
    val tiny = clip("e", durationMs = 5000L, trimStartMs = 2000L, trimEndMs = 2010L)
    assertEquals(VideoClip.MIN_CLIP_DURATION_MS, tiny.effectiveDurationMs)
  }

  @Test
  fun clampTrim_keepsDraggedEdgeAndMinimumLength() {
    val base = clip("a", durationMs = 10_000L, trimStartMs = 1000L, trimEndMs = 6000L)
    // Dragging the start past the end keeps the end and pulls the start back.
    val overStart = MultiClipMath.clampTrim(base, 6500L, 6000L)
    assertEquals(5900L, overStart.trimStartMs)
    assertEquals(6000L, overStart.trimEndMs)
    // Dragging the end before the start keeps the start and pushes the end out.
    val overEnd = MultiClipMath.clampTrim(base, 4000L, 3900L)
    assertEquals(4000L, overEnd.trimStartMs)
    assertEquals(4100L, overEnd.trimEndMs)
    // Drags never leave the source bounds.
    val outOfBounds = MultiClipMath.clampTrim(base, -500L, 50_000L)
    assertEquals(0L, outOfBounds.effectiveTrimStartMs)
    assertEquals(10_000L, outOfBounds.effectiveTrimEndMs)
  }

  @Test
  fun totalTimelineDuration_sumsEffectiveDurations() {
    val clips = listOf(
      clip("a", durationMs = 5000L, trimStartMs = 1000L, trimEndMs = 4000L),
      clip("b", durationMs = 8000L, trimStartMs = 2000L, trimEndMs = 5000L),
      clip("c", durationMs = 3000L),
    )
    assertEquals(3000L + 3000L + 3000L, MultiClipMath.totalTimelineDurationMs(clips))
    assertEquals(0L, MultiClipMath.timelineOffsetMs(clips, 0))
    assertEquals(3000L, MultiClipMath.timelineOffsetMs(clips, 1))
    assertEquals(6000L, MultiClipMath.timelineOffsetMs(clips, 2))
    assertEquals(3000L, MultiClipMath.timelineOffsetMs(clips, "b"))
  }

  @Test
  fun reorderAndDelete_updateOrderAndGuardLastClip() {
    val clips = listOf(clip("a"), clip("b"), clip("c"))
    assertEquals(listOf("b", "a", "c"), MultiClipMath.moveClip(clips, "a", 1).map { it.clipId })
    assertEquals(listOf("a", "c", "b"), MultiClipMath.moveClip(clips, "b", 5).map { it.clipId })
    assertEquals(listOf("a", "b", "c"), MultiClipMath.moveClip(clips, "a", -1).map { it.clipId })

    assertEquals(listOf("a", "c"), MultiClipMath.deleteClip(clips, "b").map { it.clipId })
    val single = listOf(clip("only"))
    assertEquals(single, MultiClipMath.deleteClip(single, "only"))
  }

  @Test
  fun promoteSessionToClip_preservesClipOneEditsMasksAndKeyframes() {
    val layer = EditLayer(
      id = "layer-tune",
      tool = "tuneImage",
      params = linkedMapOf("brightness" to 25.0),
      enabled = true,
    )
    val keyframe = KeyframeTrack("layer-tune", "brightness", listOf(Keyframe(500L, 10.0)))
    val maskKeyframes = mapOf(
      "layer-tune" to listOf(MaskStrokeKeyframe(timeMs = 300L, strokes = emptyList(), offsetX = 0.2)),
    )
    val session = VideoSessionMeta(
      uri = "content://video/clip1",
      durationMs = 6000L,
      fps = 29.0f,
      width = 1080,
      height = 1920,
      rotation = 90,
      selectedFrameMs = 1200L,
      keyframes = listOf(keyframe),
      maskKeyframes = maskKeyframes,
      displayName = "first.mp4",
    )
    assertTrue(session.clips.isEmpty())
    val promoted = MultiClipMath.promoteSessionToClip(session, listOf(layer), maskKeyframes)
    assertEquals("clip_1", promoted.clipId)
    assertEquals("content://video/clip1", promoted.uri)
    assertEquals(6000L, promoted.sourceDurationMs)
    assertEquals(0L, promoted.effectiveTrimStartMs)
    assertEquals(6000L, promoted.effectiveTrimEndMs)
    assertEquals(1200L, promoted.selectedFrameMs)
    assertEquals(listOf(layer), promoted.layers)
    assertEquals(listOf(keyframe), promoted.keyframes)
    assertEquals(maskKeyframes, promoted.maskKeyframes)
    assertTrue(promoted.hasEdits)

    // Session mirror keeps clips + audio while copying the active clip fields.
    val updated = session.copy(clips = listOf(promoted), activeClipId = "clip_1")
    val mirrored = MultiClipMath.sessionMirroring(updated, promoted.copy(selectedFrameMs = 2000L))
    assertEquals("clip_1", mirrored.activeClipId)
    assertEquals(2000L, mirrored.selectedFrameMs)
    assertEquals(listOf(promoted), mirrored.clips)
  }

  @Test
  fun exportMath_continuousPtsOffsetsAndMixedAspectLetterbox() {
    val clips = listOf(
      clip("portrait", durationMs = 4000L, trimStartMs = 500L, trimEndMs = 3500L),
      clip("landscape", durationMs = 6000L, trimStartMs = 1000L, trimEndMs = 4000L),
    )
    // Clip 2 starts exactly after clip 1's effective duration (3000 ms).
    assertEquals(3_000_000L, MultiClipExportMath.timelineOffsetUs(clips, 1))
    // Trimmed frame PTS is rebased to the clip's trim start and shifted by the clip offset.
    assertEquals(3_000_000L, MultiClipExportMath.outputPtsUs(1_000_000L, 3_000_000L, 1_000_000L))
    assertEquals(3_400_000L, MultiClipExportMath.outputPtsUs(1_400_000L, 3_000_000L, 1_000_000L))
    assertEquals(0L, MultiClipExportMath.outputPtsUs(200_000L, 0L, 500_000L))
    // Keyframe evaluation uses clip-local source time.
    assertEquals(1400L, MultiClipExportMath.clipLocalTimeMs(1_400_000L))

    // Master canvas 1920x1080 (landscape clip 1): landscape fills, portrait is pillarboxed.
    val landscapeFill = MultiClipExportMath.fitLetterbox(1920, 1080, 1920, 1080)
    assertEquals(LetterboxRect(0, 0, 1920, 1080), landscapeFill)
    val portraitFit = MultiClipExportMath.fitLetterbox(1080, 1920, 1920, 1080)
    assertEquals(1080, portraitFit.height)
    assertEquals(608, portraitFit.width)
    assertEquals(0, portraitFit.top)
    assertEquals((1920 - 608) / 2, portraitFit.left)
    // Portrait master canvas 1080x1920: portrait fills, landscape is letterboxed top/bottom.
    val landscapeFit = MultiClipExportMath.fitLetterbox(1920, 1080, 1080, 1920)
    assertEquals(1080, landscapeFit.width)
    assertEquals(608, landscapeFit.height)
    assertEquals(0, landscapeFit.left)
    assertEquals((1920 - 608) / 2, landscapeFit.top)
    // A square clip on a landscape canvas is centered and never stretched.
    val squareFit = MultiClipExportMath.fitLetterbox(1000, 1000, 1920, 1080)
    assertEquals(1080, squareFit.width)
    assertEquals(1080, squareFit.height)
    assertEquals(420, squareFit.left)
  }

  @Test
  fun exportMath_estimatesFramesAndSilencePadding() {
    val clips = listOf(
      clip("a", durationMs = 4000L, trimStartMs = 0L, trimEndMs = 2000L).copy(fps = 30f),
      clip("b", durationMs = 5000L, trimStartMs = 0L, trimEndMs = 1500L).copy(fps = 24f),
    )
    // 2.0 s * 30 fps + 1.5 s * 24 fps = 60 + 36 frames.
    assertEquals(96L, MultiClipExportMath.estimatedFrameCount(clips))
    assertEquals(3500L, MultiClipExportMath.totalAudioDurationMs(clips))
    val targetFrames = MultiClipExportMath.pcmFramesForMs(2000L)
    assertEquals(88_200L, targetFrames)
    assertEquals(88_200L, MultiClipExportMath.pcmFramesForMs(2000L))
    // A clip with no audio track is padded with silence up to its exact duration.
    assertEquals(88_200L, MultiClipExportMath.silencePaddingFrames(0L, targetFrames))
    assertEquals(0L, MultiClipExportMath.silencePaddingFrames(targetFrames, targetFrames))
    assertEquals(1000L, MultiClipExportMath.silencePaddingFrames(targetFrames, targetFrames + 1000L))
  }

  @Test
  fun timelineLogic_formatsBadgesAndDragDeltas() {
    assertEquals("4.2s", MultiClipTimelineLogic.formatDurationBadge(4200L))
    assertEquals("4.2s", MultiClipTimelineLogic.formatDurationBadge(4150L))
    assertEquals("12s", MultiClipTimelineLogic.formatDurationBadge(12_000L))
    assertEquals("0.1s", MultiClipTimelineLogic.formatDurationBadge(100L))
    // Half the tile width is half the source clip.
    assertEquals(2500L, MultiClipTimelineLogic.dragDeltaMs(50f, 100f, 5000L))
    assertEquals(-1000L, MultiClipTimelineLogic.dragDeltaMs(-20f, 100f, 5000L))
    assertEquals(0L, MultiClipTimelineLogic.dragDeltaMs(10f, 0f, 5000L))
  }
}
