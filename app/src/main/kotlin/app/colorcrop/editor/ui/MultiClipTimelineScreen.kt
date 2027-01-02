package app.colorcrop.editor.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.engine.video.VideoClip
import app.colorcrop.editor.ui.theme.SsDimens
import app.colorcrop.editor.ui.theme.SsTheme
import app.colorcrop.editor.ui.theme.SsType
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Pure timeline display and trim-drag math (unit-tested on the JVM). */
object MultiClipTimelineLogic {
  /** Short duration badge such as `4.2s` or `12s` for long clips. */
  fun formatDurationBadge(durationMs: Long): String {
    val safe = durationMs.coerceAtLeast(0L)
    val tenths = (safe + 50L) / 100L
    val seconds = tenths / 10.0
    return if (tenths >= 600L) {
      "${((tenths + 5L) / 10L) / 6L}.${(((tenths + 5L) / 10L) % 6L).toString().padStart(2, '0')}m"
    } else {
      val whole = tenths / 10L
      val frac = tenths % 10L
      if (frac == 0L) "${whole}s" else "$whole.${frac}s"
    }
  }

  /** Converts a horizontal drag (px) on a tile of [tileWidthPx] into source milliseconds. */
  fun dragDeltaMs(deltaPx: Float, tileWidthPx: Float, sourceDurationMs: Long): Long {
    if (tileWidthPx <= 0f || sourceDurationMs <= 0L) return 0L
    return (deltaPx / tileWidthPx * sourceDurationMs.toDouble()).roundToInt().toLong()
  }

  /** Total timeline duration for display, clamped at 0. */
  fun totalDurationMs(clips: List<VideoClip>): Long = clips.sumOf { it.effectiveDurationMs }
}

/**
 * Multi-Clip Timeline screen: preview stage at the playhead, a horizontal
 * track of clip tiles with trim handles on the selected clip, and the compact
 * Grade / Add / Move / Delete / Export action row.
 */
