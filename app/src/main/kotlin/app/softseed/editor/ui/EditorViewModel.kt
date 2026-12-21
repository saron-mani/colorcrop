package app.softseed.editor.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.softseed.editor.engine.export.ExportAuxProvider
import app.softseed.editor.engine.gpu.HardwarePreviewEngine
import app.softseed.editor.engine.gpu.PreviewEngine
import app.softseed.editor.engine.gpu.PreviewFrame
import app.softseed.editor.engine.gpu.PreviewRequest
import app.softseed.editor.engine.io.ImageSource
import app.softseed.editor.engine.io.SamplePhoto
import app.softseed.editor.engine.math.CropMath
import app.softseed.editor.engine.model.BrushStroke
import app.softseed.editor.engine.model.CanonicalSpecs
import app.softseed.editor.engine.model.CurveChannels
import app.softseed.editor.engine.model.CurvePoint
import app.softseed.editor.engine.model.CurvePresets
import app.softseed.editor.engine.model.EditState
import app.softseed.editor.engine.model.Point2D
import app.softseed.editor.engine.model.QuickLooks
import app.softseed.editor.engine.model.StackSerializer
import app.softseed.editor.engine.model.SavedLook
import app.softseed.editor.engine.model.SelectivePoint
import app.softseed.editor.engine.model.ToolCatalog
import app.softseed.editor.engine.model.newEntityId
import app.softseed.editor.engine.model.str
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.PI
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
import kotlinx.coroutines.delay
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
  private var hudJob: Job? = null

  /** 800 ms floating HUD pill (#2E2E2E border, param name + live value). */
  private val HUD_DURATION_MS = 800L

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
  // P4.3: Active tool presentation (HUD pill, param menu, scrubbing)
  // ------------------------------------------------------------------

  /** Shows the floating HUD pill for [HUD_DURATION_MS], then clears it. */
  fun showHud(message: String) {
    hudJob?.cancel()
    updateState { it.copy(hudMessage = message, hudToken = it.hudToken + 1) }
    hudJob = viewModelScope.launch {
      delay(HUD_DURATION_MS)
      updateState { it.copy(hudMessage = null) }
    }
  }

  /** Toggles the floating parameter list menu on the stage. */
  fun toggleParamMenu() {
    val state = _uiState.value
    if (state.photo == null) return
    updateState { it.copy(showParamMenu = !state.showParamMenu) }
  }

  /** Cycles the active parameter by [steps] (wraps) and opens the param menu. */
  fun cycleActiveParam(steps: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val spec = catalog.tool(draft.tool) ?: return
    val params = spec.params
    if (params.isEmpty()) return
    val next = ((state.activeParamIndex + steps) % params.size + params.size) % params.size
    updateState { it.copy(activeParamIndex = next, showParamMenu = true) }
    val param = params[next]
    val current = (draft.params[param.id] as? Number) ?: param.default
    showHud("${param.label}  ${current.toInt()}")
  }

  /** Selects the parameter at [index] for scrubbing (clamps, no-op if unchanged). */
  fun selectActiveParam(index: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val spec = catalog.tool(draft.tool) ?: return
    val params = spec.params
    if (params.isEmpty()) return
    val clamped = index.coerceIn(0, params.lastIndex)
    if (clamped == state.activeParamIndex) return
    updateState { it.copy(activeParamIndex = clamped) }
  }

  /**
   * Scrubs the active parameter by a horizontal delta: `value = start + dx /
   * max(220, width) * span`, then magnetic-snaps. Called from stage horizontal
   * drags (≥ 8 px). Shows the HUD pill.
   */
  fun scrubActiveParamBy(dxPx: Float, canvasWidthPx: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val spec = catalog.tool(draft.tool) ?: return
    val params = spec.params
    val index = state.activeParamIndex.coerceIn(0, params.lastIndex)
    val param = params[index]
    val current = (draft.params[param.id] as? Number) ?: param.default
    val span = param.max - param.min
    val scrubBase = maxOf(220.0, canvasWidthPx.toDouble())
    val delta = dxPx.toDouble() / scrubBase * span
    val snapped = param.snap(current.toDouble() + delta)
    updateDraftParam(param.id, snapped.value)
    showHud("${param.label}  ${snapped.value.toInt()}")
  }

  /** Applies the auto-enhance wand preset for `tuneImage` / `whiteBalance`. */
  fun autoWandActiveTool() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val params = QuickLooks.autoWandParams(draft.tool) ?: return
    updateDraftParams(params)
    showHud("Auto-enhance applied")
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

  // ------------------------------------------------------------------
  // P4.5: Stack copy / paste (canonical softseed JSON via StackSerializer)
  // ------------------------------------------------------------------

  /** Serializes the committed stack to the canonical `app:"softseed", version:1` JSON. */
  fun copyStack(): String = StackSerializer.serialize(_uiState.value.edit.layers)

  /**
   * Deserializes [json] and appends it as an undoable history entry.
   * Returns false when the payload is invalid, empty, or has no photo open.
   */
  fun pasteStack(json: String): Boolean {
    val state = _uiState.value
    if (state.photo == null) return false
    val layers = StackSerializer.deserialize(json) ?: return false
    if (layers.isEmpty()) return false
    applyLookLayers(layers)
    return true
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
  // P4.4: Hidden-param controls & tool-specific option state
  // ------------------------------------------------------------------

  // -- `color`: 8 hue bands --------------------------------------------

  /** Selects the active `color` hue band (0..7). Dials edit that band's arrays. */
  fun setColorBand(band: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "color") return
    val next = band.coerceIn(0, CanonicalSpecs.COLOR_BAND_COUNT - 1)
    if (next == state.activeColorBand) return
    updateState { it.copy(activeColorBand = next) }
  }

  /** Edits the active band's hue/sat/lum value. */
  fun setColorBandValue(key: String, value: Double) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "color") return
    val band = state.activeColorBand
    val arrayKey = when (key) {
      "hue" -> "hues"
      "sat" -> "sats"
      "lum" -> "lums"
      else -> return
    }
    val current = (draft.params[arrayKey] as? List<*>)?.mapNotNull { it as? Number } ?: emptyList()
    if (band !in current.indices) return
    val next = current.toMutableList().apply { set(band, value.coerceIn(-100.0, 100.0)) }
    updateDraftParams(linkedMapOf(arrayKey to next))
  }

  // -- `colorGrade`: wheel zone ----------------------------------------

  /** Selects the color grade wheel zone (shadows / midtones / highlights). */
  fun setColorGradeZone(zone: String) {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "colorGrade") return
    val valid = listOf("shadows", "midtones", "highlights")
    if (zone !in valid) return
    if (zone == state.colorGradeZone) return
    updateState { it.copy(colorGradeZone = zone) }
  }

  /** Drags the active color wheel zone: hue = degrees, sat = radius%. */
  fun dragColorGradeZone(dx: Float, dy: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "colorGrade") return
    val zone = state.colorGradeZone
    val r = kotlin.math.min(1.0, kotlin.math.hypot(dx.toDouble(), dy.toDouble()))
    var deg = kotlin.math.atan2(dy.toDouble(), dx.toDouble()) * 180.0 / kotlin.math.PI
    if (deg < 0) deg += 360.0
    val hue = kotlin.math.round(deg.coerceIn(0.0, 359.0)).toInt().coerceIn(0, 359)
    val sat = kotlin.math.round(r * 100).toInt().coerceIn(0, 100)
    val patch = when (zone) {
      "shadows" -> linkedMapOf("shadowsHue" to hue.toDouble(), "shadowsSat" to sat.toDouble())
      "midtones" -> linkedMapOf("midtonesHue" to hue.toDouble(), "midtonesSat" to sat.toDouble())
      "highlights" -> linkedMapOf("highlightsHue" to hue.toDouble(), "highlightsSat" to sat.toDouble())
      else -> linkedMapOf()
    }
    if (patch.isNotEmpty()) {
      updateDraftParams(patch)
      showHud("${zone.replaceFirstChar { it.uppercase() }} wheel  H=$hue S=$sat")
    }
  }

  // -- `curves`: channel tab, preset, spline point ---------------------

  /** Selects the curves channel tab (rgb / r / g / b). */
  fun setCurvesChannel(channel: String) {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "curves") return
    val valid = listOf("rgb", "r", "g", "b")
    if (channel !in valid) return
    if (channel == state.curvesChannel) return
    updateState { it.copy(curvesChannel = channel) }
  }

  /** Applies a curves preset index (0..6) and rewrites the four spline arrays. */
  fun setCurvesPreset(index: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "curves") return
    val next = index.coerceIn(0, CanonicalSpecs.CURVE_PRESET_COUNT - 1)
    val params = CurvePresets.applyToParams(draft.params.toMutableMap(), next)
    updateDraftParams(params)
    updateState { it.copy(curvesChannel = "rgb") }
    showHud("Curves preset ${CurvePresets.presetName(next)}")
  }

  /** Selects a spline control point on the current channel (-1 = none). */
  fun selectCurvesPoint(index: Int) {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "curves") return
    val clamped = index.coerceIn(-1, 7)
    if (clamped == state.curvesSelectedPoint) return
    updateState { it.copy(curvesSelectedPoint = clamped) }
  }

  /** Moves the selected curves point on the current channel to (x, y). */
  fun moveCurvesPoint(x: Double, y: Double) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "curves") return
    val channel = state.curvesChannel
    val idx = state.curvesSelectedPoint
    if (idx < 0) return
    val key = when (channel) {
      "rgb" -> "rgbPoints"
      "r" -> "rPoints"
      "g" -> "gPoints"
      "b" -> "bPoints"
      else -> return
    }
    val points = (draft.params[key] as? List<*>)?.mapNotNull { it as? Map<*, *> }
        ?.map { CurvePoint((it["x"] as? Number)?.toDouble() ?: 0.0, (it["y"] as? Number)?.toDouble() ?: 0.0) }
        ?: emptyList()
    if (idx !in points.indices) return
    val next = points.toMutableList().apply { set(idx, CurvePoint(x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0))) }
    updateDraftParams(linkedMapOf(key to next))
  }

  // -- `selective`: max-8 points, mask, add mode ----------------------

  /** Whether taps add a new point (true) or move the current one (false). */
  fun setSelectiveAddMode(add: Boolean) {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "selective") return
    if (add == state.selectiveAddMode) return
    updateState { it.copy(selectiveAddMode = add) }
  }

  /** Shows/hides the red mask overlay while dragging. */
  fun toggleSelectiveMask() {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "selective") return
    updateState { it.copy(showSelectiveMask = !state.showSelectiveMask) }
  }

  /** Adds a selective point at normalized (x, y), clamped to 0.02..0.98, max 8. */
  fun addSelectivePoint(x: Float, y: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val points = (draft.params["points"] as? List<*>)?.map { item ->
      when (item) {
        is SelectivePoint -> item
        is Map<*, *> -> SelectivePoint(
          id = (item["id"] as? String) ?: newEntityId(),
          x = (item["x"] as? Number)?.toDouble() ?: 0.5,
          y = (item["y"] as? Number)?.toDouble() ?: 0.5,
          radius = (item["radius"] as? Number)?.toDouble() ?: 0.28,
          brightness = (item["brightness"] as? Number)?.toDouble() ?: 0.0,
          contrast = (item["contrast"] as? Number)?.toDouble() ?: 0.0,
          saturation = (item["saturation"] as? Number)?.toDouble() ?: 0.0,
          structure = (item["structure"] as? Number)?.toDouble() ?: 0.0,
          sampleR = (item["sampleR"] as? Number)?.toDouble() ?: 0.5,
          sampleG = (item["sampleG"] as? Number)?.toDouble() ?: 0.5,
          sampleB = (item["sampleB"] as? Number)?.toDouble() ?: 0.5,
        )
        else -> null
      }
    } ?: emptyList()
    if (points.size >= CanonicalSpecs.SELECTIVE_MAX_POINTS) {
      updateState { it.copy(loupePosition = null) }
      return
    }
    val cx = x.coerceIn(0.02f, 0.98f).toDouble()
    val cy = y.coerceIn(0.02f, 0.98f).toDouble()
    val point = SelectivePoint(x = cx, y = cy)
    val next = points + point
    updateDraftParams(linkedMapOf("points" to next, "activePoint" to (next.size - 1).toDouble()))
    updateState { it.copy(loupePosition = Pair(cx.toFloat(), cy.toFloat()), showSelectiveMask = true) }
    showHud("Point ${next.size} added")
  }

  /** Moves the selective point with [pointId] by (dx, dy) in normalized UV. */
  fun moveSelectivePoint(pointId: String, dx: Float, dy: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val points = (draft.params["points"] as? List<*>)?.map { item ->
      when (item) {
        is SelectivePoint -> item
        is Map<*, *> -> SelectivePoint(
          id = (item["id"] as? String) ?: newEntityId(),
          x = (item["x"] as? Number)?.toDouble() ?: 0.5,
          y = (item["y"] as? Number)?.toDouble() ?: 0.5,
          radius = (item["radius"] as? Number)?.toDouble() ?: 0.28,
          brightness = (item["brightness"] as? Number)?.toDouble() ?: 0.0,
          contrast = (item["contrast"] as? Number)?.toDouble() ?: 0.0,
          saturation = (item["saturation"] as? Number)?.toDouble() ?: 0.0,
          structure = (item["structure"] as? Number)?.toDouble() ?: 0.0,
          sampleR = (item["sampleR"] as? Number)?.toDouble() ?: 0.5,
          sampleG = (item["sampleG"] as? Number)?.toDouble() ?: 0.5,
          sampleB = (item["sampleB"] as? Number)?.toDouble() ?: 0.5,
        )
        else -> null
      }
    } ?: emptyList()
    val index = points.indexOfFirst { it?.id == pointId }
    if (index < 0) return
    val point = points[index]!!
    val nx = (point.x + dx.toDouble()).coerceIn(0.02, 0.98)
    val ny = (point.y + dy.toDouble()).coerceIn(0.02, 0.98)
    val allPoints = points.toMutableList()
    allPoints[index] = point.copy(x = nx, y = ny)
    updateDraftParams(linkedMapOf("points" to allPoints))
    updateState { it.copy(loupePosition = Pair(nx.toFloat(), ny.toFloat()), showSelectiveMask = true) }
  }

  /** Deletes the selective point at [index]. */
  fun deleteSelectivePoint(index: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val points = (draft.params["points"] as? List<*>) ?: emptyList<Any>()
    if (index !in points.indices) return
    val next = points.toMutableList().apply { removeAt(index) }
    updateDraftParams(linkedMapOf<String, Any?>("points" to next))
    updateState { it.copy(loupePosition = null) }
  }

  // -- `crop`: aspect ratios, 90° rotate, flip -------------------------

  /** Sets the crop aspect ratio ("free", "1:1", "4:3", "3:2", "16:9", "4:5"). */
  fun setCropAspect(aspect: String) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "crop") return
    val valid = CanonicalSpecs.CROP_ASPECTS
    if (aspect !in valid) return
    if (aspect == state.edit.activeTool.params.str("aspect")) return
    updateDraftParams(linkedMapOf("aspect" to aspect))
  }

  /** Cycles crop rotate90 by 90° clockwise. */
  fun rotateCrop90() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "crop") return
    val rot = (draft.params["rotate90"] as? Number)?.toInt() ?: 0
    val next = CropMath.nextRotate90(rot)
    updateDraftParams(linkedMapOf("rotate90" to next.toDouble()))
  }

  /** Flips the crop horizontally and/or vertically. */
  fun flipCrop(horizontal: Boolean, vertical: Boolean) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "crop") return
    val patch = linkedMapOf<String, Any?>()
    if (horizontal) patch["flipH"] = !(draft.params["flipH"] as? Boolean ?: false)
    if (vertical) patch["flipV"] = !(draft.params["flipV"] as? Boolean ?: false)
    if (patch.isNotEmpty()) updateDraftParams(patch)
  }

  // -- `brush`: modes, eraser, showMask --------------------------------

  /** Sets the brush mode (dodgeBurn / exposure / temperature / saturation). */
  fun setBrushMode(mode: String) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "brush") return
    val valid = CanonicalSpecs.BRUSH_MODES
    if (mode !in valid) return
    if (mode == draft.params.str("mode")) return
    updateDraftParams(linkedMapOf("mode" to mode))
  }

  /** Toggles the brush eraser flag. */
  fun toggleBrushEraser() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "brush") return
    updateDraftParams(linkedMapOf("eraser" to !(draft.params["eraser"] as? Boolean ?: false)))
  }

  /** Toggles the brush mask overlay. */
  fun toggleBrushShowMask() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "brush") return
    updateDraftParams(linkedMapOf("showMask" to !(draft.params["showMask"] as? Boolean ?: false)))
  }

  // -- `healing`: undo / clear -----------------------------------------

  /** Undoes the last healing stroke. */
  fun healingUndoLastStroke() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "healing") return
    val strokes = (draft.params["strokes"] as? List<*>) ?: emptyList<Any>()
    if (strokes.isEmpty()) return
    val next = strokes.toMutableList().apply { removeAt(lastIndex) }
    updateDraftParams(linkedMapOf<String, Any?>("strokes" to next))
    updateState { it.copy(strokeCaptureTick = state.strokeCaptureTick + 1) }
  }

  /** Clears all healing strokes. */
  fun healingClearStrokes() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "healing") return
    updateDraftParams(linkedMapOf<String, Any?>("strokes" to emptyList<Any?>()))
    updateState { it.copy(strokeCaptureTick = state.strokeCaptureTick + 1) }
  }

  // -- `text`: editor, fonts, styles, color, position ------------------

  /** Sets a text tool param (text / font / style / color / opacity / scale / rotation). */
  fun setTextParam(key: String, value: Any?) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "text") return
    updateDraftParams(linkedMapOf(key to value))
  }

  /** Sets the text position in normalized UV (x, y). */
  fun setTextPosition(x: Float, y: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "text") return
    updateDraftParams(linkedMapOf("x" to x.toDouble().coerceIn(0.0, 1.0), "y" to y.toDouble().coerceIn(0.0, 1.0)))
  }

  // -- `doubleExposure`: second image + blend modes --------------------

  /** Sets whether the second-image picker is busy. */
  fun setBusyPickingSecondImage(busy: Boolean) {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "doubleExposure") return
    if (busy == state.busyPickingSecondImage) return
    updateState { it.copy(busyPickingSecondImage = busy) }
  }

  /** Records the chosen second-image reference (asset path / content URI). */
  fun setSecondImageRef(ref: String?) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "doubleExposure") return
    updateDraftParams(linkedMapOf("secondImageDataUrl" to ref))
    updateState { it.copy(secondImageRef = ref, busyPickingSecondImage = false) }
  }

  /** Sets the double exposure blend mode. */
  fun setBlendMode(mode: String) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "doubleExposure") return
    val valid = CanonicalSpecs.DOUBLE_EXPOSURE_BLEND_MODES
    if (mode !in valid) return
    if (mode == draft.params.str("blendMode")) return
    updateDraftParams(linkedMapOf("blendMode" to mode))
  }

  // -- `lensBlur` / `vignette`: draggable focus ring -------------------

  /** Moves the lensBlur/vignette focus-ring centre by (dx, dy) in UV, clamped 0.05..0.95. */
  fun moveFocusRing(dx: Float, dy: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val tool = draft.tool
    if (tool != "lensBlur" && tool != "vignette") return
    val cx = (draft.params["centerX"] as? Number)?.toFloat() ?: 0.5f
    val cy = (draft.params["centerY"] as? Number)?.toFloat() ?: 0.5f
    val nextX = (cx + dx).coerceIn(0.05f, 0.95f)
    val nextY = (cy + dy).coerceIn(0.05f, 0.95f)
    updateDraftParams(linkedMapOf("centerX" to nextX.toDouble(), "centerY" to nextY.toDouble()))
    showHud("Focus  (${(nextX * 100).toInt()}, ${(nextY * 100).toInt()})")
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
        previewEngine = HardwarePreviewEngine(provider = ExportAuxProvider(application)),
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
