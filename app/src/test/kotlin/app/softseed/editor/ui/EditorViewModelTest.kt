package app.softseed.editor.ui

import android.graphics.Bitmap
import app.softseed.editor.engine.export.ExportFormat
import app.softseed.editor.engine.gpu.PreviewEngine
import app.softseed.editor.engine.gpu.PreviewFrame
import app.softseed.editor.engine.gpu.PreviewRequest
import app.softseed.editor.engine.io.ImageSource
import app.softseed.editor.engine.io.SamplePhoto
import app.softseed.editor.engine.io.SamplePhotos
import app.softseed.editor.engine.math.CropMath
import app.softseed.editor.engine.math.SizeI
import app.softseed.editor.engine.model.CanonicalSpecs
import app.softseed.editor.engine.model.EditLayer
import app.softseed.editor.engine.model.EditState
import app.softseed.editor.engine.model.QuickLooks
import app.softseed.editor.engine.model.ToolCatalog
import app.softseed.editor.engine.model.TestFixtures
import app.softseed.editor.engine.model.CurvePoint
import app.softseed.editor.engine.model.SelectivePoint
import app.softseed.editor.engine.model.bool
import app.softseed.editor.engine.model.num
import app.softseed.editor.engine.model.str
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

  private class Env(
    val vm: EditorViewModel,
    val loader: FakeLoader,
    val engine: RecordingPreviewEngine,
    val exportRunner: FakeExportRunner?,
  )

  private fun runEditorTest(
    failLoaderWith: Throwable? = null,
    withExportRunner: Boolean = false,
    block: suspend TestScope.(Env) -> Unit,
  ) {
    runTest {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      val catalog: ToolCatalog = TestFixtures.catalog()
      val loader = FakeLoader(failLoaderWith)
      val engine = RecordingPreviewEngine()
      val runner = if (withExportRunner) FakeExportRunner() else null
      val vm = EditorViewModel(
        photoLoader = loader,
        catalog = catalog,
        previewEngine = engine,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        renderDispatcher = StandardTestDispatcher(testScheduler),
        exportRunner = runner,
      )
      try {
        block(Env(vm, loader, engine, runner))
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
  fun quickLooksAndCustomLooks_appendLayersAsUndoableEntries() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.LANDSCAPE)
    advanceUntilIdle()
    env.engine.requests.clear()

    assertFalse(vm.applyQuickLook("No Such Look"))
    assertTrue(vm.applyQuickLook("Pop"))

    var state = vm.uiState.value
    assertEquals(2, state.layers.size)
    assertEquals(listOf("tuneImage", "details"), state.layers.map { it.tool })
    assertTrue(state.canUndo)
    assertFalse(state.canRedo)
    val templateIds = QuickLooks.byName("Pop")!!.layers.map { it.id }.toSet()
    assertTrue(state.layers.none { it.id in templateIds })
    assertEquals(2, state.layers.map { it.id }.toSet().size)
    advanceUntilIdle()
    assertEquals(2, env.engine.requests.last().layers.size)

    assertFalse(vm.saveCustomLook("   "))
    assertTrue(vm.saveCustomLook("  My Pop  "))
    state = vm.uiState.value
    assertEquals(listOf("My Pop"), state.customLooks.map { it.name })
    assertNull(state.sheet)

    vm.applySavedLook(state.customLooks.single())
    state = vm.uiState.value
    assertEquals(4, state.layers.size)
    assertEquals(4, state.layers.map { it.id }.toSet().size)
    advanceUntilIdle()
    assertEquals(4, env.engine.requests.last().layers.size)

    vm.undo()
    vm.undo()
    state = vm.uiState.value
    assertTrue(state.layers.isEmpty())
    assertFalse(state.canUndo)
    assertTrue(state.canRedo)

    vm.redo()
    state = vm.uiState.value
    assertEquals(2, state.layers.size)
    assertTrue(state.canUndo)
    assertTrue(state.canRedo)

    vm.redo()
    state = vm.uiState.value
    assertEquals(4, state.layers.size)
    assertFalse(state.canRedo)
    advanceUntilIdle()
    assertEquals(4, env.engine.requests.last().layers.size)

    vm.undo()
    vm.undo()
    state = vm.uiState.value
    assertTrue(state.layers.isEmpty())
    advanceUntilIdle()
    assertTrue(env.engine.requests.last().layers.isEmpty())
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
    val draftRequest = env.engine.requests.last()
    assertEquals(1, draftRequest.layers.size)
    assertEquals(EditState.DRAFT_LAYER_ID, draftRequest.layers.single().id)
    assertEquals(35.0, draftRequest.layers.single().params.num("brightness"), 0.0)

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
  fun layerToggleAndDelete_areUndoable() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.SKY)
    advanceUntilIdle()
    vm.applyQuickLook("Pop")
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
  fun holdEyeCompare_rendersOriginalUntilReleased() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.LOWLIGHT)
    advanceUntilIdle()
    vm.applyQuickLook("Morning")
    advanceUntilIdle()
    env.engine.requests.clear()

    vm.setCompareOriginal(true)
    advanceUntilIdle()
    var state = vm.uiState.value
    assertTrue(state.isComparingOriginal)
    assertEquals(0, state.edit.previewLayers.size)
    assertEquals(2, state.edit.effectiveLayers.size)
    val compareRequest = env.engine.requests.last()
    assertTrue(compareRequest.layers.isEmpty())
    assertEquals(2, state.layers.size)

    vm.setCompareOriginal(false)
    advanceUntilIdle()
    state = vm.uiState.value
    assertFalse(state.isComparingOriginal)
    assertEquals(2, env.engine.requests.last().layers.size)
  }

  @Test
  fun splitCompare_toggleClampsDragAndResetsOnEnable() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.SKY)
    advanceUntilIdle()
    vm.applyQuickLook("Pop")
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
    val rendered = env.engine.requests
    assertTrue("expected coalesced renders, got ${rendered.size}", rendered.size in 1..2)
    assertEquals(30.0, rendered.last().layers.single().params.num("brightness"), 0.0)
    assertTrue(rendered.last().layers.single().id == EditState.DRAFT_LAYER_ID)
    // Only the newest frame (brightness 30) is posted into UI state. A stale
    // frame from the first request would have width 1010 instead of 1030.
    assertEquals(1030, vm.uiState.value.preview?.width)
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
    vm.applyQuickLook("Pop")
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
    vm.applyQuickLook("Pop")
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

    assertEquals(BottomTab.STYLES, vm.uiState.value.bottomTab)
    vm.toggleStylesTab()
    assertEquals(BottomTab.TOOLS, vm.uiState.value.bottomTab)
    vm.toggleStylesTab()
    assertEquals(BottomTab.STYLES, vm.uiState.value.bottomTab)
    vm.selectBottomTab(BottomTab.TOOLS)
    assertEquals(BottomTab.TOOLS, vm.uiState.value.bottomTab)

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
      vm.applyQuickLook("Pop")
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
    vm.applyQuickLook("Pop")
    advanceUntilIdle()
    assertEquals("shader compile failed", vm.uiState.value.previewError)
    // The previous good frame stays on screen instead of flashing blank.
    assertEquals(640, vm.uiState.value.preview?.width)

    vm.undo()
    advanceUntilIdle()
    assertNull(vm.uiState.value.previewError)
    assertNotNull(vm.uiState.value.preview)
    assertEquals(640, vm.uiState.value.preview?.width)
  }

  // ------------------------------------------------------------------
  // P4.3: Dial / gesture math
  // ------------------------------------------------------------------

  @Test
  fun dialScrub_appliesMagneticSnapAndUpdatesDraft() = runEditorTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.PORTRAIT)
    advanceUntilIdle()
    assertTrue(vm.openTool("tuneImage"))
    advanceUntilIdle()

    // Scrub brightness from 0 by +100 units worth of delta (width=1000 -> span/1000 per px)
    vm.scrubActiveParamBy(dxPx = 250f, canvasWidthPx = 1000f)
    advanceUntilIdle()
    assertEquals(50.0, vm.uiState.value.activeTool!!.params.num("brightness"), 0.0)

    // Scrub back past default (0): magnetic snap pulls to 0
    vm.scrubActiveParamBy(dxPx = -260f, canvasWidthPx = 1000f)
    advanceUntilIdle()
    assertEquals(0.0, vm.uiState.value.activeTool!!.params.num("brightness"), 0.0)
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
  // P4.4: Crop ratios / rotate 90 / flip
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

  // ------------------------------------------------------------------
  // P4.4: Curves presets
  // ------------------------------------------------------------------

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

    // Apply a look to create layers
    assertTrue(vm.applyQuickLook("Pop"))
    advanceUntilIdle()
    val originalLayers = vm.uiState.value.layers
    assertEquals(2, originalLayers.size)

    // Copy stack
    val json = vm.copyStack()
    assertTrue(json.contains("\"app\":\"softseed\""))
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
    assertFalse(vm.pasteStack("{\"app\":\"softseed\",\"version\":99,\"layers\":[]}"))
    assertFalse(vm.pasteStack("{\"app\":\"softseed\",\"version\":1,\"layers\":[]}"))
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
    assertTrue(json.contains("\"app\":\"softseed\""))
    assertTrue(json.contains("\"version\":1"))
    assertFalse(vm.pasteStack("{\"app\":\"softseed\",\"version\":1,\"layers\":[]}"))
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
}
