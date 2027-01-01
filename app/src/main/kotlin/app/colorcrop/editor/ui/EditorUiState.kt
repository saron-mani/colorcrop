package app.colorcrop.editor.ui

import app.colorcrop.editor.engine.export.ExportFormat
import app.colorcrop.editor.engine.gpu.PreviewFrame
import app.colorcrop.editor.engine.io.DecodedImage
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.model.ActiveToolDraft
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.EditState
import app.colorcrop.editor.engine.model.SavedLook
import app.colorcrop.editor.engine.video.KeyframeTrack
import app.colorcrop.editor.engine.video.VideoEditState
import app.colorcrop.editor.engine.video.VideoMediaInfo
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.engine.video.VideoResolutionPreset
import app.colorcrop.editor.engine.video.VideoSessionMeta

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
  // -- V3 Video mode state --
  /** Active video edit session (legacy Media3 state). */
  val video: VideoEditState? = null,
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
  /** Whether the video layer/keyframe history has an undo/redo entry. */
  val videoCanUndo: Boolean = false,
  val videoCanRedo: Boolean = false,
  /** Video export sheet lifecycle (Save to Movies/colorCrop / Share MP4). */
  val videoExport: VideoExportUiState = VideoExportUiState.Idle,
  /** Selected video export resolution preset. */
  val videoResolution: VideoResolutionPreset = VideoResolutionPreset.ORIGINAL,
  /** Bumped when the published video frame snapshot changes (paused redraw). */
  val videoSnapshotVersion: Long = 0L,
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
) {
  val hasPhoto: Boolean get() = photo != null
  val hasVideo: Boolean get() = video != null || videoSession != null
  val isVideoMode: Boolean get() = videoSession != null
  /** Contextual keyframe timeline is visible ONLY for Selective and Vignette in video mode. */
  val showKeyframeTimeline: Boolean
    get() = videoSession != null && VideoModeSupport.isKeyframeTimelineTool(edit.activeTool?.tool)
  val activeVideoDurationMs: Long
    get() = videoSession?.durationMs ?: video?.video?.durationMs ?: 0L
  val activeVideoPlayheadMs: Long
    get() = if (videoSession != null) videoPlayheadMs else (video?.playheadMs ?: 0L)
  val activeVideoIsPlaying: Boolean
    get() = if (videoSession != null) videoIsPlaying else (video?.isPlaying ?: false)
  val activeVideoAutoKeyframe: Boolean
    get() = if (videoSession != null) videoAutoKeyframeEnabled else (video?.autoKeyframeEnabled ?: true)
  val activeVideoKeyframes: List<KeyframeTrack>
    get() = if (videoSession != null) videoSession.keyframes else (video?.keyframeTracks ?: emptyList())
  val isComparingOriginal: Boolean get() = edit.compareOriginal
  val layers: List<EditLayer> get() = edit.layers
  val activeTool: ActiveToolDraft? get() = edit.activeTool
  val customLooks: List<SavedLook> get() = edit.customLooks
  val canUndo: Boolean get() = edit.canUndo
  val canRedo: Boolean get() = edit.canRedo

  val mode: EditorMode
    get() = when {
      photo == null && video == null -> EditorMode.EMPTY
      edit.activeTool != null -> EditorMode.ACTIVE_TOOL
      else -> EditorMode.IDLE
    }

  /** Divider in output UV, or null when split compare is off or no photo is open. */
  val splitX: Double?
    get() = if (splitCompareEnabled && photo != null) splitCompareX.toDouble() else null

  /** Back gesture has something to dismiss (frame picker, sheet, active tool, video). */
  val canHandleBack: Boolean
    get() = sheet != null || edit.activeTool != null || pendingVideoPicker != null || video != null || videoSession != null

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