@Composable
fun MultiClipTimelineScreen(
  state: EditorUiState,
  viewModel: EditorViewModel,
  onBack: () -> Unit,
  onAddClip: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val session = state.videoSession
  val clips = state.clips
  val activeClip = session?.let { app.colorcrop.editor.engine.video.MultiClipMath.activeClip(it) }
    ?: clips.firstOrNull()
  val activeIndex = clips.indexOfFirst { it.clipId == activeClip?.clipId }
  val totalMs = MultiClipTimelineLogic.totalDurationMs(clips)
  val exportBusy = state.videoExport is VideoExportUiState.Progress

  Column(modifier = modifier.fillMaxSize().background(SsTheme.bg)) {
    // -- Top bar: back, title, Export MP4 --
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .statusBarsPadding()
        .height(56.dp)
        .padding(horizontal = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier = Modifier
          .size(48.dp)
          .clip(RoundedCornerShape(12.dp))
          .clickable(enabled = !exportBusy, role = Role.Button, onClick = onBack),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
          contentDescription = "Back to projects",
          tint = SsTheme.iconInactive,
          modifier = Modifier.size(24.dp),
        )
      }
      Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
        Text(
          text = "Timeline",
          style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium),
          color = SsTheme.textPrimary,
          maxLines = 1,
        )
        Text(
          text = "${clips.size} clip${if (clips.size == 1) "" else "s"} · ${HomeGalleryLogic.formatDuration(totalMs)}",
          style = TextStyle(fontSize = 11.sp),
          color = SsTheme.textMuted,
          maxLines = 1,
        )
      }
      Row(
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(if (exportBusy) SsTheme.accentSoft else SsTheme.accent)
          .clickable(enabled = !exportBusy, role = Role.Button) {
            viewModel.openVideoExportSheet()
          }
          .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(
          imageVector = Icons.Outlined.FileUpload,
          contentDescription = null,
          tint = SsTheme.accentContent,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = "Export MP4",
          style = SsType.BodyStrong,
          color = SsTheme.accentContent,
          maxLines = 1,
        )
      }
    }

    // -- Preview stage at the playhead --
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        .padding(horizontal = 12.dp, vertical = 6.dp)
        .clip(RoundedCornerShape(SsDimens.Radius12))
        .background(Color(0xFF000000)),
      contentAlignment = Alignment.Center,
    ) {
      val clip = activeClip
      if (clip == null) {
        Text(text = "No clips", style = SsType.Body, color = SsTheme.textMuted)
      } else {
        val playheadMs = clip.clampedFrameMs
        val frame by produceState<ImageBitmap?>(
          initialValue = null,
          clip.uri,
          playheadMs / 100L,
        ) {
          delay(50)
          val bmp = viewModel.clipFrameBitmap(clip.uri, playheadMs, 1280)
          value = bmp?.takeIf { !it.isRecycled }?.asImageBitmap()
        }
        val image = frame
        if (image != null) {
          Image(
            bitmap = image,
            contentDescription = clip.displayName,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
          )
        } else {
          CircularProgressIndicator(
            modifier = Modifier.size(28.dp),
            color = SsTheme.accent,
            strokeWidth = 2.dp,
          )
        }
        Row(
          modifier = Modifier
            .align(Alignment.TopStart)
            .padding(8.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(Color(0xB30C0D0F))
            .padding(horizontal = 10.dp, vertical = 5.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(
            imageVector = Icons.Outlined.Movie,
            contentDescription = null,
            tint = SsTheme.accent,
            modifier = Modifier.size(14.dp),
          )
          Text(
            text = "Clip ${activeIndex + 1} · ${clip.displayName}",
            style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(220.dp),
          )
        }
        // Playhead scrubber over the selected clip's source range.
        if (clip.sourceDurationMs > 0L) {
          Slider(
            value = playheadMs.coerceIn(0L, clip.sourceDurationMs).toFloat(),
            onValueChange = { viewModel.setSelectedClipFrame(it.toLong()) },
            valueRange = 0f..clip.sourceDurationMs.toFloat(),
            colors = SliderDefaults.colors(
              thumbColor = SsTheme.accent,
              activeTrackColor = SsTheme.accent,
              inactiveTrackColor = SsTheme.border,
            ),
            modifier = Modifier
              .align(Alignment.BottomCenter)
              .fillMaxWidth()
              .padding(horizontal = 8.dp),
          )
        }
      }
    }

    // -- Multi-Clip timeline track --
    LazyRow(
      modifier = Modifier.fillMaxWidth(),
      contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      itemsIndexed(clips, key = { _, clip -> clip.clipId }) { index, clip ->
        ClipTimelineTile(
          clip = clip,
          index = index,
          selected = clip.clipId == activeClip?.clipId,
          totalMs = totalMs,
          viewModel = viewModel,
        )
      }
    }

    // -- Compact action row --
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      val clipId = activeClip?.clipId
      TimelineAction(
        icon = Icons.Outlined.AutoFixHigh,
        label = "Grade Clip",
        primary = true,
        enabled = clipId != null && !exportBusy,
        onClick = { clipId?.let(viewModel::gradeClip) },
      )
      TimelineAction(
        icon = Icons.Outlined.Add,
        label = "Add Clip",
        enabled = !exportBusy,
        onClick = onAddClip,
      )
      TimelineAction(
        icon = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
        label = "Move",
        enabled = clipId != null && activeIndex > 0 && !exportBusy,
        onClick = { clipId?.let { viewModel.moveClip(it, -1) } },
      )
      TimelineAction(
        icon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        label = "Move",
        enabled = clipId != null && activeIndex in 0 until clips.lastIndex && !exportBusy,
        onClick = { clipId?.let { viewModel.moveClip(it, 1) } },
      )
      TimelineAction(
        icon = Icons.Outlined.Delete,
        label = "Delete",
        tint = SsTheme.danger,
        enabled = clipId != null && clips.size > 1 && !exportBusy,
        onClick = { clipId?.let(viewModel::deleteClip) },
      )
    }
    Spacer(modifier = Modifier.height(4.dp).navigationBarsPadding())
  }
}

