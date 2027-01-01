package app.colorcrop.editor.ui.video

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import app.colorcrop.editor.ui.StageInteractions
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.engine.video.KeyframeEvaluator
import app.colorcrop.editor.engine.video.MaskKeyframeEvaluator
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.ui.EditorUiState
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.theme.SsTheme
import kotlin.math.roundToLong

/** Keyframe markers and playhead accent. */
private val KeyframeGold = Color(0xFFF5B800)

/**
 * Contextual keyframe timeline bar docked right above
 * [app.colorcrop.editor.ui.components.ActiveToolDock] ONLY when editing
 * Selective or Vignette in video mode.
 */
@Composable
fun KeyframeTimelineBar(
  state: EditorUiState,
  viewModel: EditorViewModel,
  modifier: Modifier = Modifier,
) {
  if (state.videoSession == null) return
  val duration = state.activeVideoDurationMs.coerceAtLeast(1L)
  val playhead = state.videoPlayheadMs.coerceIn(0L, duration)
  val isPlaying = state.videoIsPlaying
  val autoKeyframe = state.videoAutoKeyframeEnabled
  val tracks = state.activeVideoKeyframes
  val accent = SsTheme.accent
  val bg = SsTheme.panel
  val surface = SsTheme.surfaceCard

  val maskMode = state.showMaskKeyframeTimeline
  val maskEditor = state.maskEditor
  val maskKeyframes = state.videoSession.maskKeyframes
  val activeLayerId = if (maskMode) maskEditor?.layerId else viewModel.activeVideoKeyframeLayerId(state)
  val hasKeyframeAtHead = remember(maskMode, maskKeyframes, tracks, activeLayerId, playhead) {
    if (activeLayerId == null) {
      false
    } else if (maskMode) {
      MaskKeyframeEvaluator.hasKeyframeAt(maskKeyframes, activeLayerId, playhead)
    } else {
      KeyframeEvaluator.hasKeyframeAt(tracks, activeLayerId, playhead)
    }
  }
  val prevTarget = remember(maskMode, maskKeyframes, tracks, activeLayerId, playhead) {
    if (activeLayerId == null) {
      null
    } else if (maskMode) {
      MaskKeyframeEvaluator.prevKeyframeMs(maskKeyframes, activeLayerId, playhead)
    } else {
      KeyframeEvaluator.prevKeyframeMs(tracks, playhead, activeLayerId)
    }
  }
  val nextTarget = remember(maskMode, maskKeyframes, tracks, activeLayerId, playhead) {
    if (activeLayerId == null) {
      null
    } else if (maskMode) {
      MaskKeyframeEvaluator.nextKeyframeMs(maskKeyframes, activeLayerId, playhead)
    } else {
      KeyframeEvaluator.nextKeyframeMs(tracks, playhead, activeLayerId)
    }
  }
  val markers = remember(maskMode, maskKeyframes, tracks, activeLayerId) {
    if (maskMode && activeLayerId != null) {
      MaskKeyframeEvaluator.timestampsForLayer(maskKeyframes, activeLayerId)
    } else {
      val out = LinkedHashSet<Long>()
      for (track in tracks) {
        if (activeLayerId != null && track.layerId != activeLayerId) continue
        for (k in track.keyframes) out.add(k.timeMs)
      }
      out.sorted()
    }
  }
  val diamondPath = remember { Path() }
  val view = LocalView.current
  var lastSnappedKeyframe by remember(activeLayerId) { mutableStateOf(false) }

  Column(
    modifier = modifier
      .fillMaxWidth()
      .background(bg)
      .padding(top = 4.dp, bottom = 10.dp),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      IconButtonBox(
        icon = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
        contentDescription = if (isPlaying) "Pause" else "Play",
        onClick = viewModel::toggleVideoPlayback,
      )
      Text(
        text = "${VideoModeSupport.formatVideoTimecode(playhead)} / ${VideoModeSupport.formatVideoTimecode(duration)}",
        color = SsTheme.textPrimary,
        modifier = Modifier.weight(1f),
        style = TextStyle(
          fontSize = 11.sp,
          fontFamily = FontFamily.Monospace,
          fontFeatureSettings = "tnum",
        ),
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
      )
      Box(
        modifier = Modifier
          .heightIn(min = 48.dp)
          .clip(RoundedCornerShape(14.dp))
          .clickable(role = Role.Button) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            viewModel.setVideoAutoKeyframe(!autoKeyframe)
          }
          .padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center,
      ) {
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (autoKeyframe) accent else surface)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
          Text(
            text = "Auto ◆",
            color = if (autoKeyframe) SsTheme.accentContent else SsTheme.textPrimary,
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
          )
        }
      }
      IconButtonBox(
        icon = Icons.Outlined.SkipPrevious,
        contentDescription = "Previous keyframe",
        enabled = prevTarget != null,
        onClick = {
          view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
          viewModel.previousVideoKeyframe()
        },
      )
      IconButtonBox(
        icon = if (hasKeyframeAtHead) Icons.Outlined.Remove else Icons.Outlined.Add,
        contentDescription = if (hasKeyframeAtHead) "Remove keyframe" else "Add keyframe",
        onClick = {
          view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
          viewModel.toggleVideoKeyframeAtPlayhead()
        },
      )
      IconButtonBox(
        icon = Icons.Outlined.SkipNext,
        contentDescription = "Next keyframe",
        enabled = nextTarget != null,
        onClick = {
          view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
          viewModel.nextVideoKeyframe()
        },
      )
    }

    val density = LocalDensity.current
    val diamondRadius = with(density) { 4.5.dp.toPx() }
    Canvas(
      modifier = Modifier
        .fillMaxWidth()
        .height(44.dp)
        .padding(horizontal = StageInteractions.SLIDER_SAFE_MARGIN_DP.dp)
        .pointerInput(duration, markers) {
          val inset = 8.dp.toPx()
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val usableW = (size.width.toFloat() - inset * 2f).coerceAtLeast(1f)
            fun seekTo(x: Float, exact: Boolean) {
              val fraction = ((x - inset) / usableW).coerceIn(0f, 1f)
              val ms = (fraction * duration).roundToLong()
              val nearKf = StageInteractions.isNearKeyframe(ms, markers)
              if (nearKf && !lastSnappedKeyframe) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
              }
              lastSnappedKeyframe = nearKf
              viewModel.setVideoPlayhead(ms, exact = exact)
            }
            viewModel.pauseVideoPlayback(refineExact = false)
            var lastX = down.position.x
            seekTo(lastX, exact = false)
            down.consume()
            while (true) {
              val event = awaitPointerEvent()
              val change = event.changes.firstOrNull { it.id == down.id } ?: break
              lastX = change.position.x
              if (!change.pressed) {
                change.consume()
                break
              }
              seekTo(lastX, exact = false)
              change.consume()
            }
            seekTo(lastX, exact = true)
          }
        },
    ) {
      val inset = 8.dp.toPx()
      val trackW = (size.width - inset * 2f).coerceAtLeast(1f)
      val midY = size.height / 2f
      val trackH = 4.dp.toPx()
      val progress = (playhead.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
      drawRoundRect(
        color = surface,
        topLeft = Offset(inset, midY - trackH / 2f),
        size = androidx.compose.ui.geometry.Size(trackW, trackH),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackH / 2f),
      )
      drawRoundRect(
        color = accent,
        topLeft = Offset(inset, midY - trackH / 2f),
        size = androidx.compose.ui.geometry.Size(trackW * progress, trackH),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackH / 2f),
      )
      for (ts in markers) {
        val x = inset + (ts.toFloat() / duration.toFloat()).coerceIn(0f, 1f) * trackW
        val r = diamondRadius
        diamondPath.reset()
        diamondPath.moveTo(x, midY - r)
        diamondPath.lineTo(x + r, midY)
        diamondPath.lineTo(x, midY + r)
        diamondPath.lineTo(x - r, midY)
        diamondPath.close()
        drawPath(diamondPath, color = KeyframeGold)
      }
      val thumbX = inset + trackW * progress
      drawCircle(color = bg, center = Offset(thumbX, midY), radius = 8.dp.toPx())
      drawCircle(color = accent, center = Offset(thumbX, midY), radius = 6.dp.toPx())
      drawCircle(color = bg, center = Offset(thumbX, midY), radius = 2.5.dp.toPx())
    }
  }
}

@Composable
private fun IconButtonBox(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  contentDescription: String,
  onClick: () -> Unit,
  enabled: Boolean = true,
) {
  Box(
    modifier = Modifier
      .size(48.dp)
      .clip(RoundedCornerShape(10.dp))
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = contentDescription,
      tint = if (enabled) SsTheme.textPrimary else SsTheme.textDisabledSoft,
      modifier = Modifier.size(20.dp),
    )
  }
}
