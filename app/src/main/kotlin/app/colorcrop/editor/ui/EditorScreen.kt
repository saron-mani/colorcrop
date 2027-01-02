package app.colorcrop.editor.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RemoveRedEye
import androidx.compose.material.icons.outlined.Rotate90DegreesCw
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import android.view.HapticFeedbackConstants
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.R
import app.colorcrop.editor.engine.io.ImageLoader
import app.colorcrop.editor.engine.io.SamplePhoto
import app.colorcrop.editor.engine.io.SamplePhotos
import app.colorcrop.editor.engine.model.ActiveToolDraft
import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.CanonicalSpecs
import app.colorcrop.editor.engine.model.CurvePoint
import app.colorcrop.editor.engine.model.CurvePresets
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.EditState
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.LookStack
import app.colorcrop.editor.engine.model.ToolCatalog
import app.colorcrop.editor.engine.model.bool
import app.colorcrop.editor.engine.model.intOr
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.model.str
import app.colorcrop.editor.engine.math.Homography
import app.colorcrop.editor.ui.components.ActiveToolDock
import app.colorcrop.editor.ui.components.EditorBottomChrome
import app.colorcrop.editor.ui.components.EditorTopBar
import app.colorcrop.editor.ui.components.LayerMaskDock
import app.colorcrop.editor.ui.components.ParamMenuOverlay
import app.colorcrop.editor.ui.components.ParamMenuRowHeight
import app.colorcrop.editor.ui.components.UiRefColors
import app.colorcrop.editor.ui.overlays.CropOverlay
import app.colorcrop.editor.ui.overlays.LayerMaskOverlay
import app.colorcrop.editor.ui.overlays.SelectiveOverlay
import app.colorcrop.editor.ui.theme.SsDimens
import app.colorcrop.editor.ui.theme.SsTheme
import app.colorcrop.editor.ui.theme.SsType
import app.colorcrop.editor.ui.theme.ToolIcon
import app.colorcrop.editor.ui.theme.ThemeMode
import app.colorcrop.editor.ui.video.KeyframeTimelineBar
import app.colorcrop.editor.ui.video.VideoFramePickerScreen
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import app.colorcrop.editor.engine.export.GpuStageRenderer
import app.colorcrop.editor.engine.gpu.BlurPyramid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Idle quick-tool strip order (`MIGRATION_SPEC.md` §4). */
val QUICK_TOOL_IDS: List<String> = listOf(
  "tuneImage",
  "grainyFilm",
  "selective",
  "crop",
  "healing",
  "details",
  "curves",
  "whiteBalance",
  "portrait",
  "lensBlur",
)

@Composable
fun EditorScreen(
  state: EditorUiState,
  catalog: ToolCatalog,
  onOpenPhoto: () -> Unit,
  onPickSecondImage: (() -> Unit)? = null,
  onImportLut: (() -> Unit)? = null,
  onPickOverlayImage: (() -> Unit)? = null,
  onImportAudio: () -> Unit = {},
  onExtractAudioFromVideo: () -> Unit = {},
  onAddClip: (() -> Unit)? = null,
  onOpenSample: (SamplePhoto) -> Unit,
  viewModel: EditorViewModel,
  themeMode: ThemeMode = ThemeMode.SYSTEM,
  onThemeModeChange: (ThemeMode) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  // Release the video frame scrubber and its 8-frame LRU cache on ON_STOP.
  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(lifecycleOwner, viewModel) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_STOP) {
        viewModel.onAppStop()
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }
  BoxWithConstraints(modifier = modifier.fillMaxSize().background(UiRefColors.Bg)) {
    // Split-screen / floating windows: shrink chrome and strips so the photo
    // stage keeps room and no control is clipped or overlapping.
    val compact = maxHeight < 480.dp || maxWidth < 320.dp
    val pendingPicker = state.pendingVideoPicker
    if (pendingPicker != null) {
      VideoFramePickerScreen(
        video = pendingPicker,
        initialFrameMs = state.pendingVideoPickerInitialMs,
        onCancel = viewModel::cancelVideoFramePicker,
        onConfirmFrame = { frameMs, frameBitmap ->
          viewModel.confirmVideoFrame(pendingPicker, frameMs, frameBitmap)
        },
        modifier = Modifier.fillMaxSize(),
      )
      return@BoxWithConstraints
    }
    Column(modifier = Modifier.fillMaxSize()) {
      EditorTopBar(state = state, viewModel = viewModel, compact = compact, onAddClip = onAddClip)

      Box(
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f)
          .background(UiRefColors.Bg),
      ) {
        when {
          state.photo == null -> EmptyStage(
            onOpenPhoto = onOpenPhoto,
            onOpenSample = onOpenSample,
            compact = compact,
          )
          else -> PhotoStage(
            state = state,
            viewModel = viewModel,
            modifier = Modifier.fillMaxSize(),
          )
        }

        val error = state.overlayError ?: state.lutError ?: state.photoError ?: state.previewError
        if (error != null) {
          ErrorHud(
            message = error,
            onDismiss = viewModel::dismissError,
            modifier = Modifier
              .align(Alignment.TopCenter)
              .padding(top = SsDimens.HudTop),
          )
        } else {
          val notice = state.projectNotice
          if (notice != null) {
            NoticeHud(
              message = notice,
              onDismiss = viewModel::dismissError,
              modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = SsDimens.HudTop),
            )
          }
        }
        if (state.loadingPhoto) {
          LoadingHud(
            modifier = Modifier
              .align(Alignment.TopCenter)
              .padding(top = SsDimens.HudTop),
          )
        }
        if (state.showParamMenu && state.edit.activeTool != null) {
          ParamMenuOverlay(
            state = state,
            viewModel = viewModel,
            modifier = Modifier.align(Alignment.Center),
          )
        }
      }

      val maskEditor = state.maskEditor
      if (maskEditor != null) {
        if (state.showMaskKeyframeTimeline) {
          KeyframeTimelineBar(
            state = state,
            viewModel = viewModel,
          )
        }
        LayerMaskDock(
          editor = maskEditor,
          showMoveMode = state.showMaskKeyframeTimeline,
          onStrengthChange = viewModel::setMaskBrushStrength,
          onSizeChange = viewModel::setMaskBrushSize,
          onModeChange = viewModel::setMaskBrushMode,
          onInvert = viewModel::toggleMaskInvert,
          onCancel = viewModel::cancelLayerMask,
          onApply = { viewModel.applyLayerMask() },
          compact = compact,
        )
      } else when (state.mode) {
        EditorMode.EMPTY -> EditorBottomChrome(
          state = state,
          viewModel = viewModel,
          enabled = false,
          compact = compact,
        )
        EditorMode.IDLE -> EditorBottomChrome(
          state = state,
          viewModel = viewModel,
          enabled = true,
          compact = compact,
        )
        EditorMode.ACTIVE_TOOL -> {
          if (state.showKeyframeTimeline) {
            KeyframeTimelineBar(
              state = state,
              viewModel = viewModel,
            )
          }
          ActiveToolDock(
            state = state,
            viewModel = viewModel,
            onPickSecondImage = onPickSecondImage,
            onImportLut = onImportLut,
            onPickOverlayImage = onPickOverlayImage,
            compact = compact,
          )
        }
      }
    }

    if (state.sheet != null) {
      SheetOverlay(
        state = state,
        catalog = catalog,
        viewModel = viewModel,
        compact = compact,
        themeMode = themeMode,
        onThemeModeChange = onThemeModeChange,
        onImportAudio = onImportAudio,
        onExtractAudioFromVideo = onExtractAudioFromVideo,
      )
    }
  }
}