@Composable
private fun ClipTimelineTile(
  clip: VideoClip,
  index: Int,
  selected: Boolean,
  totalMs: Long,
  viewModel: EditorViewModel,
) {
  val density = LocalDensity.current
  val tileWidth = 124.dp
  val tileWidthPx = with(density) { tileWidth.toPx() }
  val view = LocalView.current
  val latestClip by rememberUpdatedState(clip)
  var measuredWidthPx by remember { mutableLongStateOf(tileWidthPx.toLong()) }
  val gesture = remember { floatArrayOf(0f, 0f, 0f) } // accumPx, baseStart, baseEnd
  val lastTick = remember { longArrayOf(0L) }

  val frame by produceState<ImageBitmap?>(
    initialValue = null,
    clip.uri,
    clip.trimStartMs / 100L,
  ) {
    delay(50)
    val bmp = viewModel.clipFrameBitmap(clip.uri, clip.effectiveTrimStartMs, 480)
    value = bmp?.takeIf { !it.isRecycled }?.asImageBitmap()
  }
  val widthFraction = if (totalMs > 0L) {
    (clip.effectiveDurationMs.toFloat() / totalMs.toFloat()).coerceIn(0.12f, 1f)
  } else {
    0.35f
  }
  val shape = RoundedCornerShape(SsDimens.Radius12)
  Box(
    modifier = Modifier
      .width(tileWidth)
      .height(96.dp)
      .clip(shape)
      .background(SsTheme.surfaceCard)
      .border(
        if (selected) 2.dp else 1.dp,
        if (selected) SsTheme.accent else SsTheme.border,
        shape,
      )
      .onSizeChanged { measuredWidthPx = it.width.toLong().coerceAtLeast(1L) }
      .clickable(role = Role.Button) { viewModel.selectClip(clip.clipId) },
  ) {
    val thumb = frame
    if (thumb != null) {
      Image(
        bitmap = thumb,
        contentDescription = clip.displayName,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
      )
    }
    // Bottom scrim with clip number + duration badge + edit badge.
    Box(
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .height(34.dp)
        .background(Color(0xCC0C0D0F)),
    )
    Row(
      modifier = Modifier
        .align(Alignment.BottomStart)
        .fillMaxWidth()
        .padding(horizontal = 8.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Text(
        text = "${index + 1}",
        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold),
        color = SsTheme.accent,
      )
      Text(
        text = MultiClipTimelineLogic.formatDurationBadge(clip.effectiveDurationMs),
        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
        color = Color.White,
        maxLines = 1,
      )
      Spacer(modifier = Modifier.weight(1f))
      if (clip.hasEdits) {
        Icon(
          imageVector = Icons.Outlined.Layers,
          contentDescription = "Graded clip",
          tint = SsTheme.accent,
          modifier = Modifier.size(13.dp),
        )
      }
    }
    // Duration strip along the bottom edge (visual weight of the trim range).
    Box(
      modifier = Modifier
        .align(Alignment.BottomStart)
        .fillMaxWidth(widthFraction)
        .height(3.dp)
        .background(if (selected) SsTheme.accent else SsTheme.accentSoft),
    )
    if (selected) {
      // Left trim handle: drag right to trim the start, haptic tick every 100 ms.
      TrimHandle(
        contentDescription = "Trim clip start",
        modifier = Modifier.align(Alignment.CenterStart),
        onDragStart = {
          gesture[0] = 0f
          gesture[1] = latestClip.trimStartMs.toFloat()
          gesture[2] = latestClip.effectiveTrimEndMs.toFloat()
          lastTick[0] = (latestClip.trimStartMs / 100L) * 100L
        },
        onDrag = { dragPx ->
          gesture[0] += dragPx
          val deltaMs = MultiClipTimelineLogic.dragDeltaMs(
            gesture[0],
            measuredWidthPx.toFloat(),
            latestClip.sourceDurationMs,
          )
          val end = gesture[2].toLong()
          val newStart = (gesture[1].toLong() + deltaMs)
            .coerceIn(0L, (end - VideoClip.MIN_CLIP_DURATION_MS).coerceAtLeast(0L))
          val tick = (newStart / 100L) * 100L
          if (tick != lastTick[0]) {
            lastTick[0] = tick
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
          }
          viewModel.trimClip(latestClip.clipId, newStart, end)
        },
      )
      // Right trim handle: drag left to trim the end.
      TrimHandle(
        contentDescription = "Trim clip end",
        modifier = Modifier.align(Alignment.CenterEnd),
        onDragStart = {
          gesture[0] = 0f
          gesture[1] = latestClip.effectiveTrimStartMs.toFloat()
          gesture[2] = latestClip.effectiveTrimEndMs.toFloat()
          lastTick[0] = (latestClip.effectiveTrimEndMs / 100L) * 100L
        },
        onDrag = { dragPx ->
          gesture[0] += dragPx
          val deltaMs = MultiClipTimelineLogic.dragDeltaMs(
            gesture[0],
            measuredWidthPx.toFloat(),
            latestClip.sourceDurationMs,
          )
          val start = gesture[1].toLong()
          val src = latestClip.sourceDurationMs.coerceAtLeast(0L)
          val newEnd = (gesture[2].toLong() + deltaMs)
            .coerceIn(
              (start + VideoClip.MIN_CLIP_DURATION_MS).coerceAtMost(src.coerceAtLeast(VideoClip.MIN_CLIP_DURATION_MS)),
              src.coerceAtLeast(start + VideoClip.MIN_CLIP_DURATION_MS),
            )
          val tick = (newEnd / 100L) * 100L
          if (tick != lastTick[0]) {
            lastTick[0] = tick
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
          }
          viewModel.trimClip(latestClip.clipId, start, newEnd)
        },
      )
    }
  }
}

