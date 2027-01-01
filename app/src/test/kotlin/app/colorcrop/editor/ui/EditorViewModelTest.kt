package app.colorcrop.editor.ui

import android.graphics.Bitmap
import app.colorcrop.editor.engine.export.ExportFormat
import app.colorcrop.editor.engine.gpu.PreviewEngine
import app.colorcrop.editor.engine.gpu.PreviewFrame
import app.colorcrop.editor.engine.gpu.PreviewRequest
import app.colorcrop.editor.engine.gpu.StackGeometry
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.io.SamplePhoto
import app.colorcrop.editor.engine.io.SamplePhotos
import app.colorcrop.editor.engine.math.CropHandle
import app.colorcrop.editor.engine.math.CropMath
import app.colorcrop.editor.engine.math.CropRect
import app.colorcrop.editor.engine.math.Homography
import app.colorcrop.editor.engine.math.SizeI
import app.colorcrop.editor.engine.model.CanonicalSpecs
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.EditState
import app.colorcrop.editor.engine.model.FacePose
import app.colorcrop.editor.engine.model.LookStack
import app.colorcrop.editor.engine.model.Point2D
import app.colorcrop.editor.engine.model.ToolCatalog
import app.colorcrop.editor.engine.model.TestFixtures
import app.colorcrop.editor.engine.model.CurvePoint
import app.colorcrop.editor.engine.model.CurvePresets
import app.colorcrop.editor.engine.model.SelectivePoint
import app.colorcrop.editor.engine.model.bool
import app.colorcrop.editor.engine.model.intOr
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.model.selectivePoints
import app.colorcrop.editor.engine.model.str
import app.colorcrop.editor.engine.video.Keyframe
import app.colorcrop.editor.engine.video.KeyframeEvaluator
import app.colorcrop.editor.engine.video.VideoFrameScrubber
import app.colorcrop.editor.engine.video.VideoMediaInfo
import app.colorcrop.editor.engine.video.VideoMediaLoader
import app.colorcrop.editor.engine.video.VideoSnapshotHolder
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModelTest {

  private class FakeLoader(
    private val failWith: Throwable? = null,
  ) : PhotoLoader {
    val loads = mutableListOf<Pair<ImageSource, SamplePhoto?>>()

    override suspend fun load(source: ImageSource, sample: SamplePhoto?): LoadedPhotoData {
      loads += source to sample
      failWith?.let { throw it }
      val name = when (source) {
        is ImageSource.Asset -> sample?.displayName ?: source.assetPath.substringAfterLast('/')
        is ImageSource.ContentUri -> "picked.jpg"
      }
      return LoadedPhotoData(
        photo = LoadedPhoto(
          source = source,
          displayName = name,
          sourceWidth = 4000,
          sourceHeight = 3000,
          previewWidth = 1280,
          previewHeight = 960,
          sampleId = sample?.id,
        ),
        bitmap = null,
      )
    }
  }

  private class RecordingPreviewEngine : PreviewEngine {
    val requests = mutableListOf<PreviewRequest>()
    var closed = false
    var frameWidthProvider: (PreviewRequest) -> Int = { 640 }
    var failNext: Throwable? = null

    override fun render(request: PreviewRequest, source: Bitmap?): PreviewFrame {
      requests += request
      failNext?.let { failure ->
        failNext = null
        throw failure
      }
      return PreviewFrame(
        bitmap = null,
        width = frameWidthProvider(request),
        height = 480,
        scrubbing = request.scrubbing,
      )
    }

    override fun close() {
      closed = true
    }
  }

  private class FakeExportRunner : ExportRunner {
    data class SaveCall(
      val photo: LoadedPhoto,
      val layers: List<EditLayer>,
      val format: ExportFormat.Format,
      val quality: Int,
      val copy: Boolean,
    )

    data class ShareCall(
      val photo: LoadedPhoto,
      val layers: List<EditLayer>,
      val format: ExportFormat.Format,
      val quality: Int,
    )

    val saves = mutableListOf<SaveCall>()
    val shares = mutableListOf<ShareCall>()

    override suspend fun saveToGallery(
      photo: LoadedPhoto,
      layers: List<EditLayer>,
      format: ExportFormat.Format,
      quality: Int,
      copy: Boolean,
    ): String {
      saves += SaveCall(photo, layers, format, quality, copy)
      return if (copy) "Saved a copy to your library." else "Photo saved to your library."
    }

    override suspend fun share(
      photo: LoadedPhoto,
      layers: List<EditLayer>,
      format: ExportFormat.Format,
      quality: Int,
    ): String {
      shares += ShareCall(photo, layers, format, quality)
      return "Share sheet opened."
    }
  }

  private class FakeVideoLoader : VideoMediaLoader {
    override suspend fun load(uri: String): VideoMediaInfo =
      VideoMediaInfo(
        uri = uri,
        displayName = "clip.mp4",
        durationMs = 5000L,
        width = 1080,
        height = 1920,
        frameRate = 30f,
        rotationDegrees = 0,
      )
  }

  private class FakeVideoScrubber : VideoFrameScrubber {
    data class Call(val timeMs: Long, val exact: Boolean)
    val calls = mutableListOf<Call>()
    var evictCount = 0
    var closeCount = 0

    override suspend fun getFrame(timeMs: Long, exact: Boolean): Bitmap? {
      calls += Call(timeMs, exact)
      return null
    }

    override fun evictAll() {
      evictCount++
    }

    override fun close() {
      closeCount++
    }
  }

  private class Env(
    val vm: EditorViewModel,
    val loader: FakeLoader,
    val engine: RecordingPreviewEngine,
    val exportRunner: FakeExportRunner?,
    val snapshots: VideoSnapshotHolder,
    val scrubbers: MutableList<FakeVideoScrubber>,
  )

  /** Commits a default-params layer through the normal tool open/apply flow. */
  private fun commitTool(vm: EditorViewModel, toolId: String) {
    assertTrue(vm.openTool(toolId))
    assertTrue(vm.applyActiveTool())
  }

  private fun commitTwoLayers(vm: EditorViewModel) {
    commitTool(vm, "tuneImage")
    commitTool(vm, "details")
  }

  private fun runEditorTest(
    failLoaderWith: Throwable? = null,
    withExportRunner: Boolean = false,
    videoMediaLoader: VideoMediaLoader? = null,
    block: suspend TestScope.(Env) -> Unit,
  ) {
    runTest {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      val catalog: ToolCatalog = TestFixtures.catalog()
      val loader = FakeLoader(failLoaderWith)
      val engine = RecordingPreviewEngine()
      val runner = if (withExportRunner) FakeExportRunner() else null
      val snapshots = VideoSnapshotHolder()
      val scrubbers = mutableListOf<FakeVideoScrubber>()
      val vm = EditorViewModel(
        photoLoader = loader,
        catalog = catalog,
        previewEngine = engine,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        renderDispatcher = StandardTestDispatcher(testScheduler),
        exportRunner = runner,
        videoMediaLoader = videoMediaLoader,
        videoSnapshotHolder = snapshots,
        videoScrubberFactory = {
          FakeVideoScrubber().also { scrubbers += it }
        },
      )
      try {
        block(Env(vm, loader, engine, runner, snapshots, scrubbers))
      } finally {
        vm.onCleared()
        advanceUntilIdle()
        Dispatchers.resetMain()
      }
    }
  }

  @Test
  fun startsEmpty_thenLoadsSampleIntoIdleAndRenders() = runEditorTest { env ->
    val vm = env.vm
    val initial = vm.uiState.value
    assertEquals(EditorMode.EMPTY, initial.mode)
    assertNull(initial.photo)
    assertFalse(initial.hasPhoto)
    assertFalse(initial.loadingPhoto)
    assertEquals("Tune Image", initial.toolName("tuneImage"))
    assertTrue(env.engine.requests.isEmpty())

    vm.loadSample(SamplePhotos.PORTRAIT)
    assertTrue(vm.uiState.value.loadingPhoto)
    advanceUntilIdle()

    val state = vm.uiState.value
    assertEquals(EditorMode.IDLE, state.mode)
    assertFalse(state.loadingPhoto)
    assertNull(state.photoError)
    val photo = state.photo!!
    assertEquals(ImageSource.Asset("samples/portrait.jpg"), photo.source)
    assertEquals("portrait.jpg", photo.displayName)
    assertEquals("portrait", photo.sampleId)
    assertTrue(photo.isSample)
    assertEquals(1280, photo.previewWidth)
    assertEquals(960, photo.previewHeight)
    assertEquals(4000, photo.sourceWidth)
    assertEquals(3000, photo.sourceHeight)

    val loaded = env.loader.loads.single()
    assertEquals(ImageSource.Asset("samples/portrait.jpg"), loaded.first)
    assertEquals(SamplePhotos.PORTRAIT, loaded.second)

    val request = env.engine.requests.single()
    assertTrue(request.sourceKey.contains("samples/portrait.jpg"))
    assertTrue(request.sourceKey.endsWith("#1"))
    assertEquals(1280, request.sourceWidth)
    assertEquals(960, request.sourceHeight)
    assertTrue(request.layers.isEmpty())
    assertFalse(request.scrubbing)
    assertNull(request.splitCompareX)
    assertEquals(640, state.preview?.width)
    assertEquals(480, state.preview?.height)
  }

  @Test
  fun loadPhotoFailure_keepsEmptyStateWithDismissibleError() = runEditorTest(
    failLoaderWith = IllegalStateException("cannot decode photo"),
  ) { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.LANDSCAPE)
    advanceUntilIdle()

    val state = vm.uiState.value
    assertEquals(EditorMode.EMPTY, state.mode)
    assertNull(state.photo)
    assertFalse(state.loadingPhoto)
    assertEquals("cannot decode photo", state.photoError)
    assertTrue(env.engine.requests.isEmpty())

    vm.dismissError()
    assertNull(vm.uiState.value.photoError)
  }

  @Test
  fun savedLooks_replaceToggle_areAtomicAndUndoable() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.LANDSCAPE)
    advanceUntilIdle()
    env.engine.requests.clear()

    // Built-in presets are gone; a saved look is built from the normal stack.
    commitTwoLayers(vm)
    var state = vm.uiState.value
    assertEquals(2, state.layers.size)
    assertEquals(listOf("tuneImage", "details"), state.layers.map { it.tool })
    assertTrue(state.canUndo)
    assertFalse(state.canRedo)
    val layerIdsBeforeSave = state.layers.map { it.id }.toSet()
    assertEquals(2, layerIdsBeforeSave.size)
    advanceUntilIdle()
    assertEquals(2, env.engine.requests.last().layers.size)

    assertTrue(vm.saveCustomLook("  My Look  "))
    state = vm.uiState.value
    assertEquals(listOf("My Look"), state.customLooks.map { it.name })
    assertNull(state.sheet)

    // Clear the working stack, then apply the saved look in one step.
    vm.undo()
    vm.undo()
    assertTrue(vm.uiState.value.layers.isEmpty())
    advanceUntilIdle()
    vm.applySavedLook(state.customLooks.single())
    state = vm.uiState.value
    assertEquals(2, state.layers.size)
    assertEquals(LookStack.savedLookId("My Look"), state.activeLookId)
    assertEquals(state.layers.map { it.id }.toSet(), state.activeLookLayerIds)
    assertTrue(state.layers.none { it.id in layerIdsBeforeSave })
    assertEquals(2, state.layers.map { it.id }.toSet().size)
    advanceUntilIdle()
    assertEquals(2, env.engine.requests.last().layers.size)

    // Re-applying the active saved look toggles it off in one step (never doubles).
    vm.applySavedLook(state.customLooks.single())
    state = vm.uiState.value
    assertTrue(state.layers.isEmpty())
    assertNull(state.activeLookId)
    assertTrue(state.activeLookLayerIds.isEmpty())
    advanceUntilIdle()
    assertTrue(env.engine.requests.last().layers.isEmpty())

    // Undo restores the look layers and redo removes them again.
    vm.undo()
    assertEquals(2, vm.uiState.value.layers.size)
    vm.redo()
    assertTrue(vm.uiState.value.layers.isEmpty())
  }

  @Test
  fun draftEditsAreIsolatedFromCommittedHistory_untilApply() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()

    assertFalse(vm.openTool("noSuchTool"))
    assertEquals(EditorMode.IDLE, vm.uiState.value.mode)

    assertTrue(vm.openTool("tuneImage"))
    var state = vm.uiState.value
    assertEquals(EditorMode.ACTIVE_TOOL, state.mode)
    assertEquals("tuneImage", state.activeTool?.tool)
    assertTrue(state.layers.isEmpty())
    assertFalse(state.canUndo)

    vm.updateDraftParam("brightness", 35.0)
    advanceUntilIdle()
    state = vm.uiState.value
    assertTrue(state.layers.isEmpty())
    assertFalse(state.canUndo)
    assertEquals(35.0, state.activeTool!!.params.num("brightness"), 0.0)
    val effective = state.edit.effectiveLayers
    assertEquals(1, effective.size)
    assertEquals(EditState.DRAFT_LAYER_ID, effective.single().id)
    assertEquals(35.0, effective.single().params.num("brightness"), 0.0)
    // Live path active: the brightness update must not queue a redundant
    // offscreen render; only the transition request (prefix layers, draft
    // excluded) stands.
    assertEquals(2, env.engine.requests.size)
    val draftRequest = env.engine.requests.last()
    // Prefix layers only: the draft is applied via the live RenderEffect,
    // never passed into the offscreen prefix render while live mode is active.
    assertTrue(draftRequest.layers.isEmpty())

    vm.resetActiveTool()
    assertEquals(0.0, vm.uiState.value.activeTool!!.params.num("brightness"), 0.0)

    vm.cancelActiveTool()
    state = vm.uiState.value
    assertEquals(EditorMode.IDLE, state.mode)
    assertNull(state.activeTool)
    assertTrue(state.layers.isEmpty())
    assertFalse(state.canUndo)
    advanceUntilIdle()
    assertTrue(env.engine.requests.last().layers.isEmpty())

    assertTrue(vm.openTool("tuneImage"))
    vm.updateDraftParam("contrast", 22.0)
    assertTrue(vm.applyActiveTool())
    state = vm.uiState.value
    assertEquals(EditorMode.IDLE, state.mode)
    assertNull(state.activeTool)
    assertEquals(1, state.layers.size)
    val committed = state.layers.single()
    assertEquals("tuneImage", committed.tool)
    assertEquals(22.0, committed.params.num("contrast"), 0.0)
    assertTrue(state.canUndo)

    assertTrue(vm.reopenLayer(0))
    assertEquals(EditorMode.ACTIVE_TOOL, vm.uiState.value.mode)
    assertEquals(0, vm.uiState.value.activeTool?.editingIndex)
    assertEquals(22.0, vm.uiState.value.activeTool!!.params.num("contrast"), 0.0)

    vm.updateDraftParam("contrast", 60.0)
    assertEquals(1, vm.uiState.value.layers.size)
    assertEquals(22.0, vm.uiState.value.layers.single().params.num("contrast"), 0.0)
    assertTrue(vm.applyActiveTool())
    state = vm.uiState.value
    assertEquals(1, state.layers.size)
    assertEquals(committed.id, state.layers.single().id)
    assertEquals(60.0, state.layers.single().params.num("contrast"), 0.0)

    assertFalse(vm.reopenLayer(5))
    assertFalse(vm.reopenLayer(-1))

    vm.undo()
    assertEquals(22.0, vm.uiState.value.layers.single().params.num("contrast"), 0.0)
    vm.undo()
    assertTrue(vm.uiState.value.layers.isEmpty())
    advanceUntilIdle()
    assertTrue(env.engine.requests.last().layers.isEmpty())
  }

  @Test
  fun liveEntryUsesPrefixLayers_draftExcludedFromOffscreenRender() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    env.engine.requests.clear()

    // Commit a layer first so the live base has content.
    commitTool(vm, "tuneImage")
    advanceUntilIdle()
    val committedCount = vm.uiState.value.layers.size
    assertTrue(committedCount > 0)
    env.engine.requests.clear()

    // Entering a live tool queues ONE transition render with prefix layers
    // (committed enabled layers only — the draft is excluded from offscreen).
    assertTrue(vm.openTool("tuneImage"))
    advanceUntilIdle()
    assertEquals(1, env.engine.requests.size)
    val transitionRequest = env.engine.requests.single()
    assertEquals(committedCount, transitionRequest.layers.size)
    assertTrue(transitionRequest.layers.all { it.id != EditState.DRAFT_LAYER_ID })
    assertTrue(transitionRequest.layers.all { it.enabled })

    // Draft param updates while live must NOT queue additional renders.
    vm.updateDraftParam("brightness", 35.0)
    advanceUntilIdle()
    assertEquals(1, env.engine.requests.size)

    // Exiting live mode (cancel) queues a render with previewLayersFor
    // (committed layers + draft reapplied as effective layer).
    vm.cancelActiveTool()
    advanceUntilIdle()
    assertEquals(2, env.engine.requests.size)
    val exitRequest = env.engine.requests.last()
    assertFalse(exitRequest.layers.isEmpty())
  }

  @Test
  fun liveExitReturnsToOffscreenPreview() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    env.engine.requests.clear()

    assertTrue(vm.openTool("tuneImage"))
    advanceUntilIdle()
    env.engine.requests.clear()

    // While live, param updates are silent (no offscreen renders).
    vm.updateDraftParam("contrast", 10.0)
    advanceUntilIdle()
    assertTrue(env.engine.requests.isEmpty())

    // Canceling the tool exits live mode and queues one offscreen render.
    vm.cancelActiveTool()
    advanceUntilIdle()
    assertEquals(1, env.engine.requests.size)
    assertNull(vm.uiState.value.activeTool)
    assertEquals(EditorMode.IDLE, vm.uiState.value.mode)
  }

  @Test
  fun layerToggleAndDelete_areUndoable() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.SKY)
    advanceUntilIdle()
    commitTwoLayers(vm)
    val originalLayers = vm.uiState.value.layers

    vm.toggleLayer(0)
    assertFalse(vm.uiState.value.layers[0].enabled)
    assertTrue(vm.uiState.value.layers[1].enabled)
    vm.toggleLayer(0)
    assertTrue(vm.uiState.value.layers[0].enabled)

    vm.deleteLayer(1)
    assertEquals(1, vm.uiState.value.layers.size)
    assertEquals(originalLayers[0].id, vm.uiState.value.layers.single().id)
    vm.undo()
    assertEquals(2, vm.uiState.value.layers.size)

    // Out-of-range indices are ignored without adding history entries.
    val before = vm.uiState.value.layers
    vm.toggleLayer(9)
    vm.deleteLayer(-1)
    assertEquals(before, vm.uiState.value.layers)
    advanceUntilIdle()
  }

  @Test
  fun holdEyeCompare_togglesInstantlyWithoutOffscreenRenders() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.LOWLIGHT)
    advanceUntilIdle()
    commitTool(vm, "tuneImage")
    advanceUntilIdle()
    env.engine.requests.clear()
    val previewBefore = vm.uiState.value.preview

    vm.setCompareOriginal(true)
    advanceUntilIdle()
    var state = vm.uiState.value
    assertTrue(state.isComparingOriginal)
    assertEquals(0, state.edit.previewLayers.size)
    assertEquals(1, state.edit.effectiveLayers.size)
    assertEquals(1, state.layers.size)
    // Original photo is drawn from the source bitmap by the stage, so hold and
    // release never queue an offscreen render (no lag, no live desync).
    assertTrue(env.engine.requests.isEmpty())
    assertEquals(previewBefore, state.preview)

    // Rapid repeated taps always settle back to the edited preview.
    repeat(8) {
      vm.setCompareOriginal(true)
      vm.setCompareOriginal(false)
    }
    advanceUntilIdle()
    state = vm.uiState.value
    assertFalse(state.isComparingOriginal)
    assertTrue(env.engine.requests.isEmpty())
    assertEquals(1, state.edit.previewLayers.size)

    // A held compare flag is cleared by tool actions and Back.
    vm.setCompareOriginal(true)
    assertTrue(vm.openTool("tuneImage"))
    assertFalse(vm.uiState.value.isComparingOriginal)
    vm.setCompareOriginal(true)
    assertTrue(vm.handleBack())
    assertFalse(vm.uiState.value.isComparingOriginal)
    assertEquals("tuneImage", vm.uiState.value.activeTool?.tool)
    assertTrue(vm.handleBack())
    assertNull(vm.uiState.value.activeTool)
    advanceUntilIdle()
  }

  @Test
  fun splitCompare_toggleClampsDragAndResetsOnEnable() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.SKY)
    advanceUntilIdle()
    commitTwoLayers(vm)
    advanceUntilIdle()
    assertNull(vm.uiState.value.splitX)
    env.engine.requests.clear()

    // Divider position is hidden while split compare is off, so it does not render.
    vm.setSplitCompareX(0.3f)
    advanceUntilIdle()
    assertEquals(0.3f, vm.uiState.value.splitCompareX, 0f)
    assertTrue(env.engine.requests.isEmpty())

    vm.toggleSplitCompare()
    advanceUntilIdle()
    var state = vm.uiState.value
    assertTrue(state.splitCompareEnabled)
    assertEquals(EditorUiState.DEFAULT_SPLIT_X, state.splitCompareX, 0f)
    assertEquals(0.5, state.splitX!!, 1e-6)
    assertEquals(0.5, env.engine.requests.last().splitCompareX!!, 1e-6)
    assertEquals(2, env.engine.requests.last().layers.size)

    vm.setSplitCompareX(0.75f)
    advanceUntilIdle()
    assertEquals(0.75, env.engine.requests.last().splitCompareX!!, 1e-6)

    vm.dragSplitCompareBy(0.5f)
    advanceUntilIdle()
    assertEquals(EditorUiState.SPLIT_MAX, vm.uiState.value.splitCompareX, 0f)
    assertEquals(EditorUiState.SPLIT_MAX.toDouble(), env.engine.requests.last().splitCompareX!!, 1e-6)

    vm.setSplitCompareX(-3f)
    advanceUntilIdle()
    assertEquals(EditorUiState.SPLIT_MIN, vm.uiState.value.splitCompareX, 0f)

    // A drag while disabled is ignored.
    val requestCount = env.engine.requests.size
    vm.setSplitCompareEnabled(false)
    advanceUntilIdle()
    state = vm.uiState.value
    assertFalse(state.splitCompareEnabled)
    assertNull(state.splitX)
    assertNull(env.engine.requests.last().splitCompareX)
    vm.dragSplitCompareBy(0.2f)
    advanceUntilIdle()
    assertEquals(requestCount + 1, env.engine.requests.size)

    vm.setSplitCompareEnabled(true)
    advanceUntilIdle()
    assertEquals(EditorUiState.DEFAULT_SPLIT_X, vm.uiState.value.splitCompareX, 0f)
  }

  @Test
  fun scrubbingFlag_isForwardedToPreviewRequests() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    env.engine.requests.clear()

    vm.setScrubbing(true)
    advanceUntilIdle()
    assertTrue(vm.uiState.value.isScrubbing)
    assertTrue(env.engine.requests.last().scrubbing)
    assertTrue(vm.uiState.value.preview!!.scrubbing)

    vm.setScrubbing(false)
    advanceUntilIdle()
    assertFalse(vm.uiState.value.isScrubbing)
    assertFalse(env.engine.requests.last().scrubbing)
  }

  @Test
  fun rapidDraftUpdates_areCoalescedToLatestRequest() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("tuneImage"))
    advanceUntilIdle()
    env.engine.requests.clear()
    env.engine.frameWidthProvider = { request ->
      val brightness = request.layers.firstOrNull()?.params?.num("brightness")?.toInt() ?: -1
      1000 + brightness
    }

    vm.updateDraftParam("brightness", 10.0)
    vm.updateDraftParam("brightness", 20.0)
    vm.updateDraftParam("brightness", 30.0)
    advanceUntilIdle()

    assertEquals(30.0, vm.uiState.value.activeTool!!.params.num("brightness"), 0.0)
    // Live path active: rapid draft param updates must not queue redundant
    // offscreen renders (zero redundant renders during live scrubbing).
    assertTrue(env.engine.requests.isEmpty())
    // Only the transition frame (prefix layers) was rendered; draft updates
    // go through the live zero-copy RenderEffect path instead.
    assertEquals(640, vm.uiState.value.preview?.width)
  }

  @Test
  fun backHandling_closesSheet_thenCancelsActiveTool_thenFallsThrough() = runEditorTest { env ->
    val vm = env.vm
    assertFalse(vm.uiState.value.canHandleBack)
    assertFalse(vm.handleBack())
    vm.openToolsSheet()
    assertNull(vm.uiState.value.sheet)

    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertFalse(vm.uiState.value.canHandleBack)
    assertFalse(vm.handleBack())

    vm.openToolsSheet()
    assertEquals(EditorSheet.Tools, vm.uiState.value.sheet)
    assertTrue(vm.uiState.value.canHandleBack)
    assertTrue(vm.handleBack())
    assertNull(vm.uiState.value.sheet)
    assertFalse(vm.uiState.value.canHandleBack)

    assertTrue(vm.openTool("curves"))
    assertEquals(EditorMode.ACTIVE_TOOL, vm.uiState.value.mode)
    vm.openSheet(EditorSheet.Export)
    assertEquals(EditorSheet.Export, vm.uiState.value.sheet)

    // Sheets/dialogs close before the active tool is cancelled.
    assertTrue(vm.handleBack())
    assertNull(vm.uiState.value.sheet)
    assertEquals(EditorMode.ACTIVE_TOOL, vm.uiState.value.mode)
    assertTrue(vm.handleBack())
    assertNull(vm.uiState.value.activeTool)
    assertEquals(EditorMode.IDLE, vm.uiState.value.mode)
    assertFalse(vm.uiState.value.canHandleBack)
    assertFalse(vm.handleBack())

    // Save-look dialog is only offered when the committed stack has layers.
    vm.openSaveLookDialog()
    assertNull(vm.uiState.value.sheet)
    commitTool(vm, "tuneImage")
    vm.openSaveLookDialog()
    assertEquals(EditorSheet.SaveLook, vm.uiState.value.sheet)
    assertTrue(vm.handleBack())
    assertNull(vm.uiState.value.sheet)
    assertTrue(vm.handleBack() == false)
    advanceUntilIdle()
  }

  @Test
  fun loadingAnotherPhoto_resetsStackAndSplitButKeepsCustomLooks() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    commitTool(vm, "tuneImage")
    vm.saveCustomLook("Keep Me")
    vm.setSplitCompareEnabled(true)
    vm.setCompareOriginal(true)
    assertEquals(1, vm.uiState.value.sourceVersion)

    vm.loadSample(SamplePhotos.LANDSCAPE)
    advanceUntilIdle()

    val state = vm.uiState.value
    assertEquals(EditorMode.IDLE, state.mode)
    assertEquals(2, state.sourceVersion)
    assertTrue(state.layers.isEmpty())
    assertFalse(state.canUndo)
    assertFalse(state.canRedo)
    assertFalse(state.splitCompareEnabled)
    assertNull(state.splitX)
    assertEquals(EditorUiState.DEFAULT_SPLIT_X, state.splitCompareX, 0f)
    assertFalse(state.isComparingOriginal)
    assertFalse(state.isScrubbing)
    assertEquals(listOf("Keep Me"), state.customLooks.map { it.name })
    assertEquals(ImageSource.Asset("samples/landscape.jpg"), state.photo!!.source)

    val request = env.engine.requests.last()
    assertTrue(request.sourceKey.contains("samples/landscape.jpg"))
    assertTrue(request.sourceKey.endsWith("#2"))
    assertTrue(request.layers.isEmpty())
    assertNull(request.splitCompareX)
  }

  @Test
  fun bottomTabsAndSheets_toggleAndResetExportBanner() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()

    assertEquals(BottomTab.TOOLS, vm.uiState.value.bottomTab)
    vm.selectBottomTab(BottomTab.STYLES)
    assertEquals(BottomTab.STYLES, vm.uiState.value.bottomTab)
    vm.toggleStylesTab()
    assertEquals(BottomTab.TOOLS, vm.uiState.value.bottomTab)
    vm.toggleStylesTab()
    assertEquals(BottomTab.STYLES, vm.uiState.value.bottomTab)

    vm.openStackSheet()
    assertEquals(EditorSheet.Stack, vm.uiState.value.sheet)
    vm.openExportSheet()
    assertEquals(EditorSheet.Export, vm.uiState.value.sheet)
    assertEquals(ExportUiState.Idle, vm.uiState.value.export)
    vm.closeSheet()
    assertNull(vm.uiState.value.sheet)
  }

  @Test
  fun exportWithoutRunner_reportsErrorInsteadOfSilentlyFailing() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    vm.runExport(ExportAction.SAVE)
    advanceUntilIdle()
    assertEquals(ExportUiState.Error("Export is unavailable"), vm.uiState.value.export)
  }

  @Test
  fun exportFlow_usesSelectedFormatQualityAndCommittedStack() =
    runEditorTest(withExportRunner = true) { env ->
      val vm = env.vm
      val runner = env.exportRunner!!
      vm.loadSample(SamplePhotos.PORTRAIT)
      advanceUntilIdle()
      commitTwoLayers(vm)
      vm.openExportSheet()

      vm.setExportFormat(ExportFormat.Format.WEBP)
      vm.setExportQuality(92)
      assertEquals(ExportFormat.Format.WEBP, vm.uiState.value.exportFormat)
      assertEquals(92, vm.uiState.value.exportQuality)

      vm.runExport(ExportAction.SAVE_COPY)
      assertEquals(
        ExportUiState.Progress("Exporting full-resolution photo…"),
        vm.uiState.value.export,
      )
      advanceUntilIdle()
      assertEquals(
        ExportUiState.Success("Saved a copy to your library."),
        vm.uiState.value.export,
      )
      val save = runner.saves.single()
      assertEquals(SamplePhotos.PORTRAIT.id, save.photo.sampleId)
      assertEquals(ExportFormat.Format.WEBP, save.format)
      assertEquals(92, save.quality)
      assertTrue(save.copy)
      assertEquals(listOf("tuneImage", "details"), save.layers.map { it.tool })

      vm.openExportSheet()
      assertEquals(ExportUiState.Idle, vm.uiState.value.export)

      vm.setExportFormat(ExportFormat.Format.PNG)
      vm.runExport(ExportAction.SHARE)
      assertEquals(ExportUiState.Progress("Preparing share…"), vm.uiState.value.export)
      advanceUntilIdle()
      assertEquals(ExportUiState.Success("Share sheet opened."), vm.uiState.value.export)
      assertEquals(ExportFormat.Format.PNG, runner.shares.single().format)
      assertEquals(92, runner.shares.single().quality)
      assertEquals(2, runner.shares.single().layers.size)
    }

  @Test
  fun failedRender_reportsPreviewErrorAndClearsOnNextFrame() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertEquals(640, vm.uiState.value.preview?.width)
    assertNull(vm.uiState.value.previewError)

    env.engine.failNext = IllegalStateException("shader compile failed")
    // A non-live tool renders through the offscreen path directly.
    assertTrue(vm.openTool("perspective"))
    advanceUntilIdle()
    assertEquals("shader compile failed", vm.uiState.value.previewError)
    // The previous good frame stays on screen instead of flashing blank.
    assertEquals(640, vm.uiState.value.preview?.width)

    assertTrue(vm.applyActiveTool())
    advanceUntilIdle()
    assertNull(vm.uiState.value.previewError)
    assertNotNull(vm.uiState.value.preview)
    assertEquals(640, vm.uiState.value.preview?.width)
  }

  // ------------------------------------------------------------------
  // P4.3: Dial / gesture math
  // ------------------------------------------------------------------

  @Test
  fun dialScrub_capturesStartValue_uses280dpTrackAndMagneticSnap() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("tuneImage"))
    advanceUntilIdle()

    // 280 dp track at density 1: +70 px is +25% of span (-100..100) = +50.
    vm.beginActiveParamScrub()
    vm.scrubActiveParamBy(dxPx = 70f, density = 1f)
    advanceUntilIdle()
    assertEquals(50.0, vm.uiState.value.activeTool!!.params.num("brightness"), 0.0)

    // Cumulative dx is relative to the drag start: finger back at origin restores 0.
    vm.scrubActiveParamBy(dxPx = 0f, density = 1f)
    advanceUntilIdle()
    assertEquals(0.0, vm.uiState.value.activeTool!!.params.num("brightness"), 0.0)

    // A tiny touch near the default never jumps and magnet-snaps to 0.
    vm.scrubActiveParamBy(dxPx = 2.8f, density = 1f)
    assertEquals(0.0, vm.uiState.value.activeTool!!.params.num("brightness"), 0.0)

    // Density scales the track: 140 px at density 2 is the same +25% = +50.
    vm.scrubActiveParamBy(dxPx = 140f, density = 2f)
    assertEquals(50.0, vm.uiState.value.activeTool!!.params.num("brightness"), 0.0)

    vm.endActiveParamScrub()
    advanceUntilIdle()
    assertNull(vm.uiState.value.hudMessage) // HUD cleared after 800 ms (test dispatcher advances)
  }

  @Test
  fun paramCycle_wrapsAroundAndOpensMenu() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("tuneImage"))
    advanceUntilIdle()

    val spec = env.vm.catalog.requireTool("tuneImage")
    val count = spec.params.size

    vm.cycleActiveParam(1)
    advanceUntilIdle()
    assertEquals(1, vm.uiState.value.activeParamIndex)
    assertTrue(vm.uiState.value.showParamMenu)

    // Full cycle returns to the same index
    val before = vm.uiState.value.activeParamIndex
    vm.cycleActiveParam(count)
    advanceUntilIdle()
    assertEquals(before, vm.uiState.value.activeParamIndex)

    // Negative steps wrap backwards
    vm.cycleActiveParam(-1)
    advanceUntilIdle()
    assertEquals((before - 1 + count) % count, vm.uiState.value.activeParamIndex)
  }

  // ------------------------------------------------------------------
  // P4.4: Color band sync
  // ------------------------------------------------------------------

  @Test
  fun colorBand_selectsBandAndStoresPerBandValues() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("color"))
    advanceUntilIdle()

    vm.setColorBand(3) // 120° (green)
    assertEquals(3, vm.uiState.value.activeColorBand)

    vm.setColorBandValue("sat", 42.0)
    advanceUntilIdle()
    val sats = vm.uiState.value.activeTool!!.params["sats"] as? List<*>
    assertNotNull(sats)
    assertEquals(42.0, (sats!![3] as? Number)!!.toDouble(), 0.0)

    // Out-of-range band is clamped
    vm.setColorBand(99)
    assertEquals(CanonicalSpecs.COLOR_BAND_COUNT - 1, vm.uiState.value.activeColorBand)
  }

  // ------------------------------------------------------------------
  // P4.4: Selective points (max 8, add/move/delete)
  // ------------------------------------------------------------------

  @Test
  fun selectivePoints_add_move_delete_respectMax() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("selective"))
    advanceUntilIdle()

    // Add 8 points
    repeat(CanonicalSpecs.SELECTIVE_MAX_POINTS) { i ->
      vm.addSelectivePoint(x = 0.1f + i * 0.1f, y = 0.5f)
      advanceUntilIdle()
    }
    val points = vm.uiState.value.activeTool!!.params["points"] as? List<*>
    assertEquals(CanonicalSpecs.SELECTIVE_MAX_POINTS, points!!.size)

    // 9th point is rejected
    vm.addSelectivePoint(x = 0.9f, y = 0.9f)
    advanceUntilIdle()
    assertEquals(CanonicalSpecs.SELECTIVE_MAX_POINTS, (vm.uiState.value.activeTool!!.params["points"] as? List<*>)!!.size)

    // Move point 0
    val point0 = points[0] as? SelectivePoint ?: error("point not a SelectivePoint")
    val id0 = point0.id
    vm.moveSelectivePoint(pointId = id0, dx = 0.1f, dy = 0.0f)
    advanceUntilIdle()
    val moved = (vm.uiState.value.activeTool!!.params["points"] as? List<*>)!!
    val moved0 = moved[0] as? SelectivePoint
    assertEquals(0.2, moved0!!.x, 0.001)

    // Delete point 0
    vm.deleteSelectivePoint(0)
    advanceUntilIdle()
    assertEquals(CanonicalSpecs.SELECTIVE_MAX_POINTS - 1, (vm.uiState.value.activeTool!!.params["points"] as? List<*>)!!.size)
  }

  // ------------------------------------------------------------------
  // Crop ratios / rect resize+pan / rotate 90 / flip / apply+export
  // ------------------------------------------------------------------

  @Test
  fun cropAspect_rotateAndFlip_updateParams() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("crop"))
    advanceUntilIdle()

    vm.setCropAspect("1:1")
    advanceUntilIdle()
    assertEquals("1:1", vm.uiState.value.activeTool!!.params.str("aspect"))

    vm.rotateCrop90()
    advanceUntilIdle()
    assertEquals(1.0, vm.uiState.value.activeTool!!.params.num("rotate90"), 0.0)
    vm.rotateCrop90()
    advanceUntilIdle()
    assertEquals(2.0, vm.uiState.value.activeTool!!.params.num("rotate90"), 0.0)

    vm.flipCrop(horizontal = true, vertical = false)
    advanceUntilIdle()
    assertTrue(vm.uiState.value.activeTool!!.params.bool("flipH"))
    assertFalse(vm.uiState.value.activeTool!!.params.bool("flipV"))

    // CropMath helpers are pure
    assertEquals(SizeI(3000, 4000), CropMath.rotatedSize(4000, 3000, 1))
    assertEquals(SizeI(4000, 3000), CropMath.rotatedSize(4000, 3000, 2))
  }

  @Test
  fun crop_allElevenAspects_recomputeLockedRectWithoutShrinkingPreview() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("crop"))
    advanceUntilIdle()

    // Opening Crop renders the full uncropped frame (fullFrame preview flag).
    val openLayer = env.engine.requests.last().layers.last()
    assertEquals("crop", openLayer.tool)
    assertTrue(openLayer.params.bool("fullFrame"))
    assertEquals(CropRect.FULL, CropMath.rectFromParams(openLayer.params))
    env.engine.requests.clear()

    val sourceW = 4000
    val sourceH = 3000
    val frameRatio = sourceW.toDouble() / sourceH
    assertEquals(11, CanonicalSpecs.CROP_ASPECTS.size)
    for (aspect in CanonicalSpecs.CROP_ASPECTS) {
      vm.setCropAspect(aspect)
      advanceUntilIdle()
      val params = vm.uiState.value.activeTool!!.params
      assertEquals(aspect, params.str("aspect"))
      val rect = CropMath.rectFromParams(params)
      assertEquals("aspect $aspect rect", CropMath.rectForAspect(sourceW, sourceH, 0, aspect), rect)
      val physical = (rect.width * sourceW) / (rect.height * sourceH)
      val expected = if (aspect == "free" || aspect == "original") frameRatio else CropMath.targetAspect(aspect)!!
      assertEquals("aspect $aspect physical ratio", expected, physical, 1e-9)
      assertTrue(rect.left >= 0.0 && rect.top >= 0.0 && rect.right <= 1.0 && rect.bottom <= 1.0)
    }
    // Changing only the overlay rect must not trigger GPU preview re-renders.
    assertTrue(env.engine.requests.isEmpty())

    // Straighten / flip re-render, but the draft crop layer stays at full frame
    // (fullFrame flag) while keeping the stored rect so the straighten transform
    // stays rect-aware and the preview inside the frame matches the result.
    vm.setCropAspect("16:9")
    advanceUntilIdle()
    vm.updateDraftParam("straighten", 7.5)
    advanceUntilIdle()
    val straightened = env.engine.requests.last().layers.last()
    assertTrue(straightened.params.bool("fullFrame"))
    assertEquals(CropMath.rectForAspect(sourceW, sourceH, 0, "16:9"), CropMath.rectFromParams(straightened.params))
    assertEquals(SizeI(sourceW, sourceH), StackGeometry.computeOutputDimensions(sourceW, sourceH, listOf(straightened)))
    assertEquals(7.5, straightened.params.num("straighten"), 0.0)
    assertEquals("16:9", straightened.params.str("aspect"))
  }

  @Test
  fun crop_rotate90_swapsPairedAspectAndRotatesRect_flipIsMirroredInOverlay() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("crop"))
    advanceUntilIdle()

    vm.setCropAspect("3:4")
    advanceUntilIdle()
    val before = CropMath.rectFromParams(vm.uiState.value.activeTool!!.params)
    assertEquals(CropMath.rectForAspect(4000, 3000, 0, "3:4"), before)
    env.engine.requests.clear()

    vm.rotateCrop90()
    advanceUntilIdle()
    val rotatedParams = vm.uiState.value.activeTool!!.params
    assertEquals(1.0, rotatedParams.num("rotate90"), 0.0)
    assertEquals("4:3", rotatedParams.str("aspect"))
    val rotatedRect = CropMath.rectFromParams(rotatedParams)
    assertEquals(CropMath.rotateRect90Cw(before), rotatedRect)
    assertEquals(CropMath.rectForAspect(4000, 3000, 1, "4:3"), rotatedRect)
    val rotateRequestLayer = env.engine.requests.last().layers.last()
    assertTrue(rotateRequestLayer.params.bool("fullFrame"))
    assertEquals(rotatedRect, CropMath.rectFromParams(rotateRequestLayer.params))
    assertEquals(1.0, rotateRequestLayer.params.num("rotate90"), 0.0)

    // Full cycle returns to the original rotation, rect and aspect label.
    repeat(3) {
      vm.rotateCrop90()
      advanceUntilIdle()
    }
    val fullCycle = vm.uiState.value.activeTool!!.params
    assertEquals(0.0, fullCycle.num("rotate90"), 0.0)
    assertEquals("3:4", fullCycle.str("aspect"))
    assertEquals(before, CropMath.rectFromParams(fullCycle))

    // Flip mirrors the preview overlay only; stored rect params stay in the
    // post-rotate frame and the preview override remains uncropped.
    vm.flipCrop(horizontal = true, vertical = false)
    advanceUntilIdle()
    val flipHParams = vm.uiState.value.activeTool!!.params
    assertTrue(flipHParams.bool("flipH"))
    assertFalse(flipHParams.bool("flipV"))
    assertEquals(before, CropMath.rectFromParams(flipHParams))
    val flipRequestLayer = env.engine.requests.last().layers.last()
    assertTrue(flipRequestLayer.params.bool("fullFrame"))
    assertEquals(before, CropMath.rectFromParams(flipRequestLayer.params))
    assertTrue(flipRequestLayer.params.bool("flipH"))
    val displayed = CropMath.mirrorRect(CropMath.rectFromParams(flipHParams), true, false)
    assertEquals(1.0 - displayed.right, CropMath.rectFromParams(flipHParams).left, 1e-9)
    assertEquals(1.0 - displayed.left, CropMath.rectFromParams(flipHParams).right, 1e-9)

    vm.flipCrop(horizontal = false, vertical = true)
    advanceUntilIdle()
    val bothFlips = vm.uiState.value.activeTool!!.params
    assertTrue(bothFlips.bool("flipH"))
    assertTrue(bothFlips.bool("flipV"))
    vm.flipCrop(horizontal = true, vertical = false)
    advanceUntilIdle()
    val vOnly = vm.uiState.value.activeTool!!.params
    assertFalse(vOnly.bool("flipH"))
    assertTrue(vOnly.bool("flipV"))

    // Overlay drags are computed on the mirrored display rect and written back
    // mirrored; updateCropRect does not need a GPU render.
    env.engine.requests.clear()
    vm.updateCropRect(CropRect(0.1, 0.2, 0.4, 0.6))
    advanceUntilIdle()
    assertEquals(CropRect(0.1, 0.2, 0.4, 0.6), CropMath.rectFromParams(vm.uiState.value.activeTool!!.params))
    assertTrue(env.engine.requests.isEmpty())
  }

  @Test
  fun crop_resizeAndPan_keepAspectLockClampInsideFrameAndSwapRatio() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("crop"))
    advanceUntilIdle()

    vm.setCropAspect("1:1")
    advanceUntilIdle()
    val square = CropMath.rectFromParams(vm.uiState.value.activeTool!!.params)
    val lockedSquare = CropMath.lockedAspect("1:1", 4000, 3000, 0)!!
    val frameAspect = 4000.0 / 3000.0

    // Locked corner resize keeps 1:1 physical ratio.
    val corner = CropMath.resizeRect(square, CropHandle.BOTTOM_RIGHT, -0.1, -0.05, lockedSquare, frameAspect)
    vm.updateCropRect(corner)
    advanceUntilIdle()
    val afterCorner = CropMath.rectFromParams(vm.uiState.value.activeTool!!.params)
    assertEquals(corner, afterCorner)
    assertEquals(1.0, (afterCorner.width * 4000.0) / (afterCorner.height * 3000.0), 1e-9)

    // Locked edge resize keeps 1:1 and centers the perpendicular axis.
    val edge = CropMath.resizeRect(afterCorner, CropHandle.LEFT, -0.05, 0.0, lockedSquare, frameAspect)
    vm.updateCropRect(edge)
    advanceUntilIdle()
    val afterEdge = CropMath.rectFromParams(vm.uiState.value.activeTool!!.params)
    assertEquals(edge, afterEdge)
    assertEquals(1.0, (afterEdge.width * 4000.0) / (afterEdge.height * 3000.0), 1e-9)

    // Pan clamps against frame edges without changing size.
    vm.setCropAspect("free")
    advanceUntilIdle()
    vm.updateCropRect(CropRect(0.2, 0.3, 0.5, 0.5))
    advanceUntilIdle()
    vm.updateCropRect(CropMath.panRect(CropRect(0.2, 0.3, 0.5, 0.5), 0.9, 0.9))
    advanceUntilIdle()
    assertEquals(CropRect(0.7, 0.8, 1.0, 1.0), CropMath.rectFromParams(vm.uiState.value.activeTool!!.params))
    vm.updateCropRect(CropMath.panRect(CropRect(0.2, 0.3, 0.5, 0.5), -0.9, -0.9))
    advanceUntilIdle()
    assertEquals(CropRect(0.0, 0.0, 0.3, 0.2), CropMath.rectFromParams(vm.uiState.value.activeTool!!.params))

    // Out-of-bounds rects are clamped to [0,1] with minimum span.
    vm.updateCropRect(CropRect(-0.4, 0.9, 0.2, 1.6))
    advanceUntilIdle()
    val clamped = CropMath.rectFromParams(vm.uiState.value.activeTool!!.params)
    assertEquals(0.0, clamped.left, 0.0)
    assertEquals(1.0, clamped.bottom, 0.0)
    assertEquals(0.2, clamped.right, 1e-9)
    assertTrue(clamped.top >= 0.0 && clamped.top <= 1.0)

    // Swap Ratio toggles paired aspect labels and recomputes the locked rect.
    vm.setCropAspect("4:3")
    advanceUntilIdle()
    vm.setCropAspect("3:4")
    advanceUntilIdle()
    vm.swapCropRatio()
    advanceUntilIdle()
    var params = vm.uiState.value.activeTool!!.params
    assertEquals("4:3", params.str("aspect"))
    assertEquals(CropMath.rectForAspect(4000, 3000, 0, "4:3"), CropMath.rectFromParams(params))
    vm.swapCropRatio()
    advanceUntilIdle()
    params = vm.uiState.value.activeTool!!.params
    assertEquals("3:4", params.str("aspect"))
    assertEquals(CropMath.rectForAspect(4000, 3000, 0, "3:4"), CropMath.rectFromParams(params))

    // Free aspect swap exchanges physical width/height around the center.
    vm.setCropAspect("free")
    advanceUntilIdle()
    vm.updateCropRect(CropRect(0.2, 0.2, 0.5, 0.5))
    advanceUntilIdle()
    vm.swapCropRatio()
    advanceUntilIdle()
    val swapped = CropMath.rectFromParams(vm.uiState.value.activeTool!!.params)
    assertEquals(0.2375, swapped.left, 1e-9)
    assertEquals(0.15, swapped.top, 1e-9)
    assertEquals(0.4625, swapped.right, 1e-9)
    assertEquals(0.55, swapped.bottom, 1e-9)

    // Original aspect keeps its frame ratio when swapping.
    vm.setCropAspect("original")
    advanceUntilIdle()
    env.engine.requests.clear()
    vm.swapCropRatio()
    advanceUntilIdle()
    params = vm.uiState.value.activeTool!!.params
    assertEquals("original", params.str("aspect"))
    assertEquals(CropRect.FULL, CropMath.rectFromParams(params))
    assertTrue(env.engine.requests.isEmpty())
  }

  @Test
  fun crop_applyReopenAndExport_commitExactRectAndOutputDimensions() =
    runEditorTest(withExportRunner = true) { env ->
      val vm = env.vm
      val runner = env.exportRunner!!
      vm.loadSample(SamplePhotos.PORTRAIT)
      advanceUntilIdle()
      assertTrue(vm.openTool("crop"))
      advanceUntilIdle()

      vm.updateDraftParam("straighten", 5.0)
      vm.rotateCrop90()
      advanceUntilIdle()
      val editedRect = CropRect(0.2, 0.1, 0.8, 0.6)
      vm.updateCropRect(editedRect)
      vm.flipCrop(horizontal = true, vertical = true)
      advanceUntilIdle()

      val draft = vm.uiState.value.activeTool!!.params
      assertEquals(editedRect, CropMath.rectFromParams(draft))
      assertEquals(1.0, draft.num("rotate90"), 0.0)
      assertEquals(5.0, draft.num("straighten"), 0.0)
      assertTrue(draft.bool("flipH"))
      assertTrue(draft.bool("flipV"))

      assertTrue(vm.applyActiveTool())
      advanceUntilIdle()
      val state = vm.uiState.value
      assertNull(state.activeTool)
      val committed = state.layers.single()
      assertEquals("crop", committed.tool)
      assertEquals(editedRect, CropMath.rectFromParams(committed.params))
      assertEquals(1.0, committed.params.num("rotate90"), 0.0)
      assertEquals(5.0, committed.params.num("straighten"), 0.0)
      assertTrue(committed.params.bool("flipH"))
      assertTrue(committed.params.bool("flipV"))

      // IDLE preview requests the committed crop rect, not the draft override.
      val idleLayer = env.engine.requests.last().layers.single()
      assertEquals(editedRect, CropMath.rectFromParams(idleLayer.params))
      assertEquals(1.0, idleLayer.params.num("rotate90"), 0.0)
      assertEquals(5.0, idleLayer.params.num("straighten"), 0.0)

      // Output dimensions: 4000x3000 rotated to 3000x4000, spans 0.6 x 0.5.
      val expected = CropMath.cropOutputSize(4000, 3000, 1, editedRect)
      assertEquals(SizeI(1800, 2000), expected)
      assertEquals(expected, StackGeometry.computeOutputDimensions(4000, 3000, state.layers))

      // Full-resolution export uses the same committed stack and dimensions.
      vm.runExport(ExportAction.SAVE)
      advanceUntilIdle()
      val save = runner.saves.single()
      assertEquals("crop", save.layers.single().tool)
      assertEquals(editedRect, CropMath.rectFromParams(save.layers.single().params))
      assertEquals(
        expected,
        StackGeometry.computeOutputDimensions(save.photo.sourceWidth, save.photo.sourceHeight, save.layers),
      )
      assertEquals(ExportUiState.Success("Photo saved to your library."), vm.uiState.value.export)

      // Reopening the crop layer previews the uncropped frame again while
      // remembering the exact committed rect + transforms.
      env.engine.requests.clear()
      assertTrue(vm.reopenLayer(0))
      advanceUntilIdle()
      val reopened = vm.uiState.value.activeTool!!
      assertEquals("crop", reopened.tool)
      assertEquals(editedRect, CropMath.rectFromParams(reopened.params))
      val reopenedPreview = env.engine.requests.last().layers.single()
      assertTrue(reopenedPreview.params.bool("fullFrame"))
      assertEquals(editedRect, CropMath.rectFromParams(reopenedPreview.params))
      assertEquals(1.0, reopenedPreview.params.num("rotate90"), 0.0)
      assertTrue(reopenedPreview.params.bool("flipH"))
      // The committed layer itself never carries the preview-only flag.
      assertFalse(committed.params.bool("fullFrame"))

      // Cancel discards draft changes and restores the committed crop preview.
      vm.updateCropRect(CropRect(0.0, 0.0, 1.0, 1.0))
      advanceUntilIdle()
      vm.cancelActiveTool()
      advanceUntilIdle()
      val cancelledLayer = env.engine.requests.last().layers.single()
      assertEquals(editedRect, CropMath.rectFromParams(cancelledLayer.params))
      assertEquals(1, vm.uiState.value.layers.size)
    }

  @Test
  fun crop_secondCropAfterCommittedCrop_usesCurrentStackDimensions() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("crop"))
    advanceUntilIdle()
    vm.setCropAspect("3:4")
    advanceUntilIdle()
    assertTrue(vm.applyActiveTool())
    advanceUntilIdle()
    // First crop: 4000x3000 -> width 0.5625 -> 2250x3000.
    assertEquals(SizeI(2250, 3000), StackGeometry.computeOutputDimensions(4000, 3000, vm.uiState.value.layers))

    assertTrue(vm.openTool("crop"))
    advanceUntilIdle()
    assertEquals(SizeI(2250, 3000), vm.cropInputSize())
    vm.setCropAspect("1:1")
    advanceUntilIdle()
    val secondRect = CropMath.rectFromParams(vm.uiState.value.activeTool!!.params)
    assertEquals(CropMath.rectForAspect(2250, 3000, 0, "1:1"), secondRect)
    // The cropped frame is portrait (0.75), so a 1:1 square fills the width
    // (w = 1) and trims equal bands from the top and bottom (h = 0.75).
    assertEquals(CropRect(0.0, 0.125, 1.0, 0.875), secondRect)

    // A transform change re-renders the live preview stack: committed first
    // crop + full-frame draft (fullFrame flag) that keeps the second crop rect.
    vm.updateDraftParam("straighten", 2.0)
    advanceUntilIdle()
    val request = env.engine.requests.last()
    assertEquals(2, request.layers.size)
    assertEquals("crop", request.layers[0].tool)
    assertEquals(CropMath.rectForAspect(4000, 3000, 0, "3:4"), CropMath.rectFromParams(request.layers[0].params))
    assertTrue(request.layers[1].params.bool("fullFrame"))
    assertEquals(secondRect, CropMath.rectFromParams(request.layers[1].params))
    assertEquals(2.0, request.layers[1].params.num("straighten"), 0.0)
    assertFalse(request.layers[0].params.bool("fullFrame"))
  }

  // ------------------------------------------------------------------
  // P4.4: Curves presets
  // ------------------------------------------------------------------

  @Test
  fun curvesPresetScrub_rewritesSplineArrays() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("curves"))
    advanceUntilIdle()
    vm.beginActiveParamScrub()
    // 48px of a 280px full-range track at density 1 moves preset 0 -> 1.
    vm.scrubActiveParamBy(48f, 1f)
    advanceUntilIdle()
    val params = vm.uiState.value.activeTool!!.params
    assertEquals(1.0, params.num("preset"), 0.0)
    val rgbPoints = params["rgbPoints"] as? List<*>
    assertNotNull(rgbPoints)
    assertTrue(rgbPoints!!.isNotEmpty())
    vm.endActiveParamScrub()
  }

  @Test
  fun curvesPreset_appliesAllFourChannelArrays() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("curves"))
    advanceUntilIdle()

    vm.setCurvesPreset(4) // Warm Film
    advanceUntilIdle()
    assertEquals(4.0, vm.uiState.value.activeTool!!.params.num("preset"), 0.0)
    assertEquals("rgb", vm.uiState.value.curvesChannel)

    val rgbPoints = vm.uiState.value.activeTool!!.params["rgbPoints"] as? List<*>
    assertNotNull(rgbPoints)
    assertTrue(rgbPoints!!.isNotEmpty())

    // Channel tab switch
    vm.setCurvesChannel("r")
    advanceUntilIdle()
    assertEquals("r", vm.uiState.value.curvesChannel)

    // Move selected point
    vm.selectCurvesPoint(1)
    vm.moveCurvesPoint(x = 0.3, y = 0.7)
    advanceUntilIdle()
    val rPoints = vm.uiState.value.activeTool!!.params["rPoints"] as? List<*>
    val point1 = rPoints!![1] as? CurvePoint
    assertEquals(0.3, point1!!.x, 0.001)
    assertEquals(0.7, point1!!.y, 0.001)
  }

  @Test
  fun curvesPointEditing_clampsNeighbours_pinsEndpoints_addRemovePoint() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("curves"))
    advanceUntilIdle()

    // Add an internal point at (0.5, 0.5) on the default rgb identity curve.
    assertTrue(vm.addCurvesPoint(0.5, 0.5))
    advanceUntilIdle()
    assertEquals(1, vm.uiState.value.curvesSelectedPoint)
    var pts = CurvePresets.parseCurvePoints(vm.uiState.value.activeTool!!.params["rgbPoints"])!!
    assertEquals(3, pts.size)
    assertEquals(0.5, pts[1].x, 1e-9)
    assertEquals(0.5, pts[1].y, 1e-9)

    // Moving the internal point clamps x between its neighbours (0.02 gap).
    vm.moveCurvesPoint(x = -1.0, y = 0.8)
    advanceUntilIdle()
    pts = CurvePresets.parseCurvePoints(vm.uiState.value.activeTool!!.params["rgbPoints"])!!
    assertEquals(0.02, pts[1].x, 1e-9)
    assertEquals(0.8, pts[1].y, 1e-9)
    vm.moveCurvesPoint(x = 5.0, y = 0.1)
    advanceUntilIdle()
    pts = CurvePresets.parseCurvePoints(vm.uiState.value.activeTool!!.params["rgbPoints"])!!
    assertEquals(0.98, pts[1].x, 1e-9)
    assertEquals(0.1, pts[1].y, 1e-9)

    // Endpoints are pinned: selecting and "moving" them keeps x at 0 / 1.
    vm.selectCurvesPoint(0)
    vm.moveCurvesPoint(x = 0.7, y = 0.3)
    advanceUntilIdle()
    pts = CurvePresets.parseCurvePoints(vm.uiState.value.activeTool!!.params["rgbPoints"])!!
    assertEquals(0.0, pts[0].x, 1e-9)
    assertEquals(0.3, pts[0].y, 1e-9)
    vm.selectCurvesPoint(2)
    vm.moveCurvesPoint(x = 0.4, y = 0.9)
    advanceUntilIdle()
    pts = CurvePresets.parseCurvePoints(vm.uiState.value.activeTool!!.params["rgbPoints"])!!
    assertEquals(1.0, pts[2].x, 1e-9)
    assertEquals(0.9, pts[2].y, 1e-9)

    // Endpoints cannot be removed; the internal point can.
    vm.selectCurvesPoint(0)
    assertFalse(vm.removeSelectedCurvesPoint())
    vm.selectCurvesPoint(2)
    assertFalse(vm.removeSelectedCurvesPoint())
    vm.selectCurvesPoint(1)
    assertTrue(vm.removeSelectedCurvesPoint())
    advanceUntilIdle()
    pts = CurvePresets.parseCurvePoints(vm.uiState.value.activeTool!!.params["rgbPoints"])!!
    assertEquals(2, pts.size)
    assertEquals(-1, vm.uiState.value.curvesSelectedPoint)

    // Max 10 points per channel (web parity).
    repeat(8) { assertTrue(vm.addCurvesPoint(0.1 + it * 0.1, 0.5)) }
    advanceUntilIdle()
    assertFalse(vm.addCurvesPoint(0.55, 0.5))
  }

  @Test
  fun curvesParsing_acceptsJsonMapsAndTypedPoints() {
    val jsonMaps: List<Any?> = listOf(
      linkedMapOf<String, Any?>("x" to 0.0, "y" to 0.0),
      linkedMapOf<String, Any?>("x" to 1.2, "y" to -0.5), // clamped to 1.0 / 0.0
    )
    val fromMaps = CurvePresets.parseCurvePoints(jsonMaps)!!
    assertEquals(2, fromMaps.size)
    assertEquals(1.0, fromMaps[1].x, 1e-9)
    assertEquals(0.0, fromMaps[1].y, 1e-9)

    val typed = listOf(CurvePoint(0.25, 0.75), CurvePoint(1.0, 1.0))
    val fromTyped = CurvePresets.parseCurvePoints(typed)!!
    assertEquals(0.25, fromTyped[0].x, 1e-9)
    assertEquals(0.75, fromTyped[0].y, 1e-9)

    // Malformed entries are dropped, not fatal.
    assertEquals(1, CurvePresets.parseCurvePoints(listOf(mapOf("x" to 0.5), CurvePoint(0.0, 0.0)))!!.size)
  }

  // ------------------------------------------------------------------
  // P4.4: Double exposure second image + blend mode
  // ------------------------------------------------------------------

  @Test
  fun doubleExposure_secondImageAndBlendMode() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("doubleExposure"))
    advanceUntilIdle()

    vm.setSecondImageRef("content://media/external/images/123")
    advanceUntilIdle()
    assertEquals("content://media/external/images/123", vm.uiState.value.secondImageRef)
    assertEquals("content://media/external/images/123", vm.uiState.value.activeTool!!.params.str("secondImageDataUrl"))

    vm.setBlendMode("overlay")
    advanceUntilIdle()
    assertEquals("overlay", vm.uiState.value.activeTool!!.params.str("blendMode"))

    // Invalid blend mode is ignored
    vm.setBlendMode("not_a_mode")
    advanceUntilIdle()
    assertEquals("overlay", vm.uiState.value.activeTool!!.params.str("blendMode"))
  }

  // ------------------------------------------------------------------
  // P4.4: Lens blur / vignette focus ring
  // ------------------------------------------------------------------

  @Test
  fun focusRing_movesCenterClamped() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("lensBlur"))
    advanceUntilIdle()

    vm.moveFocusRing(dx = 0.3f, dy = -0.2f)
    advanceUntilIdle()
    assertEquals(0.8, vm.uiState.value.activeTool!!.params.num("centerX"), 0.001)
    assertEquals(0.3, vm.uiState.value.activeTool!!.params.num("centerY"), 0.001)

    // Clamped to 0.05..0.95
    vm.moveFocusRing(dx = 1.0f, dy = 1.0f)
    advanceUntilIdle()
    assertEquals(0.95, vm.uiState.value.activeTool!!.params.num("centerX"), 0.001)
    assertEquals(0.95, vm.uiState.value.activeTool!!.params.num("centerY"), 0.001)
  }

  // ------------------------------------------------------------------
  // P4.5: Stack copy / paste
  // ------------------------------------------------------------------

  @Test
  fun stackCopyPaste_roundTrip_preservesLayers() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()

    // Apply two tool layers to create a stack
    commitTwoLayers(vm)
    advanceUntilIdle()
    val originalLayers = vm.uiState.value.layers
    assertEquals(2, originalLayers.size)

    // Copy stack
    val json = vm.copyStack()
    assertTrue(json.contains("\"app\":\"colorcrop\""))
    assertTrue(json.contains("\"version\":1"))
    assertTrue(json.contains("\"tool\":\"tuneImage\""))
    assertTrue(json.contains("\"tool\":\"details\""))

    // Clear and paste
    vm.undo()
    vm.undo()
    advanceUntilIdle()
    assertTrue(vm.uiState.value.layers.isEmpty())

    assertTrue(vm.pasteStack(json))
    advanceUntilIdle()
    val restored = vm.uiState.value.layers
    assertEquals(2, restored.size)
    assertEquals(listOf("tuneImage", "details"), restored.map { it.tool })
    // IDs are regenerated on paste
    assertNotEquals(originalLayers.map { it.id }, restored.map { it.id })
  }

  @Test
  fun stackPaste_invalidJson_returnsFalse() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()

    assertFalse(vm.pasteStack("not json"))
    assertFalse(vm.pasteStack("{\"app\":\"wrong\",\"version\":1,\"layers\":[]}"))
    assertFalse(vm.pasteStack("{\"app\":\"colorcrop\",\"version\":99,\"layers\":[]}"))
    assertFalse(vm.pasteStack("{\"app\":\"colorcrop\",\"version\":1,\"layers\":[]}"))
    assertFalse(vm.pasteStack(""))
    assertFalse(vm.pasteStack("null"))

    // No layers were added
    assertTrue(vm.uiState.value.layers.isEmpty())
  }

  @Test
  fun stackCopyPaste_requiresPhoto() = runEditorTest { env ->
    val vm = env.vm
    // No photo loaded: copyStack returns serialized empty stack, pasteStack returns false
    val json = vm.copyStack()
    assertTrue(json.contains("\"app\":\"colorcrop\""))
    assertTrue(json.contains("\"version\":1"))
    assertFalse(vm.pasteStack("{\"app\":\"colorcrop\",\"version\":1,\"layers\":[]}"))
  }

  // ------------------------------------------------------------------
  // P4.5: Export format / quality state transitions
  // ------------------------------------------------------------------

  @Test
  fun exportFormatPng_hidesQualityChips() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()

    assertEquals(ExportFormat.Format.JPEG, vm.uiState.value.exportFormat)
    assertEquals(92, vm.uiState.value.exportQuality)

    // Switch to PNG - quality should be ignored (effective 100)
    vm.setExportFormat(ExportFormat.Format.PNG)
    advanceUntilIdle()
    assertEquals(ExportFormat.Format.PNG, vm.uiState.value.exportFormat)
    // PNG is lossless; effective quality is forced to 100
    assertEquals(100, ExportFormat.effectiveQuality(ExportFormat.Format.PNG, vm.uiState.value.exportQuality))

    // Switch back to JPEG
    vm.setExportFormat(ExportFormat.Format.JPEG)
    advanceUntilIdle()
    assertEquals(ExportFormat.Format.JPEG, vm.uiState.value.exportFormat)
  }

  @Test
  fun exportQuality_coercedToValidRange() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()

    vm.setExportQuality(100)
    advanceUntilIdle()
    assertEquals(100, vm.uiState.value.exportQuality)

    vm.setExportQuality(80)
    advanceUntilIdle()
    assertEquals(80, vm.uiState.value.exportQuality)

    // Effective quality for non-PNG formats coerces to [80, 100]
    assertEquals(80, ExportFormat.effectiveQuality(ExportFormat.Format.JPEG, 10))
    assertEquals(100, ExportFormat.effectiveQuality(ExportFormat.Format.JPEG, 200))
    assertEquals(92, ExportFormat.effectiveQuality(ExportFormat.Format.JPEG, 92))
  }

  // ------------------------------------------------------------------
  // Fix 2: selective point params, sampling, mask + loupe lifecycle
  // ------------------------------------------------------------------

  @Test
  fun selective_activePointParams_maskLoupeAndRadius_stayInSync() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("selective"))
    advanceUntilIdle()

    var draft = vm.uiState.value.activeTool!!
    assertTrue(draft.params.bool("addMode"))
    assertTrue(draft.params.selectivePoints().isEmpty())
    assertTrue(vm.uiState.value.selectiveAddMode)

    // Adding samples the source (mid-gray fallback when no bitmap), activates
    // the newest point, exits add mode and shows the point's values.
    vm.addSelectivePoint(0.2f, 0.4f)
    advanceUntilIdle()
    vm.addSelectivePoint(0.7f, 0.6f)
    advanceUntilIdle()
    draft = vm.uiState.value.activeTool!!
    var points = draft.params.selectivePoints()
    assertEquals(2, points.size)
    assertEquals(0.2, points[0].x, 1e-4)
    assertEquals(0.4, points[0].y, 1e-4)
    assertEquals(0.7, points[1].x, 1e-4)
    assertEquals(0.6, points[1].y, 1e-4)
    assertEquals(0.5, points[0].sampleR, 1e-6)
    assertEquals(0.5, points[0].sampleG, 1e-6)
    assertEquals(0.5, points[0].sampleB, 1e-6)
    assertEquals(0.28, points[0].radius, 1e-9)
    assertEquals(1, draft.params.intOr("activePoint"))
    assertFalse(vm.uiState.value.selectiveAddMode)
    assertFalse(draft.params.bool("addMode"))
    assertEquals(1.0, draft.params.num("activePoint"), 0.0)

    // Per-point dial edits touch only the active point and mirror top-level.
    vm.updateDraftParam("brightness", 25.0)
    vm.updateDraftParam("contrast", -15.0)
    vm.updateDraftParam("structure", 5.0)
    vm.updateDraftParam("saturation", 10.0)
    vm.updateDraftParam("temperature", 9.0)
    vm.updateDraftParam("tint", -7.0)
    vm.updateDraftParam("radius", 46.0)
    draft = vm.uiState.value.activeTool!!
    points = draft.params.selectivePoints()
    assertEquals(25.0, points[1].brightness, 0.0)
    assertEquals(-15.0, points[1].contrast, 0.0)
    assertEquals(5.0, points[1].structure, 0.0)
    assertEquals(10.0, points[1].saturation, 0.0)
    assertEquals(9.0, points[1].temperature, 0.0)
    assertEquals(-7.0, points[1].tint, 0.0)
    assertEquals(0.46, points[1].radius, 1e-9)
    assertEquals(0.0, points[0].brightness, 0.0)
    assertEquals(0.0, points[0].contrast, 0.0)
    assertEquals(0.0, points[0].temperature, 0.0)
    assertEquals(0.0, points[0].tint, 0.0)
    assertEquals(46.0, draft.params.num("radius"), 0.0)
    assertEquals(9.0, draft.params.num("temperature"), 0.0)
    assertEquals(-7.0, draft.params.num("tint"), 0.0)

    val spec = vm.catalog.requireTool("selective")
    val brightnessSpec = spec.params.first { it.id == "brightness" }
    val temperatureSpec = spec.params.first { it.id == "temperature" }
    val tintSpec = spec.params.first { it.id == "tint" }
    val radiusSpec = spec.params.first { it.id == "radius" }
    assertEquals(25.0, vm.activeParamValue(brightnessSpec), 0.0)
    assertEquals(9.0, vm.activeParamValue(temperatureSpec), 0.0)
    assertEquals(-7.0, vm.activeParamValue(tintSpec), 0.0)
    assertEquals(46.0, vm.activeParamValue(radiusSpec), 1e-6)

    // showMask is mirrored into the draft params the shader binder reads.
    vm.setSelectiveMaskVisible(true)
    assertTrue(vm.uiState.value.showSelectiveMask)
    assertTrue(vm.uiState.value.activeTool!!.params.bool("showMask"))
    vm.toggleSelectiveMask()
    advanceUntilIdle()
    assertFalse(vm.uiState.value.showSelectiveMask)
    assertFalse(vm.uiState.value.activeTool!!.params.bool("showMask"))

    // Dragging point 0 switches the active point, loupe and mask on; its dial
    // values now reflect point 0 (0), not the previously active point (25).
    vm.beginSelectivePointDrag(0)
    var state = vm.uiState.value
    assertEquals(0, state.activeTool!!.params.intOr("activePoint"))
    assertTrue(state.showSelectiveMask)
    assertTrue(state.activeTool!!.params.bool("showMask"))
    assertEquals(0.2f, state.loupePosition!!.first, 1e-4f)
    assertEquals(0.4f, state.loupePosition!!.second, 1e-4f)
    assertEquals(0.0, state.activeTool!!.params.num("brightness"), 0.0)
    assertEquals(0.0, vm.activeParamValue(brightnessSpec), 0.0)

    // Moving clamps to the fitted image rect and resamples/writes the point.
    vm.moveActiveSelectivePointTo(0.5f, 0.25f)
    vm.moveActiveSelectivePointTo(1.5f, -0.5f)
    state = vm.uiState.value
    points = state.activeTool!!.params.selectivePoints()
    assertEquals(0.98, points[0].x, 1e-6)
    assertEquals(0.02, points[0].y, 1e-6)
    assertEquals(0.98f, state.loupePosition!!.first, 1e-4f)
    assertEquals(0.02f, state.loupePosition!!.second, 1e-4f)
    assertTrue(state.showSelectiveMask)

    // Radius handle writes clamp to 5..80 raw and stay normalized on the point.
    vm.setActiveSelectiveRadius(64.0)
    advanceUntilIdle()
    state = vm.uiState.value
    assertEquals(0.64, state.activeTool!!.params.selectivePoints()[0].radius, 1e-9)
    assertEquals(64.0, state.activeTool!!.params.num("radius"), 1e-9)
    assertTrue(state.showSelectiveMask)
    vm.setActiveSelectiveRadius(500.0)
    assertEquals(0.8, vm.uiState.value.activeTool!!.params.selectivePoints()[0].radius, 1e-9)
    vm.setActiveSelectiveRadius(1.0)
    assertEquals(0.05, vm.uiState.value.activeTool!!.params.selectivePoints()[0].radius, 1e-9)

    // Finger lift clears the loupe, mask and showMask flag.
    vm.endSelectiveDrag()
    advanceUntilIdle()
    state = vm.uiState.value
    assertNull(state.loupePosition)
    assertFalse(state.showSelectiveMask)
    assertFalse(state.activeTool!!.params.bool("showMask"))

    // Dragging by id moves relative, selects that point and shows the mask.
    vm.moveSelectivePoint(points[1].id, dx = 0.05f, dy = -0.05f)
    advanceUntilIdle()
    state = vm.uiState.value
    val moved1 = state.activeTool!!.params.selectivePoints()[1]
    assertEquals(0.75, moved1.x, 1e-6)
    assertEquals(0.55, moved1.y, 1e-6)
    assertEquals(1, state.activeTool!!.params.intOr("activePoint"))
    assertTrue(state.showSelectiveMask)
    vm.endSelectiveDrag()

    // Deleting the active point moves activePoint and clears lugging state.
    vm.beginSelectivePointDrag(1)
    vm.deleteSelectivePoint(1)
    advanceUntilIdle()
    state = vm.uiState.value
    assertEquals(1, state.activeTool!!.params.selectivePoints().size)
    assertEquals(0, state.activeTool!!.params.intOr("activePoint"))
    assertNull(state.loupePosition)
    assertFalse(state.showSelectiveMask)
    assertFalse(state.activeTool!!.params.bool("showMask"))

    // Add-mode toggle mirrors into the draft params.
    vm.setSelectiveAddMode(true)
    advanceUntilIdle()
    assertTrue(vm.uiState.value.selectiveAddMode)
    assertTrue(vm.uiState.value.activeTool!!.params.bool("addMode"))
    vm.setSelectiveAddMode(false)
    assertFalse(vm.uiState.value.selectiveAddMode)
    assertFalse(vm.uiState.value.activeTool!!.params.bool("addMode"))

    // Reset restores defaults and clears transient mask/loupe/menu/add-mode state.
    vm.beginSelectivePointDrag(0)
    vm.setSelectiveAddMode(true)
    vm.openParamMenu()
    vm.resetActiveTool()
    advanceUntilIdle()
    state = vm.uiState.value
    assertTrue(state.activeTool!!.params.selectivePoints().isEmpty())
    assertTrue(state.selectiveAddMode)
    assertFalse(state.showSelectiveMask)
    assertTrue(state.showSelectivePoints)
    assertNull(state.loupePosition)
    assertFalse(state.showParamMenu)
  }

  @Test
  fun selective_sixPointParams_autoAddAndEightPointCap() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("selective"))
    advanceUntilIdle()

    // Spec exposes the six per-point params plus radius, in badge order.
    val spec = vm.catalog.requireTool("selective")
    assertEquals(
      listOf("brightness", "contrast", "structure", "saturation", "temperature", "tint", "radius"),
      spec.params.map { it.id },
    )
    assertTrue(
      spec.params.filter { it.id != "radius" }.all { it.min == -100.0 && it.max == 100.0 && it.default == 0.0 },
    )
    val radiusSpec = spec.params.first { it.id == "radius" }
    assertEquals(5.0, radiusSpec.min, 0.0)
    assertEquals(80.0, radiusSpec.max, 0.0)
    assertEquals(28.0, radiusSpec.default, 0.0)

    // The vertical menu exposes only the six adjustments, not radius.
    assertEquals(listOf(0, 1, 2, 3, 4, 5), vm.paramMenuIndices("selective"))
    assertEquals(
      vm.catalog.requireTool("tuneImage").params.indices.toList(),
      vm.paramMenuIndices("tuneImage"),
    )

    // First tap auto-adds Point 1 and exits add mode.
    assertTrue(vm.uiState.value.selectiveAddMode)
    vm.addSelectivePoint(0.2f, 0.3f)
    advanceUntilIdle()
    assertFalse(vm.uiState.value.selectiveAddMode)
    assertFalse(vm.uiState.value.activeTool!!.params.bool("addMode"))
    assertEquals(1, vm.uiState.value.activeTool!!.params.selectivePoints().size)

    // Adding seven more reaches the cap of 8; the ninth is ignored.
    for (i in 2..9) {
      vm.addSelectivePoint(0.1f * i, 0.1f * i)
    }
    advanceUntilIdle()
    assertEquals(8, vm.uiState.value.activeTool!!.params.selectivePoints().size)

    // Each point owns six adjustments + radius independently.
    vm.beginSelectivePointDrag(0)
    vm.updateDraftParam("brightness", 11.0)
    vm.updateDraftParam("contrast", 22.0)
    vm.updateDraftParam("structure", 33.0)
    vm.updateDraftParam("saturation", 44.0)
    vm.updateDraftParam("temperature", 55.0)
    vm.updateDraftParam("tint", 66.0)
    vm.setActiveSelectiveRadius(64.0)
    advanceUntilIdle()
    var points = vm.uiState.value.activeTool!!.params.selectivePoints()
    assertEquals(11.0, points[0].brightness, 0.0)
    assertEquals(22.0, points[0].contrast, 0.0)
    assertEquals(33.0, points[0].structure, 0.0)
    assertEquals(44.0, points[0].saturation, 0.0)
    assertEquals(55.0, points[0].temperature, 0.0)
    assertEquals(66.0, points[0].tint, 0.0)
    assertEquals(0.64, points[0].radius, 1e-9)
    assertEquals(0.0, points[7].brightness, 0.0)
    assertEquals(0.0, points[7].temperature, 0.0)
    assertEquals(0.0, points[7].tint, 0.0)
    assertEquals(0.28, points[7].radius, 1e-9)

    // Cycling the active param wraps across the six menu params, never radius.
    vm.selectActiveParam(0)
    vm.cycleActiveParam(-1)
    advanceUntilIdle()
    assertEquals(5, vm.uiState.value.activeParamIndex)
    vm.cycleActiveParam(1)
    advanceUntilIdle()
    assertEquals(0, vm.uiState.value.activeParamIndex)
  }

  @Test
  fun selectivePinchRadius_clampsShowsMask_andQuickResetAndVisibility() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("selective"))
    advanceUntilIdle()
    vm.addSelectivePoint(0.25f, 0.25f)
    vm.addSelectivePoint(0.75f, 0.75f)
    advanceUntilIdle()

    // Pinch scales from the captured start raw radius and clamps to 5..80.
    vm.beginSelectivePointDrag(1)
    vm.pinchActiveSelectiveRadius(startRaw = 28.0, startDistPx = 100f, distPx = 200f)
    advanceUntilIdle()
    var state = vm.uiState.value
    var points = state.activeTool!!.params.selectivePoints()
    assertEquals(0.56, points[1].radius, 1e-9)
    assertEquals(56.0, state.activeTool!!.params.num("radius"), 1e-6)
    assertTrue(state.showSelectiveMask)
    assertTrue(state.activeTool!!.params.bool("showMask"))

    vm.pinchActiveSelectiveRadius(28.0, 100f, 5000f)
    assertEquals(0.8, vm.uiState.value.activeTool!!.params.selectivePoints()[1].radius, 1e-9)
    vm.pinchActiveSelectiveRadius(28.0, 100f, 1f)
    assertEquals(0.05, vm.uiState.value.activeTool!!.params.selectivePoints()[1].radius, 1e-9)

    // Release hides the auto-shown mask and loupe.
    vm.endSelectiveDrag()
    advanceUntilIdle()
    state = vm.uiState.value
    assertFalse(state.showSelectiveMask)
    assertFalse(state.activeTool!!.params.bool("showMask"))
    assertNull(state.loupePosition)

    // Edit point 1, then quick-reset only that point to defaults.
    vm.beginSelectivePointDrag(1)
    vm.updateDraftParam("brightness", 40.0)
    vm.updateDraftParam("contrast", -30.0)
    vm.updateDraftParam("structure", 20.0)
    vm.updateDraftParam("saturation", -10.0)
    vm.updateDraftParam("temperature", 15.0)
    vm.updateDraftParam("tint", -25.0)
    vm.setActiveSelectiveRadius(70.0)
    advanceUntilIdle()
    vm.resetSelectivePoint(1)
    advanceUntilIdle()
    state = vm.uiState.value
    points = state.activeTool!!.params.selectivePoints()
    assertEquals(0.25, points[0].x, 1e-6)
    assertEquals(0.28, points[1].radius, 1e-9)
    assertEquals(0.0, points[1].brightness, 0.0)
    assertEquals(0.0, points[1].contrast, 0.0)
    assertEquals(0.0, points[1].structure, 0.0)
    assertEquals(0.0, points[1].saturation, 0.0)
    assertEquals(0.0, points[1].temperature, 0.0)
    assertEquals(0.0, points[1].tint, 0.0)
    assertEquals(0.0, state.activeTool!!.params.num("brightness"), 0.0)
    assertEquals(0.0, state.activeTool!!.params.num("temperature"), 0.0)
    assertEquals(0.0, state.activeTool!!.params.num("tint"), 0.0)
    assertEquals(28.0, state.activeTool!!.params.num("radius"), 1e-6)
    assertFalse(state.showSelectiveMask)
    assertNull(state.loupePosition)

    // Resetting an absent index is a safe no-op.
    vm.resetSelectivePoint(99)

    // Hide/show points toggle is independent of the mask toggle.
    assertTrue(vm.uiState.value.showSelectivePoints)
    vm.toggleSelectivePoints()
    advanceUntilIdle()
    assertFalse(vm.uiState.value.showSelectivePoints)
    vm.toggleSelectivePoints()
    advanceUntilIdle()
    assertTrue(vm.uiState.value.showSelectivePoints)
    vm.setSelectivePointsVisible(false)
    assertFalse(vm.uiState.value.showSelectivePoints)
    vm.toggleSelectiveMask()
    advanceUntilIdle()
    assertTrue(vm.uiState.value.showSelectiveMask)
    assertFalse(vm.uiState.value.showSelectivePoints)
    vm.toggleSelectiveMask()
    advanceUntilIdle()
    assertFalse(vm.uiState.value.showSelectiveMask)

    // Deleting every point resets the top-level mirrors, including temp/tint.
    vm.beginSelectivePointDrag(0)
    vm.updateDraftParam("temperature", 33.0)
    vm.updateDraftParam("tint", -44.0)
    vm.deleteSelectivePoint(0)
    vm.deleteSelectivePoint(0)
    advanceUntilIdle()
    state = vm.uiState.value
    assertTrue(state.activeTool!!.params.selectivePoints().isEmpty())
    assertEquals(0.0, state.activeTool!!.params.num("temperature"), 0.0)
    assertEquals(0.0, state.activeTool!!.params.num("tint"), 0.0)
    assertEquals(28.0, state.activeTool!!.params.num("radius"), 1e-6)
    assertFalse(state.showSelectiveMask)
  }

  @Test
  fun selectiveDialScrub_editsOnlyTheActivePointFromItsOwnStart() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("selective"))
    advanceUntilIdle()
    vm.addSelectivePoint(0.3f, 0.3f)
    vm.addSelectivePoint(0.6f, 0.6f)
    advanceUntilIdle()

    val spec = vm.catalog.requireTool("selective")
    val brightnessIndex = spec.params.indexOfFirst { it.id == "brightness" }
    vm.selectActiveParam(brightnessIndex)
    vm.beginActiveParamScrub()
    vm.scrubActiveParamBy(dxPx = 70f, density = 1f) // +25% of 200 = +50
    vm.endActiveParamScrub()
    advanceUntilIdle()

    var points = vm.uiState.value.activeTool!!.params.selectivePoints()
    assertEquals(0.0, points[0].brightness, 0.0)
    assertEquals(50.0, points[1].brightness, 0.0)
    assertEquals(50.0, vm.uiState.value.activeTool!!.params.num("brightness"), 0.0)

    // Switching to point 0 starts its scrub from its own value (0), not 50.
    vm.beginSelectivePointDrag(0)
    vm.beginActiveParamScrub()
    vm.scrubActiveParamBy(dxPx = 14f, density = 1f) // +10
    vm.endActiveParamScrub()
    advanceUntilIdle()
    points = vm.uiState.value.activeTool!!.params.selectivePoints()
    assertEquals(10.0, points[0].brightness, 0.0)
    assertEquals(50.0, points[1].brightness, 0.0)
  }

  // ------------------------------------------------------------------
  // Fix 3: lens-blur center / radius / angle / pinch helpers
  // ------------------------------------------------------------------

  @Test
  fun lensBlur_radiusAngleCenterAndPinch_stayWithinRange() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("lensBlur"))
    advanceUntilIdle()

    var draft = vm.uiState.value.activeTool!!
    assertEquals("radial", draft.params.str("mode", "radial"))
    assertEquals(28.0, draft.params.num("radius"), 0.0)

    vm.moveFocusRingTo(0.7f, 0.2f)
    advanceUntilIdle()
    assertEquals(0.7, vm.uiState.value.activeTool!!.params.num("centerX"), 1e-6)
    assertEquals(0.2, vm.uiState.value.activeTool!!.params.num("centerY"), 1e-6)
    vm.moveFocusRingTo(2f, -1f)
    assertEquals(0.95, vm.uiState.value.activeTool!!.params.num("centerX"), 1e-6)
    assertEquals(0.05, vm.uiState.value.activeTool!!.params.num("centerY"), 1e-6)

    // Radius clamps to the spec range 5..80 (raw percent, normalized by binder).
    vm.setLensBlurRadius(60.0)
    assertEquals(60.0, vm.uiState.value.activeTool!!.params.num("radius"), 0.0)
    vm.setLensBlurRadius(200.0)
    assertEquals(80.0, vm.uiState.value.activeTool!!.params.num("radius"), 0.0)
    vm.setLensBlurRadius(1.0)
    assertEquals(5.0, vm.uiState.value.activeTool!!.params.num("radius"), 0.0)

    // Angle clamps to -90..90 degrees.
    vm.setLensBlurAngle(45.0)
    assertEquals(45.0, vm.uiState.value.activeTool!!.params.num("angle"), 0.0)
    vm.setLensBlurAngle(150.0)
    assertEquals(90.0, vm.uiState.value.activeTool!!.params.num("angle"), 0.0)
    vm.setLensBlurAngle(-150.0)
    assertEquals(-90.0, vm.uiState.value.activeTool!!.params.num("angle"), 0.0)

    // Radial pinch scales radius only and never touches angle.
    vm.setLensBlurRadius(30.0)
    vm.setLensBlurAngle(20.0)
    vm.pinchLensBlur(
      startRadiusRaw = 30.0,
      startDistPx = 100f,
      distPx = 200f,
      linear = false,
      startAngleDeg = 20.0,
      angleDeltaDeg = 30f,
    )
    draft = vm.uiState.value.activeTool!!
    assertEquals(60.0, draft.params.num("radius"), 1e-6)
    assertEquals(20.0, draft.params.num("angle"), 1e-6)

    // Mode switching is exposed in the UI strip: linear uses a narrower
    // radius/transition default, radial restores the wider defaults; invalid
    // values and re-selecting the current mode are no-ops.
    vm.setLensBlurMode("linear")
    draft = vm.uiState.value.activeTool!!
    assertEquals("linear", draft.params.str("mode", "radial"))
    assertEquals(16.0, draft.params.num("radius"), 0.0)
    assertEquals(28.0, draft.params.num("transition"), 0.0)
    vm.setLensBlurMode("linear")
    assertEquals(16.0, vm.uiState.value.activeTool!!.params.num("radius"), 0.0)
    vm.setLensBlurMode("bogus")
    assertEquals("linear", vm.uiState.value.activeTool!!.params.str("mode", "radial"))
    vm.setLensBlurMode("radial")
    draft = vm.uiState.value.activeTool!!
    assertEquals("radial", draft.params.str("mode", "radial"))
    assertEquals(26.0, draft.params.num("radius"), 0.0)
    assertEquals(40.0, draft.params.num("transition"), 0.0)

    // Linear pinch scales radius and rotates the band angle (rounded, clamped).
    vm.setLensBlurMode("linear")
    vm.pinchLensBlur(
      startRadiusRaw = 30.0,
      startDistPx = 100f,
      distPx = 160f,
      linear = true,
      startAngleDeg = 10.0,
      angleDeltaDeg = 30.2f,
    )
    draft = vm.uiState.value.activeTool!!
    assertEquals("linear", draft.params.str("mode", "radial"))
    assertEquals(48.0, draft.params.num("radius"), 1e-6)
    assertEquals(40.0, draft.params.num("angle"), 1e-6)

    vm.pinchLensBlur(
      startRadiusRaw = 70.0,
      startDistPx = 100f,
      distPx = 400f,
      linear = true,
      startAngleDeg = 80.0,
      angleDeltaDeg = 45f,
    )
    draft = vm.uiState.value.activeTool!!
    assertEquals(80.0, draft.params.num("radius"), 1e-6)
    assertEquals(90.0, draft.params.num("angle"), 1e-6)

    // Degenerate pinch start distance keeps the starting radius clamped.
    vm.pinchLensBlur(28.0, 0f, 100f, linear = false, startAngleDeg = 0.0, angleDeltaDeg = 0f)
    assertEquals(28.0, vm.uiState.value.activeTool!!.params.num("radius"), 1e-6)

    // Linear Angle is hidden in radial mode (no dead slider) and switching back
    // from Linear Angle in linear mode resets activeParamIndex to 0.
    val angleIndex = vm.catalog.tool("lensBlur")!!.params.indexOfFirst { it.id == "angle" }
    assertTrue(angleIndex >= 0)
    assertTrue(angleIndex in vm.paramMenuIndices("lensBlur"))
    vm.selectActiveParam(angleIndex)
    assertEquals(angleIndex, vm.uiState.value.activeParamIndex)
    vm.setLensBlurMode("radial")
    assertFalse(angleIndex in vm.paramMenuIndices("lensBlur"))
    assertEquals(0, vm.uiState.value.activeParamIndex)
  }

  @Test
  fun whiteBalance_autoWbAndNeutralPick_updateDraftAndDisarmEyedropper() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("whiteBalance"))
    advanceUntilIdle()

    // Eyedropper arms only while whiteBalance is active and reset disarms it.
    vm.toggleWhiteBalancePickMode()
    assertTrue(vm.uiState.value.eyedropperActive)
    vm.toggleWhiteBalancePickMode()
    assertFalse(vm.uiState.value.eyedropperActive)
    vm.toggleWhiteBalancePickMode()
    vm.resetActiveTool()
    assertFalse(vm.uiState.value.eyedropperActive)

    // Pixel-based Auto WB on a blue-cast frame yields a positive temperature.
    assertTrue(vm.applyAutoWhiteBalanceFromPixels(IntArray(64) { 0xFF6A8CC8.toInt() }))
    val auto = vm.uiState.value.activeTool!!.params
    assertTrue("blue-cast auto WB should warm, got ${auto.num("temperature")}", auto.num("temperature") > 0)

    // Neutral eyedropper on a warm pixel yields a negative temperature and disarms.
    vm.toggleWhiteBalancePickMode()
    assertTrue(vm.uiState.value.eyedropperActive)
    assertTrue(vm.applyWhiteBalanceSample(0.70, 0.50, 0.30))
    val picked = vm.uiState.value.activeTool!!.params
    assertTrue("warm pick should cool, got ${picked.num("temperature")}", picked.num("temperature") < 0)
    assertEquals(0.0, picked.num("tint"), 0.0)
    assertFalse(vm.uiState.value.eyedropperActive)

    // Both actions are ignored once the tool is applied.
    vm.applyActiveTool()
    advanceUntilIdle()
    assertFalse(vm.applyWhiteBalanceSample(0.70, 0.50, 0.30))
    assertFalse(vm.applyAutoWhiteBalanceFromPixels(IntArray(8) { 0xFF6A8CC8.toInt() }))
  }

  @Test
  fun grainyFilm_styleSelection_clampsAndUpdatesStyle() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("grainyFilm"))
    advanceUntilIdle()
    assertEquals(0, vm.uiState.value.activeTool!!.params.intOr("style"))

    vm.setGrainyFilmStyle(7)
    assertEquals(7.0, vm.uiState.value.activeTool!!.params.num("style"), 0.0)
    vm.setGrainyFilmStyle(99)
    assertEquals(7.0, vm.uiState.value.activeTool!!.params.num("style"), 0.0)
    vm.setGrainyFilmStyle(-5)
    assertEquals(0.0, vm.uiState.value.activeTool!!.params.num("style"), 0.0)
    // Style selection is ignored while a different tool is active.
    vm.openTool("tuneImage")
    advanceUntilIdle()
    vm.setGrainyFilmStyle(3)
    assertEquals(0.0, vm.uiState.value.activeTool!!.params.num("style"), 0.0)
  }

  @Test
  fun colorGradeZoneValues_andBlackAndWhiteFilter_updateDraft() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("colorGrade"))
    advanceUntilIdle()
    vm.setColorGradeZone("midtones")
    vm.setColorGradeZoneValue("hue", 120.0)
    vm.setColorGradeZoneValue("sat", 150.0)
    vm.setColorGradeZoneValue("lum", -140.0)
    val p = vm.uiState.value.activeTool!!.params
    assertEquals(120.0, p.num("midtonesHue"), 0.0)
    assertEquals(100.0, p.num("midtonesSat"), 0.0)
    assertEquals(-100.0, p.num("midtonesLum"), 0.0)
    assertEquals(120.0, vm.colorGradeZoneValue("hue"), 0.0)
    // Hue wraps around 360.
    vm.setColorGradeZoneValue("hue", 400.0)
    assertEquals(40.0, vm.uiState.value.activeTool!!.params.num("midtonesHue"), 0.0)
    vm.applyActiveTool()
    advanceUntilIdle()

    assertTrue(vm.openTool("blackAndWhite"))
    advanceUntilIdle()
    assertEquals("neutral", vm.uiState.value.activeTool!!.params.str("filter"))
    vm.updateDraftParams(linkedMapOf("filter" to "red"))
    advanceUntilIdle()
    assertEquals("red", vm.uiState.value.activeTool!!.params.str("filter"))
  }

  @Test
  fun headPoseFacePose_textFramesAndDoubleExposureControls_updateDraft() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("headPose"))
    advanceUntilIdle()
    val hp = vm.uiState.value.activeTool!!.params
    val face = FacePose.fromJson(hp["facePose"])
    assertNotNull(face)
    assertTrue(face!!.rx > 0.0 && face.ry > 0.0)
    vm.applyActiveTool()
    advanceUntilIdle()

    assertTrue(vm.openTool("frames"))
    advanceUntilIdle()
    vm.updateDraftParams(linkedMapOf("color" to "#000000"))
    vm.updateDraftParams(linkedMapOf("style" to 5))
    advanceUntilIdle()
    val fp = vm.uiState.value.activeTool!!.params
    assertEquals("#000000", fp.str("color"))
    assertEquals(5, fp.intOr("style"))
    vm.applyActiveTool()
    advanceUntilIdle()

    assertTrue(vm.openTool("text"))
    advanceUntilIdle()
    vm.setTextParam("text", "Hello")
    vm.setTextParam("color", "#ff3b30")
    vm.setTextParam("scale", 150.0)
    advanceUntilIdle()
    val tp = vm.uiState.value.activeTool!!.params
    assertEquals("Hello", tp.str("text"))
    assertEquals("#ff3b30", tp.str("color"))
    assertEquals(150.0, tp.num("scale"), 0.0)
    vm.setTextPosition(0.3f, 0.4f)
    advanceUntilIdle()
    assertEquals(0.3, vm.uiState.value.activeTool!!.params.num("x"), 1e-4)
    assertEquals(0.4, vm.uiState.value.activeTool!!.params.num("y"), 1e-4)
    vm.applyActiveTool()
    advanceUntilIdle()

    assertTrue(vm.openTool("doubleExposure"))
    advanceUntilIdle()
    vm.setSecondImageRef("/samples/landscape.jpg")
    advanceUntilIdle()
    vm.moveDoubleExposureSecond(0.25f, -0.1f, 0f, 0f)
    advanceUntilIdle()
    assertEquals(0.25, vm.uiState.value.activeTool!!.params.num("tx"), 1e-4)
    assertEquals(-0.1, vm.uiState.value.activeTool!!.params.num("ty"), 1e-4)
    vm.moveDoubleExposureSecond(5f, 0f, 0.9f, 0f)
    assertEquals(1.0, vm.uiState.value.activeTool!!.params.num("tx"), 1e-4)
  }

  @Test
  fun portraitStyle_andPerspectiveCorners_updateDraftParams() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("portrait"))
    advanceUntilIdle()
    vm.setPortraitPreset(3)
    advanceUntilIdle()
    val pp = vm.uiState.value.activeTool!!.params
    assertEquals(3, pp.intOr("preset"))
    assertEquals(55.0, pp.num("faceSpotlight"), 0.0)
    assertEquals(50.0, pp.num("skinSmoothing"), 0.0)
    assertEquals(45.0, pp.num("eyeClarity"), 0.0)
    vm.setPortraitPreset(99)
    assertEquals(3, vm.uiState.value.activeTool!!.params.intOr("preset"))
    vm.applyActiveTool()
    advanceUntilIdle()

    assertTrue(vm.openTool("perspective"))
    advanceUntilIdle()
    assertEquals("tilt", vm.uiState.value.activeTool!!.params.str("mode"))
    vm.movePerspectiveCorner(2, 0.8, 0.9)
    advanceUntilIdle()
    val persp = vm.uiState.value.activeTool!!.params
    assertEquals("free", persp.str("mode"))
    val corners = Homography.paramsFrom(persp).corners
    assertEquals(0.8, corners[2].x, 1e-6)
    assertEquals(0.9, corners[2].y, 1e-6)
    assertEquals(Point2D(0.0, 0.0), corners[0])
    // Out-of-range input clamps inside the frame.
    vm.movePerspectiveCorner(2, 5.0, -3.0)
    val clamped = Homography.paramsFrom(vm.uiState.value.activeTool!!.params).corners
    assertEquals(0.98, clamped[2].x, 1e-6)
    assertEquals(0.02, clamped[2].y, 1e-6)
    // Ignored once the tool is applied.
    vm.applyActiveTool()
    advanceUntilIdle()
    vm.movePerspectiveCorner(2, 0.5, 0.5)
    assertEquals(0.98, Homography.paramsFrom(vm.uiState.value.layers.last().params).corners[2].x, 1e-6)
  }

  // ------------------------------------------------------------------
  // Fix 5: floating param menu open/select/close from vertical drag
  // ------------------------------------------------------------------

  @Test
  fun paramMenu_verticalHelpers_openSelectClampClose() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("tuneImage"))
    advanceUntilIdle()

    val count = vm.catalog.requireTool("tuneImage").params.size
    assertTrue(count >= 2)
    assertFalse(vm.uiState.value.showParamMenu)

    vm.openParamMenu()
    assertTrue(vm.uiState.value.showParamMenu)
    vm.closeParamMenu()
    assertFalse(vm.uiState.value.showParamMenu)

    vm.toggleParamMenu()
    assertTrue(vm.uiState.value.showParamMenu)
    vm.toggleParamMenu()
    assertFalse(vm.uiState.value.showParamMenu)

    // open/close are idempotent and selectActiveParam clamps within the list.
    vm.openParamMenu()
    vm.openParamMenu()
    assertTrue(vm.uiState.value.showParamMenu)
    vm.selectActiveParam(1)
    assertEquals(1, vm.uiState.value.activeParamIndex)
    // Selection alone leaves the menu visible for the finger-lift commit.
    assertTrue(vm.uiState.value.showParamMenu)
    vm.selectActiveParam(999)
    assertEquals(count - 1, vm.uiState.value.activeParamIndex)
    vm.selectActiveParam(-5)
    assertEquals(0, vm.uiState.value.activeParamIndex)

    // closeParamMenu dismisses; opening clears on tool cancel/apply.
    vm.closeParamMenu()
    vm.closeParamMenu()
    assertFalse(vm.uiState.value.showParamMenu)
    vm.openParamMenu()
    vm.cancelActiveTool()
    assertFalse(vm.uiState.value.showParamMenu)
  }

  @Test
  fun videoToolCancel_restoresLayerAndKeyframes_closeVideoClearsSession() =
    runEditorTest(videoMediaLoader = FakeVideoLoader()) { env ->
      val vm = env.vm
      vm.applyLoadedVideo(FakeVideoLoader().load("content://v/1"))
      advanceUntilIdle()
      var state = vm.uiState.value
      assertNotNull(state.video)
      assertEquals("clip.mp4", state.video!!.video!!.displayName)
      assertNull(state.photo)
      assertEquals(1920, state.video!!.video!!.displayHeight)

      // First open creates the reusable video layer; Apply closes the draft
      // while keeping the layer and its keyframe track.
      assertTrue(vm.openTool("vignette"))
      val layerId = vm.uiState.value.video!!.layers.single().id
      vm.addVideoKeyframe(layerId, "outerBrightness", 0L, -20.0)
      vm.updateDraftParams(linkedMapOf("outerBrightness" to -10.0))
      assertTrue(vm.applyActiveTool())
      vm.addVideoKeyframe(layerId, "outerBrightness", 1000L, 0.0)
      state = vm.uiState.value
      assertEquals(2, state.video!!.keyframeTracks.single().keyframes.size)
      assertEquals(-10.0, (state.video!!.layers.single().params["outerBrightness"] as Number).toDouble(), 1e-9)
      assertTrue(env.snapshots.get().layers.isNotEmpty())

      // Reopening and editing adds a keyframe; Cancel restores both the base
      // params and the keyframe tracks captured at open.
      assertTrue(vm.openTool("vignette"))
      vm.updateDraftParams(linkedMapOf("outerBrightness" to -50.0))
      vm.addVideoKeyframe(layerId, "outerBrightness", 500L, -50.0)
      assertEquals(3, vm.uiState.value.video!!.keyframeTracks.single().keyframes.size)
      vm.cancelActiveTool()
      state = vm.uiState.value
      assertNull(state.edit.activeTool)
      assertEquals(2, state.video!!.keyframeTracks.single().keyframes.size)
      assertEquals(-10.0, (state.video!!.layers.single().params["outerBrightness"] as Number).toDouble(), 1e-9)
      assertEquals(listOf(0L, 1000L), state.video!!.keyframeTracks.single().keyframes.map { it.timeMs })

      // Closing the video clears the session, draft and published snapshot.
      vm.closeVideo()
      state = vm.uiState.value
      assertNull(state.video)
      assertNull(state.videoError)
      assertNull(state.edit.activeTool)
      assertTrue(env.snapshots.get().layers.isEmpty())
      assertTrue(env.snapshots.get().keyframeTracks.isEmpty())
    }

  @Test
  fun videoSheetsAndHistory_undoRedoLayerToggleDeleteAndSelectiveAutoKey() =
    runEditorTest(videoMediaLoader = FakeVideoLoader()) { env ->
      val vm = env.vm
      vm.applyLoadedVideo(FakeVideoLoader().load("content://v/1"))
      advanceUntilIdle()
      assertTrue(vm.uiState.value.video!!.autoKeyframeEnabled)

      // Video Tools/Stack sheets open through the shared chrome actions.
      vm.openToolsSheet()
      assertEquals(EditorSheet.Tools, vm.uiState.value.sheet)
      vm.openStackSheet()
      assertEquals(EditorSheet.Stack, vm.uiState.value.sheet)
      vm.closeSheet()

      // Apply is one undoable step; Undo/Redo restore layers + keyframes.
      assertTrue(vm.openTool("tuneImage"))
      vm.updateDraftParam("brightness", 40.0)
      assertTrue(vm.applyActiveTool())
      var state = vm.uiState.value
      assertTrue(state.videoCanUndo)
      assertFalse(state.videoCanRedo)
      val tuneId = state.video!!.layers.single().id
      assertEquals(40.0, (state.video!!.layers.single().params["brightness"] as Number).toDouble(), 1e-9)
      assertTrue(state.video!!.keyframeTracks.any { it.layerId == tuneId && it.paramKey == "brightness" })
      vm.undo()
      state = vm.uiState.value
      assertTrue(state.video!!.layers.isEmpty())
      assertTrue(state.video!!.keyframeTracks.isEmpty())
      assertFalse(state.videoCanUndo)
      assertTrue(state.videoCanRedo)
      vm.redo()
      state = vm.uiState.value
      assertEquals(1, state.video!!.layers.size)
      assertEquals(40.0, (state.video!!.layers.single().params["brightness"] as Number).toDouble(), 1e-9)
      assertTrue(state.videoCanUndo)

      // Stack sheet layer toggle/delete are undoable too.
      vm.toggleLayer(0)
      assertFalse(vm.uiState.value.video!!.layers[0].enabled)
      vm.undo()
      assertTrue(vm.uiState.value.video!!.layers[0].enabled)
      vm.deleteLayer(0)
      assertTrue(vm.uiState.value.video!!.layers.isEmpty())
      vm.undo()
      assertEquals(1, vm.uiState.value.video!!.layers.size)

      // Selective: moving a point at two timestamps auto-keys and interpolates.
      assertTrue(vm.openTool("selective"))
      vm.addSelectivePoint(0.5f, 0.5f)
      advanceUntilIdle()
      vm.setVideoPlayhead(0L)
      vm.moveActiveSelectivePointTo(0.6f, 0.4f)
      vm.setVideoPlayhead(1000L)
      vm.moveActiveSelectivePointTo(0.3f, 0.7f)
      state = vm.uiState.value
      val sel = state.video!!.layers.single { it.tool == "selective" }
      val xTrack = state.video!!.keyframeTracks.single { it.layerId == sel.id && it.paramKey == "point.0.x" }
      assertEquals(listOf(0L, 1000L), xTrack.keyframes.map { it.timeMs })
      assertEquals(0.6, xTrack.keyframes[0].value, 1e-6)
      assertEquals(0.3, xTrack.keyframes[1].value, 1e-6)
      // Playback ticks must not append stray keyframes.
      val beforeCount = state.video!!.keyframeTracks.sumOf { it.keyframes.size }
      vm.setVideoPlayhead(500L)
      assertEquals(beforeCount, vm.uiState.value.video!!.keyframeTracks.sumOf { it.keyframes.size })
      // Interpolated midpoint value via the shared evaluator.
      val mid = KeyframeEvaluator.evaluateValue(
        state.video!!.keyframeTracks,
        sel.id,
        "point.0.x",
        500L,
        0.0,
      )
      assertTrue(mid > 0.3 && mid < 0.6)
      // Apply clears the mask overlay and commits one history step.
      vm.setSelectiveMaskVisible(true)
      assertTrue(vm.applyActiveTool())
      val committedSel = vm.uiState.value.video!!.layers.single { it.tool == "selective" }
      assertFalse(committedSel.params["showMask"] as Boolean)
    }

  @Test
  fun videoResetSelective_mirrorsDraftPointsAndDropsPointTracks() =
    runEditorTest(videoMediaLoader = FakeVideoLoader()) { env ->
      val vm = env.vm
      vm.applyLoadedVideo(FakeVideoLoader().load("content://v/1"))
      advanceUntilIdle()
      assertTrue(vm.openTool("selective"))
      vm.addSelectivePoint(0.5f, 0.5f)
      advanceUntilIdle()
      vm.updateDraftParam("brightness", 35.0)
      var state = vm.uiState.value
      val sel = state.video!!.layers.single { it.tool == "selective" }
      assertEquals(1, sel.params.selectivePoints().size)
      assertTrue(state.video!!.keyframeTracks.any { it.layerId == sel.id })
      vm.resetActiveTool()
      state = vm.uiState.value
      val resetSel = state.video!!.layers.single { it.tool == "selective" }
      assertTrue(resetSel.params.selectivePoints().isEmpty())
      assertFalse(state.video!!.keyframeTracks.any { it.layerId == sel.id })
      // Cancel restores the pre-open state (no selective layer).
      vm.cancelActiveTool()
      state = vm.uiState.value
      assertNull(state.video!!.layers.firstOrNull { it.tool == "selective" })
    }

  @Test
  fun videoDraftParams_publishPlainUniformsAndSelectivePointKeys() =
    runEditorTest(videoMediaLoader = FakeVideoLoader()) { env ->
      val vm = env.vm
      vm.applyLoadedVideo(FakeVideoLoader().load("content://v/1"))
      advanceUntilIdle()

      // Tune Image brightness/contrast must land on the layer's plain param
      // keys (not remapped to point.0.*), and publish a fresh GL snapshot.
      assertTrue(vm.openTool("tuneImage"))
      vm.updateDraftParam("brightness", 100.0)
      vm.updateDraftParam("contrast", -40.0)
      var tune = env.snapshots.get().layers.single { it.tool == "tuneImage" }
      assertEquals(100.0, (tune.params["brightness"] as Number).toDouble(), 1e-9)
      assertEquals(-40.0, (tune.params["contrast"] as Number).toDouble(), 1e-9)
      assertNull(tune.params["point.0.brightness"])
      assertTrue(vm.applyActiveTool())

      // Vignette keeps its own plain keys too.
      assertTrue(vm.openTool("vignette"))
      vm.updateDraftParams(linkedMapOf("outerBrightness" to -60.0))
      val vignette = env.snapshots.get().layers.single { it.tool == "vignette" }
      assertEquals(-60.0, (vignette.params["outerBrightness"] as Number).toDouble(), 1e-9)

      // Selective maps shared slider names onto the active point.
      assertTrue(vm.openTool("selective"))
      vm.addSelectivePoint(0.5f, 0.5f)
      advanceUntilIdle()
      vm.updateDraftParam("brightness", 55.0)
      val selective = env.snapshots.get().layers.single { it.tool == "selective" }
      val points = selective.params.selectivePoints()
      assertTrue(points.isNotEmpty())
      assertEquals(55.0, points.first().brightness, 1e-9)
      // Video GL binder reads points as canonical maps (never typed instances).
      val rawPoints = selective.params["points"] as List<*>
      assertTrue(rawPoints.first() is Map<*, *>)
    }

  @Test
  fun videoLoadFailure_showsVisibleErrorOnIntroScreen() =
    runEditorTest(videoMediaLoader = object : VideoMediaLoader {
      override suspend fun load(uri: String): VideoMediaInfo {
        throw IllegalStateException("Could not read video metadata")
      }
    }) { env ->
      val vm = env.vm
      // The app is on the "+ OPEN PHOTO" intro screen when the picker returns.
      vm.openVideoString("content://media/picker/0/com.android.providers.media.photopicker/media/1.mp4")
      advanceUntilIdle()
      val state = vm.uiState.value
      assertNull(state.video)
      assertNull(state.photo)
      // The intro screen renders photoError/videoError; both must carry the
      // message so a failed pick never drops back silently.
      assertEquals("Could not open video: Could not read video metadata", state.photoError)
      assertEquals("Could not open video: Could not read video metadata", state.videoError)

      vm.dismissError()
      assertNull(vm.uiState.value.photoError)
      assertNull(vm.uiState.value.videoError)
    }

  @Test
  fun videoWithoutLoader_showsVisibleErrorOnIntroScreen() = runEditorTest { env ->
    val vm = env.vm
    vm.openVideoString("content://media/picker/0/video")
    advanceUntilIdle()
    val state = vm.uiState.value
    assertEquals("Video import is unavailable", state.photoError)
    assertEquals("Video import is unavailable", state.videoError)
    assertNull(state.video)
  }

  @Test
  fun videoFramePicker_opensCancelsWithoutDisturbingPhotoAndConfirmsIntoEditorShell() =
    runEditorTest(videoMediaLoader = FakeVideoLoader()) { env ->
      val vm = env.vm
      vm.loadSample(SamplePhotos.PORTRAIT)
      advanceUntilIdle()
      commitTool(vm, "tuneImage")
      advanceUntilIdle()
      val originalPhoto = vm.uiState.value.photo
      assertEquals(1, vm.uiState.value.layers.size)

      // Picking a video opens the frame picker without clearing the open photo.
      vm.openVideoString("content://v/picker1")
      advanceUntilIdle()
      var state = vm.uiState.value
      assertNotNull(state.pendingVideoPicker)
      assertEquals(0L, state.pendingVideoPickerInitialMs)
      assertEquals(originalPhoto, state.photo)
      assertEquals(1, state.layers.size)
      assertTrue(state.canHandleBack)

      // Back / Cancel closes the picker and leaves the photo session intact.
      assertTrue(vm.handleBack())
      state = vm.uiState.value
      assertNull(state.pendingVideoPicker)
      assertEquals(originalPhoto, state.photo)
      assertEquals(1, state.layers.size)

      // Confirming a frame enters the exact photo editor with VideoSessionMeta.
      vm.openVideoString("content://v/picker1")
      advanceUntilIdle()
      val info = vm.uiState.value.pendingVideoPicker!!
      vm.confirmVideoFrame(info, 1250L, null, ImageSource.Asset("samples/landscape.jpg"))
      advanceUntilIdle()
      state = vm.uiState.value
      assertNull(state.pendingVideoPicker)
      assertNull(state.video)
      assertNotNull(state.photo)
      assertTrue(state.isVideoMode)
      assertEquals(EditorMode.IDLE, state.mode)
      val meta = state.videoSession!!
      assertEquals("content://v/picker1", meta.uri)
      assertEquals("clip.mp4", meta.displayName)
      assertEquals(5000L, meta.durationMs)
      assertEquals(30f, meta.fps, 1e-6f)
      assertEquals(1080, meta.width)
      assertEquals(1920, meta.height)
      assertEquals(0, meta.rotation)
      assertEquals(1250L, meta.selectedFrameMs)
      assertTrue(meta.keyframes.isEmpty())
      assertTrue(state.layers.isEmpty())

      // All 33 photo tools (including non-legacy video tools like crop/healing)
      // work identically inside EditorScreen.
      assertTrue(vm.openTool("crop"))
      assertEquals("crop", vm.uiState.value.activeTool?.tool)
      vm.cancelActiveTool()
      assertTrue(vm.openTool("healing"))
      assertEquals("healing", vm.uiState.value.activeTool?.tool)
      vm.cancelActiveTool()
      assertTrue(vm.openTool("tuneImage"))
      vm.updateDraftParam("brightness", 25.0)
      assertTrue(vm.applyActiveTool())
      assertEquals(1, vm.uiState.value.layers.size)
      assertTrue(vm.uiState.value.canUndo)

      // Export routes to the video export sheet slot with the clip snapshot.
      vm.openExportSheet()
      assertEquals(EditorSheet.Export, vm.uiState.value.sheet)
      assertEquals(VideoExportUiState.Idle, vm.uiState.value.videoExport)
      assertEquals(1, env.snapshots.get().layers.size)
      vm.closeSheet()

      // Closing video clears photo, session, layers and published snapshot.
      vm.closeVideo()
      state = vm.uiState.value
      assertNull(state.photo)
      assertNull(state.videoSession)
      assertNull(state.pendingVideoPicker)
      assertTrue(state.layers.isEmpty())
      assertTrue(env.snapshots.get().layers.isEmpty())
    }

  @Test
  fun changeFrame_reopensAtSelectedMs_preservesLayersAndResetsForNewClip() =
    runEditorTest(videoMediaLoader = FakeVideoLoader()) { env ->
      val vm = env.vm
      val info = VideoMediaInfo(
        uri = "content://v/rot",
        displayName = "portrait.mp4",
        durationMs = 8000L,
        width = 1920,
        height = 1080,
        frameRate = 29.97f,
        rotationDegrees = 90,
      )
      vm.confirmVideoFrame(info, 2400L, null, ImageSource.Asset("samples/portrait.jpg"))
      advanceUntilIdle()
      commitTool(vm, "details")
      advanceUntilIdle()
      val versionBefore = vm.uiState.value.sourceVersion
      val layerId = vm.uiState.value.layers.single().id
      assertEquals(1080, vm.uiState.value.photo!!.sourceWidth)
      assertEquals(1920, vm.uiState.value.photo!!.sourceHeight)

      // Change Frame reopens the picker at the current selectedFrameMs.
      vm.openVideoFramePicker()
      assertEquals("content://v/rot", vm.uiState.value.pendingVideoPicker?.uri)
      assertEquals(2400L, vm.uiState.value.pendingVideoPickerInitialMs)

      // Confirming a new frame on the same clip preserves layers and updates timestamp.
      vm.confirmVideoFrame(info, 4800L, null, ImageSource.Asset("samples/portrait.jpg"))
      advanceUntilIdle()
      var state = vm.uiState.value
      assertNull(state.pendingVideoPicker)
      assertEquals(4800L, state.videoSession!!.selectedFrameMs)
      assertEquals(versionBefore + 1, state.sourceVersion)
      assertEquals(listOf(layerId), state.layers.map { it.id })
      assertEquals(1, env.engine.requests.last().layers.size)

      // Confirming a frame from a different video URI resets the edit stack.
      val other = info.copy(uri = "content://v/other", displayName = "other.mp4")
      vm.confirmVideoFrame(other, 99999L, null, ImageSource.Asset("samples/sky.jpg"))
      advanceUntilIdle()
      state = vm.uiState.value
      assertEquals("content://v/other", state.videoSession!!.uri)
      assertEquals(8000L, state.videoSession!!.selectedFrameMs)
      assertTrue(state.layers.isEmpty())
      assertTrue(env.snapshots.get().layers.isEmpty())
    }

  @Test
  fun keyframeTimelineVisibility_onlySelectiveAndVignetteInVideoMode() =
    runEditorTest { env ->
      val vm = env.vm
      assertFalse(vm.uiState.value.showKeyframeTimeline)

      // Photo mode: never shown, even for Selective or Vignette.
      vm.loadSample(SamplePhotos.PORTRAIT)
      advanceUntilIdle()
      assertFalse(vm.uiState.value.showKeyframeTimeline)
      assertTrue(vm.openTool("selective"))
      assertFalse(vm.uiState.value.showKeyframeTimeline)
      vm.cancelActiveTool()
      assertTrue(vm.openTool("vignette"))
      assertFalse(vm.uiState.value.showKeyframeTimeline)
      vm.cancelActiveTool()

      // Video mode: hidden in IDLE and non-keyframe tools, shown ONLY in Selective/Vignette.
      val info = FakeVideoLoader().load("content://v/vis")
      vm.confirmVideoFrame(info, 500L, null, ImageSource.Asset("samples/landscape.jpg"))
      advanceUntilIdle()
      assertFalse(vm.uiState.value.showKeyframeTimeline)

      for (nonKeyframeTool in listOf("tuneImage", "crop", "curves", "details", "whiteBalance")) {
        assertTrue(nonKeyframeTool, vm.openTool(nonKeyframeTool))
        assertFalse(nonKeyframeTool, vm.uiState.value.showKeyframeTimeline)
        vm.cancelActiveTool()
      }

      assertTrue(vm.openTool("selective"))
      assertTrue(vm.uiState.value.showKeyframeTimeline)
      vm.cancelActiveTool()
      assertFalse(vm.uiState.value.showKeyframeTimeline)

      assertTrue(vm.openTool("vignette"))
      assertTrue(vm.uiState.value.showKeyframeTimeline)
      vm.cancelActiveTool()
      assertFalse(vm.uiState.value.showKeyframeTimeline)
    }

  @Test
  fun videoSessionSelective_autoKeyframesInterpolateNavigateAndRollbackOnCancel() =
    runEditorTest { env ->
      val vm = env.vm
      val info = FakeVideoLoader().load("content://v/sel")
      vm.confirmVideoFrame(info, 1000L, null, ImageSource.Asset("samples/landscape.jpg"))
      advanceUntilIdle()

      // Opening Selective initializes playhead at selectedFrameMs with Auto ◆ ON.
      assertTrue(vm.openTool("selective"))
      var state = vm.uiState.value
      assertTrue(state.showKeyframeTimeline)
      assertEquals(1000L, state.videoPlayheadMs)
      assertTrue(state.videoAutoKeyframeEnabled)

      // Add a point at 0 ms (auto-seeds x/y/radius), set brightness, then animate at 2000 ms.
      vm.setVideoPlayhead(0L, exact = false)
      advanceUntilIdle()
      vm.setVideoPlayhead(0L, exact = true)
      advanceUntilIdle()
      assertTrue(env.scrubbers.single().calls.any { it.timeMs == 0L && !it.exact })
      assertTrue(env.scrubbers.single().calls.any { it.timeMs == 0L && it.exact })

      vm.addSelectivePoint(0.2f, 0.3f)
      vm.updateDraftParam("brightness", 10.0)
      vm.setVideoPlayhead(2000L, exact = true)
      advanceUntilIdle()
      vm.moveActiveSelectivePointTo(0.8f, 0.7f)
      vm.updateDraftParam("brightness", 50.0)
      vm.setActiveSelectiveRadius(50.0)

      state = vm.uiState.value
      val draftId = EditState.DRAFT_LAYER_ID
      val tracks = state.videoSession!!.keyframes
      assertEquals(listOf(0L, 2000L), KeyframeEvaluator.keyframeTimestamps(tracks, draftId, "point.0.x"))
      assertEquals(listOf(0L, 2000L), KeyframeEvaluator.keyframeTimestamps(tracks, draftId, "point.0.brightness"))
      assertEquals(listOf(0L, 2000L), KeyframeEvaluator.keyframeTimestamps(tracks, draftId, "point.0.radius"))

      // Scrubbing to midpoint evaluates interpolated values without adding stray keyframes.
      val kfCountBefore = tracks.sumOf { it.keyframes.size }
      vm.setVideoPlayhead(1000L, exact = true)
      advanceUntilIdle()
      state = vm.uiState.value
      val midPoint = state.activeTool!!.params.selectivePoints().single()
      assertEquals(0.5, midPoint.x, 1e-6)
      assertEquals(0.5, midPoint.y, 1e-6)
      assertEquals(30.0, midPoint.brightness, 1e-6)
      assertEquals(kfCountBefore, state.videoSession!!.keyframes.sumOf { it.keyframes.size })

      // Prev / Next keyframe jump strictly between 0 ms and 2000 ms with exact=true.
      assertTrue(vm.previousVideoKeyframe())
      advanceUntilIdle()
      assertEquals(0L, vm.uiState.value.videoPlayheadMs)
      assertTrue(env.scrubbers.single().calls.last().exact)
      assertTrue(vm.nextVideoKeyframe())
      advanceUntilIdle()
      assertEquals(2000L, vm.uiState.value.videoPlayheadMs)
      assertTrue(env.scrubbers.single().calls.last().exact)

      // Toggle keyframe removes keyframes at 2000 ms and re-adds on second tap.
      assertTrue(vm.toggleVideoKeyframeAtPlayhead())
      assertFalse(KeyframeEvaluator.hasKeyframeAt(vm.uiState.value.videoSession!!.keyframes, draftId, 2000L))
      assertTrue(vm.toggleVideoKeyframeAtPlayhead())
      assertTrue(KeyframeEvaluator.hasKeyframeAt(vm.uiState.value.videoSession!!.keyframes, draftId, 2000L))

      // Cancel rolls back keyframes, restores playhead to selectedFrameMs and closes scrubber.
      val firstScrubber = env.scrubbers.single()
      vm.cancelActiveTool()
      state = vm.uiState.value
      assertTrue(state.videoSession!!.keyframes.isEmpty())
      assertEquals(1000L, state.videoPlayheadMs)
      assertEquals(1, firstScrubber.closeCount)
      assertTrue(state.layers.isEmpty())

      // Reopen, animate, and Apply: DRAFT_LAYER_ID remaps to the committed layer id.
      assertTrue(vm.openTool("selective"))
      vm.setVideoPlayhead(0L, exact = true)
      vm.addSelectivePoint(0.25f, 0.25f)
      vm.setVideoPlayhead(1000L, exact = true)
      vm.moveActiveSelectivePointTo(0.75f, 0.75f)
      assertTrue(vm.applyActiveTool())
      advanceUntilIdle()
      state = vm.uiState.value
      val committedId = state.layers.single().id
      assertNotEquals(EditState.DRAFT_LAYER_ID, committedId)
      assertTrue(state.videoSession!!.keyframes.isNotEmpty())
      assertTrue(state.videoSession!!.keyframes.all { it.layerId == committedId })
      assertEquals(1, env.scrubbers.last().closeCount)
    }

  @Test
  fun videoSessionVignette_autoKeyframesPlayLoopAndAppStopCleanup() =
    runEditorTest { env ->
      val vm = env.vm
      val info = VideoMediaInfo(
        uri = "content://v/vig",
        displayName = "short.mp4",
        durationMs = 180L,
        width = 1280,
        height = 720,
        frameRate = 30f,
        rotationDegrees = 0,
      )
      vm.confirmVideoFrame(info, 0L, null, ImageSource.Asset("samples/sky.jpg"))
      advanceUntilIdle()

      assertTrue(vm.openTool("vignette"))
      vm.moveFocusRingTo(0.2f, 0.3f)
      vm.updateDraftParam("outerBrightness", -20.0)
      vm.setVideoPlayhead(180L, exact = true)
      advanceUntilIdle()
      vm.moveFocusRingTo(0.8f, 0.7f)
      vm.updateDraftParam("outerBrightness", -80.0)

      val draftId = EditState.DRAFT_LAYER_ID
      var tracks = vm.uiState.value.videoSession!!.keyframes
      assertEquals(listOf(0L, 180L), KeyframeEvaluator.keyframeTimestamps(tracks, draftId, "centerX"))
      assertEquals(listOf(0L, 180L), KeyframeEvaluator.keyframeTimestamps(tracks, draftId, "outerBrightness"))

      // Play from end wraps to 0 ms, advances through PLAY_STEP_MS, and auto-pauses at durationMs.
      vm.toggleVideoPlayback()
      assertTrue(vm.uiState.value.videoIsPlaying)
      advanceUntilIdle()
      val afterPlay = vm.uiState.value
      assertFalse(afterPlay.videoIsPlaying)
      assertEquals(180L, afterPlay.videoPlayheadMs)
      assertEquals(0.8, afterPlay.activeTool!!.params.num("centerX"), 1e-6)
      assertEquals(-80.0, afterPlay.activeTool!!.params.num("outerBrightness"), 1e-6)

      // Restarting playback and receiving ON_STOP pauses and closes the scrubber cleanly.
      vm.setVideoPlayhead(0L, exact = true)
      advanceUntilIdle()
      val activeScrubber = env.scrubbers.last()
      vm.toggleVideoPlayback()
      assertTrue(vm.uiState.value.videoIsPlaying)
      vm.onAppStop()
      assertFalse(vm.uiState.value.videoIsPlaying)
      assertEquals(1, activeScrubber.closeCount)

      // Applying keeps the keyframes on the committed Vignette layer.
      assertTrue(vm.applyActiveTool())
      val vigLayerId = vm.uiState.value.layers.single().id
      tracks = vm.uiState.value.videoSession!!.keyframes
      assertTrue(tracks.isNotEmpty())
      assertTrue(tracks.all { it.layerId == vigLayerId })

      // Reopening evaluates at selectedFrameMs (0 ms); deleting the layer drops its keyframes.
      assertTrue(vm.reopenLayer(0))
      assertEquals(0.2, vm.uiState.value.activeTool!!.params.num("centerX"), 1e-6)
      assertEquals(-20.0, vm.uiState.value.activeTool!!.params.num("outerBrightness"), 1e-6)
      vm.cancelActiveTool()
      vm.deleteLayer(0)
      assertTrue(vm.uiState.value.layers.isEmpty())
      assertTrue(vm.uiState.value.videoSession!!.keyframes.isEmpty())
    }
}