// ---------------------------------------------------------------------------
// EMPTY stage
// ---------------------------------------------------------------------------

@Composable
private fun ColorCropMark(modifier: Modifier = Modifier) {
  Image(
    painter = painterResource(id = R.drawable.colorcrop_intro_mark),
    contentDescription = "colorCrop",
    contentScale = ContentScale.Fit,
    modifier = modifier,
  )
}

@Composable
private fun EmptyStage(
  onOpenPhoto: () -> Unit,
  onOpenSample: (SamplePhoto) -> Unit,
  compact: Boolean = false,
) {
  Column(
    modifier = Modifier
      .fillMaxSize()
      .then(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier)
      .padding(horizontal = SsDimens.Space20)
      .padding(vertical = if (compact) SsDimens.Space10 else 0.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    if (!compact) {
      ColorCropMark(modifier = Modifier.size(64.dp))
      Spacer(modifier = Modifier.height(14.dp))
      Text(
        text = "colorCrop",
        style = androidx.compose.ui.text.TextStyle(
          fontSize = 26.sp,
          fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
          letterSpacing = (-0.5).sp,
        ),
        color = SsTheme.textPrimary,
      )
      Spacer(modifier = Modifier.height(4.dp))
      Text(
        text = "Photo & video darkroom",
        style = SsType.Body,
        color = SsTheme.textMuted,
      )
      Spacer(modifier = Modifier.height(28.dp))
    }

    Row(
      modifier = Modifier
        .defaultMinSize(minHeight = 52.dp)
        .clip(RoundedCornerShape(SsDimens.RadiusPill))
        .background(SsTheme.accent)
        .clickable(role = Role.Button, onClick = onOpenPhoto)
        .padding(horizontal = 26.dp, vertical = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(SsDimens.HeroGap),
    ) {
      Icon(
        imageVector = Icons.Outlined.Add,
        contentDescription = null,
        tint = SsTheme.accentContent,
        modifier = Modifier.size(22.dp),
      )
      Text(text = "Open Photo or Video", style = SsType.HeroLabel, color = SsTheme.accentContent)
    }

    Spacer(modifier = Modifier.height(if (compact) SsDimens.Space14 else 32.dp))
    Text(
      text = "TRY A SAMPLE",
      style = androidx.compose.ui.text.TextStyle(
        fontSize = 11.sp,
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        letterSpacing = 1.2.sp,
      ),
      color = SsTheme.textSub,
    )
    Spacer(modifier = Modifier.height(if (compact) SsDimens.Space8 else 12.dp))

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
    ) {
      SamplePhotos.ALL.forEach { sample ->
        SampleCard(sample = sample, onClick = { onOpenSample(sample) }, compact = compact)
      }
    }
  }
}

@Composable
private fun SampleCard(
  sample: SamplePhoto,
  onClick: () -> Unit,
  compact: Boolean = false,
) {
  val context = LocalContext.current
  val thumbnail by produceState<ImageBitmap?>(initialValue = null, sample.assetPath) {
    value = try {
      withContext(Dispatchers.IO) {
        val decoded = ImageLoader.decodeSample(
          context = context.applicationContext,
          sample = sample,
          maxLongEdge = SsDimens.SampleThumbLongEdge,
        )
        decoded.bitmap.asImageBitmap()
      }
    } catch (_: Throwable) {
      null
    }
  }
  val shape = RoundedCornerShape(SsDimens.Radius12)
  Column(
    modifier = Modifier
      .width(if (compact) 96.dp else 104.dp)
      .clip(shape)
      .background(SsTheme.surfaceCard)
      .border(1.dp, SsTheme.border, shape)
      .clickable(role = Role.Button, onClick = onClick),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(if (compact) 58.dp else 72.dp)
        .background(SsTheme.panel),
      contentAlignment = Alignment.Center,
    ) {
      val bitmap = thumbnail
      if (bitmap != null) {
        Image(
          bitmap = bitmap,
          contentDescription = sample.label,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        CircularProgressIndicator(
          modifier = Modifier.size(SsDimens.Space20),
          color = SsTheme.accent,
          strokeWidth = 2.dp,
        )
      }
    }
    Text(
      text = sample.label,
      style = SsType.SampleLabel,
      color = SsTheme.textLabel,
      textAlign = TextAlign.Center,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier
        .fillMaxWidth()
        .padding(SsDimens.SampleLabelPadding),
    )
  }
}

// ---------------------------------------------------------------------------
// IDLE / ACTIVE photo stage
// ---------------------------------------------------------------------------

@Composable
private fun PhotoStage(
  state: EditorUiState,
  viewModel: EditorViewModel,
  modifier: Modifier = Modifier,
) {
  val photo = state.photo ?: return
  val frame = state.preview
  val frameWidth = frame?.width?.takeIf { it > 0 } ?: photo.previewWidth.coerceAtLeast(1)
  val frameHeight = frame?.height?.takeIf { it > 0 } ?: photo.previewHeight.coerceAtLeast(1)
  val aspect = frameWidth.toFloat() / frameHeight.toFloat()

  BoxWithConstraints(
    modifier = modifier.background(UiRefColors.Bg),
    contentAlignment = Alignment.Center,
  ) {
    val availableWidth = maxWidth
    val availableHeight = maxHeight
    val fitWidth: Dp
    val fitHeight: Dp
    if (availableWidth <= 0.dp || availableHeight <= 0.dp) {
      fitWidth = maxWidth
      fitHeight = maxHeight
    } else {
      val candidateHeight = availableWidth / aspect
      if (candidateHeight <= availableHeight) {
        fitWidth = availableWidth
        fitHeight = candidateHeight
      } else {
        fitHeight = availableHeight
        fitWidth = availableHeight * aspect
      }
    }
    key(state.sourceVersion) {
      ZoomableCanvas(
        width = fitWidth,
        height = fitHeight,
        state = state,
        viewModel = viewModel,
      )
    }
  }
}

@Composable
private fun ZoomableCanvas(
  width: Dp,
  height: Dp,
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  val frame = state.preview
  val density = LocalDensity.current
  val widthPx = with(density) { width.toPx() }
  val splitEnabled = state.splitX != null
  val zoomEnabled = state.mode == EditorMode.IDLE && !state.isEditingMask

  var scale by remember { mutableStateOf(1f) }
  var tx by remember { mutableStateOf(0f) }
  var ty by remember { mutableStateOf(0f) }
  LaunchedEffect(state.isEditingMask) {
    if (!state.isEditingMask && (scale != 1f || tx != 0f || ty != 0f)) {
      scale = 1f
      tx = 0f
      ty = 0f
    }
  }
  val animationJob = remember { arrayOfNulls<Job>(1) }
  val animationScope = rememberCoroutineScope()
  val latestSplitX = rememberUpdatedState(state.splitCompareX)
  // Snapshot state read inside the stage's `graphicsLayer` block so every
  // slider drag tick invalidates the layer and re-binds the live uniforms
  // without waiting for a recomposition.
  val latestUiState = rememberUpdatedState(state)

  val imageBitmap = remember(frame) { frame?.bitmap?.asImageBitmap() }
  // Hold-to-compare original: draw the decoded source photo straight onto the
  // stage (no offscreen render round-trip), so press/release is instant.
  val originalBitmap = remember(state.sourceVersion, state.scrubFrameVersion, state.isComparingOriginal) {
    if (state.isComparingOriginal) viewModel.previewSourceBitmap()?.asImageBitmap() else null
  }

  // Live zero-copy RenderEffect host (Step 2): cached RuntimeShader per tool
  // id; uniform-only param updates while a live tool draft is active.
  val liveHost = remember(viewModel) {
    LiveRenderEffect().apply {
      setAuxProvider(viewModel.previewAuxProvider, owns = false)
    }
  }
  LaunchedEffect(state.lutLibraryVersion) {
    if (state.lutLibraryVersion > 0L) liveHost.invalidateLutCache()
  }
  // Release cached shaders/aux textures when the stage leaves composition (photo
  // switch via key(sourceVersion) or editor teardown).
  DisposableEffect(liveHost) {
    onDispose { liveHost.release() }
  }
  var blurPyramidVersion by remember { mutableStateOf(0) }
  // The base (prefix) frame bitmap is the live effect's input (uTex); needed
  // by tools whose aux (portrait mask, lensBlur pyramid) reads input pixels.
  val baseFrame = state.preview
  val activeToolId = state.maskEditor?.toolId ?: state.activeTool?.tool
  LaunchedEffect(baseFrame?.bitmap, activeToolId) {
    val bmp = baseFrame?.bitmap
    liveHost.retainOnlyTool(activeToolId)
    liveHost.setBaseBitmap(bmp)
    if (activeToolId == "lensBlur" && bmp != null && !bmp.isRecycled && !liveHost.hasBlurPyramidFor(bmp)) {
      val pyramid = withContext(Dispatchers.Default) {
        try {
          BlurPyramid.build(bmp)
        } catch (t: Throwable) {
          android.util.Log.e("LiveRenderEffect", "LensBlur pyramid build failed", t)
          null
        } finally {
          // Close the ImageReader/HardwareRenderer pool on shared Default workers
          // so opening Lens Blur never leaks native GPU surfaces per worker thread.
          GpuStageRenderer.closeCurrentThread()
        }
      }
      if (pyramid != null && isActive) {
        liveHost.setBlurPyramid(bmp, pyramid)
        blurPyramidVersion += 1
      }
    }
  }

  val transformModifier = if (zoomEnabled) {
    Modifier.pointerInput(Unit) {
      awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        animationJob[0]?.cancel()
        var canceled = false
        do {
          val event = awaitPointerEvent()
          if (event.changes.any { it.isConsumed }) {
            canceled = true
            break
          }
          val zoomChange = event.calculateZoom()
          val panChange = event.calculatePan()
          if (zoomChange != 1f || panChange != Offset.Zero) {
            val newScale = (scale * zoomChange).coerceIn(1f, 5f)
            scale = newScale
            if (newScale > 1.02f) {
              tx += panChange.x
              ty += panChange.y
            } else {
              tx = 0f
              ty = 0f
            }
            event.changes.forEach { it.consume() }
          }
        } while (event.changes.any { it.pressed })
        if (!canceled && scale <= 1.05f) {
          animationJob[0]?.cancel()
          animationJob[0] = animationScope.launch {
            val startScale = scale
            val startTx = tx
            val startTy = ty
            val spec = spring<Float>(
              stiffness = Spring.StiffnessMediumLow,
              dampingRatio = Spring.DampingRatioNoBouncy,
            )
            launch { animate(startScale, 1f, 0f, spec) { value, _ -> scale = value } }
            launch { animate(startTx, 0f, 0f, spec) { value, _ -> tx = value } }
            launch { animate(startTy, 0f, 0f, spec) { value, _ -> ty = value } }
          }
        }
      }
    }.pointerInput(Unit) {
      detectTapGestures(
        onDoubleTap = {
          animationJob[0]?.cancel()
          if (scale > 1.05f) {
            animationJob[0] = animationScope.launch {
              val startScale = scale
              val startTx = tx
              val startTy = ty
              val spec = spring<Float>(
                stiffness = Spring.StiffnessMediumLow,
                dampingRatio = Spring.DampingRatioNoBouncy,
              )
              launch { animate(startScale, 1f, 0f, spec) { value, _ -> scale = value } }
              launch { animate(startTx, 0f, 0f, spec) { value, _ -> tx = value } }
              launch { animate(startTy, 0f, 0f, spec) { value, _ -> ty = value } }
            }
          } else {
            animationJob[0] = animationScope.launch {
              val spec = spring<Float>(
                stiffness = Spring.StiffnessMediumLow,
                dampingRatio = Spring.DampingRatioNoBouncy,
              )
              animate(scale, 2.2f, 0f, spec) { value, _ -> scale = value }
              tx = 0f
              ty = 0f
            }
          }
        },
      )
    }
  } else {
    Modifier
  }

  val dividerModifier = if (splitEnabled) {
    Modifier.pointerInput(widthPx) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        val contentX = (down.position.x - widthPx / 2f - tx) / scale + widthPx / 2f
        val dividerX = latestSplitX.value * widthPx
        val hitHalf = SsDimens.SplitHandleSize.toPx() / 2f
        if (abs(contentX - dividerX) <= hitHalf) {
          down.consume()
          var lastRawX = down.position.x
          while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
              change.consume()
              break
            }
            val rawDx = change.position.x - lastRawX
            lastRawX = change.position.x
            if (rawDx != 0f) {
              viewModel.dragSplitCompareBy((rawDx / scale) / widthPx)
            }
            change.consume()
          }
        }
      }
    }
  } else {
    Modifier
  }

  // Active-tool canvas gestures: after a 10 dp slop the dominant axis locks for
  // the whole drag. Horizontal drag scrubs the active parameter on a 280 dp
  // density-scaled track from its captured start value (no initial jump);
  // vertical drag opens the floating parameter menu and tracks the finger
  // across 52 dp rows without lifting, committing and dismissing on release.
  // Tool overlays (selective points, lens-blur handles, crop) consume their
  // own touches first.
  val view = LocalView.current
  val activeToolGestureModifier = if (state.mode == EditorMode.ACTIVE_TOOL && !state.isEditingMask) {
    Modifier.pointerInput(density) {
      val slopPx = StageInteractions.TOUCH_SLOP_DP * density.density
      val rowHeightPx = with(density) { ParamMenuRowHeight.toPx() }
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        val startPos = down.position
        var lockedAxis = DragAxis.UNDECIDED
        var isScrubbing = false
        var scrubOriginX = startPos.x
        var startIndex = 0
        var lastIndex = 0
        var canceled = false
        var multiTouchLocked = false
        do {
          val event = awaitPointerEvent()
          // Strict 2-finger lock: cancel any 1-finger scrub/menu immediately and
          // stay locked until ALL fingers lift so pinches never cause stray jumps.
          if (event.changes.count { it.pressed } > 1) {
            if (!multiTouchLocked) {
              multiTouchLocked = true
              canceled = true
              if (isScrubbing) {
                viewModel.setScrubbing(false)
                viewModel.endActiveParamScrub()
                isScrubbing = false
              }
              if (lockedAxis == DragAxis.VERTICAL) {
                viewModel.closeParamMenu()
                lockedAxis = DragAxis.UNDECIDED
              }
            }
            continue
          }
          if (multiTouchLocked) continue
          val change = event.changes.firstOrNull { it.id == down.id } ?: break
          if (change.isConsumed) {
            canceled = true
            break
          }
          if (!change.pressed) {
            change.consume()
            break
          }
          val dx = change.position.x - startPos.x
          val dy = change.position.y - startPos.y

          if (lockedAxis == DragAxis.UNDECIDED) {
            when (StageInteractions.lockAxis(dx, dy, slopPx)) {
              DragAxis.HORIZONTAL -> {
                lockedAxis = DragAxis.HORIZONTAL
                isScrubbing = true
                // Anchor at the slop boundary so crossing the lock threshold
                // never produces a sudden value jump.
                scrubOriginX = startPos.x + dx.coerceIn(-slopPx, slopPx)
                viewModel.setScrubbing(true)
                viewModel.beginActiveParamScrub()
              }
              DragAxis.VERTICAL -> {
                val st = viewModel.uiState.value
                val draft = st.edit.activeTool
                val menuIndices = draft?.let { viewModel.paramMenuIndices(it.tool) }.orEmpty()
                if (menuIndices.isEmpty()) {
                  change.consume()
                  break
                }
                lockedAxis = DragAxis.VERTICAL
                val resolved = viewModel.resolvedActiveParamIndex(st, draft!!.tool)
                startIndex = menuIndices.indexOf(resolved).let { if (it < 0) 0 else it }
                lastIndex = startIndex
                viewModel.openParamMenu()
              }
              DragAxis.UNDECIDED -> Unit
            }
          }

          when (lockedAxis) {
            DragAxis.HORIZONTAL -> {
              val scrubDx = change.position.x - scrubOriginX
              if (scrubDx != 0f) {
                viewModel.scrubActiveParamBy(scrubDx, density.density)
              }
              change.consume()
            }
            DragAxis.VERTICAL -> {
              val st = viewModel.uiState.value
              val draft = st.edit.activeTool
              val menuIndices = draft?.let { viewModel.paramMenuIndices(it.tool) }.orEmpty()
              if (menuIndices.isNotEmpty()) {
                val nextPos = (startIndex + (dy / rowHeightPx).roundToInt()).coerceIn(0, menuIndices.lastIndex)
                if (nextPos != lastIndex) {
                  lastIndex = nextPos
                  viewModel.selectActiveParam(menuIndices[nextPos])
                  view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
              }
              change.consume()
            }
            DragAxis.UNDECIDED -> Unit
          }
        } while (event.changes.any { it.pressed })
        if (isScrubbing) {
          viewModel.setScrubbing(false)
          viewModel.endActiveParamScrub()
        }
        if (lockedAxis == DragAxis.VERTICAL && !canceled) {
          viewModel.closeParamMenu()
        }
      }
    }
  } else {
    Modifier
  }

  // Hold anywhere on the photo to show the original in IDLE mode ONLY (< 8 dp slop).
  // Active tools use the dedicated top-bar Compare button so drags never trigger compare.
  val holdAllowed = !state.isEditingMask && StageInteractions.allowCanvasHold(
    toolId = state.activeTool?.tool,
    eyedropperActive = state.eyedropperActive,
    splitEnabled = splitEnabled,
  )
  val holdCompareModifier = if (holdAllowed) {
    Modifier.pointerInput(density) {
      val slopPx = StageInteractions.HOLD_SLOP_DP * density.density
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        if (!StageInteractions.withinHoldSlop(
            down.position.x,
            down.position.y,
            held.position.x,
            held.position.y,
            slopPx,
          )
        ) {
          return@awaitEachGesture
        }
        viewModel.setCompareOriginal(true)
        try {
          while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            if (event.changes.count { it.pressed } > 1) break
            if (change.isConsumed) break
          }
        } finally {
          viewModel.setCompareOriginal(false)
        }
      }
    }
  } else {
    Modifier
  }

  Box(
    modifier = Modifier
      .size(width, height)
      .clip(RoundedCornerShape(0.dp))
      .background(SsTheme.bgCanvas)
      .then(dividerModifier)
      .then(transformModifier)
      .then(activeToolGestureModifier)
      .then(holdCompareModifier),
  ) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .graphicsLayer {
          scaleX = scale
          scaleY = scale
          translationX = tx
          translationY = ty
        },
    ) {
      if (imageBitmap != null) {
        Image(
          bitmap = imageBitmap,
          contentDescription = state.photo?.displayName ?: "Photo preview",
          contentScale = ContentScale.FillBounds,
          modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
              // Live zero-copy path (Step 2): while a live tool draft is
              // active, apply the active tool's shader (cached RuntimeShader)
              // to the stage content via a GPU RenderEffect. Uniforms are
              // re-bound from the draft params on every recomposition, so
              // scrubbing updates at 60 fps with no offscreen renders.
              // Outside the live mode (IDLE, compare, split, dimension-
              // changing / aux tools) the effect stays null and the
              // offscreen-rendered bitmap displays unchanged.
              val liveState = latestUiState.value
              val liveActive = LiveToolSupport.isLiveActive(liveState)
              val maskEd = liveState.maskEditor
              val liveDraft = liveState.edit.activeTool
              val liveLayer = when {
                maskEd != null -> liveState.layers.getOrNull(maskEd.layerIndex)?.copy(
                  mask = maskEd.effectiveMask,
                  enabled = true,
                )
                liveDraft != null -> EditLayer(
                  id = EditState.DRAFT_LAYER_ID,
                  tool = liveDraft.tool,
                  params = liveDraft.params,
                  enabled = true,
                )
                else -> null
              }
              if (liveActive && liveLayer != null && liveState.preview != null &&
                size.width > 0f && size.height > 0f) {
                val w = size.width.toInt()
                val h = size.height.toInt()
                // Read the changing params + blurPyramidVersion so the layer observes them.
                @Suppress("UNUSED_EXPRESSION")
                blurPyramidVersion
                liveHost.bind(liveLayer, w, h, forceMask = maskEd != null)
                // Fresh RenderEffect wrapper on every update forces RenderNode
                // invalidation (cached RuntimeShader holds the mutated uniforms).
                val effect = liveHost.effectFor(liveLayer.tool)
                renderEffect = effect?.asComposeRenderEffect()
              } else {
                renderEffect = null
              }
            },
        )
      } else {
        Box(
          modifier = Modifier.fillMaxSize().background(SsTheme.bgCanvas),
          contentAlignment = Alignment.Center,
        ) {
          if (state.previewError == null) {
            CircularProgressIndicator(
              modifier = Modifier.size(SsDimens.Space20),
              color = SsTheme.accent,
              strokeWidth = 2.dp,
            )
          }
        }
      }

      if (state.isComparingOriginal && originalBitmap != null) {
        Image(
          bitmap = originalBitmap,
          contentDescription = "Original photo",
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxSize().background(SsTheme.bgCanvas),
        )
      }

      val splitX = state.splitX
      if (splitX != null) {
        val splitAccent = SsTheme.accent
        Canvas(modifier = Modifier.fillMaxSize()) {
          val x = size.width * splitX.toFloat()
          drawLine(
            color = splitAccent,
            start = Offset(x, 0f),
            end = Offset(x, size.height),
            strokeWidth = SsDimens.SplitDividerWidth.toPx(),
          )
        }
        Box(
          modifier = Modifier
            .align(Alignment.CenterStart)
            .offset(x = width * splitX.toFloat() - SsDimens.SplitHandleSize / 2)
            .size(SsDimens.SplitHandleSize)
            .clip(CircleShape)
            .background(SsTheme.bg.copy(alpha = 0.72f))
            .border(1.5.dp, SsTheme.accent, CircleShape),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Outlined.DragHandle,
            contentDescription = null,
            tint = SsTheme.accent,
            modifier = Modifier.size(SsDimens.SplitHandleIcon),
          )
        }
      }

      // Layer Mask painting overlay or tool-specific stage overlays.
      val maskEditor = state.maskEditor
      if (maskEditor != null) {
        LayerMaskOverlay(
          editor = maskEditor,
          scale = scale,
          onTransformChange = { zoomChange, panChange ->
            val newScale = (scale * zoomChange).coerceIn(1f, 5f)
            scale = newScale
            if (newScale > 1.02f) {
              tx += panChange.x
              ty += panChange.y
            } else {
              tx = 0f
              ty = 0f
            }
          },
          onStrokeStart = viewModel::beginMaskStroke,
          onStrokeMove = viewModel::appendMaskStrokePoint,
          onStrokeEnd = viewModel::finishMaskStroke,
          onStrokeCancel = viewModel::cancelActiveMaskStroke,
          onMaskOffsetStart = viewModel::beginMaskOffsetDrag,
          onMaskOffsetDelta = viewModel::dragMaskOffsetBy,
          onMaskOffsetEnd = viewModel::finishMaskOffsetDrag,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        state.activeTool?.let { activeTool ->
          ActiveToolOverlay(
            tool = activeTool,
            state = state,
            viewModel = viewModel,
            canvasWidth = width,
            canvasHeight = height,
            density = LocalDensity.current,
          )
        }
      }

      if (state.eyedropperActive && state.activeTool?.tool == "whiteBalance") {
        Box(
          modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 14.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(SsTheme.hudBg.copy(alpha = 0.92f))
            .border(1.dp, SsTheme.accent, RoundedCornerShape(SsDimens.RadiusPill))
            .padding(horizontal = SsDimens.HudPaddingH, vertical = SsDimens.HudPaddingV),
        ) {
          Text(
            text = "Tap a neutral gray or white area",
            style = SsType.HudValue,
            color = SsTheme.textLabel,
          )
        }
      }
    }
  }
}

