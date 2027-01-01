package app.colorcrop.editor.ui

import android.graphics.Bitmap
import app.colorcrop.editor.engine.gpu.AuxFrame
import app.colorcrop.editor.engine.gpu.PrefixKeys
import app.colorcrop.editor.engine.gpu.PreviewEngine
import app.colorcrop.editor.engine.gpu.PreviewFrame
import app.colorcrop.editor.engine.gpu.PreviewRequest
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.io.SamplePhoto
import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.LayerMask
import app.colorcrop.editor.engine.model.LayerMaskSupport
import app.colorcrop.editor.engine.model.Point2D
import app.colorcrop.editor.engine.model.StackSerializer
import app.colorcrop.editor.engine.model.TestFixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LayerMaskEditorTest {

  private class FakeLoader : PhotoLoader {
    override suspend fun load(source: ImageSource, sample: SamplePhoto?): LoadedPhotoData =
      LoadedPhotoData(
        photo = LoadedPhoto(
          source = source,
          displayName = "sample.jpg",
          sourceWidth = 4000,
          sourceHeight = 3000,
          previewWidth = 1280,
          previewHeight = 960,
          sampleId = sample?.id,
        ),
        bitmap = null,
      )
  }

  private class RecordingPreviewEngine : PreviewEngine {
    val requests = mutableListOf<PreviewRequest>()
    override fun render(request: PreviewRequest, source: Bitmap?): PreviewFrame {
      requests += request
      return PreviewFrame(null, request.sourceWidth, request.sourceHeight, request.scrubbing)
    }
  }

  private fun withLoadedPhoto(block: kotlinx.coroutines.test.TestScope.(EditorViewModel, RecordingPreviewEngine) -> Unit) = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    Dispatchers.setMain(dispatcher)
    try {
      val preview = RecordingPreviewEngine()
      val vm = EditorViewModel(
        photoLoader = FakeLoader(),
        catalog = TestFixtures.catalog(),
        previewEngine = preview,
        ioDispatcher = dispatcher,
        renderDispatcher = dispatcher,
      )
      vm.loadPhoto(ImageSource.Asset("samples/landscape.jpg"))
      advanceUntilIdle()
      block(vm, preview)
      vm.onCleared()
      advanceUntilIdle()
    } finally {
      Dispatchers.resetMain()
    }
  }

  @Test
  fun geometryToolsAreNotMaskable() {
    for (tool in listOf("crop", "perspective", "expand", "rotate", "headPose")) {
      assertFalse("$tool must be non-maskable", LayerMaskSupport.isMaskableTool(tool))
    }
    for (tool in listOf("tuneImage", "vintage", "details", "selective", "vignette", "lensBlur", "healing", "text")) {
      assertTrue("$tool must be maskable", LayerMaskSupport.isMaskableTool(tool))
    }

    withLoadedPhoto { vm, _ ->
      vm.openTool("crop")
      vm.applyActiveTool()
      vm.openTool("perspective")
      vm.applyActiveTool()
      vm.openTool("expand")
      vm.applyActiveTool()
      vm.openTool("headPose")
      vm.applyActiveTool()
      advanceUntilIdle()

      assertFalse(vm.openLayerMask(0))
      assertFalse(vm.openLayerMask(1))
      assertFalse(vm.openLayerMask(2))
      assertFalse(vm.openLayerMask(3))
      assertNull(vm.uiState.value.maskEditor)
    }
  }

  @Test
  fun strokeAddEraseUndoRedoInvertAndPolarity() = withLoadedPhoto { vm, _ ->
    vm.openTool("tuneImage")
    vm.updateDraftParam("brightness", 40.0)
    vm.applyActiveTool()
    advanceUntilIdle()

    assertTrue(vm.openLayerMask(0))
    val initial = vm.uiState.value.maskEditor!!
    assertTrue(initial.showOverlay)
    assertFalse(initial.draftMask.inverted)
    assertTrue(initial.draftMask.strokes.isEmpty())

    // Brush stroke in normal mode paints in (eraser = false).
    vm.setMaskBrushMode(MaskBrushMode.BRUSH)
    vm.setMaskBrushStrength(80)
    vm.setMaskBrushSize(40)
    vm.beginMaskStroke(0.2, 0.3)
    vm.appendMaskStrokePoint(0.5, 0.5)
    vm.finishMaskStroke()
    val afterBrush = vm.uiState.value.maskEditor!!
    assertEquals(1, afterBrush.draftMask.strokes.size)
    assertFalse(afterBrush.draftMask.strokes[0].eraser)
    assertEquals(0.8, afterBrush.draftMask.strokes[0].flow, 1e-6)
    assertEquals(0.2, afterBrush.draftMask.strokes[0].size, 1e-6)
    assertTrue(afterBrush.canUndo)

    // Strength = 0 acts as full eraser with clear polarity.
    vm.setMaskBrushStrength(0)
    vm.beginMaskStroke(0.4, 0.4)
    vm.finishMaskStroke()
    val afterZero = vm.uiState.value.maskEditor!!
    assertEquals(2, afterZero.draftMask.strokes.size)
    assertTrue(afterZero.draftMask.strokes[1].eraser)
    assertEquals(1.0, afterZero.draftMask.strokes[1].flow, 1e-6)

    // Invert flips mask flag AND flips brush polarity so Brush still reveals effect.
    vm.toggleMaskInvert()
    assertTrue(vm.uiState.value.maskEditor!!.draftMask.inverted)
    vm.setMaskBrushStrength(100)
    vm.setMaskBrushMode(MaskBrushMode.BRUSH)
    vm.beginMaskStroke(0.7, 0.7)
    vm.finishMaskStroke()
    assertTrue(vm.uiState.value.maskEditor!!.draftMask.strokes.last().eraser)

    vm.setMaskBrushMode(MaskBrushMode.ERASER)
    vm.beginMaskStroke(0.8, 0.8)
    vm.finishMaskStroke()
    assertFalse(vm.uiState.value.maskEditor!!.draftMask.strokes.last().eraser)

    // Undo / redo traverse cleanly (stroke 4 -> stroke 3 -> toggleMaskInvert).
    vm.undoMaskStroke()
    assertEquals(3, vm.uiState.value.maskEditor!!.draftMask.strokes.size)
    assertTrue(vm.uiState.value.maskEditor!!.draftMask.inverted)
    assertTrue(vm.uiState.value.maskEditor!!.canRedo)
    vm.undoMaskStroke()
    assertEquals(2, vm.uiState.value.maskEditor!!.draftMask.strokes.size)
    assertTrue(vm.uiState.value.maskEditor!!.draftMask.inverted)
    vm.undoMaskStroke()
    assertFalse(vm.uiState.value.maskEditor!!.draftMask.inverted)
    vm.redoMaskStroke()
    assertTrue(vm.uiState.value.maskEditor!!.draftMask.inverted)
    vm.redoMaskStroke()
    assertEquals(3, vm.uiState.value.maskEditor!!.draftMask.strokes.size)
    vm.redoMaskStroke()
    assertEquals(4, vm.uiState.value.maskEditor!!.draftMask.strokes.size)

    // Canceling active in-progress stroke (2-finger pinch) leaves undo stack untouched.
    vm.beginMaskStroke(0.1, 0.1)
    assertNotNull(vm.uiState.value.maskEditor!!.activeStroke)
    vm.cancelActiveMaskStroke()
    assertNull(vm.uiState.value.maskEditor!!.activeStroke)
    assertEquals(4, vm.uiState.value.maskEditor!!.draftMask.strokes.size)
  }

  @Test
  fun cancelRollsBackAndApplyCommitsMaskWithoutOverlay() = withLoadedPhoto { vm, preview ->
    vm.openTool("tuneImage")
    vm.updateDraftParam("brightness", 25.0)
    vm.applyActiveTool()
    vm.openTool("vintage")
    vm.applyActiveTool()
    advanceUntilIdle()

    // Editing mask on middle layer 0, then canceling leaves layer 0 unmasked.
    assertTrue(vm.openLayerMask(0))
    assertTrue(vm.uiState.value.canHandleBack)
    vm.beginMaskStroke(0.3, 0.3)
    vm.finishMaskStroke()
    assertTrue(vm.handleBack())
    advanceUntilIdle()
    assertNull(vm.uiState.value.maskEditor)
    assertNull(vm.uiState.value.layers[0].mask)
    // Full stack re-rendered with both layers after cancel.
    assertEquals(2, preview.requests.last().layers.size)

    // Opening on unmasked layer and applying with no edits keeps mask = null.
    assertTrue(vm.openLayerMask(0))
    assertTrue(vm.applyLayerMask())
    advanceUntilIdle()
    assertNull(vm.uiState.value.layers[0].mask)

    // Painting and applying commits mask with showOverlay = false and re-renders downstream layers.
    assertTrue(vm.openLayerMask(0))
    vm.beginMaskStroke(0.25, 0.75)
    vm.appendMaskStrokePoint(0.5, 0.75)
    vm.finishMaskStroke()
    assertTrue(vm.applyLayerMask())
    advanceUntilIdle()
    val committedMask = vm.uiState.value.layers[0].mask
    assertNotNull(committedMask)
    assertFalse(committedMask!!.showOverlay)
    assertEquals(1, committedMask.strokes.size)
    assertEquals(2, preview.requests.last().layers.size)
  }

  @Test
  fun liveToolSupportAndPrefixLayersForMiddleLayerMask() = withLoadedPhoto { vm, preview ->
    vm.openTool("tuneImage")
    vm.applyActiveTool()
    vm.openTool("vintage")
    vm.applyActiveTool()
    vm.openTool("drama")
    vm.applyActiveTool()
    advanceUntilIdle()

    // Open mask on middle layer (index 1: vintage). Prefix is only layer 0.
    assertTrue(vm.openLayerMask(1))
    advanceUntilIdle()
    val st = vm.uiState.value
    assertTrue(LiveToolSupport.isLiveActive(st))
    val prefix = LiveToolSupport.prefixLayers(st)
    assertEquals(1, prefix.size)
    assertEquals("tuneImage", prefix[0].tool)

    // Subsequent strokes do not queue redundant offscreen renders when live.
    val beforeCount = preview.requests.size
    vm.beginMaskStroke(0.5, 0.5)
    vm.appendMaskStrokePoint(0.6, 0.5)
    vm.finishMaskStroke()
    advanceUntilIdle()
    assertEquals(beforeCount, preview.requests.size)

    // Non-live tool (healing) falls back to offscreen preview with forceMaskLayerId.
    vm.cancelLayerMask()
    vm.openTool("healing")
    vm.applyActiveTool()
    advanceUntilIdle()
    val healingIdx = vm.uiState.value.layers.lastIndex
    val healingId = vm.uiState.value.layers[healingIdx].id
    assertTrue(vm.openLayerMask(healingIdx))
    advanceUntilIdle()
    assertFalse(LiveToolSupport.isLiveActive(vm.uiState.value))
    assertEquals(healingId, preview.requests.last().forceMaskLayerId)
  }

  @Test
  fun normalizedOffsetAndTiledExportCoordinateScaling() {
    val stroke = BrushStroke(
      points = listOf(Point2D(0.5, 0.5)),
      size = 0.2,
      flow = 1.0,
      hardness = 0.25,
      eraser = false,
    )
    // Shift by (+0.1, -0.2) in full-frame normalized UV before tiling.
    val shifted = LayerMaskSupport.offsetStrokes(listOf(stroke), 0.1, -0.2)
    assertEquals(0.6, shifted[0].points[0].x, 1e-6)
    assertEquals(0.3, shifted[0].points[0].y, 1e-6)

    // Full-res 4000x3000 frame split into tile at origin (2000, 0), size 2000x1500.
    val tile = AuxFrame.tile(
      frameWidth = 4000,
      frameHeight = 3000,
      originX = 2000,
      originY = 0,
      tileWidth = 2000,
      tileHeight = 1500,
    )
    val tiled = tile.transformStrokes(shifted)
    // (0.6 * 4000 - 2000) / 2000 = 400 / 2000 = 0.2
    assertEquals(0.2, tiled[0].points[0].x, 1e-6)
    // (0.3 * 3000 - 0) / 1500 = 900 / 1500 = 0.6
    assertEquals(0.6, tiled[0].points[0].y, 1e-6)
    // Size scales with min(frame) / min(tile) = 3000 / 1500 = 2.0
    assertEquals(0.4, tiled[0].size, 1e-6)

    // Identity preview leaves coordinates untouched.
    val preview = AuxFrame.identity(1280, 960).transformStrokes(shifted)
    assertEquals(shifted, preview)

    // StackSerializer round-trips offsetX/offsetY and defaults missing values to 0.
    val layer = EditLayer(
      id = "l1",
      tool = "tuneImage",
      params = mapOf("brightness" to 10.0),
      mask = LayerMask(strokes = listOf(stroke), inverted = true, offsetX = 0.12, offsetY = -0.05),
    )
    val json = StackSerializer.serialize(listOf(layer))
    val restored = StackSerializer.deserialize(json)
    assertNotNull(restored)
    assertEquals(0.12, restored!![0].mask!!.offsetX, 1e-6)
    assertEquals(-0.05, restored[0].mask!!.offsetY, 1e-6)
    assertTrue(restored[0].mask!!.inverted)

    // PrefixKeys invalidates when mask offset changes.
    val k1 = PrefixKeys.key("src", 100, 100, listOf(layer))
    val k2 = PrefixKeys.key("src", 100, 100, listOf(layer.copy(mask = layer.mask!!.copy(offsetX = 0.25))))
    assertNotEquals(k1, k2)
  }

  @Test
  fun maskStrengthAndSizeHelpers() {
    assertEquals(0.0, LayerMaskSupport.strengthToFlow(-10), 1e-6)
    assertEquals(0.5, LayerMaskSupport.strengthToFlow(50), 1e-6)
    assertEquals(1.0, LayerMaskSupport.strengthToFlow(150), 1e-6)
    assertEquals(0.025, LayerMaskSupport.sizeToNormalized(1), 1e-6)
    assertEquals(0.25, LayerMaskSupport.sizeToNormalized(50), 1e-6)
    assertEquals(0.5, LayerMaskSupport.sizeToNormalized(120), 1e-6)
    assertFalse(LayerMaskSupport.hasActiveMask(null))
    assertFalse(LayerMaskSupport.hasActiveMask(LayerMask(showOverlay = true)))
    assertTrue(LayerMaskSupport.hasActiveMask(LayerMask(inverted = true)))
  }
}
