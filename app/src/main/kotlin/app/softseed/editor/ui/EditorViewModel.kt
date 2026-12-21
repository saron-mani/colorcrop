package app.softseed.editor.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.softseed.editor.engine.gpu.HardwarePreviewEngine
import app.softseed.editor.engine.gpu.PreviewEngine
import app.softseed.editor.engine.gpu.PreviewFrame
import app.softseed.editor.engine.gpu.PreviewRequest
import app.softseed.editor.engine.io.ImageSource
import app.softseed.editor.engine.io.SamplePhoto
import app.softseed.editor.engine.model.EditState
import app.softseed.editor.engine.model.QuickLooks
import app.softseed.editor.engine.model.SavedLook
import app.softseed.editor.engine.model.ToolCatalog
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Single-screen editor state machine (`MIGRATION_SPEC.md` §2).
 *
 * Owns:
 * - the decoded preview source bitmap and the currently open [LoadedPhoto];
 * - the immutable [EditState] history/draft model;
 * - coalesced background preview rendering ([PreviewEngine], latest request
 *   wins, 384 px proxy while scrubbing and 1920 px idle);
 * - presentation state for sheets / dialogs / compare / split / export.
 *
 * All public methods are main-thread entry points (Compose callbacks / tests).
 * Background loading and rendering hop back onto the caller-safe StateFlow.
 */
