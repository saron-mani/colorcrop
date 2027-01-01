package app.colorcrop.editor.ui.video

import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.bool
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.video.ColorCropVideoGlEffect
import app.colorcrop.editor.engine.video.VideoFrameSnapshot
import app.colorcrop.editor.ui.EditorUiState
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.StageInteractions
import app.colorcrop.editor.ui.overlays.SelectiveOverlay
import app.colorcrop.editor.ui.theme.SsTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Live video stage: Media3 `ExoPlayer` with the shared [ColorCropVideoGlEffect]
 * (same effect as the hardware exporter), exact paused seeking, hold-to-compare
 * original and Selective / Vignette overlays over the fitted video rect.
 *
 * The player is released on `ON_STOP` and on dispose, so leaving the app or
 * closing the video leaves no live decoder/GL pipeline behind.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoStage(
  state: EditorUiState,
  viewModel: EditorViewModel,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val videoState = state.video ?: return
  val info = videoState.video ?: return
  val snapshotProvider: () -> VideoFrameSnapshot = remember(viewModel) {
    { viewModel.videoSnapshots.get() }
  }

  val lifecycleOwner = LocalLifecycleOwner.current
  var playerActive by remember {
    mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
  }
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_START -> playerActive = true
        Lifecycle.Event.ON_STOP -> {
          playerActive = false
          viewModel.pauseVideoPlayback()
        }
        else -> {}
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  val player = remember(playerActive) {
    if (!playerActive) {
      null
    } else {
      ExoPlayer.Builder(context).build().apply {
        setSeekParameters(SeekParameters.EXACT)
        setVideoEffects(listOf(ColorCropVideoGlEffect(snapshotProvider)))
      }
    }
  }
  DisposableEffect(player) {
    onDispose { player?.release() }
  }
  LaunchedEffect(player, info.uri) {
    if (player == null) return@LaunchedEffect
    player.setMediaItem(MediaItem.fromUri(info.uri))
    val startMs = viewModel.uiState.value.video?.playheadMs ?: 0L
    if (startMs > 0L) player.seekTo(startMs)
    player.prepare()
    player.playWhenReady = false
  }

  val isPlaying = videoState.isPlaying
  LaunchedEffect(player, isPlaying, info.uri) {
    if (player == null) return@LaunchedEffect
    if (isPlaying) {
      player.playWhenReady = true
      while (isActive) {
        val currentVideo = viewModel.uiState.value.video ?: break
        val end = currentVideo.effectiveTrimEndMs
        val pos = player.currentPosition
        if (end > 0L && end < Long.MAX_VALUE && pos >= end) {
          player.playWhenReady = false
          player.pause()
          viewModel.setVideoPlayhead(end.coerceIn(0L, info.durationMs.coerceAtLeast(0L)))
          viewModel.pauseVideoPlayback()
          break
        }
        if (player.playbackState == Player.STATE_ENDED) {
          player.playWhenReady = false
          player.pause()
          viewModel.pauseVideoPlayback()
          break
        }
        if (pos >= 0L) viewModel.setVideoPlayhead(pos)
        delay(33L)
      }
    } else {
      player.playWhenReady = false
    }
  }
  LaunchedEffect(player, videoState.playheadMs, isPlaying) {
    if (player != null && !isPlaying) {
      val target = viewModel.uiState.value.video?.playheadMs ?: videoState.playheadMs
      if (abs(player.currentPosition - target) > 16L) {
        player.seekTo(target.coerceAtLeast(0L))
      }
    }
  }
  // Paused edits/compare must repaint the current frame with the latest
  // snapshot. ExoPlayer drops same-position seekTo calls, and Media3 exposes
  // no VideoFrameProcessor.redraw(), so nudge the exact-seek position by 1 ms
  // (alternating between target and target±1) to push the paused frame through
  // the GL effects pipeline again. Conflating + 48 ms spacing throttles drags.
  val snapshotVersion by rememberUpdatedState(state.videoSnapshotVersion)
  LaunchedEffect(player, isPlaying) {
    if (player == null || isPlaying) return@LaunchedEffect
    var lastVersion = snapshotVersion
    snapshotFlow { snapshotVersion }
      .conflate()
      .collect { version ->
        if (version == lastVersion) return@collect
        lastVersion = version
        delay(48L)
        val current = viewModel.uiState.value.video ?: return@collect
        if (!current.isPlaying && player.playbackState != Player.STATE_IDLE) {
          runCatching {
            val duration = current.video?.durationMs?.coerceAtLeast(0L) ?: 0L
            val target = current.playheadMs.coerceIn(0L, duration)
            val cur = player.currentPosition
            val nudge = when {
              duration <= 0L -> return@runCatching
              cur == target && target < duration -> target + 1L
              cur == target -> (target - 1L).coerceAtLeast(0L)
              else -> target
            }
            if (nudge != cur) player.seekTo(nudge)
          }
        }
      }
  }

  val vw = if (info.rotationDegrees == 90 || info.rotationDegrees == 270) {
    info.height
  } else {
    info.width
  }
  val vh = if (info.rotationDegrees == 90 || info.rotationDegrees == 270) {
    info.width
  } else {
    info.height
  }
  val aspect = if (vw > 0 && vh > 0) vw.toFloat() / vh.toFloat() else 16f / 9f
  val density = LocalDensity.current

  BoxWithConstraints(modifier = modifier.background(SsTheme.bgCanvas), contentAlignment = Alignment.Center) {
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
    val widthPx = with(density) { fitWidth.toPx() }
    val heightPx = with(density) { fitHeight.toPx() }
    val densityD = density.density

    Box(
      modifier = Modifier
        .size(fitWidth, fitHeight)
        .background(SsTheme.bgCanvas)
        .pointerInput(densityD) {
          val slopPx = StageInteractions.TOUCH_SLOP_DP * densityD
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
        },
    ) {
      if (player != null) {
        androidx.compose.ui.viewinterop.AndroidView(
          modifier = Modifier.fillMaxSize(),
          factory = { ctx ->
            android.view.SurfaceView(ctx).apply {
              holder.setFixedSize(vw.coerceAtLeast(2), vh.coerceAtLeast(2))
            }
          },
          update = { surfaceView ->
            player.setVideoSurfaceView(surfaceView)
          },
        )
      }
      if (state.loadingPhoto && state.preview == null) {
        CircularProgressIndicator(
          modifier = Modifier.align(Alignment.Center).size(28.dp),
          color = SsTheme.accent,
          strokeWidth = 2.dp,
        )
      }

      val activeTool = state.activeTool
      if (activeTool != null && activeTool.tool == "selective") {
        SelectiveOverlay(
          params = activeTool.params,
          activeParamKey = viewModel.catalog.tool("selective")?.params
            ?.getOrNull(state.activeParamIndex.coerceAtLeast(0))?.id ?: "brightness",
          showMask = state.showSelectiveMask || activeTool.params.bool("showMask"),
          showPoints = state.showSelectivePoints,
          loupePosition = state.loupePosition,
          sourceBitmap = null,
          widthPx = widthPx,
          heightPx = heightPx,
          density = densityD,
          viewModel = viewModel,
          modifier = Modifier.fillMaxSize(),
        )
      } else if (activeTool != null && activeTool.tool == "vignette") {
        VignetteVideoOverlay(
          params = activeTool.params,
          widthPx = widthPx,
          heightPx = heightPx,
          densityD = densityD,
          viewModel = viewModel,
        )
      }
    }
  }
}