@Composable
private fun TrimHandle(
  contentDescription: String,
  modifier: Modifier = Modifier,
  onDragStart: () -> Unit,
  onDrag: (Float) -> Unit,
) {
  val latestOnDragStart by rememberUpdatedState(onDragStart)
  val latestOnDrag by rememberUpdatedState(onDrag)
  Box(
    modifier = modifier
      .width(20.dp)
      .fillMaxHeight()
      .semantics { this.contentDescription = contentDescription }
      .background(SsTheme.accent.copy(alpha = 0.92f))
      .pointerInput(Unit) {
        detectDragGestures(
          onDragStart = { latestOnDragStart() },
          onDrag = { change, dragAmount ->
            change.consume()
            latestOnDrag(dragAmount.x)
          },
        )
      },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .width(3.dp)
        .height(30.dp)
        .clip(RoundedCornerShape(2.dp))
        .background(SsTheme.accentContent),
    )
  }
}

@Composable
private fun TimelineAction(
  icon: ImageVector,
  label: String,
  enabled: Boolean,
  onClick: () -> Unit,
  primary: Boolean = false,
  tint: Color? = null,
) {
  val bg = when {
    primary && enabled -> SsTheme.accent
    primary -> SsTheme.accentDim
    else -> SsTheme.surfaceCard
  }
  val contentColor = when {
    primary && enabled -> SsTheme.accentContent
    !enabled -> SsTheme.textDisabledSoft
    tint != null -> tint
    else -> SsTheme.textPrimary
  }
  Row(
    modifier = Modifier
      .defaultMinSize(minHeight = 48.dp)
      .clip(RoundedCornerShape(SsDimens.RadiusPill))
      .background(bg)
      .then(
        if (primary) Modifier else Modifier.border(1.dp, SsTheme.border, RoundedCornerShape(SsDimens.RadiusPill)),
      )
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
      .padding(horizontal = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Icon(
      imageVector = icon,
      contentDescription = if (label == "Move") contentDescriptionForMove(icon) else label,
      tint = contentColor,
      modifier = Modifier.size(18.dp),
    )
    Text(
      text = label,
      style = SsType.BodyStrong,
      color = contentColor,
      maxLines = 1,
      textAlign = TextAlign.Center,
    )
  }
}

private fun contentDescriptionForMove(icon: ImageVector): String =
  if (icon == Icons.AutoMirrored.Outlined.KeyboardArrowLeft) "Move clip earlier" else "Move clip later"
