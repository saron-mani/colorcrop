package app.colorcrop.editor.ui

import app.colorcrop.editor.engine.export.ExportFormat
import app.colorcrop.editor.engine.gpu.PreviewFrame
import app.colorcrop.editor.engine.io.DecodedImage
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.lut.BuiltInLuts
import app.colorcrop.editor.engine.lut.LutPreset
import app.colorcrop.editor.engine.model.ActiveToolDraft
import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.CanonicalSpecs
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.EditState
import app.colorcrop.editor.engine.model.LayerMask
import app.colorcrop.editor.engine.model.SavedLook
import app.colorcrop.editor.engine.video.KeyframeTrack
import app.colorcrop.editor.engine.video.VideoClip
import app.colorcrop.editor.engine.video.VideoMediaInfo
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.engine.video.VideoResolutionPreset
import app.colorcrop.editor.engine.video.VideoSessionMeta

/** Active interaction mode inside the Layer Mask editor. */
enum class MaskBrushMode { BRUSH, ERASER, MOVE }

/** Draft state for editing a single layer's brush mask inside the unified editor. */
data class LayerMaskEditorState(
  val layerIndex: Int,
  val layerId: String,
  val toolId: String,
  val originalMask: LayerMask?,
  val draftMask: LayerMask,
  val activeStroke: BrushStroke? = null,
  val undoStack: List<LayerMask> = emptyList(),
  val redoStack: List<LayerMask> = emptyList(),
  val brushStrength: Int = 100,
  val brushSize: Int = 28,
  val mode: MaskBrushMode = MaskBrushMode.BRUSH,
  val showOverlay: Boolean = true,
) {
  val canUndo: Boolean get() = undoStack.isNotEmpty()
  val canRedo: Boolean get() = redoStack.isNotEmpty()

  /** Mask rendered in live preview (draft strokes + in-progress stroke + overlay flag). */
  val effectiveMask: LayerMask
    get() = if (activeStroke != null) {
      draftMask.copy(strokes = draftMask.strokes + activeStroke, showOverlay = showOverlay)
    } else {
      draftMask.copy(showOverlay = showOverlay)
    }

  fun pushUndo(next: LayerMask): LayerMaskEditorState = copy(
    draftMask = next,
    activeStroke = null,
    undoStack = (undoStack.takeLast(CanonicalSpecs.HISTORY_LIMIT - 1) + draftMask),
    redoStack = emptyList(),
  )
}

/** The three single-screen modes from `MIGRATION_SPEC.md` §2. */
enum class EditorMode { EMPTY, IDLE, ACTIVE_TOOL }

/** Idle bottom tab state: the Styles strip is shown only on the Styles tab. */
enum class BottomTab { STYLES, TOOLS }

/** Modal surfaces drawn over the editor (scrim tap closes). */
sealed interface EditorSheet {
  data object Tools : EditorSheet
  data object Stack : EditorSheet
  data object Export : EditorSheet
  data object SaveLook : EditorSheet
  data object Appearance : EditorSheet
  data object VideoAudio : EditorSheet
}

/** Export sheet lifecycle (wired to `ExportService` in P4.5). */
sealed interface ExportUiState {
  data object Idle : ExportUiState
  data class Progress(val message: String) : ExportUiState
  data class Success(val message: String) : ExportUiState
  data class Error(val message: String) : ExportUiState
}

/** Video (MP4) export sheet lifecycle, parallel to the photo export state. */
sealed interface VideoExportUiState {
  data object Idle : VideoExportUiState
  data class Progress(val message: String) : VideoExportUiState
  data class Success(val message: String) : VideoExportUiState
  data class Error(val message: String) : VideoExportUiState
}

/**
 * The currently open photo. Keeps the source handle for full-resolution export
 * and the decoded preview dimensions for layout, but never the preview bitmap
 * itself (that lives in the ViewModel and is handed to the render engine).
 */
data class LoadedPhoto(
  val source: ImageSource,
  val displayName: String,
  /** Full-resolution oriented dimensions of the original (export target). */
  val sourceWidth: Int,
  val sourceHeight: Int,
  /** Decoded preview bitmap dimensions (preview render input). */
  val previewWidth: Int,
  val previewHeight: Int,
  val sampleId: String? = null,
) {
  val isSample: Boolean get() = sampleId != null

  companion object {
    fun fromDecoded(decoded: DecodedImage): LoadedPhoto = LoadedPhoto(
      source = decoded.source,
      displayName = decoded.displayName,
      sourceWidth = decoded.sourceWidth,
      sourceHeight = decoded.sourceHeight,
      previewWidth = decoded.bitmap.width,
      previewHeight = decoded.bitmap.height,
      sampleId = decoded.sampleId,
    )
  }
}

/**
 * Immutable editor screen state. [edit] holds the shared history/draft model;
 * everything else is presentation-only (sheets, compare, zoom-independent
 * split position, export progress, preview frame).
 */
