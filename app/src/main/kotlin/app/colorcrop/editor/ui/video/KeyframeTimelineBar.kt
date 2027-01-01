package app.colorcrop.editor.ui.video

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.engine.model.ToolCatalog
import app.colorcrop.editor.engine.video.KeyframeEvaluator
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.ui.EditorUiState
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.theme.SsTheme
import kotlin.math.roundToLong

/** Keyframe markers and playhead accent (sampled from the reference UI). */
private val KeyframeGold = Color(0xFFF5B800)

/** Video-compatible tools shown in the video tool strip. */
val VIDEO_TOOL_IDS: List<String> = listOf(
  "selective",
  "vignette",
  "tuneImage",
  "whiteBalance",
  "details",
  "blackAndWhite",
  "grainyFilm",
  "drama",
  "noir",
  "vintage",
  "curves",
)

private val VIDEO_TOOL_FALLBACK_NAMES: Map<String, String> = mapOf(
  "selective" to "Selective",
  "vignette" to "Vignette",
  "tuneImage" to "Tune Image",
  "whiteBalance" to "White Balance",
  "details" to "Details",
  "blackAndWhite" to "Black & White",
  "grainyFilm" to "Grainy Film",
  "drama" to "Drama",
  "noir" to "Noir",
  "vintage" to "Vintage",
  "curves" to "Curves",
)

@Composable
fun VideoToolStrip(
  state: EditorUiState,
  viewModel: EditorViewModel,
  modifier: Modifier = Modifier,
) {
  val video = state.video ?: return
  val activeIds = video.layers.map { it.tool }.toSet()
  Row(
    modifier = modifier
      .fillMaxWidth()
      .background(SsTheme.bg)
      .horizontalScroll(rememberScrollState())
      .padding(horizontal = 10.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    for (toolId in VIDEO_TOOL_IDS) {
      if (viewModel.catalog.tool(toolId) == null) continue
      val label = state.toolName(toolId).takeIf { it != toolId }
        ?: VIDEO_TOOL_FALLBACK_NAMES[toolId]
        ?: toolId
      val applied = toolId in activeIds
      Box(
        modifier = Modifier
          .clip(RoundedCornerShape(18.dp))
          .background(if (applied) SsTheme.accent else SsTheme.surfaceCard)
          .clickable(role = Role.Button) { viewModel.openTool(toolId) }
          .padding(horizontal = 14.dp, vertical = 8.dp),
      ) {
        Text(
          text = label,
          color = if (applied) SsTheme.accentContent else SsTheme.textPrimary,
          fontSize = 13.sp,
          maxLines = 1,
        )
      }
    }
  }
}

@Composable
fun KeyframeTimelineBar(
  state: EditorUiState,
  viewModel: EditorViewModel,
  modifier: Modifier = Modifier,
) {
  val video = state.video ?: return
  val duration = (video.video?.durationMs ?: 0L).coerceAtLeast(1L)
  val playhead = video.playheadMs.coerceIn(0L, duration)
  val accent = SsTheme.accent
  val bg = SsTheme.bg
  val surface = SsTheme.surfaceCard

  val activeLayerId = state.activeTool?.let { VideoModeSupport.layerIdForTool(video.layers, it.tool) }
    ?: video.layers.firstOrNull()?.id
  val hasKeyframeAtHead = activeLayerId != null &&
    KeyframeEvaluator.hasKeyframeAt(video.keyframeTracks, activeLayerId, playhead)
  val prevTarget = activeLayerId?.let {
    KeyframeEvaluator.prevKeyframeMs(video.keyframeTracks, playhead, it)
  }
  val nextTarget = activeLayerId?.let {
    KeyframeEvaluator.nextKeyframeMs(video.keyframeTracks, playhead, it)
  }
  val markers = remember(video.keyframeTracks, activeLayerId) {
    val out = LinkedHashSet<Long>()
    for (track in video.keyframeTracks) {
      if (activeLayerId != null && track.layerId != activeLayerId) continue
      for (k in track.keyframes) out.add(k.timeMs)
    }
    out.sorted()
  }

  Column(
    modifier = modifier
      .fillMaxWidth()
      .background(bg)
      .padding(horizontal = 8.dp, vertical = 4.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      IconButtonBox(
        icon = if (video.isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
        contentDescription = if (video.isPlaying) "Pause" else "Play",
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
          .clip(RoundedCornerShape(14.dp))
          .background(if (video.autoKeyframeEnabled) accent else surface)
          .clickable(role = Role.Button) {
            viewModel.setVideoAutoKeyframe(!video.autoKeyframeEnabled)
          }
          .padding(horizontal = 8.dp, vertical = 5.dp),
      ) {
        Text(
          text = "Auto ◆",
          color = if (video.autoKeyframeEnabled) SsTheme.accentContent else SsTheme.textPrimary,
          fontSize = 11.sp,
          maxLines = 1,
          softWrap = false,
        )
      }
      IconButtonBox(
        icon = Icons.Outlined.SkipPrevious,
        contentDescription = "Previous keyframe",
        enabled = prevTarget != null,
        onClick = { viewModel.previousVideoKeyframe() },
      )
      IconButtonBox(
        icon = if (hasKeyframeAtHead) Icons.Outlined.Remove else Icons.Outlined.Add,
        contentDescription = if (hasKeyframeAtHead) "Remove keyframe" else "Add keyframe",
        onClick = { viewModel.toggleVideoKeyframeAtPlayhead() },
      )
      IconButtonBox(
        icon = Icons.Outlined.SkipNext,
        contentDescription = "Next keyframe",
        enabled = nextTarget != null,
        onClick = { viewModel.nextVideoKeyframe() },
      )
    }

    val density = LocalDensity.current
    val diamondRadius = with(density) { 4.dp.toPx() }
    Canvas(
      modifier = Modifier
        .fillMaxWidth()
        .height(38.dp)
        .pointerInput(duration) {
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val width = size.width.toFloat().coerceAtLeast(1f)
            fun seekTo(x: Float) {
              val fraction = (x / width).coerceIn(0f, 1f)
              viewModel.setVideoPlayhead((fraction * duration).roundToLong())
            }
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
      val trackH = 4.dp.toPx()
      val progress = (playhead.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
      drawRoundRect(
        color = surface,
        topLeft = Offset(0f, midY - trackH / 2f),
        size = androidx.compose.ui.geometry.Size(w, trackH),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackH / 2f),
      )
      drawRoundRect(
        color = accent,
        topLeft = Offset(0f, midY - trackH / 2f),
        size = androidx.compose.ui.geometry.Size(w * progress, trackH),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackH / 2f),
      )
      // Diamond keyframe markers.
      for (ts in markers) {
        val x = (ts.toFloat() / duration.toFloat()).coerceIn(0f, 1f) * w
        val r = diamondRadius
        val path = Path().apply {
          moveTo(x, midY - r)
          lineTo(x + r, midY)
          lineTo(x, midY + r)
          lineTo(x - r, midY)
          close()
        }
        drawPath(path, color = KeyframeGold)
      }
      // Playhead thumb.
      val thumbX = w * progress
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
      .size(34.dp)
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