class EditorViewModel(
  private val photoLoader: PhotoLoader,
  val catalog: ToolCatalog = ToolCatalog.EMPTY,
  private val previewEngine: PreviewEngine = HardwarePreviewEngine(),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val renderDispatcher: CoroutineDispatcher = defaultRenderDispatcher(),
  private val exportRunner: ExportRunner? = null,
) : ViewModel() {

  private val ownsRenderDispatcher = renderDispatcher is ExecutorCoroutineDispatcher
  private val toolNames: Map<String, String> = catalog.tools.associate { it.id to it.name }

  private val _uiState = MutableStateFlow(EditorUiState(toolNames = toolNames))
  val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

  // ------------------------------------------------------------------
  // Preview rendering: conflated latest-wins background queue
  // ------------------------------------------------------------------

  private data class RenderJob(
    val seq: Long,
    val request: PreviewRequest,
    val source: Bitmap?,
  )

  private val renderScope = CoroutineScope(SupervisorJob() + renderDispatcher)
  private val renderChannel = Channel<RenderJob>(Channel.CONFLATED)
  private val latestRenderSeq = AtomicLong(0L)
  private val retiredSources = ConcurrentLinkedQueue<Bitmap>()

  @Volatile
  private var sourceBitmap: Bitmap? = null

  private var loadGeneration = 0L
  private var exportJob: Job? = null

  init {
    renderScope.launch {
      for (job in renderChannel) {
        renderJob(job)
      }
    }
  }

  private suspend fun renderJob(job: RenderJob) {
    val frame: PreviewFrame? = try {
      previewEngine.render(job.request, job.source)
    } catch (c: CancellationException) {
      throw c
    } catch (t: Throwable) {
      if (job.seq == latestRenderSeq.get()) {
        _uiState.update { s ->
          if (s.photo == null) s else s.copy(previewError = t.message ?: "Preview render failed")
        }
      }
      null
    }
    if (frame != null && job.seq == latestRenderSeq.get()) {
      _uiState.update { s ->
        if (s.photo == null) s else s.copy(preview = frame, previewError = null)
      }
    } else if (frame?.bitmap != null && frame.bitmap != sourceBitmap) {
      // Superseded or dropped frame: own the bitmap and release it eagerly.
      val dropped = frame.bitmap
      if (!dropped.isRecycled) dropped.recycle()
    }
    drainRetiredSources()
  }

  private fun drainRetiredSources() {
    val current = sourceBitmap
    while (true) {
      val retired = retiredSources.peek() ?: break
      if (retired === current) break
      retiredSources.poll()
      if (!retired.isRecycled) retired.recycle()
    }
  }

  /**
   * Applies [transform]. When [render] is true, bumps the request sequence
   * before mutating so an in-flight frame for the old state cannot be posted
   * over the new one, then queues a conflated latest-wins render request.
   */
  private fun updateState(render: Boolean = false, transform: (EditorUiState) -> EditorUiState) {
    val seq = if (render) latestRenderSeq.incrementAndGet() else 0L
    _uiState.update(transform)
    if (!render) return
    val state = _uiState.value
    val photo = state.photo ?: return
    val request = PreviewRequest(
      sourceKey = "${photo.source}#${state.sourceVersion}",
      sourceWidth = photo.previewWidth,
      sourceHeight = photo.previewHeight,
      layers = state.edit.previewLayers,
      scrubbing = state.isScrubbing,
      splitCompareX = state.splitX,
    )
    renderChannel.trySend(RenderJob(seq, request, sourceBitmap))
  }

  // ------------------------------------------------------------------
  // Photo loading
  // ------------------------------------------------------------------

  /** Opens a picked content URI or bundled asset; resets history on success. */
  fun loadPhoto(source: ImageSource, sample: SamplePhoto? = null) {
    val generation = ++loadGeneration
    updateState {
      it.copy(loadingPhoto = true, photoError = null, sheet = null)
    }
    viewModelScope.launch {
      try {
        val data = withContext(ioDispatcher) { photoLoader.load(source, sample) }
        if (generation != loadGeneration) return@launch
        applyLoadedPhoto(data)
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        if (generation != loadGeneration) return@launch
        updateState {
          it.copy(loadingPhoto = false, photoError = t.message ?: "Could not open photo")
        }
      }
    }
  }

  fun openUri(uri: Uri) {
    loadPhoto(ImageSource.ContentUri(uri))
  }

  fun loadSample(sample: SamplePhoto) {
    loadPhoto(ImageSource.Asset(sample.assetPath), sample)
  }

  private fun applyLoadedPhoto(data: LoadedPhotoData) {
    val previous = sourceBitmap
    sourceBitmap = data.bitmap
    if (previous != null && previous !== data.bitmap) {
      retiredSources.add(previous)
    }
    updateState(render = true) { s ->
      s.copy(
        photo = data.photo,
        sourceVersion = s.sourceVersion + 1,
        loadingPhoto = false,
        photoError = null,
        edit = s.edit.withPhotoLayers(emptyList()),
        sheet = null,
        bottomTab = BottomTab.STYLES,
        splitCompareEnabled = false,
        splitCompareX = EditorUiState.DEFAULT_SPLIT_X,
        isScrubbing = false,
        preview = null,
        previewError = null,
        export = ExportUiState.Idle,
      )
    }
  }

  fun dismissError() {
    updateState { it.copy(photoError = null, previewError = null) }
  }

  // ------------------------------------------------------------------
  // Sheets / tabs / dialogs
  // ------------------------------------------------------------------

  fun openSheet(sheet: EditorSheet) {
    updateState { it.copy(sheet = sheet) }
  }

  fun closeSheet() {
    updateState { it.copy(sheet = null) }
  }

  fun openToolsSheet() {
    if (_uiState.value.photo == null) return
    openSheet(EditorSheet.Tools)
  }

  fun openStackSheet() {
    if (_uiState.value.photo == null) return
    openSheet(EditorSheet.Stack)
  }

  fun openExportSheet() {
    if (_uiState.value.photo == null) return
    updateState { it.copy(sheet = EditorSheet.Export, export = if (it.export is ExportUiState.Progress) it.export else ExportUiState.Idle) }
  }

  fun openSaveLookDialog() {
    val state = _uiState.value
    if (state.photo == null || state.layers.isEmpty()) return
    openSheet(EditorSheet.SaveLook)
  }

  fun selectBottomTab(tab: BottomTab) {
    updateState { it.copy(bottomTab = tab) }
  }

  fun toggleStylesTab() {
    updateState {
      it.copy(bottomTab = if (it.bottomTab == BottomTab.STYLES) BottomTab.TOOLS else BottomTab.STYLES)
    }
  }

  // ------------------------------------------------------------------
  // Active tool lifecycle
  // ------------------------------------------------------------------

  /** Opens a tool draft with its spec defaults; returns false when unavailable. */
  fun openTool(toolId: String): Boolean {
    val state = _uiState.value
    if (state.photo == null) return false
    val spec = catalog.tool(toolId) ?: return false
    updateState(render = true) { s ->
      s.copy(
        sheet = null,
        isScrubbing = false,
        edit = s.edit.openTool(spec.id, spec.createDefaultParams(), editingIndex = null),
      )
    }
    return true
  }

  /** Reopens an existing layer as a draft seeded from its committed params. */
  fun reopenLayer(index: Int): Boolean {
    val state = _uiState.value
    if (state.photo == null || index !in state.layers.indices) return false
    updateState(render = true) { s ->
      s.copy(
        sheet = null,
        isScrubbing = false,
        edit = s.edit.reopenLayer(index),
      )
    }
    return true
  }

  fun updateDraftParam(key: String, value: Any?) {
    if (_uiState.value.edit.activeTool == null) return
    updateState(render = true) { s -> s.copy(edit = s.edit.updateDraftParam(key, value)) }
  }

  fun updateDraftParams(patch: Map<String, Any?>) {
    if (_uiState.value.edit.activeTool == null) return
    updateState(render = true) { s -> s.copy(edit = s.edit.updateDraftParams(patch)) }
  }

  fun resetActiveTool() {
    val draft = _uiState.value.edit.activeTool ?: return
    val defaults = catalog.tool(draft.tool)?.createDefaultParams() ?: emptyMap()
    updateState(render = true) { s -> s.copy(edit = s.edit.resetActiveTool(defaults)) }
  }

  fun cancelActiveTool() {
    val state = _uiState.value
    if (state.edit.activeTool == null) return
    updateState(render = true) { s ->
      s.copy(isScrubbing = false, edit = s.edit.cancelActiveTool())
    }
  }

  fun applyActiveTool(): Boolean {
    val state = _uiState.value
    if (state.edit.activeTool == null) return false
    updateState(render = true) { s ->
      s.copy(isScrubbing = false, edit = s.edit.applyActiveTool())
    }
    return true
  }

  // ------------------------------------------------------------------
  // History / layers
  // ------------------------------------------------------------------

  fun undo() {
    val state = _uiState.value
    if (state.photo == null || !state.canUndo) return
    updateState(render = true) { s -> s.copy(isScrubbing = false, edit = s.edit.undo()) }
  }

  fun redo() {
    val state = _uiState.value
    if (state.photo == null || !state.canRedo) return
    updateState(render = true) { s -> s.copy(isScrubbing = false, edit = s.edit.redo()) }
  }

  fun toggleLayer(index: Int) {
    val state = _uiState.value
    if (state.photo == null || index !in state.layers.indices) return
    updateState(render = true) { s -> s.copy(edit = s.edit.toggleLayer(index)) }
  }

  fun deleteLayer(index: Int) {
    val state = _uiState.value
    if (state.photo == null || index !in state.layers.indices) return
    updateState(render = true) { s -> s.copy(edit = s.edit.deleteLayer(index)) }
  }

  // ------------------------------------------------------------------
  // Styles / looks
  // ------------------------------------------------------------------

  fun applyQuickLook(name: String): Boolean {
    if (_uiState.value.photo == null) return false
    val look = QuickLooks.byName(name) ?: return false
    applyLookLayers(look.layers)
    return true
  }

  fun applySavedLook(look: SavedLook) {
    if (_uiState.value.photo == null) return
    applyLookLayers(look.layers)
  }

  fun applyLookLayers(lookLayers: List<app.softseed.editor.engine.model.EditLayer>) {
    if (_uiState.value.photo == null || lookLayers.isEmpty()) return
    updateState(render = true) { s ->
      s.copy(sheet = null, edit = s.edit.applyLookLayers(lookLayers))
    }
  }

  /** Saves the committed stack as a custom look; returns true when stored. */
  fun saveCustomLook(name: String): Boolean {
    val state = _uiState.value
    if (state.photo == null || state.layers.isEmpty() || name.isBlank()) return false
    val next = state.edit.saveCustomLook(name)
    if (next === state.edit) return false
    updateState(render = false) { s -> s.copy(edit = next, sheet = null) }
    return true
  }

  // ------------------------------------------------------------------
  // Compare / split / scrubbing
  // ------------------------------------------------------------------

  fun setCompareOriginal(on: Boolean) {
    val state = _uiState.value
    if (state.photo == null || state.edit.compareOriginal == on) return
    updateState(render = true) { s -> s.copy(edit = s.edit.setCompareOriginal(on)) }
  }

  fun toggleSplitCompare() {
    setSplitCompareEnabled(!_uiState.value.splitCompareEnabled)
  }

  fun setSplitCompareEnabled(enabled: Boolean) {
    val state = _uiState.value
    if (state.photo == null) return
    if (state.splitCompareEnabled == enabled) return
    updateState(render = true) { s ->
      s.copy(
        splitCompareEnabled = enabled,
        splitCompareX = if (enabled) EditorUiState.DEFAULT_SPLIT_X else s.splitCompareX,
      )
    }
  }

  fun setSplitCompareX(x: Float) {
    val state = _uiState.value
    if (state.photo == null) return
    val clamped = x.coerceIn(EditorUiState.SPLIT_MIN, EditorUiState.SPLIT_MAX)
    if (clamped == state.splitCompareX) return
    updateState(render = state.splitCompareEnabled) { s -> s.copy(splitCompareX = clamped) }
  }

  /** Shifts the split divider by a fraction of canvas width (draggable handle). */
  fun dragSplitCompareBy(deltaFraction: Float) {
    val state = _uiState.value
    if (state.photo == null || !state.splitCompareEnabled) return
    setSplitCompareX(state.splitCompareX + deltaFraction)
  }

  fun setScrubbing(scrubbing: Boolean) {
    val state = _uiState.value
    if (state.photo == null || state.isScrubbing == scrubbing) return
    updateState(render = true) { it.copy(isScrubbing = scrubbing) }
  }

  // ------------------------------------------------------------------
  // Export
  // ------------------------------------------------------------------

  fun setExportFormat(format: app.softseed.editor.engine.export.ExportFormat.Format) {
    updateState {
      it.copy(
        exportFormat = format,
        export = if (it.export is ExportUiState.Progress) it.export else ExportUiState.Idle,
      )
    }
  }

  fun setExportQuality(quality: Int) {
    updateState {
      it.copy(
        exportQuality = quality,
        export = if (it.export is ExportUiState.Progress) it.export else ExportUiState.Idle,
      )
    }
  }

  fun runExport(action: ExportAction) {
    val state = _uiState.value
    val photo = state.photo ?: return
    if (state.export is ExportUiState.Progress) return
    val runner = exportRunner
    if (runner == null) {
      updateState { it.copy(export = ExportUiState.Error("Export is unavailable")) }
      return
    }
    val format = state.exportFormat
    val quality = state.exportQuality
    val layers = state.edit.layers
    val progressMessage = when (action) {
      ExportAction.SAVE, ExportAction.SAVE_COPY -> "Exporting full-resolution photo…"
      ExportAction.SHARE -> "Preparing share…"
    }
    exportJob?.cancel()
    updateState { it.copy(export = ExportUiState.Progress(progressMessage)) }
    exportJob = viewModelScope.launch {
      try {
        val message = withContext(ioDispatcher) {
          when (action) {
            ExportAction.SAVE -> runner.saveToGallery(photo, layers, format, quality, copy = false)
            ExportAction.SAVE_COPY -> runner.saveToGallery(photo, layers, format, quality, copy = true)
            ExportAction.SHARE -> runner.share(photo, layers, format, quality)
          }
        }
        if (isActive) {
          updateState { it.copy(export = ExportUiState.Success(message)) }
        }
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        updateState { it.copy(export = ExportUiState.Error(t.message ?: "Export failed")) }
      }
    }
  }

  // ------------------------------------------------------------------
  // Back handling: sheet/dialog → active tool → let the system exit
  // ------------------------------------------------------------------

  fun handleBack(): Boolean {
    val state = _uiState.value
    if (state.sheet != null) {
      closeSheet()
      return true
    }
    if (state.edit.activeTool != null) {
      cancelActiveTool()
      return true
    }
    return false
  }

  public override fun onCleared() {
    loadGeneration++
    exportJob?.cancel()
    renderChannel.close()
    renderScope.cancel()
    if (ownsRenderDispatcher) {
      (renderDispatcher as? ExecutorCoroutineDispatcher)?.close()
    }
    try {
      previewEngine.close()
    } catch (_: Throwable) {
      // Best-effort cleanup during ViewModel teardown.
    }
    sourceBitmap?.let { if (!it.isRecycled) it.recycle() }
    sourceBitmap = null
    while (true) {
      val retired = retiredSources.poll() ?: break
      if (!retired.isRecycled) retired.recycle()
    }
    super.onCleared()
  }

  // ------------------------------------------------------------------
  // Factory (production wiring)
  // ------------------------------------------------------------------

  class Factory(private val appContext: Context) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      val application = appContext.applicationContext
      val catalog = loadCatalog(application)
      val vm = EditorViewModel(
        photoLoader = AndroidPhotoLoader(application),
        catalog = catalog,
        previewEngine = HardwarePreviewEngine(),
        exportRunner = AndroidExportRunner(application),
      )
      return vm as T
    }

    private fun loadCatalog(context: Context): ToolCatalog =
      context.assets.open("tools.json").bufferedReader().use { reader ->
        ToolCatalog.parse(reader.readText())
      }
  }

  companion object {
    private fun defaultRenderDispatcher(): CoroutineDispatcher =
      Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "softseed-preview").apply { isDaemon = true }
      }.asCoroutineDispatcher()
  }
}