data class EditorUiState(
  val photo: LoadedPhoto? = null,
  /** Bumped on every photo load so the renderer re-runs even for the same source. */
  val sourceVersion: Long = 0L,
  val loadingPhoto: Boolean = false,
  val photoError: String? = null,
  val videoError: String? = null,
  val edit: EditState = EditState(),
  val sheet: EditorSheet? = null,
  val bottomTab: BottomTab = BottomTab.TOOLS,
  val splitCompareEnabled: Boolean = false,
  /** Divider position in fitted-canvas UV, kept inside a grabbable range. */
  val splitCompareX: Float = DEFAULT_SPLIT_X,
  val isScrubbing: Boolean = false,
  val preview: PreviewFrame? = null,
  val export: ExportUiState = ExportUiState.Idle,
  val exportFormat: ExportFormat.Format = ExportFormat.DEFAULT_FORMAT,
  val exportQuality: Int = ExportFormat.DEFAULT_QUALITY,
  /** Tool id → display name, loaded once from `tools.json`. */
  val toolNames: Map<String, String> = emptyMap(),
  val previewError: String? = null,
  // -- P4.3 Active-tool presentation state --
  /** Whether the floating parameter list menu is visible on the stage. */
  val showParamMenu: Boolean = false,
  /** `whiteBalance` tool: neutral eyedropper armed; next stage tap samples a color. */
  val eyedropperActive: Boolean = false,
  /** Index of the parameter currently being scrubbed/cycled in the active tool. */
  val activeParamIndex: Int = 0,
  /** 800 ms floating HUD pill text (param name + live value), null when hidden. */
  val hudMessage: String? = null,
  /** Monotonic counter bumped whenever [hudMessage] is (re)shown, used for expiry. */
  val hudToken: Long = 0L,
  // -- P4.4 Tool-specific option state --
  // -- Video mode state (unified editor shell + AGSL export) --
  /** Video metadata open in the full-screen frame picker, or null when closed. */
  val pendingVideoPicker: VideoMediaInfo? = null,
  /** Initial timestamp selected when [pendingVideoPicker] opens. */
  val pendingVideoPickerInitialMs: Long = 0L,
  /** Active video session metadata when grading a video frame in the photo editor shell. */
  val videoSession: VideoSessionMeta? = null,
  /** Current timeline playhead (ms) while keyframing Selective/Vignette on a video session. */
  val videoPlayheadMs: Long = 0L,
  /** Whether the Selective/Vignette video preview loop is playing. */
  val videoIsPlaying: Boolean = false,
  /** Auto-keyframe mode for Selective/Vignette inside video mode (defaults ON). */
  val videoAutoKeyframeEnabled: Boolean = true,
  /** Bumped when the preview source bitmap swaps during video scrubbing (keeps ZoomableCanvas alive). */
  val scrubFrameVersion: Long = 0L,
  /** Video export sheet lifecycle (Save to Movies/colorCrop / Share MP4). */
  val videoExport: VideoExportUiState = VideoExportUiState.Idle,
  /** Selected video export resolution preset. */
  val videoResolution: VideoResolutionPreset = VideoResolutionPreset.ORIGINAL,
  /** True while importing or extracting a video audio track on IO dispatcher. */
  val videoAudioBusy: Boolean = false,
  /** Error displayed inside VideoAudioSheet when import/extraction/preview fails. */
  val videoAudioError: String? = null,
  /** Monotonic bump fired on `ON_STOP` / `closeVideo` so `MediaPlayer` releases immediately. */
  val videoAudioStopToken: Long = 0L,
  // -- P4.4 Tool-specific option state --
  /** `color` tool: the selected hue band (0..7). */
  val activeColorBand: Int = 0,
  /** `colorGrade` tool: selected wheel zone (shadows/midtones/highlights). */
  val colorGradeZone: String = "shadows",
  /** `curves` tool: selected channel tab (rgb/r/g/b). */
  val curvesChannel: String = "rgb",
  /** `curves` tool: index of the selected spline point, or -1 when none. */
  val curvesSelectedPoint: Int = -1,
  /** `selective` tool: whether taps add a new point (true) or move the current one. */
  val selectiveAddMode: Boolean = true,
  /** `selective` tool: show the red mask overlay while dragging or when toggled on. */
  val showSelectiveMask: Boolean = false,
  /** `selective` tool: whether control-point badges/guides are drawn on the stage. */
  val showSelectivePoints: Boolean = true,
  /** `selective` tool: loupe position in image UV while dragging a point, null when idle. */
  val loupePosition: Pair<Float, Float>? = null,
  /** `doubleExposure` tool: whether the second-image picker is busy. */
  val busyPickingSecondImage: Boolean = false,
  /** `doubleExposure` tool: chosen second image reference (asset path or URI string). */
  val secondImageRef: String? = null,
  /** `brush` tool: live stroke capture counter (bumped per stroke point batch). */
  val strokeCaptureTick: Int = 0,
  /** `quick:<name>` or `saved:<name>` of the active Styles look, or null. */
  val activeLookId: String? = null,
  /** Layer ids owned by the active look, removed together when switching/toggling. */
  val activeLookLayerIds: Set<String> = emptySet(),
  /** Active Layer Mask brush editor session, or null outside mask mode. */
  val maskEditor: LayerMaskEditorState? = null,
  /** Available LUT presets (`None`, 8 built-in looks, and user-imported `.cube` LUTs). */
  val lutPresets: List<LutPreset> = BuiltInLuts.PRESETS,
  /** Error message shown when `.cube` LUT import fails validation. */
  val lutError: String? = null,
  /** Error message shown when Image Overlay import fails validation. */
  val overlayError: String? = null,
  /** Monotonic bump on LUT library delete/import so live caches refresh cleanly. */
  val lutLibraryVersion: Long = 0L,
  // -- H1: Non-destructive project persistence --
  /** Saved project id backing the open editor, or null for an unsaved/clean session. */
  val currentProjectId: String? = null,
  /** Soft notice shown in the editor (for example a missing video source fallback). */
  val projectNotice: String? = null,
  /** False when a reopened video project fell back to its saved reference frame. */
  val videoSourceAvailable: Boolean = true,
  // -- Multi-clip video projects --
  /** True while the Multi-Clip Timeline screen is shown instead of the editor. */
  val timelineVisible: Boolean = false,
  /** Total timeline duration of the multi-clip project in milliseconds. */
  val timelineDurationMs: Long = 0L,
) {
  /** Clips of the open multi-clip project (empty for single-video and photo sessions). */
  val clips: List<VideoClip> get() = videoSession?.clips ?: emptyList()
  /** Active clip id of the open multi-clip project, or null. */
  val activeClipId: String? get() = videoSession?.activeClipId
  /** True when the open session has a multi-clip timeline. */
  val isMultiClip: Boolean get() = videoSession?.clips?.isNotEmpty() == true
  val hasPhoto: Boolean get() = photo != null
  val hasVideo: Boolean get() = videoSession != null
  val isVideoMode: Boolean get() = videoSession != null
  val isEditingMask: Boolean get() = maskEditor != null
  /** Contextual keyframe timeline is visible ONLY for Selective and Vignette in video mode. */
  val showKeyframeTimeline: Boolean
    get() = videoSession != null && maskEditor == null && VideoModeSupport.isKeyframeTimelineTool(edit.activeTool?.tool)
  /** Contextual keyframe timeline inside Layer Mask mode (Video mode ONLY, never Photo mode). */
  val showMaskKeyframeTimeline: Boolean
    get() = videoSession != null && maskEditor != null
  /** True whenever the video keyframe timeline bar should be active/visible. */
  val showAnyKeyframeTimeline: Boolean
    get() = showKeyframeTimeline || showMaskKeyframeTimeline
  val activeVideoDurationMs: Long get() = videoSession?.durationMs ?: 0L
  val activeVideoKeyframes: List<KeyframeTrack> get() = videoSession?.keyframes ?: emptyList()
  val isComparingOriginal: Boolean get() = edit.compareOriginal
  val layers: List<EditLayer> get() = edit.layers
  val activeTool: ActiveToolDraft? get() = edit.activeTool
  val customLooks: List<SavedLook> get() = edit.customLooks
  val canUndo: Boolean get() = edit.canUndo
  val canRedo: Boolean get() = edit.canRedo

  val mode: EditorMode
    get() = when {
      photo == null -> EditorMode.EMPTY
      edit.activeTool != null -> EditorMode.ACTIVE_TOOL
      else -> EditorMode.IDLE
    }

  /** Divider in output UV, or null when split compare is off or no photo is open. */
  val splitX: Double?
    get() = if (splitCompareEnabled && photo != null) splitCompareX.toDouble() else null

  /** Back gesture has something to dismiss (frame picker, sheet, mask editor, active tool, video session). */
  val canHandleBack: Boolean
    get() = sheet != null || maskEditor != null || edit.activeTool != null || pendingVideoPicker != null || videoSession != null || photo != null || timelineVisible

  fun toolName(toolId: String): String = toolNames[toolId] ?: toolId

  /**
   * Keeps the active-look highlight honest across undo/redo, layer deletion and
   * photo changes: if any layer owned by the active look disappeared, clear it.
   */
  fun reconcileLook(): EditorUiState {
    if (activeLookId == null) return this
    val presentIds = edit.layers.mapTo(HashSet()) { it.id }
    val stillPresent = activeLookLayerIds.isNotEmpty() && activeLookLayerIds.all { it in presentIds }
    return if (stillPresent) this else copy(activeLookId = null, activeLookLayerIds = emptySet())
  }

  companion object {
    const val DEFAULT_SPLIT_X = 0.5f
    const val SPLIT_MIN = 0.02f
    const val SPLIT_MAX = 0.98f
  }
}