/** Focus-ring overlay for Vignette over the fitted video rect (matches shader falloff). */
@Composable
private fun VignetteVideoOverlay(
  params: JsonMap,
  widthPx: Float,
  heightPx: Float,
  densityD: Float,
  viewModel: EditorViewModel,
) {
  val accent = SsTheme.accent
  val bg = SsTheme.bg
  val cx = params.num("centerX", 0.5).toFloat()
  val cy = params.num("centerY", 0.5).toFloat()
  val feather = (params.num("feather", 60.0) / 100.0).coerceIn(0.0, 1.0).toFloat()
  val edgeStart = 0.28f + (0.55f - 0.28f) * (1f - feather * 0.5f)
  val edgeWidth = 0.12f + (0.85f - 0.12f) * feather
  val radius = ((edgeStart + edgeWidth * 0.5f) / 1.4142f).coerceIn(0.08f, 0.7f)

  Canvas(
    modifier = Modifier
      .fillMaxSize()
      .pointerInput(widthPx, heightPx, densityD) {
        if (widthPx <= 0f || heightPx <= 0f) return@pointerInput
        val hitPx = 26f * densityD
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          if (down.isConsumed) return@awaitEachGesture
          val draft = viewModel.uiState.value.edit.activeTool
          if (draft?.tool != "vignette") return@awaitEachGesture
          val pcx = params.num("centerX", 0.5).toFloat() * widthPx
          val pcy = params.num("centerY", 0.5).toFloat() * heightPx
          if (hypot(down.position.x - pcx, down.position.y - pcy) > hitPx) return@awaitEachGesture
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
      },
  ) {
    val center = Offset(cx * size.width, cy * size.height)
    val rPx = radius * min(size.width, size.height)
    drawCircle(color = accent.copy(alpha = 0.16f), center = center, radius = rPx)
    drawCircle(color = accent, center = center, radius = rPx, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f * densityD))
    drawCircle(color = bg.copy(alpha = 0.6f), center = center, radius = 9f * densityD)
    drawCircle(color = accent, center = center, radius = 4.5f * densityD)
  }
}
