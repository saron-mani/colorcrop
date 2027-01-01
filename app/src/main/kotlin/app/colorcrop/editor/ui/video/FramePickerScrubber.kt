package app.colorcrop.editor.ui.video

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.ui.EditorUiState
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.theme.SsTheme
import kotlin.math.roundToLong

/**
 * Compact single-row frame picker scrubber shared by the video idle view and
 * the slim strip above [app.colorcrop.editor.ui.components.ActiveToolDock] for
 * non-keyframe grading tools. Shows Play/Pause, a slim draggable track and
 * tabular `MM:SS / MM:SS` timecode. Never draws keyframe diamonds.
 */
@Composable
fun FramePickerScrubber(
  state: EditorUiState,
  viewModel: EditorViewModel,
  compact: Boolean = false,
  slim: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val video = state.video ?: return
  val duration = (video.video?.durationMs ?: 0L).coerceAtLeast(1L)
  val playhead = video.playheadMs.coerceIn(0L, duration)
  val bg = SsTheme.bg
  val surface = SsTheme.surfaceCard
  val accent = SsTheme.accent
  val rowHeight = when {
    slim && compact -> 30.dp
    slim -> 34.dp
    compact -> 40.dp
    else -> 46.dp
  }
  val buttonSize = when {
    slim -> 30.dp
    compact -> 34.dp
    else -> 38.dp
  }
  val iconSize = when {
    slim -> 18.dp
    compact -> 20.dp
    else -> 22.dp
  }
  val trackHeight = if (slim) 2.dp else 3.dp
  val thumbRadius = if (slim) 5.dp else 6.dp
  val timeFont = if (compact || slim) 10.sp else 11.sp

  Row(
    modifier = modifier
      .fillMaxWidth()
      .background(bg)
      .padding(horizontal = if (slim) 6.dp else 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(if (slim) 4.dp else 8.dp),
  ) {
    Box(
      modifier = Modifier
        .size(buttonSize)
        .clip(RoundedCornerShape(10.dp))
        .clickable(role = Role.Button, onClick = viewModel::toggleVideoPlayback),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = if (video.isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
        contentDescription = if (video.isPlaying) "Pause" else "Play",
        tint = SsTheme.textPrimary,
        modifier = Modifier.size(iconSize),
      )
    }
    Canvas(
      modifier = Modifier
        .weight(1f)
        .height(rowHeight)
        .pointerInput(duration) {
          val width = size.width.toFloat().coerceAtLeast(1f)
          fun seekTo(x: Float) {
            val fraction = (x / width).coerceIn(0f, 1f)
            viewModel.setVideoPlayhead((fraction * duration).roundToLong())
          }
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            viewModel.pauseVideoPlayback()
            seekTo(down.position.x)
            down.consume()
            while (true) {
              val event = awaitPointerEvent()
              val change = event.changes.firstOrNull { it.id == down.id } ?: break
              if (!change.pressed) {
                change.consume()
                break
              }
              seekTo(change.position.x)
              change.consume()
            }
          }
        },
    ) {
      val w = size.width
      val midY = size.height / 2f
      val trackH = trackHeight.toPx()
      val progress = (playhead.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
      drawRoundRect(
        color = surface,
        topLeft = Offset(0f, midY - trackH / 2f),
        size = Size(w, trackH),
        cornerRadius = CornerRadius(trackH / 2f),
      )
      drawRoundRect(
        color = accent,
        topLeft = Offset(0f, midY - trackH / 2f),
        size = Size(w * progress, trackH),
        cornerRadius = CornerRadius(trackH / 2f),
      )
      val thumbX = w * progress
      val r = thumbRadius.toPx()
      drawCircle(color = bg, center = Offset(thumbX, midY), radius = r)
      drawCircle(color = accent, center = Offset(thumbX, midY), radius = r * 0.76f)
      drawCircle(color = bg, center = Offset(thumbX, midY), radius = r * 0.28f)
    }
    Text(
      text = "${VideoModeSupport.formatVideoClock(playhead)} / ${VideoModeSupport.formatVideoClock(duration)}",
      color = SsTheme.textPrimary,
      style = TextStyle(
        fontSize = timeFont,
        fontWeight = FontWeight.Medium,
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
      ),
      maxLines = 1,
      softWrap = false,
    )
  }
}