/**
 * Renders interactive stage overlays for the active tool.
 * Coordinates are in normalized image UV (0..1) mapped to canvas pixels.
 */
@Composable
private fun ActiveToolOverlay(
  tool: app.colorcrop.editor.engine.model.ActiveToolDraft,
  state: EditorUiState,
  viewModel: EditorViewModel,
  canvasWidth: Dp,
  canvasHeight: Dp,
  density: androidx.compose.ui.unit.Density,
) {
  val toolId = tool.tool
  val params = tool.params
  val widthPx = with(density) { canvasWidth.toPx() }
  val heightPx = with(density) { canvasHeight.toPx() }
  val densityD = density.density

  // Original preview source for the selective loupe (never the edited output).
  val sourceBitmap = remember(state.sourceVersion, state.scrubFrameVersion, state.photo?.source) {
    viewModel.previewSourceBitmap()
  }
  // Lens blur guides start visible and fade gently after finger release.
  val guideAlpha = remember(toolId) { mutableStateOf(1f) }
  val guideFadeJob = remember(toolId) { arrayOfNulls<Job>(1) }
  val guideScope = rememberCoroutineScope()
  val revealGuides: () -> Unit = remember(toolId) {
    {
      guideFadeJob[0]?.cancel()
      guideAlpha.value = 1f
    }
  }
  val fadeGuides: () -> Unit = remember(toolId) {
    {
      guideFadeJob[0]?.cancel()
      val start = guideAlpha.value
      guideFadeJob[0] = guideScope.launch {
        val anim = Animatable(start)
        anim.animateTo(0f, tween(durationMillis = 700)) {
          guideAlpha.value = value
        }
      }
    }
  }
  val lensMode = if (toolId == "lensBlur") params.str("mode", "radial") else ""
  LaunchedEffect(toolId, lensMode) {
    if (toolId == "lensBlur") {
      revealGuides()
    }
  }

  /** Map normalized UV (0..1) to canvas pixel offset. */
  fun uvToPx(u: Double, v: Double): Offset =
    Offset((u * widthPx).toFloat(), (v * heightPx).toFloat())

  val overlayPointerModifier = when (toolId) {
    "whiteBalance" -> Modifier.pointerInput("whiteBalancePick", widthPx, heightPx) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        val st = viewModel.uiState.value
        if (st.edit.activeTool?.tool != "whiteBalance" || !st.eyedropperActive) return@awaitEachGesture
        down.consume()
        val uv = StageInteractions.canvasToUv(
          down.position.x,
          down.position.y,
          widthPx,
          heightPx,
          0.0,
          1.0,
        )
        viewModel.pickWhiteBalanceAt(uv.x, uv.y)
        while (true) {
          val event = awaitPointerEvent()
          val change = event.changes.firstOrNull { it.id == down.id } ?: break
          change.consume()
          if (!change.pressed) break
        }
      }
    }
    "text" -> Modifier.pointerInput("text", widthPx, heightPx) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        val startDraft = viewModel.uiState.value.edit.activeTool
        if (startDraft?.tool != "text") return@awaitEachGesture
        down.consume()
        val startX = startDraft.params.num("x", 0.5).toFloat()
        val startY = startDraft.params.num("y", 0.5).toFloat()
        val downX = down.position.x
        val downY = down.position.y
        var multiTouchLocked = false
        var startDist = 1f
        var startAngle = 0.0
        var startScale = 100.0
        var startRot = 0.0
        while (true) {
          val event = awaitPointerEvent()
          val pressed = event.changes.filter { it.pressed }
          if (pressed.isEmpty()) break
          val draft = viewModel.uiState.value.edit.activeTool ?: break
          if (draft.tool != "text") break
          if (pressed.size >= 2) {
            val a = pressed[0].position
            val b = pressed[1].position
            val dist = max(1f, hypot(b.x - a.x, b.y - a.y))
            val angle = kotlin.math.atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble()) * 180.0 / Math.PI
            if (!multiTouchLocked) {
              multiTouchLocked = true
              startDist = dist
              startAngle = angle
              startScale = draft.params.num("scale", 100.0)
              startRot = draft.params.num("rotation", 0.0)
            } else {
              viewModel.transformText(
                scale = startScale * (dist / startDist),
                rotationDeg = startRot + (angle - startAngle),
              )
            }
            event.changes.forEach { if (it.pressed) it.consume() }
          } else if (!multiTouchLocked) {
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
              change.consume()
              break
            }
            val dx = if (widthPx > 0f) (change.position.x - downX) / widthPx else 0f
            val dy = if (heightPx > 0f) (change.position.y - downY) / heightPx else 0f
            viewModel.moveTextBy(dx, dy, startX, startY)
            change.consume()
          }
        }
      }
    }
    "overlay" -> Modifier.pointerInput("overlay", widthPx, heightPx) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        val startDraft = viewModel.uiState.value.edit.activeTool
        if (startDraft?.tool != "overlay" || startDraft.params.str("imagePath", "").isEmpty()) {
          return@awaitEachGesture
        }
        down.consume()
        val startTx = startDraft.params.num("tx", 0.0).toFloat()
        val startTy = startDraft.params.num("ty", 0.0).toFloat()
        val downX = down.position.x
        val downY = down.position.y
        var multiTouchLocked = false
        var startDist = 1f
        var startAngle = 0.0
        var startScale = 100.0
        var startRot = 0.0
        while (true) {
          val event = awaitPointerEvent()
          val pressed = event.changes.filter { it.pressed }
          if (pressed.isEmpty()) break
          val draft = viewModel.uiState.value.edit.activeTool ?: break
          if (draft.tool != "overlay") break
          if (pressed.size >= 2) {
            val a = pressed[0].position
            val b = pressed[1].position
            val dist = max(1f, hypot(b.x - a.x, b.y - a.y))
            val angle = kotlin.math.atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble()) * 180.0 / Math.PI
            if (!multiTouchLocked) {
              multiTouchLocked = true
              startDist = dist
              startAngle = angle
              startScale = draft.params.num("scale", 100.0)
              startRot = draft.params.num("rotation", 0.0)
            } else {
              viewModel.transformOverlay(
                scale = startScale * (dist / startDist),
                rotationDeg = startRot + (angle - startAngle),
              )
            }
            event.changes.forEach { if (it.pressed) it.consume() }
          } else if (!multiTouchLocked) {
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
              change.consume()
              break
            }
            val dx = if (widthPx > 0f) (change.position.x - downX) / widthPx else 0f
            val dy = if (heightPx > 0f) (change.position.y - downY) / heightPx else 0f
            viewModel.moveOverlay(dx, dy, startTx, startTy)
            change.consume()
          }
        }
      }
    }
    "doubleExposure" -> Modifier.pointerInput("doubleExposure", widthPx, heightPx) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        val draft = viewModel.uiState.value.edit.activeTool
        if (draft?.tool != "doubleExposure" || draft.params.str("secondImageDataUrl", "").isEmpty()) {
          return@awaitEachGesture
        }
        down.consume()
        val startX = draft.params.num("tx", 0.0).toFloat()
        val startY = draft.params.num("ty", 0.0).toFloat()
        val downX = down.position.x
        val downY = down.position.y
        while (true) {
          val event = awaitPointerEvent()
          val change = event.changes.firstOrNull { it.id == down.id } ?: break
          if (!change.pressed) {
            change.consume()
            break
          }
          val dx = if (widthPx > 0f) (change.position.x - downX) / widthPx else 0f
          val dy = if (heightPx > 0f) (change.position.y - downY) / heightPx else 0f
          viewModel.moveDoubleExposureSecond(dx, dy, startX, startY)
          change.consume()
        }
      }
    }
    "perspective" -> Modifier.pointerInput("perspective", widthPx, heightPx, densityD) {
      val hitPx = 28f * densityD
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        val draft = viewModel.uiState.value.edit.activeTool
        if (draft?.tool != "perspective" || draft.params.str("mode", "tilt") != "free") {
          return@awaitEachGesture
        }
        val corners = Homography.paramsFrom(draft.params).corners
        var bestIndex = -1
        var bestDist = Float.MAX_VALUE
        corners.forEachIndexed { i, c ->
          val d = hypot(down.position.x - c.x.toFloat() * widthPx, down.position.y - c.y.toFloat() * heightPx)
          if (d < bestDist) {
            bestDist = d
            bestIndex = i
          }
        }
        if (bestIndex < 0 || bestDist > hitPx) return@awaitEachGesture
        down.consume()
        while (true) {
          val event = awaitPointerEvent()
          val change = event.changes.firstOrNull { it.id == down.id } ?: break
          if (!change.pressed) {
            change.consume()
            break
          }
          val uv = StageInteractions.canvasToUv(
            change.position.x,
            change.position.y,
            widthPx,
            heightPx,
            0.02,
            0.98,
          )
          viewModel.movePerspectiveCorner(bestIndex, uv.x, uv.y)
          change.consume()
        }
      }
    }
    "lensBlur" -> Modifier.pointerInput("lensBlur", widthPx, heightPx, densityD) {
      val hitPx = 28f * densityD
      fun geometryFor(draft: ActiveToolDraft): LensGuideGeometry {
        val p = draft.params
        return LensBlurGuides.geometry(
          centerX = p.num("centerX", 0.5),
          centerY = p.num("centerY", 0.5),
          rawRadius = p.num("radius", 28.0),
          transitionRaw = p.num("transition", 40.0),
          angleDeg = p.num("angle", 0.0),
          linear = p.str("mode", "radial") == "linear",
          widthPx = widthPx,
          heightPx = heightPx,
        )
      }
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        val initialDraft = viewModel.uiState.value.edit.activeTool
        if (initialDraft?.tool != "lensBlur") return@awaitEachGesture
        val g0 = geometryFor(initialDraft)
        val p0 = down.position
        // 1 = center dot (move focus), 2 = handle dot (resize + rotate linear),
        // 3 = boundary ring/line (resize radius only, never snap linear angle).
        val dragMode = when {
          StageInteractions.hitFocusCenter(p0.x, p0.y, g0, hitPx) -> 1
          StageInteractions.hitFocusRingHandle(p0.x, p0.y, g0, hitPx) -> 2
          StageInteractions.hitFocusRadius(p0.x, p0.y, g0, hitPx) -> 3
          else -> 0
        }
        if (dragMode != 0) {
          down.consume()
          revealGuides()
        }
        var handled = dragMode != 0
        var pinching = false
        var pinchStartRaw = 0.0
        var pinchStartDist = 1f
        var pinchStartAngleRaw = 0.0
        var pinchStartAngle = 0.0
        while (true) {
          val event = awaitPointerEvent()
          val pressed = event.changes.filter { it.pressed }
          if (pressed.isEmpty()) break
          val draft = viewModel.uiState.value.edit.activeTool
          if (draft == null || draft.tool != "lensBlur") break
          if (pressed.size >= 2) {
            if (!pinching) {
              val p = draft.params
              val rawRadius = p.num("radius", 28.0)
              pinchStartRaw = if (rawRadius > 1.0) rawRadius else rawRadius * 100.0
              pinchStartAngleRaw = p.num("angle", 0.0)
              val a = pressed[0].position
              val b = pressed[1].position
              pinchStartDist = max(1f, hypot(b.x - a.x, b.y - a.y))
              pinchStartAngle =
                kotlin.math.atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble()) * 180.0 / Math.PI
              pinching = true
              handled = true
              revealGuides()
            }
            val a = pressed[0].position
            val b = pressed[1].position
            val dist = max(1f, hypot(b.x - a.x, b.y - a.y))
            val angleNow =
              kotlin.math.atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble()) * 180.0 / Math.PI
            val linear = draft.params.str("mode", "radial") == "linear"
            // Screen +Y grows downward while shader tangent is (cos a, -sin a),
            // so negate screen atan2 delta to track two-finger rotation 1:1.
            viewModel.pinchLensBlur(
              startRadiusRaw = pinchStartRaw,
              startDistPx = pinchStartDist,
              distPx = dist,
              linear = linear,
              startAngleDeg = pinchStartAngleRaw,
              angleDeltaDeg = -(angleNow - pinchStartAngle).toFloat(),
            )
            event.changes.forEach { if (it.pressed) it.consume() }
          } else if (!pinching && handled) {
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
              change.consume()
              break
            }
            val geom = geometryFor(draft)
            when (dragMode) {
              1 -> {
                val uv = StageInteractions.canvasToUv(
                  change.position.x,
                  change.position.y,
                  widthPx,
                  heightPx,
                  0.05,
                  0.95,
                )
                viewModel.moveFocusRingTo(uv.x.toFloat(), uv.y.toFloat())
              }
              2 -> {
                val raw = StageInteractions.lensRadiusRawFromTouch(
                  change.position.x,
                  change.position.y,
                  geom,
                ).coerceIn(StageInteractions.LENS_RADIUS_MIN, StageInteractions.LENS_RADIUS_MAX)
                if (draft.params.str("mode", "radial") == "linear") {
                  viewModel.setLensBlurAngle(
                    StageInteractions.lensAngleDegFromTouch(change.position.x, change.position.y, geom),
                  )
                }
                viewModel.setLensBlurRadius(raw)
              }
              else -> {
                val h = if (geom.heightPx > 0f) geom.heightPx.toDouble() else 1.0
                val raw = if (geom.linear) {
                  (StageInteractions.distanceFromCenterToBoundary(change.position.x, change.position.y, geom) / h) * 100.0
                } else {
                  StageInteractions.lensRadiusRawFromTouch(change.position.x, change.position.y, geom)
                }.coerceIn(StageInteractions.LENS_RADIUS_MIN, StageInteractions.LENS_RADIUS_MAX)
                viewModel.setLensBlurRadius(raw)
              }
            }
            change.consume()
          }
        }
        if (handled) fadeGuides()
      }
    }
    "vignette" -> Modifier.pointerInput("vignette", widthPx, heightPx, densityD) {
      val hitPx = 22f * densityD
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        val draft = viewModel.uiState.value.edit.activeTool
        if (draft?.tool != "vignette") return@awaitEachGesture
        val cx = draft.params.num("centerX", 0.5).toFloat() * widthPx
        val cy = draft.params.num("centerY", 0.5).toFloat() * heightPx
        if (hypot(down.position.x - cx, down.position.y - cy) > hitPx) {
          return@awaitEachGesture
        }
        down.consume()
        while (true) {
          val event = awaitPointerEvent()
          val change = event.changes.firstOrNull { it.id == down.id } ?: break
          if (!change.pressed) {
            change.consume()
            break
          }
          val uv = StageInteractions.canvasToUv(
            change.position.x,
            change.position.y,
            widthPx,
            heightPx,
            0.05,
            0.95,
          )
          viewModel.moveFocusRingTo(uv.x.toFloat(), uv.y.toFloat())
          change.consume()
        }
      }
    }
    else -> Modifier
  }

  if (toolId == "selective") {
    SelectiveOverlay(
      params = params,
      activeParamKey = viewModel.catalog.tool("selective")?.params
        ?.getOrNull(viewModel.resolvedActiveParamIndex(state, "selective"))?.id ?: "brightness",
      showMask = state.showSelectiveMask || params.bool("showMask"),
      showPoints = state.showSelectivePoints,
      loupePosition = state.loupePosition,
      sourceBitmap = sourceBitmap,
      widthPx = widthPx,
      heightPx = heightPx,
      density = densityD,
      viewModel = viewModel,
      modifier = Modifier.fillMaxSize(),
    )
    return
  }

  if (toolId == "crop") {
    val cropInput = viewModel.cropInputSize(state)
    val activeParamId = viewModel.catalog.tool("crop")?.params
      ?.getOrNull(viewModel.resolvedActiveParamIndex(state, "crop"))?.id
    CropOverlay(
      params = params,
      inputWidth = cropInput?.width ?: state.photo?.sourceWidth ?: 1,
      inputHeight = cropInput?.height ?: state.photo?.sourceHeight ?: 1,
      widthPx = widthPx,
      heightPx = heightPx,
      density = densityD,
      onRectChange = { rect -> viewModel.updateCropRect(rect) },
      modifier = Modifier.fillMaxSize(),
      straightenDeg = params.num("straighten", 0.0),
      straightenActive = state.isScrubbing && activeParamId == "straighten",
    )
    return
  }

  val ssAccent = SsTheme.accent
  val ssBg = SsTheme.bg
  val ssDanger = SsTheme.danger
  val ssSelectPoint = SsTheme.selectPoint
  val ssBorderSoft = SsTheme.borderSoft
  // Hoist draw objects & parsed overlay lists outside Canvas draw blocks.
  val lensDash = remember(densityD) {
    PathEffect.dashPathEffect(floatArrayOf(10f * densityD, 8f * densityD), 0f)
  }
  val lensInnerStroke = remember(densityD) { Stroke(width = 2f * densityD) }
  val lensOuterStroke = remember(densityD, lensDash) { Stroke(width = 1.5f * densityD, pathEffect = lensDash) }
  val parsedStrokes = remember(toolId, params) {
    if (toolId == "brush" || toolId == "healing") {
      val rawStrokes = params["strokes"] as? List<*> ?: emptyList<Any?>()
      rawStrokes.mapNotNull { item ->
        when (item) {
          is BrushStroke -> item
          is Map<*, *> -> BrushStroke.fromJson(item)
          else -> null
        }
      }
    } else {
      emptyList()
    }
  }
  val parsedCurvePoints = remember(toolId, state.curvesChannel, params) {
    if (toolId == "curves") {
      val key = when (state.curvesChannel) {
        "r" -> "rPoints"
        "g" -> "gPoints"
        "b" -> "bPoints"
        else -> "rgbPoints"
      }
      CurvePresets.parseCurvePoints(params[key]) ?: emptyList()
    } else {
      emptyList()
    }
  }
  Canvas(modifier = Modifier.fillMaxSize().then(overlayPointerModifier)) {
    when (toolId) {
      "lensBlur" -> {
        val guideA = guideAlpha.value.coerceIn(0f, 1f)
        val centerA = (0.55f + 0.45f * guideA).coerceIn(0f, 1f)
        val linear = params.str("mode", "radial") == "linear"
        val geom = LensBlurGuides.geometry(
          centerX = params.num("centerX", 0.5),
          centerY = params.num("centerY", 0.5),
          rawRadius = params.num("radius", 28.0),
          transitionRaw = params.num("transition", 40.0),
          angleDeg = params.num("angle", 0.0),
          linear = linear,
          widthPx = widthPx,
          heightPx = heightPx,
        )
        val center = Offset(geom.centerPxX, geom.centerPxY)
        if (guideA > 0.01f) {
          if (linear) {
            LensBlurGuides.linearLines(geom).forEach { line ->
              drawLine(
                color = if (line.dashed) {
                  ssAccent.copy(alpha = 0.85f * guideA)
                } else {
                  Color.White.copy(alpha = 0.9f * guideA)
                },
                start = Offset(line.startX, line.startY),
                end = Offset(line.endX, line.endY),
                strokeWidth = (if (line.dashed) 1.5f else 2f) * densityD,
                pathEffect = if (line.dashed) lensDash else null,
              )
            }
          } else {
            drawCircle(
              color = Color.White.copy(alpha = 0.9f * guideA),
              center = center,
              radius = geom.innerRadiusPx,
              style = lensInnerStroke,
            )
            drawCircle(
              color = ssAccent.copy(alpha = 0.85f * guideA),
              center = center,
              radius = geom.outerRadiusPx,
              style = lensOuterStroke,
            )
          }
          // Ring resize / linear angle handle on the +normal boundary.
          val (hx, hy) = StageInteractions.lensHandlePx(geom)
          val handle = Offset(hx, hy)
          drawCircle(color = ssBg.copy(alpha = 0.55f * guideA), center = handle, radius = 9f * densityD)
          drawCircle(color = Color.White.copy(alpha = 0.95f * guideA), center = handle, radius = 8f * densityD)
          drawCircle(color = ssAccent.copy(alpha = guideA), center = handle, radius = 4.5f * densityD)
        }
        // Center drag handle stays subtly visible so focus anchor is always clear.
        drawCircle(color = ssBg.copy(alpha = 0.55f * centerA), center = center, radius = 9f * densityD)
        drawCircle(
          color = Color.White.copy(alpha = 0.95f * centerA),
          center = center,
          radius = 8f * densityD,
          style = lensInnerStroke,
        )
        drawCircle(color = ssAccent.copy(alpha = centerA), center = center, radius = 4.5f * densityD)
      }
      "perspective" -> {
        if (params.str("mode", "tilt") == "free") {
          val corners = Homography.paramsFrom(params).corners.map { uvToPx(it.x, it.y) }
          if (corners.size == 4) {
            for (i in 0 until 4) {
              drawLine(
                color = ssAccent,
                start = corners[i],
                end = corners[(i + 1) % 4],
                strokeWidth = 1.5f * densityD,
              )
            }
            corners.forEach { pt ->
              drawCircle(color = ssBg.copy(alpha = 0.55f), center = pt, radius = 10f * densityD)
              drawCircle(color = Color.White, center = pt, radius = 8f * densityD)
              drawCircle(color = ssAccent, center = pt, radius = 4.5f * densityD)
            }
          }
        }
      }
      "vignette" -> {
        val cx = params.num("centerX", 0.5).toFloat()
        val cy = params.num("centerY", 0.5).toFloat()
        val feather = (params.num("feather", 60.0) / 100.0).coerceIn(0.0, 1.0).toFloat()
        // Match the shader: the vignette transition runs from edgeStart to edgeStart+edgeWidth
        // on dist = |d * aspectVec| * 1.4142. Draw the ring at the mid-point of that transition.
        val edgeStart = 0.28f + (0.55f - 0.28f) * (1f - feather * 0.5f)
        val edgeWidth = 0.12f + (0.85f - 0.12f) * feather
        val radius = ((edgeStart + edgeWidth * 0.5f) / 1.4142f).coerceIn(0.08f, 0.7f)
        val center = uvToPx(cx.toDouble(), cy.toDouble())
        val rPx = radius * min(widthPx, heightPx)
        drawCircle(color = ssAccent.copy(alpha = 0.16f), center = center, radius = rPx)
        drawCircle(color = ssAccent, center = center, radius = rPx, style = Stroke(width = 2f * densityD))
        drawCircle(color = ssBg.copy(alpha = 0.6f), center = center, radius = 9f * densityD)
        drawCircle(color = ssAccent, center = center, radius = 4.5f * densityD)
      }
      "brush", "healing" -> {
        parsedStrokes.forEach { stroke: BrushStroke ->
          if (stroke.points.size >= 2) {
            for (i in 1 until stroke.points.size) {
              val prevPos = uvToPx(stroke.points[i - 1].x, stroke.points[i - 1].y)
              val currPos = uvToPx(stroke.points[i].x, stroke.points[i].y)
              drawLine(
                color = if (stroke.eraser) ssDanger else ssSelectPoint,
                start = prevPos,
                end = currPos,
                strokeWidth = (stroke.size * 100).toFloat().coerceIn(2f, 40f),
              )
            }
          }
        }
      }
      "text" -> {
        val x = params.num("x", 0.5).toFloat()
        val y = params.num("y", 0.5).toFloat()
        val pos = uvToPx(x.toDouble(), y.toDouble())
        drawCircle(
          color = ssBg.copy(alpha = 0.55f),
          center = pos,
          radius = 9f * densityD,
        )
        drawCircle(
          color = ssAccent,
          center = pos,
          radius = 4.5f * densityD,
        )
      }
      "overlay" -> {
        if (params.str("imagePath", "").isNotEmpty()) {
          val tx = params.num("tx", 0.0)
          val ty = params.num("ty", 0.0)
          val pos = uvToPx(0.5 + tx, 0.5 + ty)
          drawCircle(
            color = ssBg.copy(alpha = 0.55f),
            center = pos,
            radius = 9f * densityD,
          )
          drawCircle(
            color = Color.White.copy(alpha = 0.9f),
            center = pos,
            radius = 7f * densityD,
            style = lensInnerStroke,
          )
          drawCircle(
            color = ssAccent,
            center = pos,
            radius = 3.5f * densityD,
          )
        }
      }
      "curves" -> {
        val points = parsedCurvePoints
        if (points.size >= 2) {
          val graphWidth = widthPx * 0.6f
          val graphHeight = heightPx * 0.3f
          val graphX = (widthPx - graphWidth) / 2f
          val graphY = heightPx * 0.1f
          drawLine(
            color = ssBorderSoft,
            start = Offset(graphX, graphY),
            end = Offset(graphX + graphWidth, graphY),
            strokeWidth = 1f,
          )
          drawLine(
            color = ssBorderSoft,
            start = Offset(graphX + graphWidth, graphY),
            end = Offset(graphX + graphWidth, graphY + graphHeight),
            strokeWidth = 1f,
          )
          drawLine(
            color = ssBorderSoft,
            start = Offset(graphX + graphWidth, graphY + graphHeight),
            end = Offset(graphX, graphY + graphHeight),
            strokeWidth = 1f,
          )
          drawLine(
            color = ssBorderSoft,
            start = Offset(graphX, graphY + graphHeight),
            end = Offset(graphX, graphY),
            strokeWidth = 1f,
          )
          // Draw curve as line segments between points
          points.forEachIndexed { i: Int, p: CurvePoint ->
            val px = graphX + (p.x.toFloat() * graphWidth)
            val py = graphY + graphHeight - (p.y.toFloat() * graphHeight)
            if (i > 0) {
              val prev = points[i - 1]
              val p1x = graphX + (prev.x.toFloat() * graphWidth)
              val p1y = graphY + graphHeight - (prev.y.toFloat() * graphHeight)
              drawLine(
                color = ssAccent,
                start = Offset(p1x, p1y),
                end = Offset(px, py),
                strokeWidth = 2f,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun LoadingHud(modifier: Modifier = Modifier) {
  Row(
    modifier = modifier
      .clip(RoundedCornerShape(SsDimens.RadiusPill))
      .background(SsTheme.hudBg)
      .border(1.dp, app.colorcrop.editor.ui.theme.SsTheme.borderHud, RoundedCornerShape(SsDimens.RadiusPill))
      .padding(horizontal = SsDimens.HudPaddingH, vertical = SsDimens.HudPaddingV),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(SsDimens.HudGap),
  ) {
    CircularProgressIndicator(
      modifier = Modifier.size(SsDimens.HudProgressSize),
      color = SsTheme.accent,
      strokeWidth = SsDimens.HudProgressStroke,
    )
    Text(text = "Preparing photo...", style = SsType.HudLabel, color = SsTheme.textLabel)
  }
}

@Composable
private fun NoticeHud(
  message: String,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier = modifier
      .clip(RoundedCornerShape(SsDimens.RadiusPill))
      .background(SsTheme.hudBg)
      .border(1.dp, SsTheme.borderActive, RoundedCornerShape(SsDimens.RadiusPill))
      .clickable(onClick = onDismiss)
      .padding(horizontal = SsDimens.HudPaddingH, vertical = SsDimens.HudPaddingV),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = message,
      style = SsType.HudLabel,
      color = SsTheme.textLabel,
      maxLines = 2,
      textAlign = TextAlign.Center,
    )
  }
}

@Composable
private fun ErrorHud(
  message: String,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier = modifier
      .clip(RoundedCornerShape(SsDimens.RadiusPill))
      .background(SsTheme.hudBg)
      .border(1.dp, app.colorcrop.editor.ui.theme.SsTheme.borderHud, RoundedCornerShape(SsDimens.RadiusPill))
      .clickable(onClick = onDismiss)
      .padding(horizontal = SsDimens.HudPaddingH, vertical = SsDimens.HudPaddingV),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = message,
      style = SsType.HudLabel,
      color = SsTheme.danger,
      maxLines = 2,
      textAlign = TextAlign.Center,
    )
  }
}

