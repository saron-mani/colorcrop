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
import app.colorcrop.editor.engine.io.SamplePhoto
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
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.LookStack
import app.colorcrop.editor.engine.model.ParamSpec
import app.colorcrop.editor.engine.model.Point2D
import app.colorcrop.editor.engine.model.AutoEnhance
import app.colorcrop.editor.engine.model.StackSerializer
import app.colorcrop.editor.engine.model.SavedLook
import app.colorcrop.editor.engine.model.SelectivePoint
import app.colorcrop.editor.engine.model.ToolCatalog
import app.colorcrop.editor.engine.model.bool
import app.colorcrop.editor.engine.model.newEntityId
import app.colorcrop.editor.engine.model.selectivePoints
import app.colorcrop.editor.engine.model.str
import app.colorcrop.editor.engine.video.AndroidVideoFrameScrubber
import app.colorcrop.editor.engine.video.AndroidVideoMediaLoader
import app.colorcrop.editor.engine.video.Keyframe
import app.colorcrop.editor.engine.video.KeyframeTrack
import app.colorcrop.editor.engine.video.KeyframeEvaluator
import app.colorcrop.editor.engine.video.VideoEditState
import app.colorcrop.editor.engine.video.VideoExportConfig
import app.colorcrop.editor.engine.video.VideoFrameScrubber
import app.colorcrop.editor.engine.video.VideoFrameSnapshot
import app.colorcrop.editor.engine.video.VideoMemoryTrim
import app.colorcrop.editor.engine.video.VideoMediaInfo
import app.colorcrop.editor.engine.video.VideoMediaLoader
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.engine.video.VideoSnapshotHolder
import app.colorcrop.editor.engine.video.VideoExporter
import app.colorcrop.editor.engine.video.VideoResolutionPreset
import app.colorcrop.editor.engine.video.VideoSessionMeta
import java.io.File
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
  private val videoMediaLoader: VideoMediaLoader? = null,
  private val videoExporter: VideoExporter? = null,
  private val videoSnapshotHolder: VideoSnapshotHolder = VideoSnapshotHolder(),
  private val videoShareStarter: ((Uri, String) -> Unit)? = null,
  private val videoScrubberFactory: ((VideoMediaInfo) -> VideoFrameScrubber)? = null,
  private val appContext: Context? = null,
) : ViewModel() {

  /** Snapshot holder shared with the Media3 GL effect (preview + export). */
  val videoSnapshots: VideoSnapshotHolder get() = videoSnapshotHolder

  /** Layer state captured when a video tool draft opens, restored on cancel. */
  private var videoToolUndoLayer: EditLayer? = null
  private var videoToolUndoLayerExisted: Boolean = false
  private var videoToolUndoToolId: String? = null
  /** Keyframe tracks captured at video tool open, restored on cancel. */
  private var videoToolUndoTracks: List<KeyframeTrack>? = null

  /** Immutable document snapshot used for video-layer undo/redo (cap 50). */
  private data class VideoEditSnapshot(
    val layers: List<EditLayer>,
    val keyframeTracks: List<KeyframeTrack>,
    val trimStartMs: Long,
    val trimEndMs: Long,
  )

  private var videoToolHistoryBase: VideoEditSnapshot? = null
  private val videoUndoPast = ArrayList<VideoEditSnapshot>()
  private val videoRedoFuture = ArrayList<VideoEditSnapshot>()
  private var selectiveSampleJob: Job? = null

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
  private var sessionToolLayerId: String? = null
  private var applyingEvaluatedKeyframes: Boolean = false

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
    // Draft param/point changes for an active video tool are pushed onto
    // the video layer state (with the keyframe auto-upsert rule applied).
    val current = _uiState.value
    val synced = current.syncVideoLayerFromDraft()
    if (synced !== current) {
      _uiState.update { it.copy(video = synced.video) }
    }
    // Publish the immutable frame snapshot for the Media3 GL thread only when
    // the layer/track/bypass data actually changed (not on playhead ticks).
    val published = _uiState.value
    val videoState = published.video
    val videoSession = published.videoSession
    val lastSnapshot = videoSnapshotHolder.get()
    if (videoState == null && videoSession == null) {
      if (lastSnapshot.layers.isNotEmpty() ||
        lastSnapshot.keyframeTracks.isNotEmpty() ||
        lastSnapshot.bypassOriginal
      ) {
        videoSnapshotHolder.set(VideoFrameSnapshot())
        _uiState.update { it.copy(videoSnapshotVersion = it.videoSnapshotVersion + 1) }
      }
    } else {
      val layers = videoState?.layers ?: published.edit.layers
      val tracks = videoState?.keyframeTracks ?: videoSession!!.keyframes
      val bypass = published.edit.compareOriginal
      if (lastSnapshot.layers !== layers ||
        lastSnapshot.keyframeTracks !== tracks ||
        lastSnapshot.bypassOriginal != bypass
      ) {
        videoSnapshotHolder.publish(
          layers = layers,
          keyframeTracks = tracks,
          bypassOriginal = bypass,
        )
        _uiState.update { it.copy(videoSnapshotVersion = it.videoSnapshotVersion + 1) }
      }
    }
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

  private fun applyLoadedPhoto(data: LoadedPhotoData) {
    releaseVideoScrubberSession(restoreReference = false)
    val previous = sourceBitmap
    val previousCached = sourceBitmapIsCachedScrubFrame
    sourceBitmap = data.bitmap
    sourceBitmapIsCachedScrubFrame = false
    if (!previousCached && previous != null && previous !== data.bitmap) {
      retiredSources.add(previous)
    }
    selectiveSampleJob?.cancel()
    clearVideoHistory()
    updateState(render = true) { s ->
      s.copy(
        photo = data.photo,
        sourceVersion = s.sourceVersion + 1,
        scrubFrameVersion = 0L,
        loadingPhoto = false,
        photoError = null,
        edit = s.edit.withPhotoLayers(emptyList()),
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
        preview = null,
        previewError = null,
        export = ExportUiState.Idle,
        video = null,
        pendingVideoPicker = null,
        pendingVideoPickerInitialMs = 0L,
        videoSession = null,
        videoPlayheadMs = 0L,
        videoIsPlaying = false,
        videoAutoKeyframeEnabled = true,
        videoError = null,
        videoCanUndo = false,
        videoCanRedo = false,
      )
    }
  }

  fun dismissError() {
    updateState {
      it.copy(photoError = null, previewError = null, videoError = null)
    }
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
    selectiveSampleJob?.cancel()
    selectiveSampleJob = null
    if (!sameClip) {
      exportJob?.cancel()
      exportJob = null
      runCatching { videoExporter?.cancel() }
      videoToolUndoLayer = null
      videoToolUndoLayerExisted = false
      videoToolUndoToolId = null
      videoToolUndoTracks = null
      clearVideoHistory()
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
          video = null,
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
          video = null,
          pendingVideoPicker = null,
          pendingVideoPickerInitialMs = 0L,
          videoSession = VideoSessionMeta.fromMediaInfo(info, selectedFrameMs = clampedMs),
          videoPlayheadMs = clampedMs,
          videoIsPlaying = false,
          videoAutoKeyframeEnabled = true,
          videoError = null,
          videoExport = VideoExportUiState.Idle,
          videoCanUndo = false,
          videoCanRedo = false,
        )
      }
    }
  }

  /** Logs video-path failures to logcat (tag `ColorCropVideo`). */
  private fun logVideoError(message: String, error: Throwable?) {
    runCatching {
      if (error != null) android.util.Log.e("ColorCropVideo", message, error)
      else android.util.Log.e("ColorCropVideo", message)
    }
  }

  internal fun applyLoadedVideo(info: VideoMediaInfo) {
    // A freshly opened clip starts a clean session: no leftover layers,
    // keyframes, draft or export from a previous clip.
    exportJob?.cancel()
    exportJob = null
    runCatching { videoExporter?.cancel() }
    selectiveSampleJob?.cancel()
    selectiveSampleJob = null
    videoToolUndoLayer = null
    videoToolUndoLayerExisted = false
    videoToolUndoToolId = null
    videoToolUndoTracks = null
    clearVideoHistory()
    updateState { s ->
      s.copy(
        photo = null,
        loadingPhoto = false,
        edit = s.edit
          .withPhotoLayers(emptyList())
          .setCompareOriginal(false)
          .cancelActiveTool(),
        video = VideoEditState(video = info),
        pendingVideoPicker = null,
        pendingVideoPickerInitialMs = 0L,
        videoSession = null,
        videoError = null,
        photoError = null,
        videoExport = VideoExportUiState.Idle,
        videoCanUndo = false,
        videoCanRedo = false,
        sheet = null,
        isScrubbing = false,
        showParamMenu = false,
        eyedropperActive = false,
        loupePosition = null,
        showSelectiveMask = false,
      )
    }
  }

  fun closeVideo() {
    exportJob?.cancel()
    exportJob = null
    runCatching { videoExporter?.cancel() }
    selectiveSampleJob?.cancel()
    selectiveSampleJob = null
    videoToolUndoLayer = null
    videoToolUndoLayerExisted = false
    videoToolUndoToolId = null
    videoToolUndoTracks = null
    clearVideoHistory()
    val clearingSession = _uiState.value.videoSession != null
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
    updateState { s ->
      s.copy(
        photo = if (clearingSession) null else s.photo,
        preview = if (clearingSession) null else s.preview,
        previewError = if (clearingSession) null else s.previewError,
        scrubFrameVersion = if (clearingSession) 0L else s.scrubFrameVersion,
        video = null,
        videoSession = null,
        videoPlayheadMs = 0L,
        videoIsPlaying = false,
        videoAutoKeyframeEnabled = true,
        pendingVideoPicker = null,
        pendingVideoPickerInitialMs = 0L,
        videoError = null,
        videoExport = VideoExportUiState.Idle,
        videoCanUndo = false,
        videoCanRedo = false,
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
      )
    }
  }

  fun showVideoError(message: String) {
    logVideoError(message, null)
    updateState { s ->
      s.copy(
        videoError = message,
        // The unified EditorScreen displays photoError/previewError; mirror
        // video import errors there whenever the legacy video screen isn't up.
        photoError = if (s.video == null) message else s.photoError,
      )
    }
  }

  fun dismissVideoError() {
    updateState { it.copy(videoError = null) }
  }

  // ------------------------------------------------------------------
  // Video edit history (layers + keyframes + trim; O(1) undo/redo cap 50)
  // ------------------------------------------------------------------

  private fun videoSnapshotOf(video: VideoEditState): VideoEditSnapshot =
    VideoEditSnapshot(
      layers = video.layers,
      keyframeTracks = video.keyframeTracks,
      trimStartMs = video.trimStartMs,
      trimEndMs = video.trimEndMs,
    )

  /** Records [before] as one undoable video step when the document changed. */
  private fun recordVideoUndo(before: VideoEditSnapshot, after: VideoEditState) {
    if (before == videoSnapshotOf(after)) return
    videoUndoPast.add(before)
    if (videoUndoPast.size > CanonicalSpecs.HISTORY_LIMIT) {
      videoUndoPast.removeAt(0)
    }
    videoRedoFuture.clear()
  }

  private fun clearVideoHistory() {
    videoUndoPast.clear()
    videoRedoFuture.clear()
    videoToolHistoryBase = null
  }

  private fun applyVideoHistorySnapshot(snapshot: VideoEditSnapshot) {
    videoToolUndoLayer = null
    videoToolUndoLayerExisted = false
    videoToolUndoToolId = null
    videoToolUndoTracks = null
    videoToolHistoryBase = null
    selectiveSampleJob?.cancel()
    selectiveSampleJob = null
    updateState(render = false) { s ->
      val v = s.video
      if (v == null) {
        s
      } else {
        s.copy(
          video = v.copy(
            layers = snapshot.layers,
            keyframeTracks = snapshot.keyframeTracks,
            trimStartMs = snapshot.trimStartMs,
            trimEndMs = snapshot.trimEndMs,
          ),
          edit = s.edit.setCompareOriginal(false).cancelActiveTool(),
          isScrubbing = false,
          showParamMenu = false,
          eyedropperActive = false,
          loupePosition = null,
          showSelectiveMask = false,
          showSelectivePoints = true,
          videoCanUndo = videoUndoPast.isNotEmpty(),
          videoCanRedo = videoRedoFuture.isNotEmpty(),
        )
      }
    }
  }

  private fun undoVideo() {
    val video = _uiState.value.video ?: return
    if (videoUndoPast.isEmpty()) return
    val current = videoSnapshotOf(video)
    val previous = videoUndoPast.removeAt(videoUndoPast.lastIndex)
    videoRedoFuture.add(0, current)
    if (videoRedoFuture.size > CanonicalSpecs.HISTORY_LIMIT) {
      videoRedoFuture.removeAt(videoRedoFuture.lastIndex)
    }
    applyVideoHistorySnapshot(previous)
  }

  private fun redoVideo() {
    val video = _uiState.value.video ?: return
    if (videoRedoFuture.isEmpty()) return
    val current = videoSnapshotOf(video)
    val next = videoRedoFuture.removeAt(0)
    videoUndoPast.add(current)
    if (videoUndoPast.size > CanonicalSpecs.HISTORY_LIMIT) {
      videoUndoPast.removeAt(0)
    }
    applyVideoHistorySnapshot(next)
  }

  /** Opens the video export sheet (reuses the shared sheet slot). */
  fun openVideoExportSheet() {
    val state = _uiState.value
    if (state.video == null && state.videoSession == null) return
    updateState {
      it.copy(
        sheet = EditorSheet.Export,
        videoExport = if (it.videoExport is VideoExportUiState.Progress) it.videoExport else VideoExportUiState.Idle,
      )
    }
  }

  /**
   * Adds a keyframe at the playhead for the active video layer/param when none
   * exists there, or removes every keyframe at the playhead for that layer.
   * Returns true when something changed.
   */
  fun toggleVideoKeyframeAtPlayhead(): Boolean {
    val state = _uiState.value
    val session = state.videoSession
    if (session != null && state.showKeyframeTimeline) {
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
      val param = spec.params.getOrNull(state.activeParamIndex.coerceIn(0, maxOf(0, spec.params.lastIndex))) ?: return false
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
    val video = state.video ?: return false
    val layerId = activeVideoLayerId(state) ?: return false
    val draft = state.edit.activeTool
    val head = video.playheadMs
    val hasAny = KeyframeEvaluator.hasKeyframeAt(video.keyframeTracks, layerId, head)
    if (hasAny) {
      updateState { s ->
        val v = s.video ?: return@updateState s
        s.copy(video = v.copy(keyframeTracks = KeyframeEvaluator.removeLayerKeyframesAt(v.keyframeTracks, layerId, head)))
      }
      return true
    }
    if (draft == null) return false
    val spec = catalog.tool(draft.tool) ?: return false
    val param = spec.params.getOrNull(state.activeParamIndex.coerceIn(0, maxOf(0, spec.params.lastIndex))) ?: return false
    val key = if (draft.tool == "selective" && param.id in SELECTIVE_POINT_KEYS) {
      val idx = (draft.params["activePoint"] as? Number)?.toInt() ?: 0
      "point.$idx.${param.id}"
    } else {
      param.id
    }
    val value = activeParamValue(param, draft)
    addVideoKeyframe(layerId, key, head, value)
    return true
  }

  fun setVideoResolution(preset: VideoResolutionPreset) {
    updateState { it.copy(videoResolution = preset) }
  }

  fun setVideoAutoKeyframe(enabled: Boolean) {
    val state = _uiState.value
    if (state.videoSession != null) {
      updateState { it.copy(videoAutoKeyframeEnabled = enabled) }
      return
    }
    updateState { s ->
      val v = s.video
      if (v == null) s
      else s.copy(video = v.copy(autoKeyframeEnabled = enabled))
    }
  }

  fun toggleVideoPlayback() {
    val state = _uiState.value
    if (state.videoSession != null && state.showKeyframeTimeline) {
      if (state.videoIsPlaying) {
        pauseVideoPlayback(refineExact = true)
      } else {
        startSessionVideoPlayback()
      }
      return
    }
    updateState { s ->
      val v = s.video
      if (v == null) s
      else s.copy(video = v.copy(isPlaying = !v.isPlaying))
    }
  }

  /** Stops playback (used on trim end, natural end, drag start and app background/stop). */
  fun pauseVideoPlayback(refineExact: Boolean = false) {
    val state = _uiState.value
    if (state.videoSession != null) {
      videoPlayJob?.cancel()
      videoPlayJob = null
      val wasPlaying = state.videoIsPlaying
      if (wasPlaying) {
        updateState { it.copy(videoIsPlaying = false) }
      }
      if (refineExact && state.showKeyframeTimeline) {
        requestScrubFrame(state.videoPlayheadMs, exact = true)
      }
      return
    }
    updateState { s ->
      val v = s.video
      if (v == null || !v.isPlaying) s
      else s.copy(video = v.copy(isPlaying = false))
    }
  }

  /**
   * Seeks the playhead, clamped to the clip range. In unified video session
   * mode (Selective / Vignette), evaluates [KeyframeEvaluator] immediately and
   * fetches the frame via [VideoFrameScrubber] (`exact = false` while dragging
   * for `OPTION_CLOSEST_SYNC`, `exact = true` on release/keyframe jump).
   */
  fun setVideoPlayhead(ms: Long, exact: Boolean = true) {
    val state = _uiState.value
    val session = state.videoSession
    if (session != null && state.showKeyframeTimeline) {
      val duration = session.durationMs.coerceAtLeast(0L)
      val clamped = ms.coerceIn(0L, duration)
      val timeChanged = clamped != state.videoPlayheadMs
      if (timeChanged) {
        applyEvaluatedDraftAt(clamped)
      }
      requestScrubFrame(clamped, exact = exact)
      return
    }
    val video = state.video ?: return
    if (ms < video.effectiveTrimStartMs || ms > video.effectiveTrimEndMs) return
    if (ms == video.playheadMs) return
    updateState { s ->
      val v = s.video
      if (v == null) s
      else s.copy(video = v.copy(playheadMs = ms))
    }
  }

  private fun startSessionVideoPlayback() {
    val state = _uiState.value
    val session = state.videoSession ?: return
    if (!state.showKeyframeTimeline) return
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
          if (!cur.videoIsPlaying || !cur.showKeyframeTimeline || cur.videoSession == null) break
          val curDur = cur.videoSession.durationMs.coerceAtLeast(0L)
          val nextMs = (cur.videoPlayheadMs + PLAY_STEP_MS).coerceAtMost(curDur)
          applyEvaluatedDraftAt(nextMs)
          val reachedEnd = nextMs >= curDur
          val frame = ensureVideoFrameScrubber(cur.videoSession)?.getFrame(nextMs, exact = reachedEnd)
          if (!isActive || !_uiState.value.showKeyframeTimeline) break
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
    if (!state.showKeyframeTimeline) return
    if (videoScrubberFactory == null && videoFrameScrubber == null) return
    val channel = videoScrubChannel ?: Channel<ScrubRequest>(Channel.CONFLATED).also { ch ->
      videoScrubChannel = ch
      videoScrubJob = viewModelScope.launch {
        for (req in ch) {
          val cur = _uiState.value
          val vs = cur.videoSession ?: break
          if (!cur.showKeyframeTimeline) break
          val scrubber = ensureVideoFrameScrubber(vs) ?: continue
          val frame = try {
            scrubber.getFrame(req.timeMs, req.exact)
          } catch (c: CancellationException) {
            throw c
          } catch (_: Throwable) {
            null
          }
          if (frame != null && _uiState.value.showKeyframeTimeline) {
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
      if (!s.showKeyframeTimeline) s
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
  }

  fun setVideoTrimStart(ms: Long) {
    updateState { s ->
      val v = s.video
      if (v == null) s
      else s.copy(video = v.copy(trimStartMs = ms.coerceIn(0L, v.effectiveTrimEndMs)))
    }
  }

  fun setVideoTrimEnd(ms: Long) {
    updateState { s ->
      val v = s.video
      if (v == null) s
      else s.copy(video = v.copy(trimEndMs = if (ms <= 0L) 0L else ms.coerceIn(v.effectiveTrimStartMs, v.effectiveTrimEndMs)))
    }
  }

  fun addVideoKeyframe(layerId: String?, paramKey: String, timeMs: Long, value: Double) {
    updateState { s ->
      val v = s.video
      if (v == null) s
      else s.copy(video = VideoModeSupport.addVideoKeyframe(v, layerId, paramKey, timeMs, value))
    }
  }

  fun removeVideoKeyframe(layerId: String?, paramKey: String, timeMs: Long) {
    updateState { s ->
      val v = s.video
      if (v == null) s
      else s.copy(video = VideoModeSupport.removeVideoKeyframe(v, layerId, paramKey, timeMs))
    }
  }

  /** Active layer id whose keyframes are shown in [app.colorcrop.editor.ui.video.KeyframeTimelineBar]. */
  fun activeVideoKeyframeLayerId(state: EditorUiState = _uiState.value): String? {
    val session = state.videoSession
    if (session != null) {
      val draft = state.edit.activeTool ?: return null
      if (!VideoModeSupport.isKeyframeTimelineTool(draft.tool)) return null
      return sessionToolLayerId
        ?: draft.editingIndex?.let { state.edit.layers.getOrNull(it)?.id }
        ?: EditState.DRAFT_LAYER_ID
    }
    return activeVideoLayerId(state)
  }

  private fun activeVideoLayerId(state: EditorUiState): String? {
    val draft = state.edit.activeTool
    if (draft != null && VideoModeSupport.isVideoTool(draft.tool)) {
      return VideoModeSupport.layerIdForTool(state.video?.layers ?: emptyList(), draft.tool)
    }
    return state.video?.layers?.firstOrNull()?.id
  }

  fun previousVideoKeyframe(): Boolean {
    val state = _uiState.value
    val layerId = activeVideoKeyframeLayerId(state) ?: return false
    val prev = KeyframeEvaluator.prevKeyframeMs(
      state.activeVideoKeyframes,
      state.activeVideoPlayheadMs,
      layerId,
    ) ?: return false
    pauseVideoPlayback(refineExact = false)
    setVideoPlayhead(prev, exact = true)
    return true
  }

  fun nextVideoKeyframe(): Boolean {
    val state = _uiState.value
    val layerId = activeVideoKeyframeLayerId(state) ?: return false
    val next = KeyframeEvaluator.nextKeyframeMs(
      state.activeVideoKeyframes,
      state.activeVideoPlayheadMs,
      layerId,
    ) ?: return false
    pauseVideoPlayback(refineExact = false)
    setVideoPlayhead(next, exact = true)
    return true
  }

  fun runVideoExport(share: Boolean = false) {
    val state = _uiState.value
    val video = state.video
    val session = state.videoSession
    if (video == null && session == null) return
    if (state.videoExport is VideoExportUiState.Progress) return
    val exporter = videoExporter
    if (exporter == null) {
      updateState { it.copy(videoExport = VideoExportUiState.Error("Video export is unavailable")) }
      return
    }
    val info = session?.toMediaInfo() ?: video?.video
    if (info == null) {
      updateState { it.copy(videoExport = VideoExportUiState.Error("Video metadata is missing")) }
      return
    }
    if (session != null) {
      videoSnapshotHolder.publish(
        layers = state.edit.layers,
        keyframeTracks = session.keyframes,
        bypassOriginal = false,
      )
    }
    val config = VideoExportConfig(
      inputUri = info.uri,
      displayName = info.displayName,
      resolution = state.videoResolution,
      trimStartMs = video?.trimStartMs ?: 0L,
      trimEndMs = video?.trimEndMs ?: 0L,
      durationMs = info.durationMs,
      // Preset limiting uses the upright display height so portrait clips
      // recorded with rotation metadata scale correctly (never stretched).
      sourceHeight = if (info.displayHeight > 0) info.displayHeight else info.height,
    )
    exportJob?.cancel()
    updateState { it.copy(videoExport = VideoExportUiState.Progress("Exporting video…")) }
    exportJob = viewModelScope.launch {
      try {
        val uri = withContext(ioDispatcher) {
          exporter.export(
            config,
            { videoSnapshotHolder.get() },
            { fraction ->
              if (_uiState.value.videoExport is VideoExportUiState.Progress) {
                val pct = (fraction * 100).toInt()
                updateState { it.copy(videoExport = VideoExportUiState.Progress("Exporting… ${pct}%")) }
              }
            },
          )
        }
        if (!isActive) return@launch
        val name = VideoExportConfig(info.displayName).outputFileName
        if (share) videoShareStarter?.invoke(uri, name)
        updateState { it.copy(videoExport = VideoExportUiState.Success("Exported $name")) }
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
  // Draft → video layer sync helpers
  // ------------------------------------------------------------------

  /** Diff-based push of active-tool draft params/point fields onto the video layer. */
  private fun EditorUiState.syncVideoLayerFromDraft(): EditorUiState {
    val video = this.video ?: return this
    val draft = edit.activeTool ?: return this
    if (!VideoModeSupport.isVideoTool(draft.tool)) return this
    val layerId = VideoModeSupport.layerIdForTool(video.layers, draft.tool) ?: return this
    val initialLayer = video.layers.firstOrNull { it.id == layerId } ?: return this
    var next = this
    var layer = initialLayer

    // Selective points are mirrored from the draft so adds/deletes/reset stay
    // consistent, while existing points keep the layer's animated base values
    // and only receive the freshly sampled target colour.
    if (draft.tool == "selective") {
      val draftPts = draft.params.selectivePoints()
      val layerPts = layer.params.selectivePoints()
      val byId = HashMap<String, SelectivePoint>(layerPts.size)
      for (p in layerPts) byId[p.id] = p
      val mirrored = ArrayList<SelectivePoint>(draftPts.size)
      for (dp in draftPts) {
        val old = byId[dp.id]
        mirrored.add(
          if (old != null) {
            old.copy(sampleR = dp.sampleR, sampleG = dp.sampleG, sampleB = dp.sampleB)
          } else {
            dp
          },
        )
      }
      var newParams = layer.params
      var paramsChanged = false
      if (mirrored != layerPts) {
        newParams = VideoModeSupport.withSelectivePointMaps(newParams, mirrored)
        paramsChanged = true
      }
      // UI-only mask overlay fields are read by the GL effect but never keyed.
      val activeVal = draft.params["activePoint"]
      if (activeVal != null && !videoParamValuesEqual(newParams["activePoint"], activeVal)) {
        newParams = LinkedHashMap(newParams).apply { put("activePoint", activeVal) }
        paramsChanged = true
      }
      val showMaskVal = draft.params["showMask"]
      if (showMaskVal != null && newParams["showMask"] != showMaskVal) {
        newParams = LinkedHashMap(newParams).apply { put("showMask", showMaskVal) }
        paramsChanged = true
      }
      if (paramsChanged) {
        val updated = layer.copy(params = newParams)
        val updatedLayers = next.video!!.layers.map { if (it.id == layerId) updated else it }
        next = next.copy(video = next.video!!.copy(layers = updatedLayers))
        layer = updated
      }
      if (mirrored != layerPts) {
        val reindexed = VideoModeSupport.reindexSelectivePointTracks(
          tracks = next.video!!.keyframeTracks,
          layerId = layerId,
          oldPoints = layerPts,
          newPoints = mirrored,
        )
        if (reindexed !== next.video!!.keyframeTracks) {
          next = next.copy(video = next.video!!.copy(keyframeTracks = reindexed))
        }
      }
    }

    // Plain params: apply only when the draft actually differs from the layer
    // (playhead/HUD updates during playback must never create stray keyframes).
    for ((k, v) in draft.params) {
      if (k in VIDEO_SYNC_SKIP_KEYS) continue
      if (draft.tool == "selective" && k == "radius") continue
      val currentLayer = next.video?.layers?.firstOrNull { it.id == layerId } ?: return next
      val paramKey: String
      val currentValue: Any?
      if (draft.tool == "selective" && k in SELECTIVE_POINT_KEYS) {
        val idx = draftPointIndex(draft)
        val point = currentLayer.params.selectivePoints().getOrNull(idx) ?: continue
        paramKey = "point.$idx.$k"
        currentValue = selectivePointFieldValue(point, k)
      } else {
        paramKey = k
        currentValue = currentLayer.params[k]
      }
      if (!videoParamValuesEqual(currentValue, v)) {
        next = next.applyVideoDraftParamChange(paramKey, v)
      }
    }

    // Selective per-point field diffs (x/y/radius/adjustments).
    if (draft.tool == "selective") {
      val draftPts = draft.params.selectivePoints()
      for (i in draftPts.indices) {
        val currentLayer = next.video?.layers?.firstOrNull { it.id == layerId } ?: return next
        val layerPoint = currentLayer.params.selectivePoints().getOrNull(i) ?: continue
        val draftPoint = draftPts[i]
        for (field in SELECTIVE_DIFF_FIELDS) {
          val dv = selectivePointFieldValue(draftPoint, field)
          val lv = selectivePointFieldValue(layerPoint, field)
          if (dv != lv) {
            next = next.applyVideoDraftParamChange("point.$i.$field", dv)
          }
        }
      }
    }
    return next
  }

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

  /** Maps a draft param/point key onto the video param key and applies it. */
  private fun EditorUiState.applyVideoDraftParamChange(key: String, value: Any?): EditorUiState {
    val video = this.video ?: return this
    val draft = edit.activeTool ?: return this
    if (!VideoModeSupport.isVideoTool(draft.tool)) return this
    val layerId = VideoModeSupport.layerIdForTool(video.layers, draft.tool) ?: return this
    val paramKey = when {
      key.startsWith("point.") -> key
      // Only Selective remaps shared slider names (brightness/contrast/...) onto
      // the active point; other tools write the plain param key on their layer.
      draft.tool == "selective" && key in SELECTIVE_POINT_KEYS ->
        "point.${draftPointIndex(draft)}.$key"
      else -> key
    }
    val next = VideoModeSupport.applyVideoParamChange(video, layerId, paramKey, value)
    return copy(video = next)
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
    val state = _uiState.value
    if (state.photo == null && state.video == null) return
    openSheet(EditorSheet.Tools)
  }

  fun openStackSheet() {
    val state = _uiState.value
    if (state.photo == null && state.video == null) return
    openSheet(EditorSheet.Stack)
  }

  fun openExportSheet() {
    val state = _uiState.value
    if (state.videoSession != null || (state.photo == null && state.video != null)) {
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
    val videoActive = state.video != null
    if (!videoActive && state.photo == null) return false
    if (videoActive && !VideoModeSupport.isVideoTool(toolId)) return false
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
    if (videoActive) {
      val existing = state.video?.layers?.firstOrNull { it.tool == toolId }
      videoToolUndoLayer = existing?.let { it.copy(params = LinkedHashMap(it.params)) }
      videoToolUndoLayerExisted = existing != null
      videoToolUndoToolId = toolId
      videoToolUndoTracks = state.video?.keyframeTracks
      videoToolHistoryBase = state.video?.let { videoSnapshotOf(it) }
    } else {
      videoToolUndoLayer = null
      videoToolUndoLayerExisted = false
      videoToolUndoToolId = null
      videoToolUndoTracks = null
      videoToolHistoryBase = null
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
    val render = state.photo != null
    updateState(render = render) { s ->
      var next = s.copy(
        sheet = null,
        isScrubbing = false,
        showParamMenu = false,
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
      )
      // In video mode, create the video layer for the draft immediately so
      // param changes reach the GL pipeline without waiting for Apply.
      val video = if (videoActive) next.video else null
      if (video != null) {
        val existing = video.layers.firstOrNull { it.tool == toolId }
        if (existing == null) {
          val layer = EditLayer(
            id = newEntityId(),
            tool = toolId,
            params = JsonSupport.deepCopyMap(defaults),
            enabled = true,
          )
          next = next.copy(video = video.copy(layers = video.layers + layer))
        } else {
          // Reopen: seed the draft from the existing video layer params.
          val layer = existing.copy(params = JsonSupport.deepCopyMap(existing.params))
          val draftParams = LinkedHashMap(defaults)
          for ((k, v) in layer.params) {
            if (k == "points" || k == "activePoint" || k == "addMode" || k == "showMask") {
              if (toolId == "selective") draftParams[k] = JsonSupport.deepCopy(v)
              continue
            }
            draftParams[k] = JsonSupport.deepCopy(v)
          }
          val draft = next.edit.activeTool
          if (draft != null) {
            next = next.copy(edit = next.edit.copy(activeTool = draft.copy(params = draftParams)))
          }
        }
      }
      next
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
    if (state.photo == null && state.video != null) {
      val layer = state.video.layers.getOrNull(index) ?: return false
      if (!VideoModeSupport.isVideoTool(layer.tool)) return false
      return openTool(layer.tool)
    }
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
        eyedropperActive = false,
        loupePosition = null,
        showSelectiveMask = false,
        showSelectivePoints = true,
        videoPlayheadMs = if (isSessionKeyframeTool) startMs else s.videoPlayheadMs,
        videoIsPlaying = false,
        videoAutoKeyframeEnabled = if (isSessionKeyframeTool) true else s.videoAutoKeyframeEnabled,
        edit = if (seededDraft !== reopened.activeTool) reopened.copy(activeTool = seededDraft) else reopened,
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
    val draft = state.edit.activeTool ?: return
    val video = state.video
    if (video != null && VideoModeSupport.isVideoTool(draft.tool) && videoToolUndoToolId == draft.tool) {
      // Restore the video layer to its state before this draft opened.
      val layerId = VideoModeSupport.layerIdForTool(video.layers, draft.tool)
      val undoLayer = videoToolUndoLayer
      val existed = videoToolUndoLayerExisted
      val restoredLayers = when {
        !existed -> video.layers.filterNot { it.tool == draft.tool }
        undoLayer != null -> video.layers.map { if (it.tool == draft.tool) undoLayer else it }
        else -> video.layers
      }
      val undoTracks = videoToolUndoTracks
      val restoredTracks = when {
        !existed && layerId != null -> video.keyframeTracks.filterNot { it.layerId == layerId }
        undoTracks != null -> undoTracks
        else -> video.keyframeTracks
      }
      videoToolUndoLayer = null
      videoToolUndoLayerExisted = false
      videoToolUndoToolId = null
      videoToolUndoTracks = null
      videoToolHistoryBase = null
      updateState(render = state.photo != null) { s ->
        s.copy(
          isScrubbing = false,
          showParamMenu = false,
          eyedropperActive = false,
          loupePosition = null,
          showSelectiveMask = false,
          showSelectivePoints = true,
          edit = s.edit.setCompareOriginal(false).cancelActiveTool(),
          video = s.video?.copy(layers = restoredLayers, keyframeTracks = restoredTracks),
        )
      }
      return
    }
    videoToolHistoryBase = null
    if (state.edit.activeTool == null) return
    val undoSessionTracks = sessionToolUndoKeyframes
    val wasSessionKeyframeTool = state.showKeyframeTimeline
    val restoredSource = if (wasSessionKeyframeTool) releaseVideoScrubberSession(restoreReference = true) else false
    if (restoredSource) liveMode = false
    updateState(render = true, forceRender = restoredSource) { s ->
      s.copy(
        isScrubbing = false,
        showParamMenu = false,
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
    // In video mode, video tool layers are created when the draft opens; Apply
    // only commits the draft (cancels it).
    if (state.video != null && VideoModeSupport.isVideoTool(draft.tool)) {
      val video = state.video
      val historyBase = videoToolHistoryBase
      if (historyBase != null) recordVideoUndo(historyBase, video)
      videoToolUndoLayer = null
      videoToolUndoLayerExisted = false
      videoToolUndoToolId = null
      videoToolUndoTracks = null
      videoToolHistoryBase = null
      updateState(render = false) { s ->
        val v = s.video
        // The mask overlay preview is never baked into the committed layer.
        val committed = if (v != null && draft.tool == "selective") {
          val layerId = VideoModeSupport.layerIdForTool(v.layers, draft.tool)
          if (layerId != null) {
            v.copy(
              layers = v.layers.map { layer ->
                if (layer.id == layerId) {
                  layer.copy(params = LinkedHashMap(layer.params).apply { put("showMask", false) })
                } else {
                  layer
                }
              },
            )
          } else v
        } else v
        s.copy(
          edit = s.edit.setCompareOriginal(false).cancelActiveTool(),
          video = committed,
          isScrubbing = false,
          showParamMenu = false,
          eyedropperActive = false,
          loupePosition = null,
          showSelectiveMask = false,
          showSelectivePoints = true,
          videoCanUndo = videoUndoPast.isNotEmpty(),
          videoCanRedo = videoRedoFuture.isNotEmpty(),
        )
      }
      return true
    }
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
    if (state.photo == null && state.video == null) return
    updateState { it.copy(showParamMenu = !state.showParamMenu) }
  }

  /** Forces the floating parameter menu visible (vertical-drag gesture lock). */
  fun openParamMenu() {
    val state = _uiState.value
    if ((state.photo == null && state.video == null) || state.edit.activeTool == null) return
    if (!state.showParamMenu) updateState { it.copy(showParamMenu = true) }
  }

  /** Dismisses the floating parameter menu (finger lift commits the selection). */
  fun closeParamMenu() {
    if (!_uiState.value.showParamMenu) return
    updateState { it.copy(showParamMenu = false) }
  }

  /** Cycles the active parameter by [steps] (wraps) and opens the param menu. */
  fun cycleActiveParam(steps: Int) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val spec = catalog.tool(draft.tool) ?: return
    val indices = paramMenuIndices(draft.tool)
    if (indices.isEmpty()) return
    val currentPos = indices.indexOf(state.activeParamIndex).let { if (it < 0) 0 else it }
    val nextPos = ((currentPos + steps) % indices.size + indices.size) % indices.size
    val next = indices[nextPos]
    updateState { it.copy(activeParamIndex = next, showParamMenu = true) }
    val param = spec.params[next]
    val current = activeParamValue(param, draft)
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

  /** Captures the active parameter's current value once at the start of a drag. */
  fun beginActiveParamScrub() {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val spec = catalog.tool(draft.tool) ?: return
    val param = spec.params.getOrNull(state.activeParamIndex.coerceIn(0, (spec.params.size - 1).coerceAtLeast(0))) ?: return
    paramScrubParamId = param.id
    paramScrubStartValue = activeParamValue(param, draft)
  }

  /**
   * Scrubs the active parameter from the value captured at drag start:
   * `value = start + dx / (280 dp px) * span`, then magnetic-snaps. Using the
   * captured start means tiny touches never compound or jump 0 → 100.
   */
  fun scrubActiveParamBy(dxPx: Float, density: Float) {
    val state = _uiState.value
    val draft = state.edit.activeTool ?: return
    val spec = catalog.tool(draft.tool) ?: return
    val params = spec.params
    if (params.isEmpty()) return
    val index = state.activeParamIndex.coerceIn(0, params.lastIndex)
    val param = params[index]
    val start = if (paramScrubParamId == param.id) {
      paramScrubStartValue
    } else {
      null
    } ?: activeParamValue(param, draft).also {
      paramScrubParamId = param.id
      paramScrubStartValue = it
    }
    val raw = StageInteractions.scrubRaw(start, dxPx, density, param.min, param.max)
    val snapped = param.snap(raw)
    // Curves preset is an index into spline presets; the shader reads the four
    // point arrays, so the scrub must rewrite them or the slider does nothing.
    if (draft.tool == "curves" && param.id == "preset") {
      setCurvesPreset(snapped.value.toInt())
      return
    }
    updateDraftParam(param.id, snapped.value)
    showHud("${param.label}  ${snapped.value.toInt()}")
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
    if (state.video != null && state.photo == null) {
      undoVideo()
      return
    }
    if (state.photo == null || !state.canUndo) return
    updateState(render = true) { s ->
      s.copy(isScrubbing = false, edit = s.edit.setCompareOriginal(false).undo()).reconcileLook()
    }
  }

  fun redo() {
    val state = _uiState.value
    if (state.video != null && state.photo == null) {
      redoVideo()
      return
    }
    if (state.photo == null || !state.canRedo) return
    updateState(render = true) { s ->
      s.copy(isScrubbing = false, edit = s.edit.setCompareOriginal(false).redo()).reconcileLook()
    }
  }

  fun toggleLayer(index: Int) {
    val state = _uiState.value
    if (state.photo == null && state.video != null) {
      val video = state.video
      if (index !in video.layers.indices) return
      val before = videoSnapshotOf(video)
      val next = video.copy(
        layers = video.layers.mapIndexed { i, layer ->
          if (i == index) layer.copy(enabled = !layer.enabled) else layer
        },
      )
      recordVideoUndo(before, next)
      updateState(render = false) { s ->
        s.copy(
          video = next,
          videoCanUndo = videoUndoPast.isNotEmpty(),
          videoCanRedo = videoRedoFuture.isNotEmpty(),
        )
      }
      return
    }
    if (state.photo == null || index !in state.layers.indices) return
    updateState(render = true) { s -> s.copy(edit = s.edit.toggleLayer(index)) }
  }

  fun deleteLayer(index: Int) {
    val state = _uiState.value
    if (state.photo == null && state.video != null) {
      val video = state.video
      if (index !in video.layers.indices) return
      val before = videoSnapshotOf(video)
      val removedId = video.layers[index].id
      val next = video.copy(
        layers = video.layers.filterIndexed { i, _ -> i != index },
        keyframeTracks = video.keyframeTracks.filterNot { it.layerId == removedId },
      )
      recordVideoUndo(before, next)
      updateState(render = false) { s ->
        s.copy(
          video = next,
          videoCanUndo = videoUndoPast.isNotEmpty(),
          videoCanRedo = videoRedoFuture.isNotEmpty(),
        )
      }
      return
    }
    if (state.photo == null || index !in state.layers.indices) return
    val removedId = state.layers[index].id
    updateState(render = true) { s ->
      val nextSession = s.videoSession?.let { vs ->
        val filtered = vs.keyframes.filterNot { it.layerId == removedId }
        if (filtered.size == vs.keyframes.size) vs else vs.copy(keyframes = filtered)
      }
      s.copy(
        edit = s.edit.deleteLayer(index),
        videoSession = nextSession,
      ).reconcileLook()
    }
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
    val videoInfo = state.video?.video
    val loader = videoMediaLoader
    if (videoInfo != null && loader != null) {
      // Video mode: sample the paused frame at the playhead on IO.
      val playheadMs = state.video.playheadMs
      viewModelScope.launch {
        val rgb = try {
          withContext(ioDispatcher) { loader.sampleColor(videoInfo.uri, playheadMs, cx, cy) }
        } catch (c: CancellationException) {
          throw c
        } catch (_: Throwable) {
          null
        } ?: Triple(0.5, 0.5, 0.5)
        addSelectivePointWithColor(cx, cy, rgb)
      }
      return
    }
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
    // Video keeps its existing target colour while dragging (the paused frame
    // is resampled once on release); photo resamples synchronously as before.
    val moved = if (state.video != null) {
      point.copy(x = nx, y = ny)
    } else {
      val (r, g, b) = sampleSourceColor(nx, ny)
      point.copy(x = nx, y = ny, sampleR = r, sampleG = g, sampleB = b)
    }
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
    val state = _uiState.value
    val draft = state.edit.activeTool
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
    // Video: resample the paused frame once at the released point position.
    val video = state.video ?: return
    val videoInfo = video.video ?: return
    val loader = videoMediaLoader ?: return
    if (draft?.tool != "selective") return
    val points = draft.params.selectivePoints()
    val index = (draft.params["activePoint"] as? Number)?.toInt() ?: 0
    val point = points.getOrNull(index) ?: return
    val capturedId = point.id
    val capturedX = point.x
    val capturedY = point.y
    val playheadMs = video.playheadMs
    selectiveSampleJob?.cancel()
    selectiveSampleJob = viewModelScope.launch {
      val rgb = try {
        withContext(ioDispatcher) {
          loader.sampleColor(videoInfo.uri, playheadMs, capturedX, capturedY)
        }
      } catch (c: CancellationException) {
        throw c
      } catch (_: Throwable) {
        null
      } ?: return@launch
      updateState(render = true) { s ->
        val curDraft = s.edit.activeTool
        if (curDraft?.tool != "selective" || s.video == null) return@updateState s
        val pts = curDraft.params.selectivePoints()
        val curIndex = pts.indexOfFirst { it.id == capturedId }
        if (curIndex < 0) return@updateState s
        val curPoint = pts[curIndex]
        if (kotlin.math.abs(curPoint.x - capturedX) > 1e-4 ||
          kotlin.math.abs(curPoint.y - capturedY) > 1e-4
        ) {
          return@updateState s
        }
        val updated = pts.toMutableList()
        updated[curIndex] = curPoint.copy(sampleR = rgb.first, sampleG = rgb.second, sampleB = rgb.third)
        s.copy(edit = s.edit.updateDraftParams(linkedMapOf("points" to updated)))
      }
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
      val angle = kotlin.math.round(startAngleDeg + angleDeltaDeg).coerceIn(-90.0, 90.0)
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
    if ((state.photo == null && state.video == null) || state.edit.compareOriginal == on) return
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
    if ((state.photo == null && state.video == null) || state.isScrubbing == scrubbing) return
    updateState(render = state.photo != null) { it.copy(isScrubbing = scrubbing) }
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
    if (state.edit.activeTool != null) {
      cancelActiveTool()
      return true
    }
    if (state.video != null || state.videoSession != null) {
      closeVideo()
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
    val ctx = appContext ?: return
    val exportBusy = _uiState.value.videoExport is VideoExportUiState.Progress
    viewModelScope.launch(ioDispatcher) {
      runCatching {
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
    releaseVideoScrubberSession(restoreReference = false)
    videoSnapshotHolder.set(VideoFrameSnapshot())
    videoToolUndoTracks = null
    selectiveSampleJob?.cancel()
    selectiveSampleJob = null
    clearVideoHistory()
    hudJob?.cancel()
    renderChannel.close()
    // The render loop's finally block closes the preview engine, recycles the
    // owned bitmaps and disposes the render thread's GPU pool once any
    // in-flight render has finished.
    renderScope.cancel()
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
        videoMediaLoader = AndroidVideoMediaLoader(application),
        videoExporter = VideoExporter(application),
        videoShareStarter = { uri, name ->
          app.colorcrop.editor.engine.video.VideoShare.shareExportedVideo(application, uri, name)
        },
        videoScrubberFactory = { info ->
          AndroidVideoFrameScrubber(application, info)
        },
        appContext = application,
      )
      return vm as T
    }

    private fun loadCatalog(context: Context): ToolCatalog =
      context.assets.open("tools.json").bufferedReader().use { reader ->
        ToolCatalog.parse(reader.readText())
      }
  }

  companion object {
    private val SELECTIVE_POINT_KEYS = setOf(
      "brightness", "contrast", "saturation", "structure", "temperature", "tint", "radius",
    )

    /** Draft-only keys synced structurally or ignored by the GL layer sync. */
    private val VIDEO_SYNC_SKIP_KEYS = setOf(
      "points", "activePoint", "addMode", "showMask",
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
