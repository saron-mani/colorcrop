package app.colorcrop.editor.engine.video

import android.graphics.Bitmap
import app.colorcrop.editor.engine.gpu.PreviewEngine
import app.colorcrop.editor.engine.gpu.PreviewFrame
import app.colorcrop.editor.engine.gpu.PreviewRequest
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.io.SamplePhoto
import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.LayerMask
import app.colorcrop.editor.engine.model.Point2D
import app.colorcrop.editor.engine.model.TestFixtures
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.LoadedPhoto
import app.colorcrop.editor.ui.LoadedPhotoData
import app.colorcrop.editor.ui.MaskBrushMode
import app.colorcrop.editor.ui.PhotoLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VideoMaskKeyframeTest {

  private class FakePhotoLoader : PhotoLoader {
    override suspend fun load(source: ImageSource, sample: SamplePhoto?): LoadedPhotoData =
      LoadedPhotoData(
        photo = LoadedPhoto(
          source = source,
          displayName = "sample.jpg",
          sourceWidth = 1920,
          sourceHeight = 1080,
          previewWidth = 1280,
          previewHeight = 720,
          sampleId = sample?.id,
        ),
        bitmap = null,
      )
  }

  private class FakePreviewEngine : PreviewEngine {
    val requests = mutableListOf<PreviewRequest>()
    override fun render(request: PreviewRequest, source: Bitmap?): PreviewFrame {
      requests += request
      return PreviewFrame(null, request.sourceWidth, request.sourceHeight, request.scrubbing)
    }
  }

  private val sampleStrokeA = BrushStroke(
    points = listOf(Point2D(0.2, 0.3), Point2D(0.3, 0.4)),
    size = 0.2,
    flow = 1.0,
    hardness = 0.25,
    eraser = false,
  )

  private val sampleStrokeB = BrushStroke(
    points = listOf(Point2D(0.7, 0.6), Point2D(0.8, 0.7)),
    size = 0.25,
    flow = 0.8,
    hardness = 0.25,
    eraser = false,
  )

  private fun sampleVideo(): VideoMediaInfo = VideoMediaInfo(
    uri = "content://media/video/42",
    displayName = "clip.mp4",
    durationMs = 4000L,
    width = 1920,
    height = 1080,
    frameRate = 30f,
    rotationDegrees = 0,
  )

  private fun withVm(block: TestScope.(EditorViewModel, FakePreviewEngine) -> Unit) = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    Dispatchers.setMain(dispatcher)
    try {
      val preview = FakePreviewEngine()
      val vm = EditorViewModel(
        photoLoader = FakePhotoLoader(),
        catalog = TestFixtures.catalog(),
        previewEngine = preview,
        ioDispatcher = dispatcher,
        renderDispatcher = dispatcher,
      )
      block(vm, preview)
      vm.onCleared()
      advanceUntilIdle()
    } finally {
      Dispatchers.resetMain()
    }
  }

  @Test
  fun maskTimelineVisibleOnlyInVideoMaskMode() = withVm { vm, _ ->
    // Photo mode: mask timeline stays hidden even when editing a layer mask.
    vm.loadPhoto(ImageSource.Asset("samples/landscape.jpg"))
    advanceUntilIdle()
    vm.openTool("tuneImage")
    vm.applyActiveTool()
    advanceUntilIdle()
    assertTrue(vm.openLayerMask(0))
    assertTrue(vm.uiState.value.isEditingMask)
    assertFalse(vm.uiState.value.showMaskKeyframeTimeline)
    assertFalse(vm.uiState.value.showAnyKeyframeTimeline)
    // Move mode is video-only; Photo mode falls back to BRUSH.
    vm.setMaskBrushMode(MaskBrushMode.MOVE)
    assertEquals(MaskBrushMode.BRUSH, vm.uiState.value.maskEditor!!.mode)
    vm.cancelLayerMask()
    advanceUntilIdle()

    // Video mode: hidden in idle and tuneImage, visible ONLY in Layer Mask (or Selective/Vignette).
    vm.confirmVideoFrame(sampleVideo(), 1000L, null, ImageSource.Asset("video://clip.mp4"))
    advanceUntilIdle()
    assertFalse(vm.uiState.value.showMaskKeyframeTimeline)
    vm.openTool("tuneImage")
    assertFalse(vm.uiState.value.showMaskKeyframeTimeline)
    assertFalse(vm.uiState.value.showKeyframeTimeline)
    vm.applyActiveTool()
    advanceUntilIdle()

    assertTrue(vm.openLayerMask(0))
    assertTrue(vm.uiState.value.showMaskKeyframeTimeline)
    assertTrue(vm.uiState.value.showAnyKeyframeTimeline)
    assertTrue(vm.uiState.value.videoAutoKeyframeEnabled)
    assertEquals(1000L, vm.uiState.value.videoPlayheadMs)
    vm.setMaskBrushMode(MaskBrushMode.MOVE)
    assertEquals(MaskBrushMode.MOVE, vm.uiState.value.maskEditor!!.mode)
  }

  @Test
  fun offsetInterpolationAndClampOnSameStrokes() {
    val kfs = listOf(
      MaskStrokeKeyframe(timeMs = 1000L, strokes = listOf(sampleStrokeA), offsetX = 0.0, offsetY = -0.1),
      MaskStrokeKeyframe(timeMs = 3000L, strokes = listOf(sampleStrokeA), offsetX = 0.4, offsetY = 0.3),
    )

    val before = MaskKeyframeEvaluator.evaluateMask(null, kfs, 0L)!!
    assertEquals(0.0, before.offsetX, 1e-6)
    assertEquals(-0.1, before.offsetY, 1e-6)
    assertFalse(before.hasSecondaryBlend)

    // Midpoint with cubic ease-in-out is exact 0.5.
    val mid = MaskKeyframeEvaluator.evaluateMask(null, kfs, 2000L)!!
    assertEquals(0.2, mid.offsetX, 1e-6)
    assertEquals(0.1, mid.offsetY, 1e-6)
    assertFalse(mid.hasSecondaryBlend)

    val after = MaskKeyframeEvaluator.evaluateMask(null, kfs, 5000L)!!
    assertEquals(0.4, after.offsetX, 1e-6)
    assertEquals(0.3, after.offsetY, 1e-6)
    assertFalse(after.hasSecondaryBlend)
  }

  @Test
  fun strokeSnapshotCrossBlendAtPresentationTimeUs() {
    val layer = EditLayer(
      id = "layer-1",
      tool = "vintage",
      params = mapOf("strength" to 70.0),
      mask = LayerMask(strokes = listOf(sampleStrokeA)),
    )
    val map = mapOf(
      "layer-1" to listOf(
        MaskStrokeKeyframe(
          timeMs = 0L,
          strokes = listOf(sampleStrokeA),
          offsetX = 0.0,
          offsetY = 0.0,
          inverted = false,
        ),
        MaskStrokeKeyframe(
          timeMs = 2000L,
          strokes = listOf(sampleStrokeB),
          offsetX = 0.1,
          offsetY = -0.05,
          inverted = true,
        ),
      ),
    )

    // presentationTimeUs = 1_000_000 us -> 1000 ms (exact midpoint, blendT = 0.5).
    val timeMs = KeyframeEvaluator.frameTimeMs(1_000_000L)
    assertEquals(1000L, timeMs)
    val evaluated = MaskKeyframeEvaluator.evaluateLayers(listOf(layer), map, timeMs)
    val mask = evaluated[0].mask!!
    assertTrue(mask.hasSecondaryBlend)
    assertEquals(0.5f, mask.blendT, 1e-4f)
    assertEquals(listOf(sampleStrokeA), mask.strokes)
    assertEquals(listOf(sampleStrokeB), mask.secondaryStrokes)
    assertFalse(mask.inverted)
    assertTrue(mask.secondaryInverted)
    assertEquals(0.1, mask.secondaryOffsetX, 1e-6)
    assertEquals(-0.05, mask.secondaryOffsetY, 1e-6)

    // At exact end timestamp, collapses cleanly to primary B (no blend pass needed).
    val endMask = MaskKeyframeEvaluator.evaluateLayers(listOf(layer), map, 2000L)[0].mask!!
    assertFalse(endMask.hasSecondaryBlend)
    assertEquals(listOf(sampleStrokeB), endMask.strokes)
    assertTrue(endMask.inverted)
  }

  @Test
  fun keyframeNavigationCancelRollbackAndDeleteCleanup() = withVm { vm, _ ->
    vm.confirmVideoFrame(sampleVideo(), 0L, null, ImageSource.Asset("video://clip.mp4"))
    advanceUntilIdle()
    vm.openTool("tuneImage")
    vm.updateDraftParam("brightness", 30.0)
    vm.applyActiveTool()
    advanceUntilIdle()
    val layerId = vm.uiState.value.layers[0].id

    // Paint at T=0, move at T=2000, apply.
    assertTrue(vm.openLayerMask(0))
    vm.beginMaskStroke(0.2, 0.2)
    vm.finishMaskStroke()
    assertTrue(vm.uiState.value.videoSession!!.maskKeyframes[layerId]?.size == 1)

    vm.setVideoPlayhead(2000L, exact = true)
    vm.setMaskBrushMode(MaskBrushMode.MOVE)
    vm.beginMaskOffsetDrag()
    vm.dragMaskOffsetBy(0.3, -0.1)
    vm.finishMaskOffsetDrag()
    assertEquals(listOf(0L, 2000L), MaskKeyframeEvaluator.timestampsForLayer(vm.uiState.value.videoSession!!.maskKeyframes, layerId))

    // Scrub to midpoint -> interpolated offset (0.15, -0.05).
    vm.setVideoPlayhead(1000L, exact = true)
    assertEquals(0.15, vm.uiState.value.maskEditor!!.draftMask.offsetX, 1e-6)
    assertEquals(-0.05, vm.uiState.value.maskEditor!!.draftMask.offsetY, 1e-6)

    // Prev / Next jump cleanly to 0 ms and 2000 ms.
    assertTrue(vm.previousVideoKeyframe())
    assertEquals(0L, vm.uiState.value.videoPlayheadMs)
    assertTrue(vm.nextVideoKeyframe())
    assertEquals(2000L, vm.uiState.value.videoPlayheadMs)

    assertTrue(vm.applyLayerMask())
    advanceUntilIdle()
    val committedKfs = vm.uiState.value.videoSession!!.maskKeyframes[layerId]!!
    assertEquals(2, committedKfs.size)

    // Reopen, paint a new stroke at T=3000, then Cancel -> restores pre-edit mask & keyframes!
    assertTrue(vm.openLayerMask(0))
    vm.setVideoPlayhead(3000L, exact = true)
    vm.setMaskBrushMode(MaskBrushMode.BRUSH)
    vm.beginMaskStroke(0.8, 0.8)
    vm.finishMaskStroke()
    assertEquals(3, vm.uiState.value.videoSession!!.maskKeyframes[layerId]!!.size)
    vm.cancelLayerMask()
    advanceUntilIdle()
    assertEquals(2, vm.uiState.value.videoSession!!.maskKeyframes[layerId]!!.size)
    assertEquals(0L, vm.uiState.value.videoPlayheadMs)

    // Deleting the layer removes its mask keyframes cleanly.
    vm.deleteLayer(0)
    advanceUntilIdle()
    assertTrue(vm.uiState.value.layers.isEmpty())
    assertFalse(layerId in vm.uiState.value.videoSession!!.maskKeyframes)
  }

  @Test
  fun toggleMaskKeyframeAddRemoveAtPlayhead() = withVm { vm, _ ->
    vm.confirmVideoFrame(sampleVideo(), 500L, null, ImageSource.Asset("video://clip.mp4"))
    advanceUntilIdle()
    vm.openTool("vintage")
    vm.applyActiveTool()
    advanceUntilIdle()
    val layerId = vm.uiState.value.layers[0].id

    assertTrue(vm.openLayerMask(0))
    assertTrue(vm.toggleVideoKeyframeAtPlayhead())
    assertTrue(MaskKeyframeEvaluator.hasKeyframeAt(vm.uiState.value.videoSession!!.maskKeyframes, layerId, 500L))
    assertTrue(vm.toggleVideoKeyframeAtPlayhead())
    assertFalse(MaskKeyframeEvaluator.hasKeyframeAt(vm.uiState.value.videoSession!!.maskKeyframes, layerId, 500L))
  }
}
