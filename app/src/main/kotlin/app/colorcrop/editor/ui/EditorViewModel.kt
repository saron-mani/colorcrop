package app.colorcrop.editor.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.colorcrop.editor.engine.export.ExportAuxProvider
import app.colorcrop.editor.engine.export.GpuStageRenderer
import app.colorcrop.editor.engine.gpu.HardwarePreviewEngine
import app.colorcrop.editor.engine.gpu.PreviewEngine
import app.colorcrop.editor.engine.gpu.PreviewFrame
import app.colorcrop.editor.engine.gpu.PreviewRequest
import app.colorcrop.editor.engine.gpu.StackGeometry
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.io.OverlayImageStore
import app.colorcrop.editor.engine.io.OverlayTransform
import app.colorcrop.editor.engine.io.SamplePhoto
import app.colorcrop.editor.engine.io.SamplePhotos
import app.colorcrop.editor.engine.lut.BuiltInLuts
import app.colorcrop.editor.engine.lut.CubeLutException
import app.colorcrop.editor.engine.lut.LutCatalogStore
import app.colorcrop.editor.engine.lut.LutLibrary
import app.colorcrop.editor.engine.gpu.StackRenderer
import app.colorcrop.editor.engine.math.CropMath
import app.colorcrop.editor.engine.math.CropRect
import app.colorcrop.editor.engine.math.Homography
import app.colorcrop.editor.engine.math.PortraitMath
import app.colorcrop.editor.engine.math.SizeI
import app.colorcrop.editor.engine.math.WhiteBalanceMath
import app.colorcrop.editor.engine.model.ActiveToolDraft
import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.CanonicalSpecs
import app.colorcrop.editor.engine.model.CurveChannels
import app.colorcrop.editor.engine.model.CurvePoint
import app.colorcrop.editor.engine.model.CurvePresets
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.EditState
import app.colorcrop.editor.engine.model.JsonSupport
import app.colorcrop.editor.engine.model.FacePose
import app.colorcrop.editor.engine.model.HistoryState
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.LayerMask
import app.colorcrop.editor.engine.model.LayerMaskSupport
import app.colorcrop.editor.engine.model.LookStack
import app.colorcrop.editor.engine.model.ParamSpec
import app.colorcrop.editor.engine.model.Point2D
import app.colorcrop.editor.engine.model.TextRangeSupport
import app.colorcrop.editor.engine.model.AutoEnhance
import app.colorcrop.editor.engine.model.StackSerializer
import app.colorcrop.editor.engine.model.SavedLook
import app.colorcrop.editor.engine.model.SelectivePoint
import app.colorcrop.editor.engine.model.ToolCatalog
import app.colorcrop.editor.engine.model.bool
import app.colorcrop.editor.engine.model.cloneLayers
import app.colorcrop.editor.engine.model.newEntityId
import app.colorcrop.editor.engine.model.selectivePoints
import app.colorcrop.editor.engine.model.str
import app.colorcrop.editor.engine.project.ProjectDocument
import app.colorcrop.editor.engine.project.ProjectMediaType
import app.colorcrop.editor.engine.project.ProjectPhotoSource
import app.colorcrop.editor.engine.project.ProjectSourceProvider
import app.colorcrop.editor.engine.project.ProjectStore
import app.colorcrop.editor.engine.project.ProjectSummary
import app.colorcrop.editor.engine.video.AgslVideoExporter
import app.colorcrop.editor.engine.video.VideoCodecCapabilities
import app.colorcrop.editor.engine.video.AndroidVideoFrameScrubber
import app.colorcrop.editor.engine.video.AndroidVideoMediaLoader
import app.colorcrop.editor.engine.video.Keyframe
import app.colorcrop.editor.engine.video.KeyframeTrack
import app.colorcrop.editor.engine.video.KeyframeEvaluator
import app.colorcrop.editor.engine.video.MaskKeyframeEvaluator
import app.colorcrop.editor.engine.video.MaskStrokeKeyframe
import app.colorcrop.editor.engine.video.MediaUriClassifier
import app.colorcrop.editor.engine.video.MultiClipMath
import app.colorcrop.editor.engine.video.VideoAudioImporter
import app.colorcrop.editor.engine.video.VideoAudioMath
import app.colorcrop.editor.engine.video.VideoAudioTrack
import app.colorcrop.editor.engine.video.VideoClip
import app.colorcrop.editor.engine.video.VideoExportConfig
import app.colorcrop.editor.engine.video.VideoFrameScrubber
import app.colorcrop.editor.engine.video.VideoMemoryTrim
import app.colorcrop.editor.engine.video.VideoMediaInfo
import app.colorcrop.editor.engine.video.VideoMediaLoader
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.engine.video.VideoResolutionPreset
import app.colorcrop.editor.engine.video.VideoSessionMeta
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.roundToInt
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
  private val videoMediaLoader: VideoMediaLoader? = null,
  private val videoExporter: AgslVideoExporter? = null,
  private val videoShareStarter: ((Uri, String) -> Unit)? = null,
  private val videoScrubberFactory: ((VideoMediaInfo) -> VideoFrameScrubber)? = null,
  private val appContext: Context? = null,
  internal val previewAuxProvider: StackRenderer.AuxProvider = StackRenderer.DefaultAuxProvider(),
  private val lutLibrary: LutLibrary? = null,
  private val lutStore: LutCatalogStore? = null,
  private val overlayImageStore: OverlayImageStore? = null,
  private val audioImporter: VideoAudioImporter? = null,
  private val projectStore: ProjectStore? = null,
  private val projectSourceProvider: ProjectSourceProvider? = null,
) : ViewModel() {

  // -- H1: Non-destructive project persistence state --
  private data class PersistedPhoto(
    val projectId: String,
    val sourceKey: String,
    val source: ProjectPhotoSource,
  )

  private data class PersistedVideo(
    val projectId: String,
    val sourceKey: String,
    val file: String?,
    val uri: String,
    val available: Boolean,
    val refFrame: String?,
  )

  private data class PersistedAudio(
    val projectId: String,
    val sourcePath: String,
    val storedPath: String,
  )

  private data class VideoSourcePersist(
    val file: String?,
    val uri: String,
    val available: Boolean,
    val refFrame: String?,
  )

  private data class ProjectSignature(
    val sourceKey: String,
    val mediaType: ProjectMediaType,
    val layers: List<EditLayer>,
    val videoSourceKey: String?,
    val selectedFrameMs: Long,
    val keyframes: List<KeyframeTrack>,
    val maskKeyframes: Map<String, List<MaskStrokeKeyframe>>,
    val audioTrack: VideoAudioTrack?,
    val activeLookId: String?,
    val activeLookLayerIds: Set<String>,
    val clips: List<VideoClip>,
    val activeClipId: String?,
    val timelineDurationMs: Long,
  )

  private val _recentProjects = MutableStateFlow<List<ProjectSummary>>(emptyList())
  /** Saved projects for the Home Gallery, newest edit first. */
  val recentProjects: StateFlow<List<ProjectSummary>> = _recentProjects.asStateFlow()
  private val saveMutex = Mutex()
  private var autoSaveJob: Job? = null
  private var closeProjectJob: Job? = null
  private var lastAutoSaveSignature: ProjectSignature? = null
  private var projectEpoch: Long = 0L
  private var suppressAutoSave: Boolean = false
  private var persistedPhoto: PersistedPhoto? = null
  private var persistedVideo: PersistedVideo? = null
  private var persistedAudio: PersistedAudio? = null
  private val persistedClipFiles = HashMap<String, String>()

  // -- R2: Contextual keyframe timeline state (Selective / Vignette) --
  private data class ScrubRequest(val timeMs: Long, val exact: Boolean)
  private var videoFrameScrubber: VideoFrameScrubber? = null
  private var videoScrubChannel: Channel<ScrubRequest>? = null
  private var videoScrubJob: Job? = null
  private var videoPlayJob: Job? = null
  private var videoReferenceBitmap: Bitmap? = null
  private var sourceBitmapIsCachedScrubFrame: Boolean = false
  private var videoScrubActive: Boolean = false
  private var sessionToolUndoKeyframes: List<KeyframeTrack>? = null
  private var sessionMaskUndoKeyframes: Map<String, List<MaskStrokeKeyframe>>? = null
  private var sessionToolLayerId: String? = null
  private var applyingEvaluatedKeyframes: Boolean = false

  private val ownsRenderDispatcher = renderDispatcher is ExecutorCoroutineDispatcher
  private val toolNames: Map<String, String> = catalog.tools.associate { it.id to it.name }

  private val _uiState = MutableStateFlow(
    EditorUiState(
      toolNames = toolNames,
      lutPresets = lutLibrary?.listAllPresets() ?: lutStore?.listAllPresets() ?: BuiltInLuts.PRESETS,
    ),
  )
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
  /** Captured at scrub start so cumulative drag deltas never compound. */
  private var paramScrubStartValue: Double? = null
  private var paramScrubParamId: String? = null

  /** 800 ms floating HUD pill (#2E2E2E border, param name + live value). */
  private val HUD_DURATION_MS = 800L

  init {
    renderScope.launch {
      try {
        for (job in renderChannel) {
          renderJob(job)
        }
      } finally {
        releaseRenderResources()
      }
    }
    refreshRecentProjects()
  }

  /**
   * Releases the preview engine, the per-thread GPU stage pool and all owned
   * bitmaps. Runs on the render thread after the render loop exits so an
   * in-flight render can never touch a recycled bitmap, and so the render
   * thread's pooled `ImageReader`/`HardwareRenderer` is disposed on the thread
   * that owns it.
   */
  private fun releaseRenderResources() {
    GpuStageRenderer.closeCurrentThread()
    try {
      previewEngine.close()
    } catch (_: Throwable) {
      // Best-effort cleanup during ViewModel teardown.
    }
    val source = sourceBitmap
    val isCachedScrub = sourceBitmapIsCachedScrubFrame
    sourceBitmap = null
    sourceBitmapIsCachedScrubFrame = false
    val ref = videoReferenceBitmap
    videoReferenceBitmap = null
    if (!isCachedScrub && source != null && !source.isRecycled) source.recycle()
    if (ref != null && ref !== source && !ref.isRecycled) ref.recycle()
    while (true) {
      val retired = retiredSources.poll() ?: break
      if (!retired.isRecycled) retired.recycle()
    }
    val previewBitmap = _uiState.value.preview?.bitmap
    if (previewBitmap != null && previewBitmap !== source && previewBitmap !== ref && !previewBitmap.isRecycled) {
      previewBitmap.recycle()
    }
    if (ownsRenderDispatcher) {
      (renderDispatcher as? ExecutorCoroutineDispatcher)?.close()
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
    } else if (frame?.bitmap != null && frame.bitmap !== sourceBitmap && frame.bitmap !== videoReferenceBitmap) {
      // Superseded or dropped frame: own the bitmap and release it eagerly.
      val dropped = frame.bitmap
      if (!dropped.isRecycled) dropped.recycle()
    }
    drainRetiredSources()
  }

  private fun drainRetiredSources() {
    val current = sourceBitmap
    val ref = videoReferenceBitmap
    while (true) {
      val retired = retiredSources.peek() ?: break
      if (retired === current || retired === ref) break
      retiredSources.poll()
      if (!retired.isRecycled) retired.recycle()
    }
  }

  /**
   * Layers fed to the live preview. While the Crop tool is active the draft
   * crop layer keeps its rotate90 / straighten / flip transforms but renders
   * the full [0,1] frame, so the stage never shrinks or double-crops as the
   * crop rect changes. Apply/export still use the committed rect params.
   */
  private fun previewLayersFor(state: EditorUiState): List<EditLayer> {
    val edit = state.edit
    if (edit.compareOriginal) return emptyList()
    val maskEditor = state.maskEditor
    if (maskEditor != null) {
      val target = edit.layers.getOrNull(maskEditor.layerIndex)
      if (target != null) {
        return edit.layers.take(maskEditor.layerIndex) +
          target.copy(mask = maskEditor.effectiveMask, enabled = true)
      }
    }
    val draft = edit.activeTool
    if (draft != null && draft.tool == "crop") {
      val params = CropMath.uncroppedParams(draft.params)
      val idx = draft.editingIndex
      return if (idx != null && idx in edit.layers.indices) {
        edit.layers.mapIndexed { i, layer ->
          if (i == idx) layer.copy(tool = draft.tool, params = params) else layer
        }
      } else {
        edit.layers + EditLayer(
          id = EditState.DRAFT_LAYER_ID,
          tool = draft.tool,
          params = params,
          enabled = true,
        )
      }
    }
    return edit.previewLayers
  }

  /**
   * Applies [transform]. When [render] is true, bumps the request sequence
   * before mutating so an in-flight frame for the old state cannot be posted
   * over the new one, then queues a conflated latest-wins render request.
   */
  private var liveMode = false

  private fun updateState(
    render: Boolean = false,
    forceRender: Boolean = false,
    transform: (EditorUiState) -> EditorUiState,
  ) {
    val beforeState = _uiState.value
    val beforeDraft = beforeState.edit.activeTool
    val seq = if (render) latestRenderSeq.incrementAndGet() else 0L
    _uiState.update(transform)
    // Auto-keyframe / point re-index for Selective & Vignette in the unified video session.
    val preSessionSync = _uiState.value
    if (!applyingEvaluatedKeyframes && preSessionSync.showKeyframeTimeline) {
      val afterDraft = preSessionSync.edit.activeTool
      if (beforeDraft != null && afterDraft != null && beforeDraft.tool == afterDraft.tool) {
        val recorded = recordSessionKeyframesDiff(preSessionSync, beforeDraft, afterDraft)
        if (recorded !== preSessionSync) {
          _uiState.update { it.copy(videoSession = recorded.videoSession) }
        }
      }
    }
    maybeScheduleAutoSave(_uiState.value)
    if (!render) return
    val state = _uiState.value
    // While the live zero-copy RenderEffect path is active, param updates
    // must not queue redundant offscreen preview renders (Step 2/3: zero
    // redundant renders while live). Only the transition into / out of the
    // live mode queues a render.
    val wasLive = liveMode
    val nowLive = LiveToolSupport.isLiveActive(state)
    liveMode = nowLive
    if (!forceRender && nowLive && wasLive) return
    val photo = state.photo ?: return
    // When transitioning into the live mode (or swapping a scrubbed video frame),
    // render only the prefix layers (the base); the active draft is applied on
    // top via the live zero-copy RenderEffect path (never passed into the
    // offscreen prefix render while live mode is active).
    val layers = if (nowLive && (!wasLive || forceRender)) {
      LiveToolSupport.prefixLayers(state)
    } else {
      previewLayersFor(state)
    }
    val sourceKey = if (state.scrubFrameVersion > 0L) {
      "${photo.source}#${state.sourceVersion}#s${state.scrubFrameVersion}"
    } else {
      "${photo.source}#${state.sourceVersion}"
    }
    val request = PreviewRequest(
      sourceKey = sourceKey,
      sourceWidth = photo.previewWidth,
      sourceHeight = photo.previewHeight,
      layers = layers,
      scrubbing = state.isScrubbing || videoScrubActive,
      splitCompareX = state.splitX,
      forceMaskLayerId = if (!nowLive) state.maskEditor?.layerId else null,
    )
    renderChannel.trySend(RenderJob(seq, request, sourceBitmap))
  }

  // ------------------------------------------------------------------
  // Photo loading
  // ------------------------------------------------------------------

  /** Opens a picked content URI or bundled asset; resets history on success. */
  fun loadPhoto(source: ImageSource, sample: SamplePhoto? = null) {
    // Save the project currently open in the editor before switching media.
    if (_uiState.value.photo != null || _uiState.value.timelineVisible) flushSaveCurrentProject()
    val generation = ++loadGeneration
    updateState {
      it.copy(loadingPhoto = true, photoError = null, sheet = null)
    }
    viewModelScope.launch {
      try {
        val data = withContext(ioDispatcher) { photoLoader.load(source, sample) }
        if (generation != loadGeneration) {
          // Photo was superseded or the ViewModel cleared while decoding:
          // release the freshly decoded bitmap instead of leaking it to GC.
          data.bitmap?.let { if (!it.isRecycled) it.recycle() }
          return@launch
        }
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

  private fun applyLoadedPhoto(
    data: LoadedPhotoData,
    restoreLayers: List<EditLayer> = emptyList(),
    restoreProjectId: String? = null,
    displayNameOverride: String? = null,
    restoreLookId: String? = null,
    restoreLookLayerIds: Set<String> = emptySet(),
  ) {
    releaseVideoScrubberSession(restoreReference = false)
    val previous = sourceBitmap
    val previousCached = sourceBitmapIsCachedScrubFrame
    sourceBitmap = data.bitmap
    sourceBitmapIsCachedScrubFrame = false
    if (!previousCached && previous != null && previous !== data.bitmap) {
      retiredSources.add(previous)
    }
    val loadedPhoto = if (displayNameOverride != null) {
      data.photo.copy(displayName = displayNameOverride)
    } else {
      data.photo
    }
    updateState(render = true) { s ->
      s.copy(
        photo = loadedPhoto,
        sourceVersion = s.sourceVersion + 1,
        scrubFrameVersion = 0L,
        loadingPhoto = false,
        photoError = null,
        edit = s.edit.withPhotoLayers(restoreLayers),
        sheet = null,
        activeLookId = restoreLookId,
        activeLookLayerIds = restoreLookLayerIds,
        showParamMenu = false,
        eyedropperActive = false,
        loupePosition = null,
        showSelectiveMask = false,
        showSelectivePoints = true,
        selectiveAddMode = true,
        bottomTab = BottomTab.TOOLS,
        splitCompareEnabled = false,
        splitCompareX = EditorUiState.DEFAULT_SPLIT_X,
        isScrubbing = false,
        preview = null,
        previewError = null,
        export = ExportUiState.Idle,
        pendingVideoPicker = null,
        pendingVideoPickerInitialMs = 0L,
        videoSession = null,
        videoPlayheadMs = 0L,
        videoIsPlaying = false,
        videoAutoKeyframeEnabled = true,
        videoError = null,
        maskEditor = null,
        currentProjectId = restoreProjectId,
        projectNotice = null,
        videoSourceAvailable = true,
      )
    }
    resetPersistenceTracking()
  }

  fun dismissError() {
    updateState {
      it.copy(
        photoError = null,
        previewError = null,
        videoError = null,
        lutError = null,
        overlayError = null,
        projectNotice = null,
      )
    }
  }

  /** Selects a built-in or user-imported 3D `.cube` LUT on the active `lut` draft. */
  fun setLutPreset(lutId: String) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "lut") return
    val normalized = lutId.trim().ifEmpty { BuiltInLuts.NONE_ID }
    updateDraftParams(linkedMapOf("lutId" to normalized))
  }

  /** Imports a `.cube` 3D LUT from a Storage Access Framework URI on IO dispatcher. */
  fun importLutUri(uri: Uri) {
    val lib = lutLibrary
    if (lib == null) {
      updateState { it.copy(lutError = "LUT import is unavailable") }
      return
    }
    viewModelScope.launch {
      try {
        val preset = withContext(ioDispatcher) { lib.importFromUri(uri) }
        val allPresets = withContext(ioDispatcher) { lib.listAllPresets() }
        updateState(render = true) { s ->
          val activeDraft = s.edit.activeTool
          val nextEdit = if (activeDraft?.tool == "lut") {
            s.edit.updateDraftParams(linkedMapOf("lutId" to preset.id))
          } else {
            s.edit
          }
          s.copy(
            lutPresets = allPresets,
            lutError = null,
            lutLibraryVersion = s.lutLibraryVersion + 1,
            edit = nextEdit,
          )
        }
        showHud("Imported ${preset.name}")
      } catch (c: CancellationException) {
        throw c
      } catch (e: CubeLutException) {
        updateState { it.copy(lutError = e.message ?: "Invalid .cube LUT file") }
      } catch (t: Throwable) {
        updateState { it.copy(lutError = t.message ?: "Could not import LUT file") }
      }
    }
  }

  /** Deletes a user-imported custom LUT; falls back to `None` if active on the draft. */
  fun deleteCustomLut(id: String): Boolean {
    if (!id.startsWith("custom_")) return false
    val lib = lutLibrary
    val store = lutStore
    val deleted = when {
      lib != null -> lib.deleteCustomLut(id)
      store != null -> store.deleteCustomLut(id)
      else -> false
    }
    if (!deleted) return false
    val allPresets = lib?.listAllPresets() ?: store?.listAllPresets() ?: BuiltInLuts.PRESETS
    updateState(render = true) { s ->
      val activeDraft = s.edit.activeTool
      val nextEdit = if (activeDraft?.tool == "lut" && activeDraft.params.str("lutId") == id) {
        s.edit.updateDraftParams(linkedMapOf("lutId" to BuiltInLuts.NONE_ID))
      } else {
        s.edit
      }
      s.copy(
        lutPresets = allPresets,
        lutLibraryVersion = s.lutLibraryVersion + 1,
        edit = nextEdit,
      )
    }
    showHud("Deleted custom LUT")
    return true
  }

  fun dismissLutError() {
    updateState { it.copy(lutError = null) }
  }

  /** Shows a photo-level error banner (for example a failed share import). */
  fun showPhotoError(message: String) {
    updateState { it.copy(photoError = message) }
  }

  // ------------------------------------------------------------------
  // Video mode session (V3)
  // ------------------------------------------------------------------

  /** Opens a picked video URI; loads metadata via [VideoMediaLoader]. */
  fun openVideo(uri: Uri) = openVideoString(uri.toString())

  /** String-URI entry point for [openVideo] (also JVM-test friendly). */
  internal fun openVideoString(uri: String) {
    if (_uiState.value.photo != null || _uiState.value.timelineVisible) flushSaveCurrentProject()
    val loader = videoMediaLoader
    if (loader == null) {
      logVideoError("Video import is unavailable for $uri", null)
      showVideoError("Video import is unavailable")
      return
    }
    updateState { it.copy(videoError = null, photoError = null) }
    val generation = ++loadGeneration
    viewModelScope.launch {
      val info = try {
        withContext(ioDispatcher) { loader.load(uri) }
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        if (generation != loadGeneration) return@launch
        logVideoError("openVideo failed for $uri", t)
        val reason = t.message?.takeIf { it.isNotBlank() }
        showVideoError(if (reason != null) "Could not open video: $reason" else "Could not open video")
        return@launch
      }
      if (generation != loadGeneration) return@launch
      openVideoFramePickerFor(info, initialMs = 0L)
    }
  }

  /** Opens the frame picker for the active video session (Change Frame action). */
  fun openVideoFramePicker() {
    val session = _uiState.value.videoSession ?: return
    openVideoFramePickerFor(session.toMediaInfo(), initialMs = session.selectedFrameMs)
  }

  private fun openVideoFramePickerFor(info: VideoMediaInfo, initialMs: Long) {
    val clamped = initialMs.coerceIn(0L, info.durationMs.coerceAtLeast(0L))
    updateState {
      it.copy(
        sheet = null,
        pendingVideoPicker = info,
        pendingVideoPickerInitialMs = clamped,
        videoError = null,
        photoError = null,
      )
    }
  }

  /** Dismisses the frame picker without altering the current photo or video session. */
  fun cancelVideoFramePicker() {
    if (_uiState.value.pendingVideoPicker == null) return
    updateState {
      it.copy(pendingVideoPicker = null, pendingVideoPickerInitialMs = 0L)
    }
  }

  /**
   * Commits the frame chosen in [app.colorcrop.editor.ui.video.VideoFramePickerScreen]
   * directly into the existing photo editor (`HardwarePreviewEngine` +
   * `LiveRenderEffect`) while retaining [VideoSessionMeta] in state.
   */
  fun confirmVideoFrame(info: VideoMediaInfo, frameMs: Long, frameBitmap: Bitmap?) {
    confirmVideoFrame(info, frameMs, frameBitmap, ImageSource.ContentUri(Uri.parse(info.uri)))
  }

  /** Internal overload accepting an explicit [ImageSource] for pure JVM tests. */
  internal fun confirmVideoFrame(
    info: VideoMediaInfo,
    frameMs: Long,
    frameBitmap: Bitmap?,
    frameSource: ImageSource,
  ) {
    loadGeneration++
    val currentSession = _uiState.value.videoSession
    val sameClip = currentSession != null && currentSession.uri == info.uri
    if (!sameClip && _uiState.value.photo != null) flushSaveCurrentProject()
    val clampedMs = frameMs.coerceIn(0L, info.durationMs.coerceAtLeast(0L))
    val displayW = info.displayWidth.takeIf { it > 0 } ?: frameBitmap?.width?.takeIf { it > 0 } ?: 1
    val displayH = info.displayHeight.takeIf { it > 0 } ?: frameBitmap?.height?.takeIf { it > 0 } ?: 1
    val previewW = frameBitmap?.width?.takeIf { it > 0 } ?: displayW
    val previewH = frameBitmap?.height?.takeIf { it > 0 } ?: displayH
    val loadedPhoto = LoadedPhoto(
      source = frameSource,
      displayName = info.displayName,
      sourceWidth = displayW,
      sourceHeight = displayH,
      previewWidth = previewW,
      previewHeight = previewH,
      sampleId = null,
    )
    val currentRef = videoReferenceBitmap
    releaseVideoScrubberSession(restoreReference = false)
    val previous = sourceBitmap
    val previousCached = sourceBitmapIsCachedScrubFrame
    sourceBitmap = frameBitmap
    sourceBitmapIsCachedScrubFrame = false
    if (!previousCached && previous != null && previous !== frameBitmap) {
      retiredSources.add(previous)
    }
    if (currentRef != null && currentRef !== previous && currentRef !== frameBitmap) {
      retiredSources.add(currentRef)
    }
    if (!sameClip) {
      exportJob?.cancel()
      exportJob = null
      runCatching { videoExporter?.cancel() }
    }
    liveMode = false
    updateState(render = true) { s ->
      if (sameClip) {
        s.copy(
          photo = loadedPhoto,
          sourceVersion = s.sourceVersion + 1,
          scrubFrameVersion = 0L,
          loadingPhoto = false,
          photoError = null,
          preview = null,
          previewError = null,
          pendingVideoPicker = null,
          pendingVideoPickerInitialMs = 0L,
          videoSession = currentSession.copy(
            durationMs = info.durationMs,
            fps = info.frameRate,
            width = info.width,
            height = info.height,
            rotation = info.rotationDegrees,
            selectedFrameMs = clampedMs,
            displayName = info.displayName,
          ),
          videoPlayheadMs = clampedMs,
          videoIsPlaying = false,
          videoError = null,
          sheet = null,
          edit = s.edit.setCompareOriginal(false).cancelActiveTool(),
          isScrubbing = false,
          showParamMenu = false,
          eyedropperActive = false,
          loupePosition = null,
          showSelectiveMask = false,
          showSelectivePoints = true,
          maskEditor = null,
        )
      } else {
        s.copy(
          photo = loadedPhoto,
          sourceVersion = s.sourceVersion + 1,
          scrubFrameVersion = 0L,
          loadingPhoto = false,
          photoError = null,
          preview = null,
          previewError = null,
          edit = s.edit
            .withPhotoLayers(emptyList())
            .setCompareOriginal(false)
            .cancelActiveTool(),
          sheet = null,
          activeLookId = null,
          activeLookLayerIds = emptySet(),
          showParamMenu = false,
          eyedropperActive = false,
          loupePosition = null,
          showSelectiveMask = false,
          showSelectivePoints = true,
          selectiveAddMode = true,
          bottomTab = BottomTab.TOOLS,
          splitCompareEnabled = false,
          splitCompareX = EditorUiState.DEFAULT_SPLIT_X,
          isScrubbing = false,
          export = ExportUiState.Idle,
          pendingVideoPicker = null,
          pendingVideoPickerInitialMs = 0L,
          videoSession = VideoSessionMeta.fromMediaInfo(info, selectedFrameMs = clampedMs),
          videoPlayheadMs = clampedMs,
          videoIsPlaying = false,
          videoAutoKeyframeEnabled = true,
          videoResolution = VideoCodecCapabilities.defaultPresetFor(displayW, displayH, info.frameRate),
          videoError = null,
          videoExport = VideoExportUiState.Idle,
          maskEditor = null,
          timelineVisible = false,
          timelineDurationMs = 0L,
          currentProjectId = null,
          projectNotice = null,
          videoSourceAvailable = true,
        )
      }
    }
    if (!sameClip) resetPersistenceTracking()
  }

  /** Logs video-path failures to logcat (tag `ColorCropVideo`). */
  private fun logVideoError(message: String, error: Throwable?) {
    runCatching {
      if (error != null) android.util.Log.e("ColorCropVideo", message, error)
      else android.util.Log.e("ColorCropVideo", message)
    }
  }

  fun closeVideo() {
    val closingState = _uiState.value
    if (closingState.photo != null && closingState.videoSession != null) flushSaveCurrentProject()
    exportJob?.cancel()
    exportJob = null
    runCatching { videoExporter?.cancel() }
    val clearingSession = _uiState.value.videoSession != null
    val oldAudioPath = _uiState.value.videoSession?.audioTrack?.cachedFilePath
    val currentRef = videoReferenceBitmap
    releaseVideoScrubberSession(restoreReference = false)
    if (clearingSession) {
      val previous = sourceBitmap
      val previousCached = sourceBitmapIsCachedScrubFrame
      sourceBitmap = null
      sourceBitmapIsCachedScrubFrame = false
      if (!previousCached && previous != null) retiredSources.add(previous)
      if (currentRef != null && currentRef !== previous) retiredSources.add(currentRef)
      liveMode = false
    }
    if (oldAudioPath != null) {
      val importer = audioImporter
      viewModelScope.launch(ioDispatcher) { importer?.deleteFileSafely(oldAudioPath) }
    }
    updateState { s ->
      s.copy(
        photo = if (clearingSession) null else s.photo,
        preview = if (clearingSession) null else s.preview,
        previewError = if (clearingSession) null else s.previewError,
        scrubFrameVersion = if (clearingSession) 0L else s.scrubFrameVersion,
        videoSession = null,
        videoPlayheadMs = 0L,
        videoIsPlaying = false,
        videoAutoKeyframeEnabled = true,
        videoAudioBusy = false,
        videoAudioError = null,
        videoAudioStopToken = s.videoAudioStopToken + 1,
        pendingVideoPicker = null,
        pendingVideoPickerInitialMs = 0L,
        // Reset export preset when closing the video session.
        videoResolution = VideoResolutionPreset.ORIGINAL,
        videoError = null,
        videoExport = VideoExportUiState.Idle,
        timelineVisible = if (clearingSession) false else s.timelineVisible,
        timelineDurationMs = if (clearingSession) 0L else s.timelineDurationMs,
        currentProjectId = if (clearingSession) null else s.currentProjectId,
        projectNotice = if (clearingSession) null else s.projectNotice,
        videoSourceAvailable = if (clearingSession) true else s.videoSourceAvailable,
        sheet = if (s.sheet == EditorSheet.Export) null else s.sheet,
        edit = if (clearingSession) {
          s.edit.withPhotoLayers(emptyList()).setCompareOriginal(false).cancelActiveTool()
        } else {
          s.edit.setCompareOriginal(false).cancelActiveTool()
        },
        activeLookId = if (clearingSession) null else s.activeLookId,
        activeLookLayerIds = if (clearingSession) emptySet() else s.activeLookLayerIds,
        splitCompareEnabled = if (clearingSession) false else s.splitCompareEnabled,
        isScrubbing = false,
        showParamMenu = false,
        eyedropperActive = false,
        loupePosition = null,
        showSelectiveMask = false,
        maskEditor = null,
      )
    }
    if (clearingSession) resetPersistenceTracking()
  }

  fun showVideoError(message: String) {
    logVideoError(message, null)
    updateState { s ->
      s.copy(
        videoError = message,
        photoError = message,
      )
    }
  }

  fun dismissVideoError() {
    updateState { it.copy(videoError = null) }
  }

  /** Opens the video export sheet (reuses the shared sheet slot). */
  fun openVideoExportSheet() {
    if (_uiState.value.videoSession == null) return
    updateState {
      it.copy(
        sheet = EditorSheet.Export,
        videoExport = if (it.videoExport is VideoExportUiState.Progress) it.videoExport else VideoExportUiState.Idle,
      )
    }
  }

  /**
   * Adds a keyframe at the playhead for the active Selective/Vignette layer
   * when none exists there, or removes every keyframe at the playhead for
   * that layer. Returns true when something changed.
   */
  fun toggleVideoKeyframeAtPlayhead(): Boolean {
    val state = _uiState.value
    val session = state.videoSession ?: return false
    if (state.showMaskKeyframeTimeline) {
      val editor = state.maskEditor ?: return false
      val head = state.videoPlayheadMs.coerceIn(0L, session.durationMs.coerceAtLeast(0L))
      val nextMap = if (MaskKeyframeEvaluator.hasKeyframeAt(session.maskKeyframes, editor.layerId, head)) {
        MaskKeyframeEvaluator.removeKeyframeAt(session.maskKeyframes, editor.layerId, head)
      } else {
        MaskKeyframeEvaluator.upsertKeyframe(
          session.maskKeyframes,
          editor.layerId,
          MaskStrokeKeyframe(
            timeMs = head,
            strokes = editor.draftMask.strokes,
            offsetX = editor.draftMask.offsetX,
            offsetY = editor.draftMask.offsetY,
            inverted = editor.draftMask.inverted,
          ),
        )
      }
      updateState { s ->
        val vs = s.videoSession ?: return@updateState s
        s.copy(videoSession = vs.copy(maskKeyframes = nextMap))
      }
      return true
    }
    if (!state.showKeyframeTimeline) return false
    val layerId = activeVideoKeyframeLayerId(state) ?: return false
    val draft = state.edit.activeTool ?: return false
    val head = state.videoPlayheadMs.coerceIn(0L, session.durationMs.coerceAtLeast(0L))
    if (KeyframeEvaluator.hasKeyframeAt(session.keyframes, layerId, head)) {
      updateState { s ->
        val vs = s.videoSession ?: return@updateState s
        s.copy(videoSession = vs.copy(keyframes = KeyframeEvaluator.removeLayerKeyframesAt(vs.keyframes, layerId, head)))
      }
      return true
    }
    val spec = catalog.tool(draft.tool) ?: return false
    val param = spec.params.getOrNull(resolvedActiveParamIndex(state, draft.tool)) ?: return false
    val key = if (draft.tool == "selective" && param.id in SELECTIVE_POINT_KEYS) {
      val points = draft.params.selectivePoints()
      val idx = draftPointIndex(draft)
      if (idx !in points.indices) return false
      KeyframeEvaluator.selectivePointKey(idx, param.id)
    } else {
      param.id
    }
    val value = activeParamValue(param, draft)
    updateState { s ->
      val vs = s.videoSession ?: return@updateState s
      val updated = KeyframeEvaluator.upsertKeyframe(
        vs.keyframes,
        layerId,
        key,
        Keyframe(timeMs = head, value = value),
      )
      s.copy(videoSession = vs.copy(keyframes = updated))
    }
    return true
  }

  fun setVideoResolution(preset: VideoResolutionPreset) {
    updateState { it.copy(videoResolution = preset) }
  }

  fun setVideoAutoKeyframe(enabled: Boolean) {
    if (_uiState.value.videoSession == null) return
    updateState { it.copy(videoAutoKeyframeEnabled = enabled) }
  }

  fun toggleVideoPlayback() {
    val state = _uiState.value
    if (state.videoSession == null || !state.showAnyKeyframeTimeline) return
    if (state.videoIsPlaying) {
      pauseVideoPlayback(refineExact = true)
    } else {
      startSessionVideoPlayback()
    }
  }

  /** Stops playback (used on natural end, drag start and app background/stop). */
  fun pauseVideoPlayback(refineExact: Boolean = false) {
    val state = _uiState.value
    if (state.videoSession == null) return
    videoPlayJob?.cancel()
    videoPlayJob = null
    if (state.videoIsPlaying) {
      updateState { it.copy(videoIsPlaying = false) }
    }
    if (refineExact && state.showAnyKeyframeTimeline) {
      requestScrubFrame(state.videoPlayheadMs, exact = true)
    }
  }

  /**
   * Seeks the playhead, clamped to the clip range. Evaluates
   * [KeyframeEvaluator] / [MaskKeyframeEvaluator] immediately and fetches the frame via
   * [VideoFrameScrubber] (`exact = false` while dragging for
   * `OPTION_CLOSEST_SYNC`, `exact = true` on release/keyframe jump).
   */
  fun setVideoPlayhead(ms: Long, exact: Boolean = true) {
    val state = _uiState.value
    val session = state.videoSession ?: return
    if (!state.showAnyKeyframeTimeline) return
    val duration = session.durationMs.coerceAtLeast(0L)
    val clamped = ms.coerceIn(0L, duration)
    if (clamped != state.videoPlayheadMs) {
      applyEvaluatedDraftAt(clamped)
    }
    requestScrubFrame(clamped, exact = exact)
  }

  private fun startSessionVideoPlayback() {
    val state = _uiState.value
    val session = state.videoSession ?: return
    if (!state.showAnyKeyframeTimeline) return
    val duration = session.durationMs.coerceAtLeast(0L)
    if (duration <= 0L) return
    videoPlayJob?.cancel()
    if (state.videoPlayheadMs >= duration) {
      applyEvaluatedDraftAt(0L)
    }
    updateState { it.copy(videoIsPlaying = true) }
    videoPlayJob = viewModelScope.launch {
      try {
        while (isActive) {
          delay(PLAY_STEP_MS)
          val cur = _uiState.value
          if (!cur.videoIsPlaying || !cur.showAnyKeyframeTimeline || cur.videoSession == null) break
          val curDur = cur.videoSession.durationMs.coerceAtLeast(0L)
          val nextMs = (cur.videoPlayheadMs + PLAY_STEP_MS).coerceAtMost(curDur)
          applyEvaluatedDraftAt(nextMs)
          val reachedEnd = nextMs >= curDur
          val frame = ensureVideoFrameScrubber(cur.videoSession)?.getFrame(nextMs, exact = reachedEnd)
          if (!isActive || !_uiState.value.showAnyKeyframeTimeline) break
          if (frame != null) {
            swapScrubSourceBitmap(frame, scrubbing = !reachedEnd)
          }
          if (reachedEnd) {
            updateState { it.copy(videoIsPlaying = false) }
            break
          }
        }
      } finally {
        if (_uiState.value.videoIsPlaying) {
          _uiState.update { it.copy(videoIsPlaying = false) }
        }
      }
    }
  }

  private fun applyEvaluatedDraftAt(timeMs: Long) {
    val state = _uiState.value
    val session = state.videoSession ?: return
    val maskEditor = state.maskEditor
    if (maskEditor != null) {
      val kfs = session.maskKeyframes[maskEditor.layerId].orEmpty()
      val evaluated = if (kfs.isNotEmpty()) {
        MaskKeyframeEvaluator.evaluateMask(maskEditor.draftMask, kfs, timeMs)
      } else {
        maskEditor.draftMask
      }
      // Render live GPU mask preview immediately without re-queuing offscreen renders on live tools.
      updateState(render = !LiveToolSupport.isLiveActive(state)) { s ->
        val cur = s.maskEditor ?: return@updateState s
        s.copy(
          videoPlayheadMs = timeMs,
          maskEditor = if (evaluated != null && evaluated != cur.draftMask) {
            cur.copy(draftMask = evaluated, activeStroke = null)
          } else {
            cur
          },
        )
      }
      return
    }
    val draft = state.edit.activeTool ?: return
    val layerId = activeVideoKeyframeLayerId(state)
    val evaluatedDraft = if (layerId != null) {
      evaluateSessionDraft(draft, session.keyframes, layerId, timeMs)
    } else {
      draft
    }
    applyingEvaluatedKeyframes = true
    try {
      updateState(render = false) { s ->
        if (!s.showKeyframeTimeline) s
        else s.copy(
          videoPlayheadMs = timeMs,
          edit = if (evaluatedDraft !== s.edit.activeTool) {
            s.edit.copy(activeTool = evaluatedDraft)
          } else {
            s.edit
          },
        )
      }
    } finally {
      applyingEvaluatedKeyframes = false
    }
  }

  private fun ensureVideoFrameScrubber(session: VideoSessionMeta): VideoFrameScrubber? {
    videoFrameScrubber?.let { return it }
    val factory = videoScrubberFactory ?: return null
    return factory(session.toMediaInfo()).also { videoFrameScrubber = it }
  }

  private fun requestScrubFrame(timeMs: Long, exact: Boolean) {
    val state = _uiState.value
    val session = state.videoSession ?: return
    if (!state.showAnyKeyframeTimeline) return
    if (videoScrubberFactory == null && videoFrameScrubber == null) return
    val channel = videoScrubChannel ?: Channel<ScrubRequest>(Channel.CONFLATED).also { ch ->
      videoScrubChannel = ch
      videoScrubJob = viewModelScope.launch {
        for (req in ch) {
          val cur = _uiState.value
          val vs = cur.videoSession ?: break
          if (!cur.showAnyKeyframeTimeline) break
          val scrubber = ensureVideoFrameScrubber(vs) ?: continue
          val frame = try {
            scrubber.getFrame(req.timeMs, req.exact)
          } catch (c: CancellationException) {
            throw c
          } catch (_: Throwable) {
            null
          }
          if (frame != null && _uiState.value.showAnyKeyframeTimeline) {
            swapScrubSourceBitmap(frame, scrubbing = !req.exact)
          }
        }
      }
    }
    channel.trySend(ScrubRequest(timeMs, exact))
  }

  private fun swapScrubSourceBitmap(frame: Bitmap, scrubbing: Boolean) {
    if (frame.isRecycled) return
    sourceBitmap = frame
    sourceBitmapIsCachedScrubFrame = true
    videoScrubActive = scrubbing
    updateState(render = true, forceRender = true) { s ->
      if (!s.showAnyKeyframeTimeline) s
      else s.copy(scrubFrameVersion = s.scrubFrameVersion + 1)
    }
  }

  private fun stopVideoScrubWorker() {
    videoPlayJob?.cancel()
    videoPlayJob = null
    videoScrubJob?.cancel()
    videoScrubJob = null
    videoScrubChannel?.close()
    videoScrubChannel = null
    videoScrubActive = false
  }

  private fun releaseVideoScrubberSession(restoreReference: Boolean): Boolean {
    stopVideoScrubWorker()
    videoFrameScrubber?.close()
    videoFrameScrubber = null
    sessionToolUndoKeyframes = null
    sessionMaskUndoKeyframes = null
    sessionToolLayerId = null
    val ref = videoReferenceBitmap
    videoReferenceBitmap = null
    val changedSource = restoreReference && sourceBitmapIsCachedScrubFrame && ref != null
    if (restoreReference && ref != null) {
      sourceBitmap = ref
      sourceBitmapIsCachedScrubFrame = false
    } else if (sourceBitmapIsCachedScrubFrame) {
      sourceBitmapIsCachedScrubFrame = false
    }
    return changedSource
  }

  /** Called on `ON_STOP`: pauses playback and drops the scrubber and 8-frame LRU cache safely. */
  fun onAppStop() {
    pauseVideoPlayback(refineExact = false)
    stopVideoScrubWorker()
    videoFrameScrubber?.close()
    videoFrameScrubber = null
    updateState { it.copy(videoAudioStopToken = it.videoAudioStopToken + 1) }
    val state = _uiState.value
    if (state.photo != null && state.edit.activeTool == null && state.maskEditor == null) {
      flushSaveCurrentProject()
    }
  }

  // ------------------------------------------------------------------
  // Multi-clip video projects (C1)
  // ------------------------------------------------------------------

  /** Opens 2+ picked videos as a new multi-clip timeline project (1 video keeps the single flow). */
  fun openMultiClipVideos(uris: List<Uri>) = openMultiClipUris(uris.map { it.toString() })

  /** String-URI entry point for [openMultiClipVideos] (also JVM-test friendly). */
  internal fun openMultiClipUris(uris: List<String>) {
    val cleaned = uris.filter { it.isNotBlank() }
    if (cleaned.isEmpty()) return
    if (cleaned.size == 1) {
      openVideoString(cleaned[0])
      return
    }
    val loader = videoMediaLoader
    if (loader == null) {
      showVideoError("Video import is unavailable")
      return
    }
    if (_uiState.value.photo != null || _uiState.value.timelineVisible) flushSaveCurrentProject()
    updateState { it.copy(videoError = null, photoError = null, loadingPhoto = true) }
    val generation = ++loadGeneration
    viewModelScope.launch {
      val infos = try {
        withContext(ioDispatcher) { cleaned.map { uri -> loader.load(uri) } }
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        if (generation != loadGeneration) return@launch
        logVideoError("openMultiClip failed", t)
        val reason = t.message?.takeIf { it.isNotBlank() }
        showVideoError(if (reason != null) "Could not open video: $reason" else "Could not open video")
        updateState { it.copy(loadingPhoto = false) }
        return@launch
      }
      if (generation != loadGeneration) return@launch
      val clips = ArrayList<VideoClip>(infos.size)
      for (info in infos) clips.add(MultiClipMath.clipFromMediaInfo(info, MultiClipMath.nextClipId(clips)))
      if (clips.isEmpty()) {
        updateState { it.copy(loadingPhoto = false) }
        return@launch
      }
      switchToTimeline(clips, clips.first().clipId, _uiState.value.videoSession)
      flushSaveCurrentProject()
    }
  }

  /** Adds one or more picked videos to the open video session and opens the timeline. */
  fun addVideoClipUris(uris: List<Uri>) = addVideoClipStrings(uris.map { it.toString() })

  /** String-URI entry point for [addVideoClipUris] (also JVM-test friendly). */
  internal fun addVideoClipStrings(uris: List<String>) {
    val cleaned = uris.filter { it.isNotBlank() }
    if (cleaned.isEmpty()) return
    val loader = videoMediaLoader
    if (loader == null) {
      showVideoError("Video import is unavailable")
      return
    }
    if (_uiState.value.videoSession == null) {
      openMultiClipUris(cleaned)
      return
    }
    updateState { it.copy(videoError = null) }
    viewModelScope.launch {
      val infos = try {
        withContext(ioDispatcher) { cleaned.map { uri -> loader.load(uri) } }
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        logVideoError("addVideoClip failed", t)
        showVideoError("Could not add clip: ${t.message ?: "unknown error"}")
        return@launch
      }
      appendClips(infos)
    }
  }

  /** Appends loaded clip metadata to the current session (promoting a single video first). */
  internal fun appendClips(infos: List<VideoMediaInfo>) {
    if (infos.isEmpty()) return
    val state = _uiState.value
    val session = state.videoSession ?: return
    val existing = if (session.clips.isEmpty()) {
      listOf(
        MultiClipMath.promoteSessionToClip(
          session = session,
          layers = if (state.photo != null) state.edit.layers else emptyList(),
          maskKeyframes = session.maskKeyframes,
        ),
      )
    } else {
      clipsWithActiveEdits(state)
    }
    val out = existing.toMutableList()
    for (info in infos) out.add(MultiClipMath.clipFromMediaInfo(info, MultiClipMath.nextClipId(out)))
    val newActiveId = out[existing.size].clipId
    switchToTimeline(out, newActiveId, session)
    flushSaveCurrentProject()
  }

  /** Flushes the active clip's edits back into the clips and opens the timeline screen. */
  fun openMultiClipTimeline() {
    val state = _uiState.value
    val session = state.videoSession ?: return
    if (state.edit.activeTool != null || state.maskEditor != null) return
    if (state.timelineVisible) return
    val clips = if (session.clips.isEmpty()) {
      if (state.photo == null) return
      listOf(MultiClipMath.promoteSessionToClip(session, state.edit.layers, session.maskKeyframes))
    } else {
      clipsWithActiveEdits(state)
    }
    val activeId = session.activeClipId?.takeIf { id -> clips.any { it.clipId == id } } ?: clips.first().clipId
    switchToTimeline(clips, activeId, session)
    flushSaveCurrentProject()
  }

  /** Flush-saves the timeline project and returns to the Home Gallery. */
  fun closeTimelineProject() {
    val state = _uiState.value
    if (!state.timelineVisible) return
    autoSaveJob?.cancel()
    autoSaveJob = null
    closeProjectJob?.cancel()
    closeProjectJob = viewModelScope.launch {
      val snapshot = _uiState.value
      if (projectStore != null && snapshot.edit.activeTool == null && snapshot.maskEditor == null &&
        hasPersistableContent(snapshot)
      ) {
        runCatching { persistSnapshot(snapshot, projectEpoch, updateCurrentId = false) }
      }
      clearWorkspace()
      refreshRecentProjects()
    }
  }

  /** Opens [clipId] for grading straight in the photo editor shell with its own stack. */
  fun gradeClip(clipId: String) {
    val state = _uiState.value
    val session = state.videoSession ?: return
    val clips = clipsWithActiveEdits(state)
    val target = clips.firstOrNull { it.clipId == clipId } ?: return
    if (state.photo != null && !state.timelineVisible && session.activeClipId == clipId) return
    val updatedSession = session.copy(clips = clips, activeClipId = target.clipId)
    val loader = videoMediaLoader
    val frameMs = target.clampedFrameMs.coerceIn(0L, target.sourceDurationMs.coerceAtLeast(0L))
    val generation = ++loadGeneration
    updateState { it.copy(loadingPhoto = true, videoError = null) }
    viewModelScope.launch {
      val frame = if (loader != null) {
        runCatching {
          withContext(ioDispatcher) { loader.frameBitmap(target.uri, frameMs, REF_FRAME_LONG_EDGE) }
        }.getOrNull()
      } else {
        null
      }
      if (generation != loadGeneration) {
        frame?.takeIf { !it.isRecycled }?.recycle()
        return@launch
      }
      applyClipGrading(updatedSession, target, frameMs, frame)
    }
  }

  private fun applyClipGrading(
    session: VideoSessionMeta,
    clip: VideoClip,
    frameMs: Long,
    frameBitmap: Bitmap?,
  ) {
    val displayW = clip.displayWidth.takeIf { it > 0 } ?: frameBitmap?.width?.takeIf { it > 0 } ?: 1
    val displayH = clip.displayHeight.takeIf { it > 0 } ?: frameBitmap?.height?.takeIf { it > 0 } ?: 1
    val previewW = frameBitmap?.width?.takeIf { it > 0 } ?: displayW
    val previewH = frameBitmap?.height?.takeIf { it > 0 } ?: displayH
    val frameSource = runCatching { ImageSource.ContentUri(Uri.parse(clip.uri)) }
      .getOrElse { ImageSource.Asset(clip.uri) }
    val loadedPhoto = LoadedPhoto(
      source = frameSource,
      displayName = clip.displayName,
      sourceWidth = displayW,
      sourceHeight = displayH,
      previewWidth = previewW,
      previewHeight = previewH,
      sampleId = null,
    )
    releaseVideoScrubberSession(restoreReference = false)
    val previous = sourceBitmap
    val previousCached = sourceBitmapIsCachedScrubFrame
    sourceBitmap = frameBitmap
    sourceBitmapIsCachedScrubFrame = false
    if (!previousCached && previous != null && previous !== frameBitmap) retiredSources.add(previous)
    val previousRef = videoReferenceBitmap
    if (previousRef != null && previousRef !== previous && previousRef !== frameBitmap) retiredSources.add(previousRef)
    videoReferenceBitmap = frameBitmap
    liveMode = false
    val activeSession = MultiClipMath.sessionMirroring(session, clip).copy(
      clips = session.clips,
      activeClipId = clip.clipId,
      selectedFrameMs = frameMs,
      durationMs = clip.sourceDurationMs,
    )
    suppressAutoSave = true
    try {
      updateState(render = true) { s ->
        s.copy(
          photo = loadedPhoto,
          sourceVersion = s.sourceVersion + 1,
          scrubFrameVersion = 0L,
          loadingPhoto = false,
          photoError = null,
          preview = null,
          previewError = null,
          pendingVideoPicker = null,
          pendingVideoPickerInitialMs = 0L,
          videoSession = activeSession,
          videoPlayheadMs = frameMs,
          videoIsPlaying = false,
          videoAutoKeyframeEnabled = true,
          videoResolution = VideoCodecCapabilities.defaultPresetFor(displayW, displayH, clip.fps),
          videoError = null,
          videoExport = VideoExportUiState.Idle,
          videoAudioBusy = false,
          videoAudioError = null,
          videoAudioStopToken = s.videoAudioStopToken + 1,
          videoSourceAvailable = true,
          projectNotice = null,
          sheet = null,
          edit = EditState(history = HistoryState(present = cloneLayers(clip.layers))),
          activeLookId = null,
          activeLookLayerIds = emptySet(),
          showParamMenu = false,
          eyedropperActive = false,
          loupePosition = null,
          showSelectiveMask = false,
          showSelectivePoints = true,
          selectiveAddMode = true,
          bottomTab = BottomTab.TOOLS,
          splitCompareEnabled = false,
          splitCompareX = EditorUiState.DEFAULT_SPLIT_X,
          isScrubbing = false,
          export = ExportUiState.Idle,
          maskEditor = null,
          timelineVisible = false,
          timelineDurationMs = MultiClipMath.totalTimelineDurationMs(session.clips),
        )
      }
    } finally {
      suppressAutoSave = false
    }
    lastAutoSaveSignature = signatureOf(_uiState.value)
  }

  /** Selects a clip on the timeline and mirrors it into the preview fields. */
  fun selectClip(clipId: String) {
    val state = _uiState.value
    val session = state.videoSession ?: return
    if (!state.timelineVisible) return
    val active = session.clips.firstOrNull { it.clipId == clipId } ?: return
    val total = MultiClipMath.totalTimelineDurationMs(session.clips)
    updateState { s ->
      val vs = s.videoSession ?: return@updateState s
      s.copy(
        videoSession = MultiClipMath.sessionMirroring(vs.copy(activeClipId = clipId), active).copy(
          clips = vs.clips,
          activeClipId = clipId,
          durationMs = total,
        ),
        videoPlayheadMs = active.clampedFrameMs,
        timelineDurationMs = total,
      )
    }
  }

  /** Trims [clipId] to [startMs]..[endMs] (clamped, min 100 ms) on the timeline. */
  fun trimClip(clipId: String, startMs: Long, endMs: Long) {
    val state = _uiState.value
    val session = state.videoSession ?: return
    if (!state.timelineVisible) return
    val target = session.clips.firstOrNull { it.clipId == clipId } ?: return
    val trimmed = MultiClipMath.clampTrim(target, startMs, endMs)
    if (trimmed.trimStartMs == target.trimStartMs && trimmed.trimEndMs == target.trimEndMs) return
    val nextClips = MultiClipMath.upsertClip(session.clips, trimmed)
    applyTimelineClips(nextClips, session.activeClipId ?: trimmed.clipId)
  }

  /** Moves a clip earlier/later on the timeline by [offset] positions. */
  fun moveClip(clipId: String, offset: Int) {
    val state = _uiState.value
    val session = state.videoSession ?: return
    if (!state.timelineVisible) return
    val nextClips = MultiClipMath.moveClip(session.clips, clipId, offset)
    if (nextClips == session.clips) return
    applyTimelineClips(nextClips, session.activeClipId ?: nextClips.first().clipId)
  }

  /** Deletes [clipId] from the timeline (the last remaining clip cannot be deleted). */
  fun deleteClip(clipId: String) {
    val state = _uiState.value
    val session = state.videoSession ?: return
    if (!state.timelineVisible) return
    val nextClips = MultiClipMath.deleteClip(session.clips, clipId)
    if (nextClips.size == session.clips.size) return
    val nextActive = session.activeClipId?.takeIf { id -> nextClips.any { it.clipId == id } }
      ?: nextClips.first().clipId
    applyTimelineClips(nextClips, nextActive)
  }

  /** Sets the selected frame of the active timeline clip (clamped to its source range). */
  fun setSelectedClipFrame(frameMs: Long) {
    val state = _uiState.value
    val session = state.videoSession ?: return
    if (!state.timelineVisible) return
    val active = MultiClipMath.activeClip(session) ?: return
    val clamped = frameMs.coerceIn(0L, active.sourceDurationMs.coerceAtLeast(0L))
    if (clamped == active.selectedFrameMs) return
    val updated = active.copy(selectedFrameMs = clamped)
    val nextClips = MultiClipMath.upsertClip(session.clips, updated)
    updateState { s ->
      val vs = s.videoSession ?: return@updateState s
      s.copy(
        videoSession = MultiClipMath.sessionMirroring(vs, updated).copy(
          clips = nextClips,
          activeClipId = updated.clipId,
          durationMs = MultiClipMath.totalTimelineDurationMs(nextClips),
        ),
        videoPlayheadMs = clamped,
      )
    }
  }

  /** Decodes an upright preview frame of a timeline clip near [timeMs] (bounded for 4K safety). */
  suspend fun clipFrameBitmap(uri: String, timeMs: Long, maxLongEdge: Int = REF_FRAME_LONG_EDGE): Bitmap? {
    val loader = videoMediaLoader ?: return null
    return withContext(ioDispatcher) {
      runCatching { loader.frameBitmap(uri, timeMs, maxLongEdge) }.getOrNull()
    }
  }

  /** Active clip edits folded into the clip list; timeline mode keeps clips as-is. */
  private fun clipsWithActiveEdits(state: EditorUiState): List<VideoClip> {
    val session = state.videoSession ?: return state.clips
    val clips = session.clips
    if (clips.isEmpty() || state.photo == null || state.timelineVisible) return clips
    val activeId = session.activeClipId ?: clips.first().clipId
    return clips.map { clip ->
      if (clip.clipId == activeId) {
        clip.copy(
          layers = state.edit.layers,
          keyframes = session.keyframes,
          maskKeyframes = session.maskKeyframes,
          selectedFrameMs = session.selectedFrameMs,
        )
      } else {
        clip
      }
    }
  }

  private fun applyTimelineClips(clips: List<VideoClip>, activeClipId: String) {
    val active = clips.firstOrNull { it.clipId == activeClipId } ?: clips.first()
    val total = MultiClipMath.totalTimelineDurationMs(clips)
    updateState { s ->
      val vs = s.videoSession ?: return@updateState s
      s.copy(
        videoSession = MultiClipMath.sessionMirroring(vs, active).copy(
          clips = clips,
          activeClipId = active.clipId,
          durationMs = total,
        ),
        videoPlayheadMs = active.clampedFrameMs,
        timelineDurationMs = total,
      )
    }
  }

  /** Moves from the editor (or single-video session) to the timeline screen. */
  private fun switchToTimeline(
    clips: List<VideoClip>,
    activeClipId: String,
    baseSession: VideoSessionMeta?,
  ) {
    if (clips.isEmpty()) return
    val state = _uiState.value
    val active = clips.firstOrNull { it.clipId == activeClipId } ?: clips.first()
    val first = clips.first()
    val base = baseSession ?: VideoSessionMeta(
      uri = first.uri,
      durationMs = first.sourceDurationMs,
      fps = first.fps,
      width = first.width,
      height = first.height,
      rotation = first.rotation,
      displayName = first.displayName,
    )
    val total = MultiClipMath.totalTimelineDurationMs(clips)
    val session = MultiClipMath.sessionMirroring(base, active).copy(
      clips = clips,
      activeClipId = active.clipId,
      durationMs = total,
      displayName = first.displayName,
      selectedFrameMs = active.clampedFrameMs,
    )
    releaseVideoScrubberSession(restoreReference = false)
    if (state.photo != null || sourceBitmap != null || videoReferenceBitmap != null) {
      val previous = sourceBitmap
      val previousCached = sourceBitmapIsCachedScrubFrame
      sourceBitmap = null
      sourceBitmapIsCachedScrubFrame = false
      if (!previousCached && previous != null) retiredSources.add(previous)
      val ref = videoReferenceBitmap
      videoReferenceBitmap = null
      if (ref != null && ref !== previous) retiredSources.add(ref)
    }
    liveMode = false
    suppressAutoSave = true
    try {
      updateState {
        it.copy(
          photo = null,
          preview = null,
          previewError = null,
          loadingPhoto = false,
          photoError = null,
          scrubFrameVersion = 0L,
          pendingVideoPicker = null,
          pendingVideoPickerInitialMs = 0L,
          videoSession = session,
          videoPlayheadMs = active.clampedFrameMs,
          videoIsPlaying = false,
          videoAutoKeyframeEnabled = true,
          videoResolution = VideoCodecCapabilities.defaultPresetFor(active.displayWidth, active.displayHeight, active.fps),
          videoError = null,
          videoExport = VideoExportUiState.Idle,
          videoAudioBusy = false,
          videoAudioError = null,
          videoAudioStopToken = it.videoAudioStopToken + 1,
          videoSourceAvailable = true,
          projectNotice = null,
          sheet = null,
          edit = EditState(history = HistoryState(present = emptyList())),
          activeLookId = null,
          activeLookLayerIds = emptySet(),
          showParamMenu = false,
          eyedropperActive = false,
          loupePosition = null,
          showSelectiveMask = false,
          showSelectivePoints = true,
          selectiveAddMode = true,
          bottomTab = BottomTab.TOOLS,
          splitCompareEnabled = false,
          splitCompareX = EditorUiState.DEFAULT_SPLIT_X,
          isScrubbing = false,
          export = ExportUiState.Idle,
          maskEditor = null,
          timelineVisible = true,
          timelineDurationMs = total,
        )
      }
    } finally {
      suppressAutoSave = false
    }
    maybeScheduleAutoSave(_uiState.value)
  }

  // -- F2: Video Music / Audio import, extract, trim, preview lifecycle --

  fun openVideoAudioSheet() {
    if (_uiState.value.videoSession == null) return
    updateState { it.copy(sheet = EditorSheet.VideoAudio, videoAudioError = null) }
  }

  fun showVideoAudioError(message: String) {
    updateState { it.copy(videoAudioError = message, videoAudioBusy = false) }
  }

  fun importVideoAudioUri(uri: Uri) {
    val session = _uiState.value.videoSession ?: return
    val importer = audioImporter ?: run {
      showVideoAudioError("Audio import is unavailable")
      return
    }
    val oldPath = session.audioTrack?.cachedFilePath
    updateState { it.copy(videoAudioBusy = true, videoAudioError = null) }
    viewModelScope.launch {
      try {
        val track = withContext(ioDispatcher) { importer.importAudioFile(uri, session.durationMs) }
        updateState { s ->
          val vs = s.videoSession ?: return@updateState s.copy(videoAudioBusy = false)
          s.copy(
            videoSession = vs.copy(audioTrack = VideoAudioMath.clampToVideoDuration(track, audioClampDurationMs(vs))),
            videoAudioBusy = false,
            videoAudioError = null,
          )
        }
        if (oldPath != null && oldPath != track.cachedFilePath) {
          withContext(ioDispatcher) { importer.deleteFileSafely(oldPath) }
        }
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        showVideoAudioError(t.message ?: "Could not import audio file")
      }
    }
  }

  fun extractAudioFromVideoUri(uri: Uri) {
    val session = _uiState.value.videoSession ?: return
    val importer = audioImporter ?: run {
      showVideoAudioError("Audio extraction is unavailable")
      return
    }
    val oldPath = session.audioTrack?.cachedFilePath
    updateState { it.copy(videoAudioBusy = true, videoAudioError = null) }
    viewModelScope.launch {
      try {
        val track = withContext(ioDispatcher) { importer.extractAudioFromVideo(uri, session.durationMs) }
        updateState { s ->
          val vs = s.videoSession ?: return@updateState s.copy(videoAudioBusy = false)
          s.copy(
            videoSession = vs.copy(audioTrack = VideoAudioMath.clampToVideoDuration(track, audioClampDurationMs(vs))),
            videoAudioBusy = false,
            videoAudioError = null,
          )
        }
        if (oldPath != null && oldPath != track.cachedFilePath) {
          withContext(ioDispatcher) { importer.deleteFileSafely(oldPath) }
        }
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        showVideoAudioError(t.message ?: "Could not extract audio from video")
      }
    }
  }

  fun updateVideoAudioTrack(transform: (VideoAudioTrack) -> VideoAudioTrack) {
    updateState { s ->
      val vs = s.videoSession ?: return@updateState s
      val cur = vs.audioTrack ?: return@updateState s
      val next = VideoAudioMath.clampToVideoDuration(transform(cur), audioClampDurationMs(vs))
      s.copy(videoSession = vs.copy(audioTrack = next))
    }
  }

  /** Music is trimmed/mixed across the whole concatenated timeline in multi-clip projects. */
  private fun audioClampDurationMs(session: VideoSessionMeta): Long =
    if (session.clips.isNotEmpty()) MultiClipMath.totalTimelineDurationMs(session.clips) else session.durationMs

  /** Sets or clears the video session audio track (clamped to the clip duration). */
  internal fun setVideoAudioTrack(track: VideoAudioTrack?) {
    updateState { s ->
      val vs = s.videoSession ?: return@updateState s
      s.copy(
        videoSession = vs.copy(audioTrack = track?.let { VideoAudioMath.clampToVideoDuration(it, audioClampDurationMs(vs)) }),
        videoAudioError = null,
        videoAudioStopToken = if (track == null) s.videoAudioStopToken + 1 else s.videoAudioStopToken,
      )
    }
  }

  fun removeVideoAudio() {
    val oldPath = _uiState.value.videoSession?.audioTrack?.cachedFilePath
    val exportBusy = _uiState.value.videoExport is VideoExportUiState.Progress
    updateState { s ->
      val vs = s.videoSession ?: return@updateState s
      s.copy(
        videoSession = vs.copy(audioTrack = null),
        videoAudioError = null,
        videoAudioStopToken = s.videoAudioStopToken + 1,
      )
    }
    if (oldPath != null && !exportBusy) {
      val importer = audioImporter
      viewModelScope.launch(ioDispatcher) { importer?.deleteFileSafely(oldPath) }
    }
  }

  /** Active layer id whose keyframes are shown in [app.colorcrop.editor.ui.video.KeyframeTimelineBar]. */
  fun activeVideoKeyframeLayerId(state: EditorUiState = _uiState.value): String? {
    if (state.videoSession == null) return null
    val draft = state.edit.activeTool ?: return null
    if (!VideoModeSupport.isKeyframeTimelineTool(draft.tool)) return null
    return sessionToolLayerId
      ?: draft.editingIndex?.let { state.edit.layers.getOrNull(it)?.id }
      ?: EditState.DRAFT_LAYER_ID
  }

  fun previousVideoKeyframe(): Boolean {
    val state = _uiState.value
    if (state.showMaskKeyframeTimeline) {
      val editor = state.maskEditor ?: return false
      val session = state.videoSession ?: return false
      val prev = MaskKeyframeEvaluator.prevKeyframeMs(
        session.maskKeyframes,
        editor.layerId,
        state.videoPlayheadMs,
      ) ?: return false
      pauseVideoPlayback(refineExact = false)
      setVideoPlayhead(prev, exact = true)
      return true
    }
    val layerId = activeVideoKeyframeLayerId(state) ?: return false
    val prev = KeyframeEvaluator.prevKeyframeMs(
      state.activeVideoKeyframes,
      state.videoPlayheadMs,
      layerId,
    ) ?: return false
    pauseVideoPlayback(refineExact = false)
    setVideoPlayhead(prev, exact = true)
    return true
  }

  fun nextVideoKeyframe(): Boolean {
    val state = _uiState.value
    if (state.showMaskKeyframeTimeline) {
      val editor = state.maskEditor ?: return false
      val session = state.videoSession ?: return false
      val next = MaskKeyframeEvaluator.nextKeyframeMs(
        session.maskKeyframes,
        editor.layerId,
        state.videoPlayheadMs,
      ) ?: return false
      pauseVideoPlayback(refineExact = false)
      setVideoPlayhead(next, exact = true)
      return true
    }
    val layerId = activeVideoKeyframeLayerId(state) ?: return false
    val next = KeyframeEvaluator.nextKeyframeMs(
      state.activeVideoKeyframes,
      state.videoPlayheadMs,
      layerId,
    ) ?: return false
    pauseVideoPlayback(refineExact = false)
    setVideoPlayhead(next, exact = true)
    return true
  }

  fun runVideoExport(share: Boolean = false) {
    val state = _uiState.value
    val session = state.videoSession ?: return
    if (state.videoExport is VideoExportUiState.Progress) return
    if (!state.videoSourceAvailable) {
      updateState { it.copy(videoExport = VideoExportUiState.Error("Video source unavailable")) }
      return
    }
    val exporter = videoExporter
    if (exporter == null) {
      updateState { it.copy(videoExport = VideoExportUiState.Error("Video export is unavailable")) }
      return
    }
    val config = VideoExportConfig(
      inputUri = session.uri,
      displayName = session.displayName,
      resolution = state.videoResolution,
      durationMs = session.durationMs,
      sourceHeight = session.displayHeight,
      sourceWidth = session.displayWidth,
      rotationDegrees = session.rotation,
      fps = session.fps,
      layers = state.edit.layers,
      keyframes = session.keyframes,
      maskKeyframes = session.maskKeyframes,
      audioTrack = session.audioTrack,
    )
    exportJob?.cancel()
    updateState { it.copy(videoExport = VideoExportUiState.Progress("Exporting video…")) }
    exportJob = viewModelScope.launch {
      try {
        val uri = withContext(ioDispatcher) {
          exporter.export(
            config = config,
            onProgress = { _ -> },
            onDetailedProgress = { p ->
              if (_uiState.value.videoExport is VideoExportUiState.Progress) {
                val pct = (p.fraction * 100).toInt()
                val label = if (p.estimatedTotalFrames > 0L) {
                  "Frame ${p.frameIndex} / ${p.estimatedTotalFrames} · ${pct}%"
                } else {
                  "Frame ${p.frameIndex} · ${pct}%"
                }
                updateState { it.copy(videoExport = VideoExportUiState.Progress(label)) }
              }
            },
          )
        }
        if (!isActive) return@launch
        val name = config.outputFileName
        if (share) videoShareStarter?.invoke(uri, name)
        updateState { it.copy(videoExport = VideoExportUiState.Success("Exported $name")) }
        flushSaveCurrentProject()
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        if (isActive) {
          updateState { it.copy(videoExport = VideoExportUiState.Error(t.message ?: "Video export failed")) }
        }
      }
    }
  }

  fun cancelVideoExport() {
    exportJob?.cancel()
    exportJob = null
    videoExporter?.cancel()
    updateState { it.copy(videoExport = VideoExportUiState.Idle) }
  }

  // ------------------------------------------------------------------
  // Keyframe diff & evaluation helpers (Selective / Vignette)
  // ------------------------------------------------------------------

  private fun recordSessionKeyframesDiff(
    state: EditorUiState,
    beforeDraft: ActiveToolDraft,
    afterDraft: ActiveToolDraft,
  ): EditorUiState {
    val session = state.videoSession ?: return state
    val layerId = activeVideoKeyframeLayerId(state) ?: return state
    val head = state.videoPlayheadMs.coerceIn(0L, session.durationMs.coerceAtLeast(0L))
    val auto = state.videoAutoKeyframeEnabled
    var tracks = session.keyframes

    fun upsertIfAllowed(paramKey: String, value: Double) {
      if (!auto && !KeyframeEvaluator.hasKeyframeTrack(tracks, layerId, paramKey)) return
      tracks = KeyframeEvaluator.upsertKeyframe(
        tracks,
        layerId,
        paramKey,
        Keyframe(timeMs = head, value = value),
      )
    }

    if (afterDraft.tool == "selective") {
      val beforePts = beforeDraft.params.selectivePoints()
      val afterPts = afterDraft.params.selectivePoints()
      val beforeIds = beforePts.map { it.id }
      val afterIds = afterPts.map { it.id }
      if (afterPts.size < beforePts.size || (beforePts.isNotEmpty() && afterIds.size == beforeIds.size && beforeIds != afterIds)) {
        tracks = VideoModeSupport.reindexSelectivePointTracks(tracks, layerId, beforePts, afterPts)
      } else {
        val beforeById = beforePts.associateBy { it.id }
        for ((idx, pt) in afterPts.withIndex()) {
          val prev = beforeById[pt.id]
          if (prev == null) {
            if (auto) {
              // Seed initial keyframes for newly placed points so dragging at
              // another timestamp animates cleanly from placement.
              upsertIfAllowed(KeyframeEvaluator.selectivePointKey(idx, "x"), pt.x)
              upsertIfAllowed(KeyframeEvaluator.selectivePointKey(idx, "y"), pt.y)
              upsertIfAllowed(KeyframeEvaluator.selectivePointKey(idx, "radius"), pt.radius)
            }
          } else {
            for (field in SELECTIVE_DIFF_FIELDS) {
              val oldVal = selectivePointFieldValue(prev, field)
              val newVal = selectivePointFieldValue(pt, field)
              if (oldVal != newVal) {
                upsertIfAllowed(KeyframeEvaluator.selectivePointKey(idx, field), newVal)
              }
            }
          }
        }
      }
    } else if (afterDraft.tool == "vignette") {
      for (key in VIGNETTE_KEYFRAME_KEYS) {
        val oldVal = beforeDraft.params[key]
        val newVal = afterDraft.params[key]
        if (newVal is Number && !videoParamValuesEqual(oldVal, newVal)) {
          upsertIfAllowed(key, newVal.toDouble())
        }
      }
    }
    return if (tracks === session.keyframes) state else state.copy(videoSession = session.copy(keyframes = tracks))
  }

  private fun evaluateSessionDraft(
    draft: ActiveToolDraft,
    tracks: List<KeyframeTrack>,
    layerId: String,
    timeMs: Long,
  ): ActiveToolDraft {
    val layerTracks = tracks.filter { it.layerId == layerId }
    if (layerTracks.isEmpty()) return draft
    val evaluated = KeyframeEvaluator.evaluateParams(draft.params, layerTracks, timeMs)
    if (evaluated === draft.params) return draft
    val merged = if (draft.tool == "selective") {
      val pts = evaluated.selectivePoints()
      val activeIdx = (evaluated["activePoint"] as? Number)?.toInt() ?: 0
      val activePt = pts.getOrNull(activeIdx)
      if (activePt != null) {
        LinkedHashMap(evaluated).apply {
          putAll(StageInteractions.selectiveTopLevelPatch(activePt))
        }
      } else {
        evaluated
      }
    } else {
      evaluated
    }
    return draft.copy(params = merged)
  }

  private fun videoParamValuesEqual(a: Any?, b: Any?): Boolean = when {
    a is Number && b is Number -> a.toDouble() == b.toDouble()
    else -> a == b
  }

  private fun draftPointIndex(draft: ActiveToolDraft): Int =
    (draft.params["activePoint"] as? Number)?.toInt() ?: 0

  private fun selectivePointFieldValue(point: SelectivePoint, field: String): Double = when (field) {
    "x" -> point.x
    "y" -> point.y
    "radius" -> point.radius
    "brightness" -> point.brightness
    "contrast" -> point.contrast
    "saturation" -> point.saturation
    "structure" -> point.structure
    "temperature" -> point.temperature
    "tint" -> point.tint
    else -> 0.0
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
    val state = _uiState.value
    if (state.videoSession != null) {
      openVideoExportSheet()
      return
    }
    if (state.photo == null) return
    updateState { it.copy(sheet = EditorSheet.Export, export = if (it.export is ExportUiState.Progress) it.export else ExportUiState.Idle) }
  }

  fun openSaveLookDialog() {
    val state = _uiState.value
    if (state.photo == null || state.layers.isEmpty()) return
    openSheet(EditorSheet.SaveLook)
  }

  fun openAppearanceSheet() {
    openSheet(EditorSheet.Appearance)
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
    val defaults = if (toolId == "headPose") {
      // The head-pose warp needs a face box in params; without it the shader
      // falls back to a passthrough. Estimate it from the source preview.
      val pose = estimateFacePoseFromBitmap(sourceBitmap) ?: FacePose(0.5, 0.45, 0.28, 0.34)
      LinkedHashMap(spec.createDefaultParams()).apply {
        put(
          "facePose",
          linkedMapOf<String, Any?>("cx" to pose.cx, "cy" to pose.cy, "rx" to pose.rx, "ry" to pose.ry),
        )
      }
    } else {
      spec.createDefaultParams()
    }
    val session = state.videoSession
    val isSessionKeyframeTool = session != null && VideoModeSupport.isKeyframeTimelineTool(toolId)
    if (isSessionKeyframeTool) {
      releaseVideoScrubberSession(restoreReference = true)
      videoReferenceBitmap = sourceBitmap
      sourceBitmapIsCachedScrubFrame = false
      sessionToolUndoKeyframes = session.keyframes
      sessionToolLayerId = EditState.DRAFT_LAYER_ID
    }
    updateState(render = true) { s ->
      s.copy(
        sheet = null,
        isScrubbing = false,
        showParamMenu = false,
        activeParamIndex = 0,
        eyedropperActive = false,
        loupePosition = null,
        showSelectiveMask = false,
        showSelectivePoints = true,
        videoPlayheadMs = if (isSessionKeyframeTool) {
          session.selectedFrameMs.coerceIn(0L, session.durationMs.coerceAtLeast(0L))
        } else {
          s.videoPlayheadMs
        },
        videoIsPlaying = false,
        videoAutoKeyframeEnabled = if (isSessionKeyframeTool) true else s.videoAutoKeyframeEnabled,
        edit = s.edit.setCompareOriginal(false)
          .openTool(spec.id, defaults, editingIndex = null),
        maskEditor = null,
      )
    }
    return true
  }

  /** Estimates a face box (normalized) from skin pixels of a small downsampled copy. */
  private fun estimateFacePoseFromBitmap(bitmap: Bitmap?): FacePose? {
    val src = bitmap ?: return null
    if (src.isRecycled) return null
    val srcW = src.width
    val srcH = src.height
    if (srcW <= 0 || srcH <= 0) return null
    val sw = 64
    val sh = ((64L * srcH) / srcW).toInt().coerceIn(8, 64)
    return try {
      val probs = FloatArray(sw * sh)
      for (y in 0 until sh) {
        val py = (y * srcH / sh).coerceIn(0, srcH - 1)
        for (x in 0 until sw) {
          val px = (x * srcW / sw).coerceIn(0, srcW - 1)
          val c = src.getPixel(px, py)
          probs[y * sw + x] = PortraitMath.skinProbability(
            android.graphics.Color.red(c) / 255f,
            android.graphics.Color.green(c) / 255f,
            android.graphics.Color.blue(c) / 255f,
          )
        }
      }
      PortraitMath.estimateFacePose(sw, sh, probs)
    } catch (_: Throwable) {
      null
    }
  }

  /** Reopens an existing layer as a draft seeded from its committed params. */
  fun reopenLayer(index: Int): Boolean {
    val state = _uiState.value
    if (state.photo == null || index !in state.layers.indices) return false
    val layer = state.layers[index]
    val session = state.videoSession
    val isSessionKeyframeTool = session != null && VideoModeSupport.isKeyframeTimelineTool(layer.tool)
    if (isSessionKeyframeTool) {
      releaseVideoScrubberSession(restoreReference = true)
      videoReferenceBitmap = sourceBitmap
      sourceBitmapIsCachedScrubFrame = false
      sessionToolUndoKeyframes = session.keyframes
      sessionToolLayerId = layer.id
    }
    val startMs = session?.selectedFrameMs?.coerceIn(0L, session.durationMs.coerceAtLeast(0L)) ?: state.videoPlayheadMs
    updateState(render = true) { s ->
      val reopened = s.edit.setCompareOriginal(false).reopenLayer(index)
      val seededDraft = if (isSessionKeyframeTool && reopened.activeTool != null) {
        evaluateSessionDraft(reopened.activeTool, session.keyframes, layer.id, startMs)
      } else {
        reopened.activeTool
      }
      s.copy(
        sheet = null,
        isScrubbing = false,
        showParamMenu = false,
        activeParamIndex = 0,
        eyedropperActive = false,
        loupePosition = null,
        showSelectiveMask = false,
        showSelectivePoints = true,
        videoPlayheadMs = if (isSessionKeyframeTool) startMs else s.videoPlayheadMs,
        videoIsPlaying = false,
        videoAutoKeyframeEnabled = if (isSessionKeyframeTool) true else s.videoAutoKeyframeEnabled,
        edit = if (seededDraft !== reopened.activeTool) reopened.copy(activeTool = seededDraft) else reopened,
        maskEditor = null,
      )
    }
    return true
  }

  /** Exposes the decoded preview source for the on-stage loupe (main thread). */
  fun previewSourceBitmap(): Bitmap? = sourceBitmap?.takeIf { !it.isRecycled }

  /** Samples the source preview at normalized UV; neutral gray when unavailable. */
  fun sampleSourceColor(x: Double, y: Double): Triple<Double, Double, Double> {
    val bitmap = previewSourceBitmap() ?: return Triple(0.5, 0.5, 0.5)
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return Triple(0.5, 0.5, 0.5)
    return try {
      val px = StageInteractions.pixelCoord(x, w)
      val py = StageInteractions.pixelCoord(y, h)
      StageInteractions.rgbFromArgb(bitmap.getPixel(px, py))
    } catch (_: Throwable) {
      Triple(0.5, 0.5, 0.5)
    }
  }

  /**
   * Resolves the displayed value for [param] on [draft]. Selective reads the
   * active point's own adjustment so each point keeps independent values.
   */
  fun activeParamValue(param: ParamSpec, draft: ActiveToolDraft? = _uiState.value.edit.activeTool): Double {
    if (draft == null) return param.default
    if (draft.tool == "selective" && param.id in SELECTIVE_POINT_KEYS) {
      val points = draft.params.selectivePoints()
      val index = (draft.params["activePoint"] as? Number)?.toInt() ?: 0
      val point = points.getOrNull(index)
      if (point != null) return StageInteractions.selectiveParamValue(point, param.id, param.default)
    }
    return (draft.params[param.id] as? Number)?.toDouble() ?: param.default
  }

  fun updateDraftParam(key: String, value: Any?) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool == "selective" && key in SELECTIVE_POINT_KEYS && value is Number) {
      updateState(render = true) { s ->
        val active = s.edit.activeTool ?: return@updateState s
        if (active.tool != "selective") return@updateState s
        val points = active.params.selectivePoints()
        val index = (active.params["activePoint"] as? Number)?.toInt() ?: 0
        if (index !in points.indices) return@updateState s
        val updated = points.toMutableList()
        updated[index] = StageInteractions.withSelectiveParam(points[index], key, value.toDouble())
        val patch = LinkedHashMap(active.params).apply {
          put(key, value.toDouble())
          put("points", updated.toList())
        }
        s.copy(edit = s.edit.copy(activeTool = active.copy(params = patch)))
      }
      return
    }
    updateState(render = true) { s -> s.copy(edit = s.edit.updateDraftParam(key, value)) }
  }

  fun updateDraftParams(patch: Map<String, Any?>) {
    if (_uiState.value.edit.activeTool == null) return
    updateState(render = true) { s -> s.copy(edit = s.edit.updateDraftParams(patch)) }
  }

  fun resetActiveTool() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val defaults = catalog.tool(draft.tool)?.createDefaultParams() ?: emptyMap()
    val resetLayerId = if (state.showKeyframeTimeline) activeVideoKeyframeLayerId(state) else null
    applyingEvaluatedKeyframes = true
    try {
      updateState(render = true) { s ->
        val nextSession = if (resetLayerId != null && s.videoSession != null) {
          s.videoSession.copy(keyframes = s.videoSession.keyframes.filterNot { it.layerId == resetLayerId })
        } else {
          s.videoSession
        }
        s.copy(
          isScrubbing = false,
          showParamMenu = false,
          eyedropperActive = false,
          loupePosition = null,
          showSelectiveMask = false,
          showSelectivePoints = true,
          selectiveAddMode = true,
          videoSession = nextSession,
          edit = s.edit.setCompareOriginal(false).resetActiveTool(defaults),
        )
      }
    } finally {
      applyingEvaluatedKeyframes = false
    }
  }

  fun cancelActiveTool() {
    val state = _uiState.value
    if (state.edit.activeTool == null) return
    val undoSessionTracks = sessionToolUndoKeyframes
    val wasSessionKeyframeTool = state.showKeyframeTimeline
    val restoredSource = if (wasSessionKeyframeTool) releaseVideoScrubberSession(restoreReference = true) else false
    if (restoredSource) liveMode = false
    updateState(render = true, forceRender = restoredSource) { s ->
      s.copy(
        isScrubbing = false,
        showParamMenu = false,
        activeParamIndex = 0,
        eyedropperActive = false,
        loupePosition = null,
        showSelectiveMask = false,
        showSelectivePoints = true,
        scrubFrameVersion = if (restoredSource) s.scrubFrameVersion + 1 else s.scrubFrameVersion,
        videoIsPlaying = false,
        videoPlayheadMs = if (wasSessionKeyframeTool && s.videoSession != null) {
          s.videoSession.selectedFrameMs.coerceIn(0L, s.videoSession.durationMs.coerceAtLeast(0L))
        } else {
          s.videoPlayheadMs
        },
        videoSession = if (wasSessionKeyframeTool && undoSessionTracks != null && s.videoSession != null) {
          s.videoSession.copy(keyframes = undoSessionTracks)
        } else {
          s.videoSession
        },
        edit = s.edit.setCompareOriginal(false).cancelActiveTool(),
      )
    }
  }

  fun applyActiveTool(): Boolean {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return false
    val wasSessionKeyframeTool = state.showKeyframeTimeline
    val draftLayerIdBeforeApply = if (wasSessionKeyframeTool) activeVideoKeyframeLayerId(state) else null
    val wasNewLayer = draft.editingIndex == null
    val restoredSource = if (wasSessionKeyframeTool) releaseVideoScrubberSession(restoreReference = true) else false
    if (restoredSource) liveMode = false
    updateState(render = true, forceRender = restoredSource) { s ->
      val appliedEdit = s.edit.setCompareOriginal(false).applyActiveTool()
      val nextSession = if (wasSessionKeyframeTool && s.videoSession != null) {
        val committedTracks = if (wasNewLayer && draftLayerIdBeforeApply == EditState.DRAFT_LAYER_ID) {
          val committedId = appliedEdit.layers.lastOrNull()?.id
          if (committedId != null) {
            s.videoSession.keyframes.map { track ->
              if (track.layerId == EditState.DRAFT_LAYER_ID) track.copy(layerId = committedId) else track
            }
          } else {
            s.videoSession.keyframes.filterNot { it.layerId == EditState.DRAFT_LAYER_ID }
          }
        } else {
          s.videoSession.keyframes
        }
        s.videoSession.copy(keyframes = committedTracks)
      } else {
        s.videoSession
      }
      s.copy(
        isScrubbing = false,
        showParamMenu = false,
        activeParamIndex = 0,
        eyedropperActive = false,
        loupePosition = null,
        showSelectiveMask = false,
        showSelectivePoints = true,
        scrubFrameVersion = if (restoredSource) s.scrubFrameVersion + 1 else s.scrubFrameVersion,
        videoIsPlaying = false,
        videoPlayheadMs = if (wasSessionKeyframeTool && nextSession != null) {
          nextSession.selectedFrameMs.coerceIn(0L, nextSession.durationMs.coerceAtLeast(0L))
        } else {
          s.videoPlayheadMs
        },
        videoSession = nextSession,
        edit = appliedEdit,
      )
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

  /** Forces the floating parameter menu visible (vertical-drag gesture lock). */
  fun openParamMenu() {
    val state = _uiState.value
    if (state.photo == null || state.edit.activeTool == null) return
    if (!state.showParamMenu) updateState { it.copy(showParamMenu = true) }
  }

  /** Dismisses the floating parameter menu (finger lift commits the selection). */
  fun closeParamMenu() {
    if (!_uiState.value.showParamMenu) return
    updateState { it.copy(showParamMenu = false) }
  }

  /**
   * Canonical active-parameter index for [toolId], guaranteed to belong to
   * [paramMenuIndices] whenever the tool has visible parameters so the value
   * bar, dock dial, vertical menu, canvas scrub, and tap all control the exact
   * same parameter.
   */
  fun resolvedActiveParamIndex(
    state: EditorUiState = _uiState.value,
    toolId: String = state.edit.activeTool?.tool ?: "",
  ): Int {
    val params = catalog.tool(toolId)?.params ?: return 0
    if (params.isEmpty()) return 0
    val menuIndices = paramMenuIndices(toolId)
    if (menuIndices.isNotEmpty()) {
      return if (state.activeParamIndex in menuIndices) state.activeParamIndex else menuIndices.first()
    }
    return state.activeParamIndex.coerceIn(0, params.lastIndex)
  }

  /**
   * Writes [value] for [paramId] on the active tool, routing `curves` preset
   * updates through [setCurvesPreset] so spline arrays always stay in sync.
   */
  fun setActiveParamValue(paramId: String, value: Double) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool == "curves" && paramId == "preset") {
      setCurvesPreset(value.toInt())
      return
    }
    updateDraftParam(paramId, value)
  }

  /** Cycles the active parameter by [steps] (wraps) and opens the param menu. */
  fun cycleActiveParam(steps: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val spec = catalog.tool(draft.tool) ?: return
    val indices = paramMenuIndices(draft.tool)
    if (indices.isEmpty()) return
    val currentPos = indices.indexOf(resolvedActiveParamIndex(state, draft.tool)).let { if (it < 0) 0 else it }
    val nextPos = ((currentPos + steps) % indices.size + indices.size) % indices.size
    val next = indices[nextPos]
    updateState { it.copy(activeParamIndex = next, showParamMenu = true) }
    val param = spec.params[next]
    val current = activeParamValue(param, draft)
    showHud("${param.label}  ${current.toInt()}")
  }

  /** Selects the parameter at [index] for scrubbing (clamps to visible menu indices). */
  fun selectActiveParam(index: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val spec = catalog.tool(draft.tool) ?: return
    val params = spec.params
    if (params.isEmpty()) return
    val menuIndices = paramMenuIndices(draft.tool)
    val target = if (menuIndices.isNotEmpty() && index !in menuIndices) {
      val clamped = index.coerceIn(0, params.lastIndex)
      if (clamped in menuIndices) clamped else menuIndices.first()
    } else {
      index.coerceIn(0, params.lastIndex)
    }
    if (target == state.activeParamIndex) return
    endActiveParamScrub()
    updateState { it.copy(activeParamIndex = target) }
  }

  /** Captures the active parameter's current value once at the start of a drag. */
  fun beginActiveParamScrub(expectedParamId: String? = null) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val spec = catalog.tool(draft.tool) ?: return
    val param = if (expectedParamId != null) {
      spec.params.firstOrNull { it.id == expectedParamId }
    } else {
      spec.params.getOrNull(resolvedActiveParamIndex(state, draft.tool))
    } ?: return
    paramScrubParamId = param.id
    paramScrubStartValue = activeParamValue(param, draft)
  }

  /**
   * Scrubs the active parameter from the value captured at drag start:
   * `value = start + dx / (280 dp px) * span`, then magnetic-snaps. Using the
   * captured start means tiny touches never compound or jump 0 → 100.
   */
  fun scrubActiveParamBy(dxPx: Float, density: Float, expectedParamId: String? = null) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val spec = catalog.tool(draft.tool) ?: return
    val params = spec.params
    if (params.isEmpty()) return
    val param = if (expectedParamId != null) {
      params.firstOrNull { it.id == expectedParamId } ?: return
    } else {
      params[resolvedActiveParamIndex(state, draft.tool)]
    }
    val start = if (paramScrubParamId == param.id) {
      paramScrubStartValue
    } else {
      null
    } ?: activeParamValue(param, draft).also {
      paramScrubParamId = param.id
      paramScrubStartValue = it
    }
    val raw = StageInteractions.scrubRaw(start, dxPx, density, param.min, param.max)
    val (snappedValue, _) = StageInteractions.snapWithZeroDetent(raw, param.min, param.max, param.step)
    setActiveParamValue(param.id, snappedValue)
    if (!(draft.tool == "curves" && param.id == "preset")) {
      showHud("${param.label}  ${snappedValue.toInt()}")
    }
  }

  /** Clears the captured scrub start when the finger lifts or cancels. */
  fun endActiveParamScrub() {
    paramScrubStartValue = null
    paramScrubParamId = null
  }

  /** Applies the auto-enhance wand preset for `tuneImage` / `whiteBalance`. */
  fun autoWandActiveTool() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val params = AutoEnhance.paramsFor(draft.tool) ?: return
    updateState(render = true) { s -> s.copy(eyedropperActive = false, edit = s.edit.updateDraftParams(params)) }
    showHud("Auto-enhance applied")
  }

  // ------------------------------------------------------------------
  // White Balance: pixel-based Auto (Gray-World) + neutral eyedropper
  // ------------------------------------------------------------------

  /** Arms/disarms the White Balance neutral eyedropper. */
  fun toggleWhiteBalancePickMode() {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "whiteBalance") return
    val on = !state.eyedropperActive
    updateState { it.copy(eyedropperActive = on) }
    if (on) showHud("Tap a neutral gray or white area")
  }

  /**
   * Renders the stack before the active White Balance draft at proxy size and
   * samples it, mirroring the web reference's `layersBefore` sampling.
   */
  private suspend fun renderWhiteBalanceBase(draft: ActiveToolDraft): Bitmap? {
    val state = _uiState.value
    val photo = state.photo ?: return null
    val layersBefore = draft.editingIndex?.let { state.edit.layers.take(it) } ?: state.edit.layers
    val request = PreviewRequest(
      sourceKey = "${photo.source}#${state.sourceVersion}",
      sourceWidth = photo.previewWidth,
      sourceHeight = photo.previewHeight,
      layers = layersBefore,
      scrubbing = true,
    )
    return try {
      withContext(renderDispatcher) {
        previewEngine.render(request, sourceBitmap).bitmap
      }
    } catch (c: CancellationException) {
      throw c
    } catch (_: Throwable) {
      null
    }
  }

  /** Pixel-based Auto WB for the active White Balance draft (Gray-World). */
  fun autoWhiteBalanceActiveTool() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "whiteBalance") return
    viewModelScope.launch {
      val bitmap = renderWhiteBalanceBase(draft) ?: return@launch
      val pixels = try {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) {
          null
        } else {
          IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
        }
      } catch (_: Throwable) {
        null
      } finally {
        if (!bitmap.isRecycled) bitmap.recycle()
      }
      if (pixels != null) applyAutoWhiteBalanceFromPixels(pixels)
    }
  }

  /** Eyedropper tap: samples the pre-draft image at (x, y) UV. */
  fun pickWhiteBalanceAt(x: Double, y: Double) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "whiteBalance" || !state.eyedropperActive) return
    val u = x.coerceIn(0.0, 1.0)
    val v = y.coerceIn(0.0, 1.0)
    viewModelScope.launch {
      val bitmap = renderWhiteBalanceBase(draft)
      if (bitmap == null) {
        updateState { it.copy(eyedropperActive = false) }
        return@launch
      }
      val rgb = try {
        val px = StageInteractions.pixelCoord(u, bitmap.width)
        val py = StageInteractions.pixelCoord(v, bitmap.height)
        StageInteractions.rgbFromArgb(bitmap.getPixel(px, py))
      } catch (_: Throwable) {
        null
      } finally {
        if (!bitmap.isRecycled) bitmap.recycle()
      }
      updateState { it.copy(eyedropperActive = false) }
      if (rgb != null) applyWhiteBalanceSample(rgb.first, rgb.second, rgb.third)
    }
  }

  /** Applies Gray-World Auto WB from ARGB pixels; JVM-testable. */
  internal fun applyAutoWhiteBalanceFromPixels(pixels: IntArray): Boolean {
    if (_uiState.value.edit.activeTool?.tool != "whiteBalance") return false
    val wb = WhiteBalanceMath.computeAutoWhiteBalance(pixels)
    val patch = linkedMapOf<String, Any?>(
      "temperature" to wb.temperature.toDouble(),
      "tint" to wb.tint.toDouble(),
    )
    updateState(render = true) { s ->
      if (s.edit.activeTool?.tool != "whiteBalance") s
      else s.copy(eyedropperActive = false, edit = s.edit.updateDraftParams(patch))
    }
    showHud("Auto WB applied")
    return true
  }

  /** Neutralizes a sampled RGB (0..1) color into Temperature/Tint; JVM-testable. */
  internal fun applyWhiteBalanceSample(r: Double, g: Double, b: Double): Boolean {
    if (_uiState.value.edit.activeTool?.tool != "whiteBalance") return false
    val wb = WhiteBalanceMath.wbFromRgbNeutral(r, g, b)
    val patch = linkedMapOf<String, Any?>(
      "temperature" to wb.temperature.toDouble(),
      "tint" to wb.tint.toDouble(),
    )
    updateState(render = true) { s ->
      if (s.edit.activeTool?.tool != "whiteBalance") s
      else s.copy(eyedropperActive = false, edit = s.edit.updateDraftParams(patch))
    }
    showHud("Neutral picked")
    return true
  }

  // ------------------------------------------------------------------
  // Portrait: style presets
  // ------------------------------------------------------------------

  /** Applies a Portrait style preset index and writes the three dial params. */
  fun setPortraitPreset(index: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "portrait") return
    val next = index.coerceIn(0, CanonicalSpecs.PORTRAIT_PRESET_COUNT - 1)
    val preset = CanonicalSpecs.portraitPreset(next)
    val patch = linkedMapOf<String, Any?>(
      "preset" to next,
      "faceSpotlight" to preset.faceSpotlight,
      "skinSmoothing" to preset.skinSmoothing,
      "eyeClarity" to preset.eyeClarity,
    )
    updateDraftParams(patch)
    showHud("Portrait style ${preset.name}")
  }

  // ------------------------------------------------------------------
  // Perspective: free-mode corners
  // ------------------------------------------------------------------

  /** Moves a free-mode perspective corner (0..3) to a top-down UV position. */
  fun movePerspectiveCorner(index: Int, x: Double, y: Double) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "perspective") return
    if (index !in 0..3) return
    val corners = Homography.paramsFrom(draft.params).corners.toMutableList()
    corners[index] = Point2D(x.coerceIn(0.02, 0.98), y.coerceIn(0.02, 0.98))
    val list = corners.map { linkedMapOf<String, Any?>("x" to it.x, "y" to it.y) }
    updateDraftParams(linkedMapOf("mode" to "free", "corners" to list))
  }

  // ------------------------------------------------------------------
  // History / layers
  // ------------------------------------------------------------------

  fun undo() {
    val state = _uiState.value
    if (state.photo == null || !state.canUndo) return
    updateState(render = true) { s ->
      s.copy(isScrubbing = false, maskEditor = null, edit = s.edit.setCompareOriginal(false).undo()).reconcileLook()
    }
  }

  fun redo() {
    val state = _uiState.value
    if (state.photo == null || !state.canRedo) return
    updateState(render = true) { s ->
      s.copy(isScrubbing = false, maskEditor = null, edit = s.edit.setCompareOriginal(false).redo()).reconcileLook()
    }
  }

  fun toggleLayer(index: Int) {
    val state = _uiState.value
    if (state.photo == null || index !in state.layers.indices) return
    updateState(render = true) { s -> s.copy(edit = s.edit.toggleLayer(index)) }
  }

  fun deleteLayer(index: Int) {
    val state = _uiState.value
    if (state.photo == null || index !in state.layers.indices) return
    val removedId = state.layers[index].id
    updateState(render = true) { s ->
      val nextSession = s.videoSession?.let { vs ->
        val filtered = vs.keyframes.filterNot { it.layerId == removedId }
        val filteredMasks = MaskKeyframeEvaluator.removeLayer(vs.maskKeyframes, removedId)
        if (filtered.size == vs.keyframes.size && filteredMasks === vs.maskKeyframes) {
          vs
        } else {
          vs.copy(keyframes = filtered, maskKeyframes = filteredMasks)
        }
      }
      s.copy(
        edit = s.edit.deleteLayer(index),
        videoSession = nextSession,
        maskEditor = null,
      ).reconcileLook()
    }
  }

  // ------------------------------------------------------------------
  // Layer Mask (Stack Brush) editor
  // ------------------------------------------------------------------

  /** Opens the Layer Mask editor for [index]. Rejects non-maskable geometry layers. */
  fun openLayerMask(index: Int): Boolean {
    val state = _uiState.value
    if (state.photo == null || index !in state.layers.indices) return false
    val layer = state.layers[index]
    if (!LayerMaskSupport.isMaskableTool(layer.tool)) return false
    val session = state.videoSession
    val startMs = session?.selectedFrameMs?.coerceIn(0L, session.durationMs.coerceAtLeast(0L)) ?: state.videoPlayheadMs
    val initialBaseMask = layer.mask?.copy(showOverlay = false) ?: LayerMask(showOverlay = false)
    val initialMask = if (session != null) {
      val kfs = session.maskKeyframes[layer.id].orEmpty()
      if (kfs.isNotEmpty()) {
        MaskKeyframeEvaluator.evaluateMask(initialBaseMask, kfs, startMs)?.copy(showOverlay = false)
          ?: initialBaseMask
      } else {
        initialBaseMask
      }
    } else {
      initialBaseMask
    }
    if (session != null) {
      releaseVideoScrubberSession(restoreReference = true)
      videoReferenceBitmap = sourceBitmap
      sourceBitmapIsCachedScrubFrame = false
      sessionMaskUndoKeyframes = session.maskKeyframes
      sessionToolLayerId = layer.id
    }
    val maskState = LayerMaskEditorState(
      layerIndex = index,
      layerId = layer.id,
      toolId = layer.tool,
      originalMask = layer.mask,
      draftMask = initialMask,
      brushStrength = 100,
      brushSize = 28,
      mode = MaskBrushMode.BRUSH,
      showOverlay = true,
    )
    updateState(render = true, forceRender = true) { s ->
      s.copy(
        sheet = null,
        isScrubbing = false,
        showParamMenu = false,
        splitCompareEnabled = false,
        eyedropperActive = false,
        loupePosition = null,
        videoPlayheadMs = if (session != null) startMs else s.videoPlayheadMs,
        videoIsPlaying = false,
        videoAutoKeyframeEnabled = if (session != null) true else s.videoAutoKeyframeEnabled,
        edit = s.edit.setCompareOriginal(false).cancelActiveTool(),
        maskEditor = maskState,
      )
    }
    return true
  }

  private fun autoRecordMaskKeyframe(s: EditorUiState, layerId: String, mask: LayerMask): VideoSessionMeta? {
    val vs = s.videoSession ?: return null
    if (!s.videoAutoKeyframeEnabled) return vs
    val head = s.videoPlayheadMs.coerceIn(0L, vs.durationMs.coerceAtLeast(0L))
    val snapshot = MaskStrokeKeyframe(
      timeMs = head,
      strokes = mask.strokes,
      offsetX = mask.offsetX,
      offsetY = mask.offsetY,
      inverted = mask.inverted,
    )
    return vs.copy(maskKeyframes = MaskKeyframeEvaluator.upsertKeyframe(vs.maskKeyframes, layerId, snapshot))
  }

  /** Clears secondary cross-blend state before mutating a keyframed mask at the playhead. */
  private fun flattenedForEdit(mask: LayerMask): LayerMask =
    if (mask.hasSecondaryBlend) {
      mask.copy(
        secondaryStrokes = null,
        secondaryOffsetX = 0.0,
        secondaryOffsetY = 0.0,
        secondaryInverted = false,
        blendT = 0f,
      )
    } else {
      mask
    }

  /** Starts a Move-mode offset drag (captures one undo snapshot for the entire drag). */
  fun beginMaskOffsetDrag() {
    val editor = _uiState.value.maskEditor ?: return
    if (editor.mode != MaskBrushMode.MOVE) return
    val base = flattenedForEdit(editor.draftMask)
    updateState(render = true) { s ->
      val cur = s.maskEditor ?: return@updateState s
      s.copy(maskEditor = cur.pushUndo(base))
    }
  }

  /** Translates the active layer mask by normalized ([dx], [dy]) (Move mode, video only). */
  fun dragMaskOffsetBy(dx: Double, dy: Double) {
    val editor = _uiState.value.maskEditor ?: return
    if (editor.mode != MaskBrushMode.MOVE) return
    updateState(render = true) { s ->
      val cur = s.maskEditor ?: return@updateState s
      val base = flattenedForEdit(cur.draftMask)
      val next = base.copy(
        offsetX = (base.offsetX + dx).coerceIn(-1.0, 1.0),
        offsetY = (base.offsetY + dy).coerceIn(-1.0, 1.0),
      )
      s.copy(maskEditor = cur.copy(draftMask = next))
    }
  }

  /** Finishes a Move-mode offset drag and auto-keyframes at the playhead if Auto is ON. */
  fun finishMaskOffsetDrag() {
    val editor = _uiState.value.maskEditor ?: return
    if (editor.mode != MaskBrushMode.MOVE) return
    updateState { s ->
      val cur = s.maskEditor ?: return@updateState s
      val nextSession = autoRecordMaskKeyframe(s, cur.layerId, cur.draftMask)
      if (nextSession != null && nextSession !== s.videoSession) {
        s.copy(videoSession = nextSession)
      } else {
        s
      }
    }
  }

  private fun buildMaskStroke(
    points: List<Point2D>,
    editor: LayerMaskEditorState,
  ): BrushStroke {
    val treatAsEraser = editor.mode == MaskBrushMode.ERASER || editor.brushStrength == 0
    val flow = if (editor.brushStrength == 0) 1.0 else LayerMaskSupport.strengthToFlow(editor.brushStrength)
    return BrushStroke(
      points = points,
      size = LayerMaskSupport.sizeToNormalized(editor.brushSize),
      flow = flow,
      hardness = 0.25,
      eraser = LayerMaskSupport.effectiveEraser(
        eraserMode = treatAsEraser,
        inverted = editor.draftMask.inverted,
      ),
    )
  }

  /** Starts an interactive brush/eraser stroke at normalized canvas UV ([x], [y]). */
  fun beginMaskStroke(x: Double, y: Double) {
    val state = _uiState.value
    val editor = state.maskEditor ?: return
    if (editor.mode == MaskBrushMode.MOVE) return
    val pt = Point2D(x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0))
    val stroke = buildMaskStroke(listOf(pt), editor)
    updateState(render = true) { s ->
      val cur = s.maskEditor ?: return@updateState s
      val base = flattenedForEdit(cur.draftMask)
      s.copy(maskEditor = cur.copy(draftMask = base, activeStroke = stroke))
    }
  }

  /** Appends a normalized canvas UV point to the active brush/eraser stroke. */
  fun appendMaskStrokePoint(x: Double, y: Double) {
    val state = _uiState.value
    val editor = state.maskEditor ?: return
    val active = editor.activeStroke ?: return
    val pt = Point2D(x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0))
    val last = active.points.lastOrNull()
    if (last != null && kotlin.math.hypot(pt.x - last.x, pt.y - last.y) < 0.0025) return
    val updated = active.copy(points = active.points + pt)
    updateState(render = true) { s ->
      val cur = s.maskEditor ?: return@updateState s
      s.copy(maskEditor = cur.copy(activeStroke = updated))
    }
  }

  /** Commits the in-progress stroke as one undoable entry on the mask undo stack. */
  fun finishMaskStroke() {
    val state = _uiState.value
    val editor = state.maskEditor ?: return
    val active = editor.activeStroke ?: return
    addMaskStroke(active)
  }

  /** Discards an in-progress stroke (e.g. when a second finger initiates zoom/pan). */
  fun cancelActiveMaskStroke() {
    if (_uiState.value.maskEditor?.activeStroke == null) return
    updateState(render = true) { s ->
      val cur = s.maskEditor ?: return@updateState s
      s.copy(maskEditor = cur.copy(activeStroke = null))
    }
  }

  /** Appends [stroke] to the draft mask as a single undoable edit (auto-keys in video mode). */
  fun addMaskStroke(stroke: BrushStroke) {
    val state = _uiState.value
    if (state.maskEditor == null) return
    updateState(render = true) { s ->
      val cur = s.maskEditor ?: return@updateState s
      val base = flattenedForEdit(cur.draftMask)
      val nextMask = base.copy(strokes = base.strokes + stroke)
      val nextSession = autoRecordMaskKeyframe(s, cur.layerId, nextMask) ?: s.videoSession
      s.copy(maskEditor = cur.pushUndo(nextMask), videoSession = nextSession)
    }
  }

  fun undoMaskStroke() {
    val state = _uiState.value
    val editor = state.maskEditor ?: return
    if (!editor.canUndo) return
    updateState(render = true) { s ->
      val cur = s.maskEditor ?: return@updateState s
      if (cur.undoStack.isEmpty()) return@updateState s
      val prev = cur.undoStack.last()
      val nextSession = autoRecordMaskKeyframe(s, cur.layerId, prev) ?: s.videoSession
      s.copy(
        maskEditor = cur.copy(
          draftMask = prev,
          activeStroke = null,
          undoStack = cur.undoStack.dropLast(1),
          redoStack = (cur.redoStack.takeLast(CanonicalSpecs.HISTORY_LIMIT - 1) + cur.draftMask),
        ),
        videoSession = nextSession,
      )
    }
  }

  fun redoMaskStroke() {
    val state = _uiState.value
    val editor = state.maskEditor ?: return
    if (!editor.canRedo) return
    updateState(render = true) { s ->
      val cur = s.maskEditor ?: return@updateState s
      if (cur.redoStack.isEmpty()) return@updateState s
      val next = cur.redoStack.last()
      val nextSession = autoRecordMaskKeyframe(s, cur.layerId, next) ?: s.videoSession
      s.copy(
        maskEditor = cur.copy(
          draftMask = next,
          activeStroke = null,
          undoStack = (cur.undoStack.takeLast(CanonicalSpecs.HISTORY_LIMIT - 1) + cur.draftMask),
          redoStack = cur.redoStack.dropLast(1),
        ),
        videoSession = nextSession,
      )
    }
  }

  fun toggleMaskOverlay() {
    if (_uiState.value.maskEditor == null) return
    updateState(render = true) { s ->
      val cur = s.maskEditor ?: return@updateState s
      s.copy(maskEditor = cur.copy(showOverlay = !cur.showOverlay))
    }
  }

  fun toggleMaskInvert() {
    if (_uiState.value.maskEditor == null) return
    updateState(render = true) { s ->
      val cur = s.maskEditor ?: return@updateState s
      val base = flattenedForEdit(cur.draftMask)
      val nextMask = base.copy(inverted = !base.inverted)
      val nextSession = autoRecordMaskKeyframe(s, cur.layerId, nextMask) ?: s.videoSession
      s.copy(maskEditor = cur.pushUndo(nextMask), videoSession = nextSession)
    }
  }

  fun setMaskBrushMode(mode: MaskBrushMode) {
    val state = _uiState.value
    if (state.maskEditor == null) return
    // Move mode is available in video mode only.
    val resolved = if (mode == MaskBrushMode.MOVE && !state.showMaskKeyframeTimeline) {
      MaskBrushMode.BRUSH
    } else {
      mode
    }
    updateState { s ->
      val cur = s.maskEditor ?: return@updateState s
      s.copy(maskEditor = cur.copy(mode = resolved, activeStroke = null))
    }
  }

  fun setMaskBrushStrength(strength: Int) {
    if (_uiState.value.maskEditor == null) return
    val clamped = strength.coerceIn(0, 100)
    updateState { s ->
      val cur = s.maskEditor ?: return@updateState s
      s.copy(maskEditor = cur.copy(brushStrength = clamped))
    }
  }

  fun setMaskBrushSize(size: Int) {
    if (_uiState.value.maskEditor == null) return
    val clamped = size.coerceIn(5, 100)
    updateState { s ->
      val cur = s.maskEditor ?: return@updateState s
      s.copy(maskEditor = cur.copy(brushSize = clamped))
    }
  }

  /** Discards all draft mask edits (and mask keyframes in video mode) and re-renders. */
  fun cancelLayerMask() {
    val state = _uiState.value
    if (state.maskEditor == null) return
    val wasVideoMask = state.showMaskKeyframeTimeline
    val undoMaskKeyframes = sessionMaskUndoKeyframes
    val restoredSource = if (wasVideoMask) releaseVideoScrubberSession(restoreReference = true) else false
    if (restoredSource) liveMode = false
    updateState(render = true, forceRender = true) { s ->
      val nextSession = if (wasVideoMask && undoMaskKeyframes != null && s.videoSession != null) {
        s.videoSession.copy(maskKeyframes = undoMaskKeyframes)
      } else {
        s.videoSession
      }
      s.copy(
        maskEditor = null,
        scrubFrameVersion = if (restoredSource) s.scrubFrameVersion + 1 else s.scrubFrameVersion,
        videoIsPlaying = false,
        videoPlayheadMs = if (wasVideoMask && nextSession != null) {
          nextSession.selectedFrameMs.coerceIn(0L, nextSession.durationMs.coerceAtLeast(0L))
        } else {
          s.videoPlayheadMs
        },
        videoSession = nextSession,
        edit = s.edit.setCompareOriginal(false),
      )
    }
  }

  /** Commits the draft mask (and mask keyframes in video mode) and re-renders downstream layers. */
  fun applyLayerMask(): Boolean {
    val state = _uiState.value
    val editor = state.maskEditor ?: return false
    val idx = editor.layerIndex
    val layer = state.layers.getOrNull(idx)
    if (layer == null || layer.id != editor.layerId) {
      cancelLayerMask()
      return false
    }
    val wasVideoMask = state.showMaskKeyframeTimeline
    val restoredSource = if (wasVideoMask) releaseVideoScrubberSession(restoreReference = true) else false
    if (restoredSource) liveMode = false
    val cleanedDraft = flattenedForEdit(editor.draftMask).copy(showOverlay = false)
    val finalMask = if (cleanedDraft.isActive) cleanedDraft else null
    updateState(render = true, forceRender = true) { s ->
      val target = s.layers.getOrNull(idx)
      val nextEdit = if (target != null && target.mask != finalMask) {
        val nextLayers = s.layers.mapIndexed { i, item ->
          if (i == idx) item.copy(mask = finalMask) else item
        }
        s.edit.setCompareOriginal(false).replaceLayers(nextLayers)
      } else {
        s.edit.setCompareOriginal(false)
      }
      s.copy(
        maskEditor = null,
        scrubFrameVersion = if (restoredSource) s.scrubFrameVersion + 1 else s.scrubFrameVersion,
        videoIsPlaying = false,
        videoPlayheadMs = if (wasVideoMask && s.videoSession != null) {
          s.videoSession.selectedFrameMs.coerceIn(0L, s.videoSession.durationMs.coerceAtLeast(0L))
        } else {
          s.videoPlayheadMs
        },
        edit = nextEdit,
      )
    }
    return true
  }

  // ------------------------------------------------------------------
  // Styles / looks
  // ------------------------------------------------------------------

  fun applySavedLook(look: SavedLook) {
    if (_uiState.value.photo == null) return
    applyLookSelection(LookStack.savedLookId(look.name), look.layers)
  }

  /**
   * One atomic look selection: tapping a different Look removes the active
   * Look's layers and appends the new cloned layers; tapping the active Look
   * toggles it off. Each interaction is one undoable history entry.
   */
  private fun applyLookSelection(lookId: String, templateLayers: List<EditLayer>) {
    if (_uiState.value.photo == null) return
    updateState(render = true) { s ->
      if (s.photo == null) return@updateState s
      val result = LookStack.select(
        currentLayers = s.layers,
        activeLookId = s.activeLookId,
        activeLookLayerIds = s.activeLookLayerIds,
        targetLookId = lookId,
        templateLayers = templateLayers,
      )
      s.copy(
        sheet = null,
        edit = s.edit.replaceLayers(result.layers),
        activeLookId = result.activeLookId,
        activeLookLayerIds = result.activeLookLayerIds,
      )
    }
  }

  fun applyLookLayers(lookLayers: List<EditLayer>) {
    if (_uiState.value.photo == null || lookLayers.isEmpty()) return
    updateState(render = true) { s ->
      s.copy(
        sheet = null,
        edit = s.edit.applyLookLayers(lookLayers),
        activeLookId = null,
        activeLookLayerIds = emptySet(),
      )
    }
  }

  // ------------------------------------------------------------------
  // P4.5: Stack copy / paste (canonical colorcrop JSON via StackSerializer)
  // ------------------------------------------------------------------

  /** Serializes the committed stack to the canonical `app:"colorcrop", version:1` JSON. */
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

  /** Reads the active color-grade wheel zone value: hue 0..359, sat 0..100, lum -100..100. */
  fun colorGradeZoneValue(field: String, zone: String? = null): Double {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return 0.0
    if (draft.tool != "colorGrade") return 0.0
    val z = zone ?: state.colorGradeZone
    val key = when (field) {
      "hue" -> "${z}Hue"
      "sat" -> "${z}Sat"
      "lum" -> "${z}Lum"
      else -> return 0.0
    }
    return (draft.params[key] as? Number)?.toDouble() ?: 0.0
  }

  /** Writes the active color-grade wheel zone value (hue wraps, sat/lum clamp). */
  fun setColorGradeZoneValue(field: String, value: Double) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "colorGrade") return
    val zone = state.colorGradeZone
    val key = when (field) {
      "hue" -> "${zone}Hue"
      "sat" -> "${zone}Sat"
      "lum" -> "${zone}Lum"
      else -> return
    }
    val v = when (field) {
      "hue" -> (((value % 360.0) + 360.0) % 360.0).let { if (it >= 359.5) 0.0 else it }
      "sat" -> value.coerceIn(0.0, 100.0)
      else -> value.coerceIn(-100.0, 100.0)
    }
    updateDraftParams(linkedMapOf(key to v))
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

  private fun curvesKey(channel: String): String? = when (channel) {
    "rgb" -> "rgbPoints"
    "r" -> "rPoints"
    "g" -> "gPoints"
    "b" -> "bPoints"
    else -> null
  }

  private fun curvesPointsFor(params: JsonMap, channel: String): List<CurvePoint> {
    val key = curvesKey(channel) ?: return emptyList()
    return CurvePresets.parseCurvePoints(params[key])
      ?: listOf(CurvePoint(0.0, 0.0), CurvePoint(1.0, 1.0))
  }

  private fun writeCurvesPoints(channel: String, points: List<CurvePoint>) {
    val key = curvesKey(channel) ?: return
    updateDraftParams(linkedMapOf(key to points.toList()))
  }

  /** Selects the curves channel tab (rgb / r / g / b). */
  fun setCurvesChannel(channel: String) {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "curves") return
    if (curvesKey(channel) == null) return
    if (channel == state.curvesChannel) return
    updateState { it.copy(curvesChannel = channel, curvesSelectedPoint = -1) }
  }

  /** Applies a curves preset index (0..6) and rewrites the four spline arrays. */
  fun setCurvesPreset(index: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "curves") return
    val next = index.coerceIn(0, CanonicalSpecs.CURVE_PRESET_COUNT - 1)
    val params = CurvePresets.applyToParams(draft.params.toMutableMap(), next)
    updateDraftParams(params)
    updateState { it.copy(curvesChannel = "rgb", curvesSelectedPoint = -1) }
    showHud("Curves preset ${CurvePresets.presetName(next)}")
  }

  /** Selects a spline control point on the current channel (-1 = none). */
  fun selectCurvesPoint(index: Int) {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "curves") return
    val clamped = index.coerceIn(-1, 9)
    if (clamped == state.curvesSelectedPoint) return
    updateState { it.copy(curvesSelectedPoint = clamped) }
  }

  /**
   * Moves the selected curves point on the current channel to (x, y). The x
   * coordinate stays between its neighbours (as in the web editor), endpoints
   * keep their pinned x, and y is clamped to 0..1.
   */
  fun moveCurvesPoint(x: Double, y: Double) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "curves") return
    val channel = state.curvesChannel
    val idx = state.curvesSelectedPoint
    if (idx < 0 || curvesKey(channel) == null) return
    val points = curvesPointsFor(draft.params, channel)
    if (idx !in points.indices) return
    val isFirst = idx == 0
    val isLast = idx == points.lastIndex
    val minX = if (isFirst) 0.0 else points[idx - 1].x + 0.02
    val maxX = if (isLast) 1.0 else points[idx + 1].x - 0.02
    val nx = when {
      isFirst -> 0.0
      isLast -> 1.0
      else -> x.coerceIn(minX, maxX)
    }
    val next = points.toMutableList().apply {
      set(idx, CurvePoint(nx, y.coerceIn(0.0, 1.0)))
    }
    writeCurvesPoints(channel, next)
  }

  /**
   * Adds a control point at (x, y) on the active channel (max 10 points,
   * matching the web editor), sorts by x and selects the new point.
   */
  fun addCurvesPoint(x: Double, y: Double): Boolean {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return false
    if (draft.tool != "curves") return false
    val channel = state.curvesChannel
    if (curvesKey(channel) == null) return false
    val points = curvesPointsFor(draft.params, channel)
    if (points.size >= 10) return false
    val px = x.coerceIn(0.0, 1.0)
    val py = y.coerceIn(0.0, 1.0)
    val next = (points + CurvePoint(px, py)).sortedBy { it.x }
    val newIndex = next.indexOfFirst { it.x == px && it.y == py }.coerceAtLeast(0)
    writeCurvesPoints(channel, next)
    updateState { it.copy(curvesSelectedPoint = newIndex) }
    return true
  }

  /** Removes the selected internal curve point; endpoints are pinned. */
  fun removeSelectedCurvesPoint(): Boolean {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return false
    if (draft.tool != "curves") return false
    val channel = state.curvesChannel
    if (curvesKey(channel) == null) return false
    val idx = state.curvesSelectedPoint
    val points = curvesPointsFor(draft.params, channel)
    if (idx <= 0 || idx >= points.lastIndex) return false
    val next = points.toMutableList().apply { removeAt(idx) }
    writeCurvesPoints(channel, next)
    updateState { it.copy(curvesSelectedPoint = -1) }
    return true
  }

  // -- `selective`: max-8 points, mask, add mode ----------------------

  /** Whether taps add a new point (true) or move the current one (false). */
  fun setSelectiveAddMode(add: Boolean) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    if (add == state.selectiveAddMode && draft.params.bool("addMode") == add) return
    updateState(render = true) { s ->
      if (s.edit.activeTool?.tool != "selective") return@updateState s
      s.copy(
        selectiveAddMode = add,
        edit = s.edit.updateDraftParams(linkedMapOf("addMode" to add)),
      )
    }
  }

  /** Shows/hides the red mask overlay while dragging or when toggled on. */
  fun toggleSelectiveMask() {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "selective") return
    setSelectiveMaskVisible(!state.showSelectiveMask)
  }

  /** Shows/hides all selective point badges and guides on the stage. */
  fun toggleSelectivePoints() {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "selective") return
    setSelectivePointsVisible(!state.showSelectivePoints)
  }

  /** Toggles the stage points visibility flag. */
  fun setSelectivePointsVisible(visible: Boolean) {
    val state = _uiState.value
    if (state.edit.activeTool?.tool != "selective") return
    if (state.showSelectivePoints == visible) return
    updateState { it.copy(showSelectivePoints = visible) }
  }

  /**
   * Parameter indices shown in the floating parameter menu. Selective hides the
   * six per-point adjustments there — radius is driven by pinch/handle instead.
   */
  fun paramMenuIndices(toolId: String): List<Int> {
    val params = catalog.tool(toolId)?.params ?: return emptyList()
    return when (toolId) {
      "selective" -> params.indices.filter { params[it].id != "radius" }
      "lensBlur" -> {
        val draft = _uiState.value.edit.activeTool
        val linear = draft?.tool == "lensBlur" && draft.params.str("mode", "radial") == "linear"
        if (linear) params.indices.toList() else params.indices.filter { params[it].id != "angle" }
      }
      else -> params.indices.toList()
    }
  }

  /** Resets one selective point's six adjustments and radius to defaults. */
  fun resetSelectivePoint(index: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val points = draft.params.selectivePoints()
    val point = points.getOrNull(index) ?: return
    val reset = point.copy(
      radius = 0.28,
      brightness = 0.0,
      contrast = 0.0,
      saturation = 0.0,
      structure = 0.0,
      temperature = 0.0,
      tint = 0.0,
    )
    val next = points.toMutableList().apply { this[index] = reset }
    val patch = linkedMapOf<String, Any?>(
      "points" to next.toList(),
      "showMask" to false,
    )
    val activeIndex = draft.params["activePoint"]?.let { (it as? Number)?.toInt() } ?: 0
    if (activeIndex == index) patch.putAll(StageInteractions.selectiveTopLevelPatch(reset))
    updateState(render = true) { s ->
      if (s.edit.activeTool?.tool != "selective") return@updateState s
      s.copy(
        loupePosition = null,
        showSelectiveMask = false,
        edit = s.edit.updateDraftParams(patch),
      )
    }
  }

  /** Writes the shader's `showMask` flag and the UI mask state together. */
  fun setSelectiveMaskVisible(visible: Boolean) {
    updateState(render = true) { s ->
      if (s.edit.activeTool?.tool != "selective") return@updateState s
      if (s.showSelectiveMask == visible && s.edit.activeTool.params.bool("showMask") == visible) {
        return@updateState s
      }
      s.copy(
        showSelectiveMask = visible,
        edit = s.edit.updateDraftParams(linkedMapOf("showMask" to visible)),
      )
    }
  }

  /** Adds a selective point at normalized (x, y), clamped to 0.02..0.98, max 8. */
  fun addSelectivePoint(x: Float, y: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val points = draft.params.selectivePoints()
    if (points.size >= CanonicalSpecs.SELECTIVE_MAX_POINTS) {
      updateState { it.copy(loupePosition = null, showSelectiveMask = false) }
      return
    }
    val cx = x.coerceIn(0.02f, 0.98f).toDouble()
    val cy = y.coerceIn(0.02f, 0.98f).toDouble()
    addSelectivePointWithColor(cx, cy, sampleSourceColor(cx, cy))
  }

  private fun addSelectivePointWithColor(cx: Double, cy: Double, rgb: Triple<Double, Double, Double>) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val points = draft.params.selectivePoints()
    if (points.size >= CanonicalSpecs.SELECTIVE_MAX_POINTS) return
    val (r, g, b) = rgb
    val point = SelectivePoint(
      x = cx,
      y = cy,
      radius = 0.28,
      sampleR = r,
      sampleG = g,
      sampleB = b,
    )
    val next = points + point
    val patch = linkedMapOf<String, Any?>(
      "points" to next,
      "activePoint" to (next.size - 1).toDouble(),
      "addMode" to false,
      "showMask" to false,
      "brightness" to 0.0,
      "contrast" to 0.0,
      "saturation" to 0.0,
      "structure" to 0.0,
      "temperature" to 0.0,
      "tint" to 0.0,
      "radius" to 28.0,
    )
    updateState(render = true) { s ->
      s.copy(
        selectiveAddMode = false,
        showSelectiveMask = false,
        loupePosition = null,
        edit = s.edit.updateDraftParams(patch),
      )
    }
    showHud("Point ${next.size} added")
  }

  /** Makes [index] the active point, shows the loupe and red mask while dragging. */
  fun beginSelectivePointDrag(index: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val points = draft.params.selectivePoints()
    val point = points.getOrNull(index) ?: return
    val patch = linkedMapOf<String, Any?>(
      "activePoint" to index.toDouble(),
      "addMode" to false,
      "showMask" to true,
    ).apply { putAll(StageInteractions.selectiveTopLevelPatch(point)) }
    updateState(render = true) { s ->
      if (s.edit.activeTool?.tool != "selective") return@updateState s
      s.copy(
        selectiveAddMode = false,
        showSelectiveMask = true,
        loupePosition = Pair(point.x.toFloat(), point.y.toFloat()),
        edit = s.edit.updateDraftParams(patch),
      )
    }
  }

  /** Moves the active selective point to absolute normalized (x, y) and resamples. */
  fun moveActiveSelectivePointTo(x: Float, y: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val index = (draft.params["activePoint"] as? Number)?.toInt() ?: 0
    applySelectivePointMove(index, x, y)
  }

  /** Moves the selective point with [pointId] by (dx, dy) in normalized UV. */
  fun moveSelectivePoint(pointId: String, dx: Float, dy: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val points = draft.params.selectivePoints()
    val index = points.indexOfFirst { it.id == pointId }
    if (index < 0) return
    val point = points[index]
    applySelectivePointMove(index, (point.x + dx).toFloat(), (point.y + dy).toFloat())
  }

  private fun applySelectivePointMove(index: Int, x: Float, y: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val points = draft.params.selectivePoints()
    val point = points.getOrNull(index) ?: return
    val nx = x.toDouble().coerceIn(0.02, 0.98)
    val ny = y.toDouble().coerceIn(0.02, 0.98)
    val (r, g, b) = sampleSourceColor(nx, ny)
    val moved = point.copy(x = nx, y = ny, sampleR = r, sampleG = g, sampleB = b)
    val allPoints = points.toMutableList()
    allPoints[index] = moved
    val patch = linkedMapOf<String, Any?>(
      "points" to allPoints.toList(),
      "activePoint" to index.toDouble(),
      "showMask" to true,
    )
    updateState(render = true) { s ->
      if (s.edit.activeTool?.tool != "selective") return@updateState s
      s.copy(
        loupePosition = Pair(nx.toFloat(), ny.toFloat()),
        showSelectiveMask = true,
        edit = s.edit.updateDraftParams(patch),
      )
    }
  }

  /** Clears the loupe and red mask when the point/radius finger lifts. */
  fun endSelectiveDrag() {
    updateState(render = true) { s ->
      if (s.edit.activeTool?.tool != "selective") return@updateState s
      if (s.loupePosition == null && !s.showSelectiveMask && !s.edit.activeTool.params.bool("showMask")) {
        return@updateState s
      }
      s.copy(
        loupePosition = null,
        showSelectiveMask = false,
        edit = s.edit.updateDraftParams(linkedMapOf("showMask" to false)),
      )
    }
  }

  /** Two-finger pinch from a captured start raw radius; clamps to 5..80 and shows mask. */
  fun pinchActiveSelectiveRadius(startRaw: Double, startDistPx: Float, distPx: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val raw = StageInteractions.pinchSelectiveRadius(startRaw, startDistPx, distPx)
    setActiveSelectiveRadius(raw)
  }

  /** Resizes the active selective point's radius (raw 5..80) while dragging its handle. */
  fun setActiveSelectiveRadius(raw: Double) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val points = draft.params.selectivePoints()
    val index = (draft.params["activePoint"] as? Number)?.toInt() ?: 0
    val point = points.getOrNull(index) ?: return
    val normalized = StageInteractions.normalizedRadius(raw.coerceIn(5.0, 80.0))
    val updated = points.toMutableList()
    updated[index] = point.copy(radius = normalized)
    val patch = linkedMapOf<String, Any?>(
      "points" to updated.toList(),
      "activePoint" to index.toDouble(),
      "radius" to normalized * 100.0,
      "showMask" to true,
    )
    updateState(render = true) { s ->
      if (s.edit.activeTool?.tool != "selective") return@updateState s
      s.copy(
        showSelectiveMask = true,
        edit = s.edit.updateDraftParams(patch),
      )
    }
  }

  /** Deletes the selective point at [index]. */
  fun deleteSelectivePoint(index: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "selective") return
    val points = draft.params.selectivePoints()
    if (index !in points.indices) return
    val activeIndex = (draft.params["activePoint"] as? Number)?.toInt() ?: 0
    val next = points.toMutableList().apply { removeAt(index) }
    val newActive = when {
      next.isEmpty() -> 0
      index < activeIndex -> (activeIndex - 1).coerceIn(0, next.lastIndex)
      else -> activeIndex.coerceIn(0, next.lastIndex)
    }
    val patch = linkedMapOf<String, Any?>(
      "points" to next.toList(),
      "activePoint" to newActive.toDouble(),
      "showMask" to false,
    )
    if (next.isNotEmpty()) {
      patch.putAll(StageInteractions.selectiveTopLevelPatch(next[newActive]))
    } else {
      patch.putAll(
        linkedMapOf(
          "brightness" to 0.0,
          "contrast" to 0.0,
          "saturation" to 0.0,
          "structure" to 0.0,
          "temperature" to 0.0,
          "tint" to 0.0,
          "radius" to 28.0,
        ),
      )
    }
    updateState(render = true) { s ->
      s.copy(
        loupePosition = null,
        showSelectiveMask = false,
        edit = s.edit.updateDraftParams(patch),
      )
    }
  }

  // -- `crop`: aspect ratios, rect drags, 90° rotate, flips -----------

  /**
   * Pixel dimensions fed into the active crop draft: the output of all layers
   * before it. For a new crop layer that is the current stack output; when
   * reopening an existing crop layer it is the layer's original input size.
   */
  fun cropInputSize(state: EditorUiState = _uiState.value): SizeI? {
    val photo = state.photo ?: return null
    val draft = state.edit.activeTool ?: return null
    if (draft.tool != "crop") return null
    val layers = state.edit.layers
    val idx = draft.editingIndex
    val before = if (idx != null && idx in layers.indices) layers.take(idx) else layers
    return StackGeometry.computeOutputDimensions(photo.sourceWidth, photo.sourceHeight, before)
  }

  private fun updateCropDraftParams(patch: Map<String, Any?>, render: Boolean): Boolean {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return false
    if (draft.tool != "crop") return false
    updateState(render = render) { s ->
      if (s.edit.activeTool?.tool != "crop") s
      else s.copy(edit = s.edit.updateDraftParams(patch))
    }
    return true
  }

  /**
   * Sets the crop aspect ratio (`free`, `original`, `1:1`, `4:3`, `3:4`,
   * `3:2`, `2:3`, `16:9`, `9:16`, `4:5`, `5:4`) and recomputes the largest
   * centered rect in the post-rotate90 frame. Locked ratios apply while resizing.
   */
  fun setCropAspect(aspect: String) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "crop") return
    if (aspect !in CanonicalSpecs.CROP_ASPECTS) return
    if (aspect == draft.params.str("aspect", "free")) return
    val input = cropInputSize(state) ?: return
    val rot = (draft.params["rotate90"] as? Number)?.toInt() ?: 0
    val rect = CropMath.rectForAspect(input.width, input.height, rot, aspect)
    val patch = CropMath.rectPatch(rect).apply { put("aspect", aspect) }
    // Only the overlay rect changes; the active-crop live preview is always
    // uncropped, so no GPU render is needed.
    updateCropDraftParams(patch, render = false)
  }

  /** Updates the normalized crop rect (0..1 in the post-rotate90 frame). */
  fun updateCropRect(rect: CropRect) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "crop") return
    val clamped = CropMath.clampRect(rect)
    val current = CropMath.rectFromParams(draft.params)
    if (rectsNear(clamped, current)) return
    updateCropDraftParams(CropMath.rectPatch(clamped), render = false)
  }

  /** Cycles crop rotate90 by 90° clockwise, rotating the frame + crop rect. */
  fun rotateCrop90() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "crop") return
    val rot = (draft.params["rotate90"] as? Number)?.toInt() ?: 0
    val next = CropMath.nextRotate90(rot)
    val aspect = draft.params.str("aspect", "free")
    val rect = CropMath.rotateRect90Cw(CropMath.rectFromParams(draft.params))
    val patch = CropMath.rectPatch(rect).apply {
      put("rotate90", next.toDouble())
      put("aspect", CropMath.swapAspect(aspect))
    }
    updateCropDraftParams(patch, render = true)
  }

  /** Swaps the crop ratio orientation (e.g. 4:3 ↔ 3:4, 16:9 ↔ 9:16). */
  fun swapCropRatio() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "crop") return
    val input = cropInputSize(state) ?: return
    val aspect = draft.params.str("aspect", "free")
    val rot = (draft.params["rotate90"] as? Number)?.toInt() ?: 0
    when (aspect) {
      "free" -> {
        val frameAspect = CropMath.frameAspect(input.width, input.height, rot)
        val swapped = CropMath.swapRectRatio(CropMath.rectFromParams(draft.params), frameAspect)
        updateCropDraftParams(CropMath.rectPatch(swapped), render = false)
      }
      "original" -> Unit
      else -> {
        val nextAspect = CropMath.swapAspect(aspect)
        if (nextAspect == aspect) return
        val rect = CropMath.rectForAspect(input.width, input.height, rot, nextAspect)
        val patch = CropMath.rectPatch(rect).apply { put("aspect", nextAspect) }
        updateCropDraftParams(patch, render = false)
      }
    }
  }

  /** Flips the crop horizontally and/or vertically. */
  fun flipCrop(horizontal: Boolean, vertical: Boolean) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "crop") return
    val patch = linkedMapOf<String, Any?>()
    if (horizontal) patch["flipH"] = !(draft.params["flipH"] as? Boolean ?: false)
    if (vertical) patch["flipV"] = !(draft.params["flipV"] as? Boolean ?: false)
    if (patch.isNotEmpty()) updateCropDraftParams(patch, render = true)
  }

  private fun rectsNear(a: CropRect, b: CropRect): Boolean =
    kotlin.math.abs(a.left - b.left) < 1e-9 &&
      kotlin.math.abs(a.top - b.top) < 1e-9 &&
      kotlin.math.abs(a.right - b.right) < 1e-9 &&
      kotlin.math.abs(a.bottom - b.bottom) < 1e-9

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

  /** Moves the text overlay by a normalized UV delta from a captured start position. */
  fun moveTextBy(deltaX: Float, deltaY: Float, startX: Float? = null, startY: Float? = null) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "text") return
    val baseX = startX ?: (draft.params["x"] as? Number)?.toFloat() ?: 0.5f
    val baseY = startY ?: (draft.params["y"] as? Number)?.toFloat() ?: 0.5f
    updateDraftParams(
      linkedMapOf(
        "x" to (baseX + deltaX).toDouble().coerceIn(0.0, 1.0),
        "y" to (baseY + deltaY).toDouble().coerceIn(0.0, 1.0),
      ),
    )
  }

  /** Updates text scale (20..300) and rotation (-180..180) from two-finger pinch/rotate gestures. */
  fun transformText(scale: Double, rotationDeg: Double) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "text") return
    val clampedScale = if (scale.isFinite()) scale.coerceIn(20.0, 300.0) else 100.0
    val wrappedRot = OverlayTransform.wrapRotation(rotationDeg)
    updateDraftParams(linkedMapOf("scale" to clampedScale, "rotation" to wrappedRot))
  }

  /** Sets optional video Visible Range (`startMs`, `endMs`) on the active text draft. */
  fun setTextVisibleRange(startMs: Long, endMs: Long) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "text") return
    val durationMs = state.videoSession?.durationMs ?: return
    val (normStart, normEnd) = TextRangeSupport.normalizeRange(startMs, endMs, durationMs)
    updateDraftParams(linkedMapOf("startMs" to normStart.toDouble(), "endMs" to normEnd.toDouble()))
  }

  /** Resets the active text layer's video Visible Range back to full clip. */
  fun clearTextVisibleRange() {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "text") return
    updateDraftParams(linkedMapOf("startMs" to -1.0, "endMs" to -1.0))
  }

  // -- `overlay`: imported PNG/logo/watermark with transform & blend ----

  /** Imports a user-chosen overlay image (preserving PNG alpha) into app-private storage. */
  fun importOverlayImage(uri: Uri) {
    val store = overlayImageStore
    if (store == null) {
      updateState { it.copy(overlayError = "Image overlay import is unavailable") }
      return
    }
    viewModelScope.launch {
      try {
        val path = withContext(ioDispatcher) { store.importFromUri(uri) }
        updateState(render = true) { s ->
          val activeDraft = s.edit.activeTool
          val nextEdit = if (activeDraft?.tool == "overlay") {
            s.edit.updateDraftParams(linkedMapOf("imagePath" to path))
          } else {
            s.edit
          }
          s.copy(overlayError = null, edit = nextEdit)
        }
        showHud("Overlay image added")
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        updateState { it.copy(overlayError = t.message ?: "Could not import overlay image") }
      }
    }
  }

  /** Sets the active Image Overlay blend mode (`normal`, `screen`, `multiply`, `overlay`, `add`). */
  fun setOverlayBlendMode(mode: String) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "overlay") return
    val normalized = mode.lowercase().trim()
    if (normalized !in OverlayTransform.BLEND_MODES) return
    if (normalized == draft.params.str("blendMode", "normal")) return
    updateDraftParams(linkedMapOf("blendMode" to normalized))
  }

  /** Moves the active Image Overlay by a UV delta from a captured start translation. */
  fun moveOverlay(deltaX: Float, deltaY: Float, startX: Float? = null, startY: Float? = null) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "overlay") return
    val baseX = startX ?: (draft.params["tx"] as? Number)?.toFloat() ?: 0f
    val baseY = startY ?: (draft.params["ty"] as? Number)?.toFloat() ?: 0f
    updateDraftParams(
      linkedMapOf(
        "tx" to OverlayTransform.clampTranslate((baseX + deltaX).toDouble()),
        "ty" to OverlayTransform.clampTranslate((baseY + deltaY).toDouble()),
      ),
    )
  }

  /** Updates overlay scale (10..400) and rotation (-180..180) from pinch/rotate gestures. */
  fun transformOverlay(scale: Double, rotationDeg: Double) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "overlay") return
    updateDraftParams(
      linkedMapOf(
        "scale" to OverlayTransform.clampScale(scale),
        "rotation" to OverlayTransform.wrapRotation(rotationDeg),
      ),
    )
  }

  private fun collectReferencedOverlayPaths(state: EditorUiState): Set<String> {
    val paths = HashSet<String>()
    fun addFromLayers(layers: List<EditLayer>) {
      for (layer in layers) {
        if (layer.tool == "overlay") {
          layer.params.str("imagePath", "").trim().takeIf { it.isNotEmpty() }?.let(paths::add)
        }
      }
    }
    addFromLayers(state.edit.history.present)
    state.edit.history.past.forEach(::addFromLayers)
    state.edit.history.future.forEach(::addFromLayers)
    state.edit.activeTool?.let { draft ->
      if (draft.tool == "overlay") {
        draft.params.str("imagePath", "").trim().takeIf { it.isNotEmpty() }?.let(paths::add)
      }
    }
    return paths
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

  /** Moves the double-exposure second image by a UV delta (clamped -1..1). */
  fun moveDoubleExposureSecond(deltaX: Float, deltaY: Float, startX: Float? = null, startY: Float? = null) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    if (draft.tool != "doubleExposure") return
    val baseX = startX ?: (draft.params["tx"] as? Number)?.toFloat() ?: 0f
    val baseY = startY ?: (draft.params["ty"] as? Number)?.toFloat() ?: 0f
    val tx = (baseX + deltaX).coerceIn(-1f, 1f)
    val ty = (baseY + deltaY).coerceIn(-1f, 1f)
    updateDraftParams(linkedMapOf("tx" to tx.toDouble(), "ty" to ty.toDouble()))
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
    moveFocusRingTo(cx + dx, cy + dy)
  }

  /** Places the lensBlur/vignette focus-ring centre at normalized (x, y), clamped 0.05..0.95. */
  fun moveFocusRingTo(x: Float, y: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val tool = draft.tool
    if (tool != "lensBlur" && tool != "vignette") return
    val nextX = x.coerceIn(0.05f, 0.95f)
    val nextY = y.coerceIn(0.05f, 0.95f)
    if ((draft.params["centerX"] as? Number)?.toFloat() == nextX &&
      (draft.params["centerY"] as? Number)?.toFloat() == nextY
    ) return
    updateDraftParams(linkedMapOf("centerX" to nextX.toDouble(), "centerY" to nextY.toDouble()))
    showHud("Focus  (${(nextX * 100).toInt()}, ${(nextY * 100).toInt()})")
  }

  /** Selects one of the 8 grainyFilm style looks (clamped to 0..7). */
  fun setGrainyFilmStyle(index: Int) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "grainyFilm") return
    val next = index.coerceIn(0, CanonicalSpecs.GRAINY_FILM_STYLE_NAMES.lastIndex)
    if (next == ((draft.params["style"] as? Number)?.toInt() ?: 0)) return
    updateDraftParams(linkedMapOf("style" to next.toDouble()))
    showHud("Style  ${CanonicalSpecs.GRAINY_FILM_STYLE_NAMES[next]}")
  }

  /**
   * Switches lensBlur between `radial` and `linear` focus modes, matching the
   * web defaults for each mode's radius and transition width.
   */
  fun setLensBlurMode(mode: String) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "lensBlur") return
    if (mode != "radial" && mode != "linear") return
    if (mode == draft.params.str("mode", "radial")) return
    val linear = mode == "linear"
    updateDraftParams(
      linkedMapOf(
        "mode" to mode,
        "radius" to if (linear) 16.0 else 26.0,
        "transition" to if (linear) 28.0 else 40.0,
      ),
    )
    if (!linear) {
      val params = catalog.tool("lensBlur")?.params
      val currentParamId = params?.getOrNull(_uiState.value.activeParamIndex)?.id
      if (currentParamId == "angle") {
        updateState { it.copy(activeParamIndex = 0) }
      }
    }
    showHud(if (linear) "Linear" else "Radial")
  }

  /** Sets the lensBlur focus radius (raw 5..80, stored raw like web). */
  fun setLensBlurRadius(raw: Double) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "lensBlur") return
    val next = raw.coerceIn(StageInteractions.LENS_RADIUS_MIN, StageInteractions.LENS_RADIUS_MAX)
    updateDraftParams(linkedMapOf("radius" to next))
    showHud("Focus Radius  ${next.toInt()}")
  }

  /** Sets the lensBlur linear-strip angle in degrees (-90..90). */
  fun setLensBlurAngle(angleDeg: Double) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "lensBlur") return
    val next = angleDeg.coerceIn(-90.0, 90.0)
    updateDraftParams(linkedMapOf("angle" to next))
    showHud("Linear Angle  ${next.toInt()}")
  }

  /**
   * Applies a two-finger pinch to lensBlur: radius scales with finger distance
   * from the drag-start radius (clamped 5..80); linear mode also rotates the
   * band angle by [angleDeltaDeg] from its drag-start angle.
   */
  fun pinchLensBlur(
    startRadiusRaw: Double,
    startDistPx: Float,
    distPx: Float,
    linear: Boolean,
    startAngleDeg: Double,
    angleDeltaDeg: Float,
  ) {
    val draft = _uiState.value.edit.activeTool ?: return
    if (draft.tool != "lensBlur") return
    val radius = StageInteractions.pinchRadius(startRadiusRaw, startDistPx, distPx)
    val patch = linkedMapOf<String, Any?>("radius" to radius)
    if (linear) {
      val angle = StageInteractions.wrapLensAngleDeg(kotlin.math.round(startAngleDeg + angleDeltaDeg))
      patch["angle"] = angle
    }
    updateDraftParams(patch)
    showHud("Focus Radius  ${radius.toInt()}")
  }

  // ------------------------------------------------------------------
  // Compare / split / scrubbing
  // ------------------------------------------------------------------

  /**
   * Hold-to-preview-original. Deliberately does NOT queue an offscreen render:
   * the stage draws the decoded original source bitmap directly while the flag
   * is on, so press/release (and rapid repeated taps) are instant and can never
   * desync the live RenderEffect path.
   */
  fun setCompareOriginal(on: Boolean) {
    val state = _uiState.value
    if (state.photo == null || state.edit.compareOriginal == on) return
    updateState { s -> s.copy(edit = s.edit.setCompareOriginal(on)) }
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

  fun setExportFormat(format: app.colorcrop.editor.engine.export.ExportFormat.Format) {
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
          flushSaveCurrentProject()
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
    if (state.pendingVideoPicker != null) {
      cancelVideoFramePicker()
      return true
    }
    if (state.edit.compareOriginal) {
      setCompareOriginal(false)
      return true
    }
    if (state.sheet != null) {
      closeSheet()
      return true
    }
    if (state.maskEditor != null) {
      cancelLayerMask()
      return true
    }
    if (state.edit.activeTool != null) {
      cancelActiveTool()
      return true
    }
    // Timeline screen: flush-save and return to the Home Gallery.
    if (state.timelineVisible) {
      closeTimelineProject()
      return true
    }
    // Idle grading editor in a multi-clip project: return to the timeline.
    if (state.photo != null && state.videoSession?.clips?.isNotEmpty() == true) {
      openMultiClipTimeline()
      return true
    }
    // Idle editor (photo or single video): flush-save the project and return to Home Gallery.
    if (state.photo != null) {
      closeProject()
      return true
    }
    return false
  }

  /**
   * Drops non-essential caches under system memory pressure. Safe from the
   * main thread: file cleanup runs on the IO dispatcher, active exports keep
   * their temp file, and no bitmap that Compose may still draw is recycled.
   */
  fun onTrimMemory(level: Int) {
    if (!VideoMemoryTrim.shouldTrimCaches(level)) return
    // Evict cached scrub frames and 3D LUT textures safely (no recycled bitmaps Compose may draw).
    videoFrameScrubber?.evictAll()
    lutLibrary?.trimCache()
    (previewAuxProvider as? ExportAuxProvider)?.trimOverlayCache()
    val ctx = appContext ?: return
    val exportBusy = _uiState.value.videoExport is VideoExportUiState.Progress
    val overlayStore = overlayImageStore
    val referencedOverlays = collectReferencedOverlayPaths(_uiState.value)
    viewModelScope.launch(ioDispatcher) {
      runCatching {
        overlayStore?.cleanupUnused(referencedOverlays)
        if (!exportBusy) {
          File(ctx.cacheDir, "video_export").listFiles()?.forEach { file ->
            runCatching { file.delete() }
          }
        }
        if (VideoMemoryTrim.shouldTrimShareCache(level)) {
          File(ctx.cacheDir, "shared").listFiles()?.forEach { file ->
            if (file.name.startsWith("video_share_")) runCatching { file.delete() }
          }
        }
      }
    }
  }

  public override fun onCleared() {
    loadGeneration++
    exportJob?.cancel()
    runCatching { videoExporter?.cancel() }
    val clearedAudioPath = _uiState.value.videoSession?.audioTrack?.cachedFilePath
    if (clearedAudioPath != null) {
      audioImporter?.deleteFileSafely(clearedAudioPath)
    }
    releaseVideoScrubberSession(restoreReference = false)
    lutLibrary?.trimCache()
    hudJob?.cancel()
    renderChannel.close()
    // The render loop's finally block closes the preview engine, recycles the
    // owned bitmaps and disposes the render thread's GPU pool once any
    // in-flight render has finished.
    renderScope.cancel()
    super.onCleared()
  }

  // ------------------------------------------------------------------
  // H1: Non-destructive project persistence & Home Gallery actions
  // ------------------------------------------------------------------

  /** Refreshes the Home Gallery project list from disk. */
  fun refreshRecentProjects() {
    val store = projectStore ?: return
    viewModelScope.launch {
      val list = runCatching {
        withContext(ioDispatcher) { store.listProjects() }
      }.getOrDefault(emptyList())
      _recentProjects.value = list
    }
  }

  /** Returns the saved thumbnail file for a project, or null when missing. */
  fun projectThumbnailFile(projectId: String): File? = projectStore?.thumbnailFile(projectId)

  /** Deletes saved projects and reclaims their disk space. */
  fun deleteProjects(ids: Collection<String>) {
    val store = projectStore ?: return
    val targets = ids.toList()
    if (targets.isEmpty()) return
    viewModelScope.launch {
      runCatching { withContext(ioDispatcher) { store.deleteProjects(targets) } }
      val updated = runCatching { withContext(ioDispatcher) { store.listProjects() } }.getOrDefault(emptyList())
      _recentProjects.value = updated
    }
  }

  /** Duplicates a saved project folder. */
  fun duplicateProject(projectId: String) {
    val store = projectStore ?: return
    viewModelScope.launch {
      runCatching { withContext(ioDispatcher) { store.duplicateProject(projectId) } }
      val updated = runCatching { withContext(ioDispatcher) { store.listProjects() } }.getOrDefault(emptyList())
      _recentProjects.value = updated
    }
  }

  /** Flush-saves the active editor session now (cancels the debounce timer). */
  fun flushSaveCurrentProject() {
    if (projectStore == null) return
    val snapshot = _uiState.value
    if (!hasPersistableContent(snapshot)) return
    autoSaveJob?.cancel()
    autoSaveJob = null
    lastAutoSaveSignature = signatureOf(snapshot)
    val epoch = projectEpoch
    viewModelScope.launch {
      runCatching { persistSnapshot(snapshot, epoch, updateCurrentId = true) }
    }
  }

  /**
   * Flush-saves the active project and returns to the Home Gallery (clears the
   * open photo/video session). The save runs before the editor clears so the
   * saved thumbnail can use the current rendered preview bitmap.
   */
  fun closeProject() {
    val state = _uiState.value
    if (state.photo == null && !state.timelineVisible) return
    autoSaveJob?.cancel()
    autoSaveJob = null
    closeProjectJob?.cancel()
    closeProjectJob = viewModelScope.launch {
      val canSave = state.edit.activeTool == null && state.maskEditor == null
      if (projectStore != null && canSave && hasPersistableContent(state)) {
        runCatching { persistSnapshot(state, projectEpoch, updateCurrentId = false) }
      }
      clearWorkspace()
    }
  }

  /** Opens a saved project straight into the editor with its full stack restored. */
  fun openProject(projectId: String) {
    val store = projectStore
    if (store == null) {
      showPhotoError("Project storage is unavailable")
      return
    }
    if (_uiState.value.photo != null || _uiState.value.timelineVisible) flushSaveCurrentProject()
    closeProjectJob?.cancel()
    val generation = ++loadGeneration
    updateState { it.copy(loadingPhoto = true, photoError = null, sheet = null, projectNotice = null) }
    viewModelScope.launch {
      try {
        val doc = withContext(ioDispatcher) { store.loadProject(projectId) }
        if (generation != loadGeneration) return@launch
        if (doc == null) {
          updateState { it.copy(loadingPhoto = false, photoError = "Could not open project") }
          refreshRecentProjects()
          return@launch
        }
        when (doc.mediaType) {
          ProjectMediaType.PHOTO -> restorePhotoProject(doc, generation)
          ProjectMediaType.VIDEO -> restoreVideoProject(doc, generation)
        }
      } catch (c: CancellationException) {
        throw c
      } catch (t: Throwable) {
        if (generation != loadGeneration) return@launch
        updateState { it.copy(loadingPhoto = false, photoError = t.message ?: "Could not open project") }
        refreshRecentProjects()
      }
    }
  }

  private suspend fun restorePhotoProject(doc: ProjectDocument, generation: Long) {
    val sourceSpec = doc.photoSource ?: throw IOException("Photo source unavailable")
    val resolved = photoSourceFor(doc, sourceSpec) ?: throw IOException("Photo source unavailable")
    val data = withContext(ioDispatcher) { photoLoader.load(resolved.first, resolved.second) }
    if (generation != loadGeneration) {
      data.bitmap?.takeIf { !it.isRecycled }?.recycle()
      return
    }
    suppressAutoSave = true
    try {
      applyLoadedPhoto(
        data = data,
        restoreLayers = cloneLayers(doc.layers),
        restoreProjectId = doc.projectId,
        displayNameOverride = doc.displayName.takeIf { it.isNotBlank() },
        restoreLookId = doc.activeLookId,
        restoreLookLayerIds = doc.activeLookLayerIds,
      )
    } finally {
      suppressAutoSave = false
    }
    lastAutoSaveSignature = signatureOf(_uiState.value)
  }

  private fun photoSourceFor(doc: ProjectDocument, spec: ProjectPhotoSource): Pair<ImageSource, SamplePhoto?>? {
    return when (spec.kind) {
      ProjectPhotoSource.ASSET -> ImageSource.Asset(spec.ref) to SamplePhotos.ALL.firstOrNull { it.assetPath == spec.ref }
      ProjectPhotoSource.FILE -> {
        val store = projectStore ?: return null
        val file = store.fileIn(doc.projectId, spec.ref)?.takeIf { it.isFile } ?: return null
        fileImageSource(file) to null
      }
      ProjectPhotoSource.URI -> {
        val source = runCatching { ImageSource.ContentUri(android.net.Uri.parse(spec.ref)) }
          .getOrElse { ImageSource.Asset(spec.ref) }
        source to null
      }
      else -> null
    }
  }

  private suspend fun restoreVideoProject(doc: ProjectDocument, generation: Long) {
    val store = projectStore ?: throw IOException("Project storage unavailable")
    val savedMeta = doc.video ?: throw IOException("Video project is missing clip data")
    if (savedMeta.clips.isNotEmpty()) {
      restoreMultiClipProject(doc, savedMeta, store, generation)
      return
    }
    val sourceFile = doc.videoSourceFile?.let { store.fileIn(doc.projectId, it) }?.takeIf { it.isFile }
    val refFile = doc.refFrameFile?.let { store.fileIn(doc.projectId, it) }?.takeIf { it.isFile }
    val savedUri = doc.videoSourceUri?.takeIf { it.isNotBlank() }
    val resolvedUri = when {
      sourceFile != null -> fileUriString(sourceFile)
      savedUri != null -> savedUri
      else -> savedMeta.uri
    }
    var available = doc.videoSourceAvailable &&
      (sourceFile != null || savedUri != null || savedMeta.uri.isNotBlank())
    val selectedMs = savedMeta.selectedFrameMs.coerceIn(0L, savedMeta.durationMs.coerceAtLeast(0L))
    var info: VideoMediaInfo? = null
    var frameBitmap: Bitmap? = null
    val loader = videoMediaLoader
    if (available && loader != null) {
      info = runCatching { withContext(ioDispatcher) { loader.load(resolvedUri) } }.getOrNull()
      if (info != null) {
        frameBitmap = runCatching {
          withContext(ioDispatcher) { loader.frameBitmap(resolvedUri, selectedMs, REF_FRAME_LONG_EDGE) }
        }.getOrNull()
      } else {
        available = false
      }
    }
    if (generation != loadGeneration) {
      frameBitmap?.takeIf { !it.isRecycled }?.recycle()
      return
    }
    if (frameBitmap == null && refFile != null) {
      val decoded = runCatching {
        withContext(ioDispatcher) { photoLoader.load(fileImageSource(refFile), null) }
      }.getOrNull()
      frameBitmap = decoded?.bitmap
    }
    if (!available && frameBitmap == null) throw IOException("Video source unavailable")
    val effectiveInfo = info ?: VideoMediaInfo(
      uri = resolvedUri,
      displayName = doc.displayName.ifBlank { savedMeta.displayName },
      durationMs = savedMeta.durationMs,
      width = savedMeta.width,
      height = savedMeta.height,
      frameRate = savedMeta.fps,
      rotationDegrees = savedMeta.rotation,
    )
    val audio = savedMeta.audioTrack?.let { track ->
      if (runCatching { File(track.cachedFilePath).isFile }.getOrDefault(false)) track else null
    }
    val session = savedMeta.copy(
      uri = resolvedUri,
      displayName = doc.displayName.ifBlank { savedMeta.displayName },
      audioTrack = audio,
    )
    val frameSource = runCatching { ImageSource.ContentUri(android.net.Uri.parse(resolvedUri)) }
      .getOrElse { ImageSource.Asset(resolvedUri) }
    applyRestoredVideoProject(doc, effectiveInfo, selectedMs, frameBitmap, frameSource, session, available)
  }

  /** Restores a saved multi-clip project straight to the timeline screen. */
  private suspend fun restoreMultiClipProject(
    doc: ProjectDocument,
    savedMeta: VideoSessionMeta,
    store: ProjectStore,
    generation: Long,
  ) {
    val restoredClips = savedMeta.clips.map { clip ->
      val localName = projectLocalFileName(clip.uri, store.projectDir(doc.projectId))
      val localFile = localName?.let { store.fileIn(doc.projectId, it) }?.takeIf { it.isFile }
      when {
        localFile != null -> clip.copy(uri = fileUriString(localFile))
        clip.uri.isNotBlank() -> clip
        else -> clip.copy(uri = doc.videoSourceUri.orEmpty())
      }
    }.filter { it.uri.isNotBlank() }
    if (restoredClips.isEmpty()) {
      // Fall back to the single-clip restore path so the project still opens.
      restoreSingleVideoProject(doc, savedMeta, store, generation)
      return
    }
    if (generation != loadGeneration) return
    val activeId = savedMeta.activeClipId?.takeIf { id -> restoredClips.any { it.clipId == id } }
      ?: restoredClips.first().clipId
    val active = restoredClips.firstOrNull { it.clipId == activeId } ?: restoredClips.first()
    val audio = savedMeta.audioTrack?.let { track ->
      if (runCatching { File(track.cachedFilePath).isFile }.getOrDefault(false)) track else null
    }
    val total = MultiClipMath.totalTimelineDurationMs(restoredClips)
    val session = MultiClipMath.sessionMirroring(savedMeta, active).copy(
      clips = restoredClips,
      activeClipId = active.clipId,
      audioTrack = audio,
      durationMs = total,
      displayName = restoredClips.first().displayName,
    )
    releaseVideoScrubberSession(restoreReference = false)
    val previous = sourceBitmap
    val previousCached = sourceBitmapIsCachedScrubFrame
    sourceBitmap = null
    sourceBitmapIsCachedScrubFrame = false
    if (!previousCached && previous != null) retiredSources.add(previous)
    val ref = videoReferenceBitmap
    videoReferenceBitmap = null
    if (ref != null && ref !== previous) retiredSources.add(ref)
    liveMode = false
    suppressAutoSave = true
    try {
      updateState {
        it.copy(
          photo = null,
          preview = null,
          previewError = null,
          loadingPhoto = false,
          photoError = null,
          scrubFrameVersion = 0L,
          pendingVideoPicker = null,
          pendingVideoPickerInitialMs = 0L,
          videoSession = session,
          videoPlayheadMs = active.clampedFrameMs,
          videoIsPlaying = false,
          videoAutoKeyframeEnabled = true,
          videoResolution = VideoCodecCapabilities.defaultPresetFor(active.displayWidth, active.displayHeight, active.fps),
          videoError = null,
          videoExport = VideoExportUiState.Idle,
          videoAudioBusy = false,
          videoAudioError = null,
          videoAudioStopToken = it.videoAudioStopToken + 1,
          videoSourceAvailable = true,
          projectNotice = null,
          sheet = null,
          edit = EditState(history = HistoryState(present = emptyList())),
          activeLookId = null,
          activeLookLayerIds = emptySet(),
          showParamMenu = false,
          eyedropperActive = false,
          loupePosition = null,
          showSelectiveMask = false,
          showSelectivePoints = true,
          selectiveAddMode = true,
          bottomTab = BottomTab.TOOLS,
          splitCompareEnabled = false,
          splitCompareX = EditorUiState.DEFAULT_SPLIT_X,
          isScrubbing = false,
          export = ExportUiState.Idle,
          maskEditor = null,
          timelineVisible = true,
          timelineDurationMs = total,
          currentProjectId = doc.projectId,
        )
      }
    } finally {
      suppressAutoSave = false
    }
    resetPersistenceTracking()
    lastAutoSaveSignature = signatureOf(_uiState.value)
  }

  private suspend fun restoreSingleVideoProject(
    doc: ProjectDocument,
    savedMeta: VideoSessionMeta,
    store: ProjectStore,
    generation: Long,
  ) {
    val sourceFile = doc.videoSourceFile?.let { store.fileIn(doc.projectId, it) }?.takeIf { it.isFile }
    val refFile = doc.refFrameFile?.let { store.fileIn(doc.projectId, it) }?.takeIf { it.isFile }
    val savedUri = doc.videoSourceUri?.takeIf { it.isNotBlank() }
    val resolvedUri = when {
      sourceFile != null -> fileUriString(sourceFile)
      savedUri != null -> savedUri
      else -> savedMeta.uri
    }
    var available = doc.videoSourceAvailable &&
      (sourceFile != null || savedUri != null || savedMeta.uri.isNotBlank())
    val selectedMs = savedMeta.selectedFrameMs.coerceIn(0L, savedMeta.durationMs.coerceAtLeast(0L))
    var info: VideoMediaInfo? = null
    var frameBitmap: Bitmap? = null
    val loader = videoMediaLoader
    if (available && loader != null) {
      info = runCatching { withContext(ioDispatcher) { loader.load(resolvedUri) } }.getOrNull()
      if (info != null) {
        frameBitmap = runCatching {
          withContext(ioDispatcher) { loader.frameBitmap(resolvedUri, selectedMs, REF_FRAME_LONG_EDGE) }
        }.getOrNull()
      } else {
        available = false
      }
    }
    if (generation != loadGeneration) {
      frameBitmap?.takeIf { !it.isRecycled }?.recycle()
      return
    }
    if (frameBitmap == null && refFile != null) {
      val decoded = runCatching {
        withContext(ioDispatcher) { photoLoader.load(fileImageSource(refFile), null) }
      }.getOrNull()
      frameBitmap = decoded?.bitmap
    }
    if (!available && frameBitmap == null) throw IOException("Video source unavailable")
    val effectiveInfo = info ?: VideoMediaInfo(
      uri = resolvedUri,
      displayName = doc.displayName.ifBlank { savedMeta.displayName },
      durationMs = savedMeta.durationMs,
      width = savedMeta.width,
      height = savedMeta.height,
      frameRate = savedMeta.fps,
      rotationDegrees = savedMeta.rotation,
    )
    val audio = savedMeta.audioTrack?.let { track ->
      if (runCatching { File(track.cachedFilePath).isFile }.getOrDefault(false)) track else null
    }
    val session = savedMeta.copy(
      uri = resolvedUri,
      displayName = doc.displayName.ifBlank { savedMeta.displayName },
      audioTrack = audio,
    )
    val frameSource = runCatching { ImageSource.ContentUri(Uri.parse(resolvedUri)) }
      .getOrElse { ImageSource.Asset(resolvedUri) }
    applyRestoredVideoProject(doc, effectiveInfo, selectedMs, frameBitmap, frameSource, session, available)
  }

  private fun applyRestoredVideoProject(
    doc: ProjectDocument,
    info: VideoMediaInfo,
    frameMs: Long,
    frameBitmap: Bitmap?,
    frameSource: ImageSource,
    session: VideoSessionMeta,
    available: Boolean,
  ) {
    loadGeneration++
    val clampedMs = frameMs.coerceIn(0L, info.durationMs.coerceAtLeast(0L))
    val displayW = info.displayWidth.takeIf { it > 0 } ?: frameBitmap?.width?.takeIf { it > 0 } ?: 1
    val displayH = info.displayHeight.takeIf { it > 0 } ?: frameBitmap?.height?.takeIf { it > 0 } ?: 1
    val previewW = frameBitmap?.width?.takeIf { it > 0 } ?: displayW
    val previewH = frameBitmap?.height?.takeIf { it > 0 } ?: displayH
    val name = doc.displayName.ifBlank { info.displayName }
    val loadedPhoto = LoadedPhoto(
      source = frameSource,
      displayName = name,
      sourceWidth = displayW,
      sourceHeight = displayH,
      previewWidth = previewW,
      previewHeight = previewH,
      sampleId = null,
    )
    releaseVideoScrubberSession(restoreReference = false)
    val previous = sourceBitmap
    val previousCached = sourceBitmapIsCachedScrubFrame
    sourceBitmap = frameBitmap
    sourceBitmapIsCachedScrubFrame = false
    if (!previousCached && previous != null && previous !== frameBitmap) {
      retiredSources.add(previous)
    }
    liveMode = false
    suppressAutoSave = true
    try {
      updateState(render = true) { s ->
        s.copy(
          photo = loadedPhoto,
          sourceVersion = s.sourceVersion + 1,
          scrubFrameVersion = 0L,
          loadingPhoto = false,
          photoError = null,
          preview = null,
          previewError = null,
          pendingVideoPicker = null,
          pendingVideoPickerInitialMs = 0L,
          videoSession = session,
          videoPlayheadMs = clampedMs,
          videoIsPlaying = false,
          videoAutoKeyframeEnabled = true,
          videoResolution = VideoCodecCapabilities.defaultPresetFor(displayW, displayH, info.frameRate),
          videoError = null,
          videoExport = VideoExportUiState.Idle,
          videoAudioBusy = false,
          videoAudioError = null,
          videoAudioStopToken = s.videoAudioStopToken + 1,
          videoSourceAvailable = available,
          projectNotice = if (!available) "Video source unavailable — showing the saved reference frame" else null,
          sheet = null,
          edit = EditState(history = HistoryState(present = cloneLayers(doc.layers))),
          activeLookId = doc.activeLookId,
          activeLookLayerIds = doc.activeLookLayerIds,
          showParamMenu = false,
          eyedropperActive = false,
          loupePosition = null,
          showSelectiveMask = false,
          showSelectivePoints = true,
          selectiveAddMode = true,
          bottomTab = BottomTab.TOOLS,
          splitCompareEnabled = false,
          splitCompareX = EditorUiState.DEFAULT_SPLIT_X,
          isScrubbing = false,
          export = ExportUiState.Idle,
          maskEditor = null,
          timelineVisible = false,
          timelineDurationMs = 0L,
          currentProjectId = doc.projectId,
        )
      }
    } finally {
      suppressAutoSave = false
    }
    resetPersistenceTracking()
    lastAutoSaveSignature = signatureOf(_uiState.value)
  }

  private fun clearWorkspace() {
    exportJob?.cancel()
    exportJob = null
    runCatching { videoExporter?.cancel() }
    val currentRef = videoReferenceBitmap
    releaseVideoScrubberSession(restoreReference = false)
    val previous = sourceBitmap
    val previousCached = sourceBitmapIsCachedScrubFrame
    sourceBitmap = null
    sourceBitmapIsCachedScrubFrame = false
    if (!previousCached && previous != null) retiredSources.add(previous)
    if (currentRef != null && currentRef !== previous) retiredSources.add(currentRef)
    liveMode = false
    updateState {
      it.copy(
        photo = null,
        preview = null,
        previewError = null,
        loadingPhoto = false,
        photoError = null,
        videoError = null,
        scrubFrameVersion = 0L,
        videoSession = null,
        videoPlayheadMs = 0L,
        videoIsPlaying = false,
        videoAutoKeyframeEnabled = true,
        videoAudioBusy = false,
        videoAudioError = null,
        videoAudioStopToken = it.videoAudioStopToken + 1,
        pendingVideoPicker = null,
        pendingVideoPickerInitialMs = 0L,
        videoResolution = VideoResolutionPreset.ORIGINAL,
        videoExport = VideoExportUiState.Idle,
        videoSourceAvailable = true,
        sheet = null,
        edit = it.edit.withPhotoLayers(emptyList()).setCompareOriginal(false).cancelActiveTool(),
        activeLookId = null,
        activeLookLayerIds = emptySet(),
        splitCompareEnabled = false,
        splitCompareX = EditorUiState.DEFAULT_SPLIT_X,
        isScrubbing = false,
        showParamMenu = false,
        eyedropperActive = false,
        loupePosition = null,
        showSelectiveMask = false,
        showSelectivePoints = true,
        selectiveAddMode = true,
        bottomTab = BottomTab.TOOLS,
        export = ExportUiState.Idle,
        maskEditor = null,
        timelineVisible = false,
        timelineDurationMs = 0L,
        currentProjectId = null,
        projectNotice = null,
      )
    }
    resetPersistenceTracking()
  }

  private fun hasPersistableContent(state: EditorUiState): Boolean {
    if (state.photo == null) {
      return state.timelineVisible && state.clips.isNotEmpty()
    }
    val session = state.videoSession
    if (state.currentProjectId != null || state.layers.isNotEmpty()) return true
    if (session != null && session.clips.isNotEmpty()) return true
    if (session == null) return false
    return session.keyframes.isNotEmpty() ||
      session.maskKeyframes.isNotEmpty() ||
      session.audioTrack != null
  }

  private fun photoSourceKey(photo: LoadedPhoto?): String = when (val source = photo?.source) {
    null -> ""
    is ImageSource.Asset -> "asset:${source.assetPath}"
    is ImageSource.ContentUri -> "uri:" + runCatching { source.uri.toString() }.getOrDefault("")
  }

  private fun signatureOf(state: EditorUiState): ProjectSignature {
    val session = state.videoSession
    return ProjectSignature(
      sourceKey = photoSourceKey(state.photo),
      mediaType = if (session != null) ProjectMediaType.VIDEO else ProjectMediaType.PHOTO,
      layers = state.edit.layers,
      videoSourceKey = session?.uri,
      selectedFrameMs = session?.selectedFrameMs ?: 0L,
      keyframes = session?.keyframes ?: emptyList(),
      maskKeyframes = session?.maskKeyframes ?: emptyMap(),
      audioTrack = session?.audioTrack,
      activeLookId = state.activeLookId,
      activeLookLayerIds = state.activeLookLayerIds,
      clips = if (session != null && state.timelineVisible) session.clips else emptyList(),
      activeClipId = session?.activeClipId?.takeIf { session.clips.isNotEmpty() },
      timelineDurationMs = state.timelineDurationMs,
    )
  }

  private fun maybeScheduleAutoSave(state: EditorUiState) {
    if (suppressAutoSave || projectStore == null) return
    val timelineMode = state.photo == null && state.timelineVisible && state.clips.isNotEmpty()
    if (state.photo == null && !timelineMode) return
    if (state.edit.activeTool != null || state.maskEditor != null) return
    if (!hasPersistableContent(state)) return
    val signature = signatureOf(state)
    if (signature == lastAutoSaveSignature) return
    lastAutoSaveSignature = signature
    val epoch = projectEpoch
    autoSaveJob?.cancel()
    autoSaveJob = viewModelScope.launch {
      delay(AUTO_SAVE_DEBOUNCE_MS)
      if (epoch != projectEpoch) return@launch
      val current = _uiState.value
      val currentTimeline = current.photo == null && current.timelineVisible && current.clips.isNotEmpty()
      if (current.photo == null && !currentTimeline) return@launch
      if (current.edit.activeTool != null || current.maskEditor != null) return@launch
      if (!hasPersistableContent(current)) return@launch
      runCatching { persistSnapshot(current, epoch, updateCurrentId = true) }
    }
  }

  private fun resetPersistenceTracking() {
    projectEpoch++
    autoSaveJob?.cancel()
    autoSaveJob = null
    lastAutoSaveSignature = null
    persistedPhoto = null
    persistedVideo = null
    persistedAudio = null
    persistedClipFiles.clear()
  }

  private suspend fun persistSnapshot(
    snapshot: EditorUiState,
    epoch: Long,
    updateCurrentId: Boolean,
  ): ProjectDocument? {
    val store = projectStore ?: return null
    val photo = snapshot.photo
    if (!hasPersistableContent(snapshot)) return null
    return saveMutex.withLock {
      val saved = withContext(ioDispatcher) {
        val projectId = snapshot.currentProjectId ?: store.newProjectId()
        val existing = runCatching { store.loadProject(projectId) }.getOrNull()
        val session = snapshot.videoSession
        val mediaType = if (session != null) ProjectMediaType.VIDEO else ProjectMediaType.PHOTO
        val multiClips = session?.clips?.isNotEmpty() == true
        val baseName = session?.displayName?.takeIf { it.isNotBlank() } ?: photo?.displayName ?: "video"
        val displayName = if (session != null && session.clips.size > 1) {
          "$baseName +${session.clips.size - 1}"
        } else {
          baseName
        }
        val photoSource = if (session == null && photo != null) {
          persistPhotoSourceFor(store, projectId, photo, epoch)
        } else {
          null
        }
        val videoPersist = if (session != null && !multiClips) {
          persistVideoSourceFor(store, projectId, snapshot, session, epoch)
        } else {
          null
        }
        val storedAudio = session?.audioTrack?.let { track -> persistAudioFor(store, projectId, track, epoch) }
        val savedClips = if (session != null && multiClips) {
          persistClipSourcesFor(store, projectId, session.clips, epoch)
        } else {
          emptyList()
        }
        val totalTimeline = if (savedClips.isNotEmpty()) MultiClipMath.totalTimelineDurationMs(savedClips) else 0L
        val savedSession = session?.copy(
          audioTrack = storedAudio,
          clips = savedClips,
          durationMs = if (savedClips.isNotEmpty()) totalTimeline else session.durationMs,
        )
        val now = System.currentTimeMillis()
        val doc = ProjectDocument(
          projectId = projectId,
          mediaType = mediaType,
          displayName = displayName,
          createdAtMs = existing?.createdAtMs?.takeIf { it > 0L } ?: now,
          updatedAtMs = now,
          layers = cloneLayers(snapshot.edit.layers),
          photoSource = photoSource,
          video = savedSession,
          videoSourceAvailable = videoPersist?.available ?: true,
          videoSourceFile = videoPersist?.file,
          videoSourceUri = videoPersist?.uri ?: savedClips.firstOrNull()?.uri ?: session?.uri,
          refFrameFile = videoPersist?.refFrame,
          activeLookId = snapshot.activeLookId,
          activeLookLayerIds = snapshot.activeLookLayerIds,
        )
        val thumbBytes = encodeJpegBytes(
          snapshot.preview?.bitmap,
          ProjectStore.THUMB_MAX_EDGE,
          ProjectStore.THUMB_QUALITY,
        )
        val stamped = store.saveProject(doc)
        if (thumbBytes != null) store.saveThumbnailBytes(projectId, thumbBytes)
        stamped
      }
      val list = runCatching { withContext(ioDispatcher) { store.listProjects() } }
        .getOrDefault(_recentProjects.value)
      _recentProjects.value = list
      if (updateCurrentId && epoch == projectEpoch) {
        val live = _uiState.value
        val sameMedia = photoSourceKey(live.photo) == photoSourceKey(snapshot.photo) &&
          live.videoSession?.uri == snapshot.videoSession?.uri &&
          live.videoSession?.clips?.map { it.clipId } == snapshot.videoSession?.clips?.map { it.clipId } &&
          live.timelineVisible == snapshot.timelineVisible
        if (sameMedia && live.currentProjectId != saved.projectId) {
          _uiState.update { it.copy(currentProjectId = saved.projectId) }
        }
      }
      saved
    }
  }

  private fun persistPhotoSourceFor(
    store: ProjectStore,
    projectId: String,
    photo: LoadedPhoto,
    epoch: Long,
  ): ProjectPhotoSource {
    val source = photo.source
    if (source is ImageSource.Asset) {
      return ProjectPhotoSource(ProjectPhotoSource.ASSET, source.assetPath)
    }
    val uriStr = runCatching { (source as ImageSource.ContentUri).uri.toString() }.getOrDefault("")
    if (uriStr.isBlank()) return ProjectPhotoSource(ProjectPhotoSource.URI, "")
    val dir = store.projectDir(projectId)
    val localName = projectLocalFileName(uriStr, dir)
    if (localName != null) return ProjectPhotoSource(ProjectPhotoSource.FILE, localName)
    persistedPhoto?.takeIf { it.projectId == projectId && it.sourceKey == uriStr }?.let { return it.source }
    val ext = normalizedImageExtension(photo.displayName) ?: MediaUriClassifier.extensionOf(uriStr) ?: "jpg"
    var result = ProjectPhotoSource(ProjectPhotoSource.URI, uriStr)
    val provider = projectSourceProvider
    if (provider != null) {
      val copied = runCatching {
        provider.openUri(uriStr)?.use { input -> store.savePhotoSource(projectId, input, ext) }
      }.getOrNull()
      if (copied != null) result = ProjectPhotoSource(ProjectPhotoSource.FILE, copied)
    }
    if (epoch == projectEpoch) persistedPhoto = PersistedPhoto(projectId, uriStr, result)
    return result
  }

  private fun persistVideoSourceFor(
    store: ProjectStore,
    projectId: String,
    snapshot: EditorUiState,
    session: VideoSessionMeta,
    epoch: Long,
  ): VideoSourcePersist {
    val uri = session.uri
    val dir = store.projectDir(projectId)
    val localName = projectLocalFileName(uri, dir)
    if (localName != null) {
      val exists = store.fileIn(projectId, localName)?.isFile == true
      return VideoSourcePersist(file = localName, uri = uri, available = exists, refFrame = null)
    }
    persistedVideo?.takeIf { it.projectId == projectId && it.sourceKey == uri }?.let { cached ->
      return VideoSourcePersist(cached.file, cached.uri, cached.available, cached.refFrame)
    }
    val provider = projectSourceProvider
    val result = if (provider == null) {
      VideoSourcePersist(file = null, uri = uri, available = true, refFrame = null)
    } else {
      val persisted = runCatching { provider.tryPersistUriPermission(uri) }.getOrDefault(false)
      if (persisted) {
        VideoSourcePersist(file = null, uri = uri, available = true, refFrame = null)
      } else {
        val copied = runCatching {
          provider.openUri(uri)?.use { input -> store.saveVideoSource(projectId, input) }
        }.getOrNull()
        if (copied != null) {
          VideoSourcePersist(file = copied, uri = uri, available = true, refFrame = null)
        } else {
          val refBytes = encodeJpegBytes(
            snapshot.preview?.bitmap ?: videoReferenceBitmap,
            REF_FRAME_LONG_EDGE,
            ProjectStore.THUMB_QUALITY,
          )
          val refFrame = store.saveRefFrame(projectId, refBytes)
          VideoSourcePersist(file = null, uri = uri, available = false, refFrame = refFrame)
        }
      }
    }
    if (epoch == projectEpoch) {
      persistedVideo = PersistedVideo(projectId, uri, result.file, result.uri, result.available, result.refFrame)
    }
    return result
  }

  /**
   * Persists multi-clip sources: project-local files stay, persistable URI
   * grants stay, everything else is copied into `clip_<id>.mp4` when the
   * size/disk guard allows. Returns the clips with their stored URIs.
   */
  private fun persistClipSourcesFor(
    store: ProjectStore,
    projectId: String,
    clips: List<VideoClip>,
    epoch: Long,
  ): List<VideoClip> {
    val dir = store.projectDir(projectId)
    val provider = projectSourceProvider
    return clips.map { clip ->
      val localName = projectLocalFileName(clip.uri, dir)
      if (localName != null && store.fileIn(projectId, localName)?.isFile == true) {
        return@map clip
      }
      val cached = persistedClipFiles[clip.clipId]
      if (cached != null) {
        val cachedFile = store.fileIn(projectId, cached)
        if (cachedFile != null && cachedFile.isFile) return@map clip.copy(uri = fileUriString(cachedFile))
      }
      if (provider == null) return@map clip
      val persisted = runCatching { provider.tryPersistUriPermission(clip.uri) }.getOrDefault(false)
      if (persisted) return@map clip
      val copied = runCatching {
        provider.openUri(clip.uri)?.use { input -> store.saveClipSource(projectId, clip.clipId, input) }
      }.getOrNull()
      if (copied != null) {
        if (epoch == projectEpoch) persistedClipFiles[clip.clipId] = copied
        val file = store.fileIn(projectId, copied)
        if (file != null) return@map clip.copy(uri = fileUriString(file))
      }
      clip
    }
  }

  private fun persistAudioFor(
    store: ProjectStore,
    projectId: String,
    track: VideoAudioTrack,
    epoch: Long,
  ): VideoAudioTrack {
    val sourcePath = track.cachedFilePath
    if (sourcePath.isBlank()) return track
    val dir = store.projectDir(projectId)
    val inside = runCatching {
      File(sourcePath).canonicalPath.startsWith(dir.canonicalPath + File.separator)
    }.getOrDefault(false)
    if (inside) return track
    val storedPath = persistedAudio?.takeIf { it.projectId == projectId && it.sourcePath == sourcePath }?.storedPath
      ?: runCatching { store.saveAudioCopy(projectId, sourcePath) }.getOrNull()
    if (storedPath == null) return track
    if (epoch == projectEpoch) persistedAudio = PersistedAudio(projectId, sourcePath, storedPath)
    return track.copy(cachedFilePath = storedPath)
  }

  private fun normalizedImageExtension(name: String?): String? {
    val ext = MediaUriClassifier.extensionOf(name) ?: return null
    return ext.takeIf { it in IMAGE_SOURCE_EXTENSIONS }
  }

  private fun projectLocalFileName(uri: String, dir: File): String? {
    val prefix = "file://" + dir.absolutePath.replace('\\', '/').trimEnd('/') + "/"
    if (!uri.startsWith(prefix)) return null
    val name = uri.removePrefix(prefix).substringBefore('/').substringBefore('?').substringBefore('#')
    return name.takeIf { it.isNotBlank() && !it.contains("..") }
  }

  private fun fileUriString(file: File): String =
    runCatching { android.net.Uri.fromFile(file).toString() }
      .getOrElse { "file://" + file.absolutePath.replace('\\', '/') }

  private fun fileImageSource(file: File): ImageSource =
    runCatching { ImageSource.ContentUri(android.net.Uri.fromFile(file)) }
      .getOrElse { ImageSource.Asset(file.absolutePath) }

  private fun encodeJpegBytes(bitmap: Bitmap?, maxEdge: Int, quality: Int): ByteArray? {
    val src = bitmap?.takeIf { !it.isRecycled } ?: return null
    return runCatching {
      val w = src.width
      val h = src.height
      if (w <= 0 || h <= 0) return@runCatching null
      val longest = maxOf(w, h)
      val scaled = if (longest > maxEdge) {
        val scale = maxEdge.toFloat() / longest.toFloat()
        Bitmap.createScaledBitmap(
          src,
          (w * scale).roundToInt().coerceAtLeast(1),
          (h * scale).roundToInt().coerceAtLeast(1),
          true,
        )
      } else {
        src
      }
      try {
        val out = ByteArrayOutputStream()
        if (scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), out)) out.toByteArray() else null
      } finally {
        if (scaled !== src && !scaled.isRecycled) scaled.recycle()
      }
    }.getOrNull()
  }

  // ------------------------------------------------------------------
  // Factory (production wiring)
  // ------------------------------------------------------------------

  class Factory(private val appContext: Context) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      val application = appContext.applicationContext
      val catalog = loadCatalog(application)
      val sharedAuxProvider = ExportAuxProvider(application)
      val lutLib = LutLibrary.get(application)
      val overlayStore = OverlayImageStore(application)
      val videoAudioImporter = VideoAudioImporter(application)
      val vm = EditorViewModel(
        photoLoader = AndroidPhotoLoader(application),
        catalog = catalog,
        previewEngine = HardwarePreviewEngine(provider = sharedAuxProvider),
        exportRunner = AndroidExportRunner(application),
        videoMediaLoader = AndroidVideoMediaLoader(application),
        videoExporter = AgslVideoExporter(application),
        videoShareStarter = { uri, name ->
          app.colorcrop.editor.engine.video.VideoShare.shareExportedVideo(application, uri, name)
        },
        videoScrubberFactory = { info ->
          AndroidVideoFrameScrubber(application, info)
        },
        appContext = application,
        previewAuxProvider = sharedAuxProvider,
        lutLibrary = lutLib,
        overlayImageStore = overlayStore,
        audioImporter = videoAudioImporter,
        projectStore = ProjectStore(application),
        projectSourceProvider = app.colorcrop.editor.engine.project.AndroidProjectSourceProvider(application),
      )
      return vm as T
    }

    private fun loadCatalog(context: Context): ToolCatalog =
      context.assets.open("tools.json").bufferedReader().use { reader ->
        ToolCatalog.parse(reader.readText())
      }
  }

  companion object {
    /** Debounce for background auto-save after edit changes (ms). */
    const val AUTO_SAVE_DEBOUNCE_MS = 450L

    /** Long edge for a saved fallback reference frame JPEG. */
    const val REF_FRAME_LONG_EDGE = 1280

    private val IMAGE_SOURCE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif")

    private val SELECTIVE_POINT_KEYS = setOf(
      "brightness", "contrast", "saturation", "structure", "temperature", "tint", "radius",
    )

    /** Per-point fields diffed when the draft points change (matches the GL point binding). */
    private val SELECTIVE_DIFF_FIELDS = listOf(
      "x", "y", "radius", "brightness", "contrast", "saturation", "structure", "temperature", "tint",
    )

    /** Vignette parameters auto-keyframed when adjusted in video mode. */
    private val VIGNETTE_KEYFRAME_KEYS = listOf(
      "outerBrightness", "innerBrightness", "roundness", "feather", "centerX", "centerY",
    )

    /** Playback loop step interval (~11.1 fps) for motion preview inside Selective/Vignette. */
    const val PLAY_STEP_MS = 90L

    private fun defaultRenderDispatcher(): CoroutineDispatcher =
      Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "colorcrop-preview").apply { isDaemon = true }
      }.asCoroutineDispatcher()
  }
}
