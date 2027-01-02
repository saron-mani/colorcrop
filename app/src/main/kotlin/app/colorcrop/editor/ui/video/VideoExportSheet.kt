package app.colorcrop.editor.ui.video

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.engine.video.EncodePath
import app.colorcrop.editor.engine.video.VideoCodecCapabilities
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.engine.video.VideoResolutionPreset
import app.colorcrop.editor.ui.EditorUiState
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.VideoExportUiState
import app.colorcrop.editor.ui.theme.SsTheme

/**
 * Video export bottom sheet: resolution chips (Original / 1080p / 720p),
 * Save to Movies/colorCrop, Share MP4, live progress with Cancel, and a
 * success / error message.
 */
@Composable
fun VideoExportSheet(
  state: EditorUiState,
  viewModel: EditorViewModel,
  compact: Boolean = false,
) {
  val session = state.videoSession ?: return
  val clipDisplayName = session.displayName
  val originalPlan = remember(
    session.displayWidth,
    session.displayHeight,
    state.edit.layers,
    session.fps,
  ) {
    VideoCodecCapabilities.planExport(
      srcDisplayWidth = session.displayWidth,
      srcDisplayHeight = session.displayHeight,
      layers = state.edit.layers,
      preset = VideoResolutionPreset.ORIGINAL,
      fps = session.fps,
    )
  }
  val hasSoftware4k = originalPlan.encodePath == EncodePath.SOFTWARE
  val resolvedExport = remember(
    session.displayWidth,
    session.displayHeight,
    state.edit.layers,
    state.videoResolution,
    session.fps,
  ) {
    VideoCodecCapabilities.planExport(
      srcDisplayWidth = session.displayWidth,
      srcDisplayHeight = session.displayHeight,
      layers = state.edit.layers,
      preset = state.videoResolution,
      fps = session.fps,
    )
  }
  val outputMeta = remember(resolvedExport.width, resolvedExport.height, session.fps) {
    VideoModeSupport.formatResolutionFps(resolvedExport.width, resolvedExport.height, session.fps)
  }
  val exportState = state.videoExport
  val busy = exportState is VideoExportUiState.Progress
  // Keep screen awake during video exports (especially slower offline software 4K encodes).
  val context = LocalContext.current
  DisposableEffect(busy) {
    val window = context.findActivity()?.window
    if (busy) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    onDispose {
      if (busy) window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
  }
  val scrimInteraction = remember { MutableInteractionSource() }
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(SsTheme.scrimExport)
      .clickable(
        interactionSource = scrimInteraction,
        indication = null,
        onClick = { if (!busy) viewModel.closeSheet() },
      ),
    contentAlignment = Alignment.BottomCenter,
  ) {
    val innerInteraction = remember { MutableInteractionSource() }
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
        .background(SsTheme.panel)
        .border(1.dp, SsTheme.divider, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
        .clickable(interactionSource = innerInteraction, indication = null) {}
        .navigationBarsPadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 18.dp, vertical = if (compact) 12.dp else 18.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Export Video",
          color = SsTheme.textPrimary,
          fontSize = 17.sp,
          fontWeight = FontWeight.Medium,
        )
        Spacer(modifier = Modifier.weight(1f))
        Box(
          modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button) { if (!busy) viewModel.closeSheet() },
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Outlined.Close,
            contentDescription = "Close",
            tint = SsTheme.iconInactive,
            modifier = Modifier.size(22.dp),
          )
        }
      }
      Spacer(modifier = Modifier.height(10.dp))
      Text(
        text = "Resolution",
        color = SsTheme.textSecondary,
        fontSize = 12.sp,
      )
      Spacer(modifier = Modifier.height(8.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (preset in VideoResolutionPreset.entries) {
          val selected = state.videoResolution == preset
          val label = if (preset == VideoResolutionPreset.ORIGINAL && hasSoftware4k) {
            "Original 4K"
          } else {
            preset.label
          }
          Box(
            modifier = Modifier
              .heightIn(min = 48.dp)
              .clip(RoundedCornerShape(18.dp))
              .background(if (selected) SsTheme.accent else SsTheme.surfaceCard)
              .clickable(enabled = !busy, role = Role.Button) { viewModel.setVideoResolution(preset) }
              .padding(horizontal = 16.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              text = label,
              color = if (selected) SsTheme.accentContent else SsTheme.textPrimary,
              fontSize = 13.sp,
              maxLines = 1,
            )
          }
        }
      }
      if (resolvedExport.fallbackNote != null) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
          text = resolvedExport.fallbackNote,
          color = SsTheme.textSecondary,
          fontSize = 11.sp,
          maxLines = 2,
        )
      }
      Spacer(modifier = Modifier.height(14.dp))

      when (exportState) {
        is VideoExportUiState.Progress -> {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            CircularProgressIndicator(
              modifier = Modifier.size(18.dp),
              color = SsTheme.accent,
              strokeWidth = 2.dp,
            )
            Text(
              text = exportState.message,
              color = SsTheme.textPrimary,
              fontSize = 13.sp,
              maxLines = 2,
            )
          }
          Spacer(modifier = Modifier.height(12.dp))
          SheetButton(
            text = "Cancel",
            primary = false,
            onClick = viewModel::cancelVideoExport,
          )
        }
        is VideoExportUiState.Success -> {
          Text(
            text = exportState.message,
            color = SsTheme.textPrimary,
            fontSize = 13.sp,
          )
          Spacer(modifier = Modifier.height(12.dp))
          SheetButton(
            text = "Save to Movies/colorCrop",
            primary = true,
            onClick = { viewModel.runVideoExport(share = false) },
          )
          Spacer(modifier = Modifier.height(8.dp))
          SheetButton(
            text = "Share MP4",
            primary = false,
            onClick = { viewModel.runVideoExport(share = true) },
          )
        }
        is VideoExportUiState.Error -> {
          Text(
            text = exportState.message,
            color = SsTheme.danger,
            fontSize = 13.sp,
          )
          Spacer(modifier = Modifier.height(12.dp))
          SheetButton(
            text = "Save to Movies/colorCrop",
            primary = true,
            onClick = { viewModel.runVideoExport(share = false) },
          )
          Spacer(modifier = Modifier.height(8.dp))
          SheetButton(
            text = "Share MP4",
            primary = false,
            onClick = { viewModel.runVideoExport(share = true) },
          )
        }
        else -> {
          Text(
            text = if (state.clips.size > 1) {
              val total = app.colorcrop.editor.ui.MultiClipTimelineLogic.totalDurationMs(state.clips)
              "${state.clips.size} clips · ${app.colorcrop.editor.ui.HomeGalleryLogic.formatDuration(total)} · single MP4"
            } else if (outputMeta.isNotEmpty()) {
              "$clipDisplayName · $outputMeta"
            } else {
              "Edited clip $clipDisplayName"
            },
            color = SsTheme.textSecondary,
            fontSize = 12.sp,
            maxLines = 1,
          )
          Spacer(modifier = Modifier.height(10.dp))
          SheetButton(
            text = "Save to Movies/colorCrop",
            primary = true,
            onClick = { viewModel.runVideoExport(share = false) },
          )
          Spacer(modifier = Modifier.height(8.dp))
          SheetButton(
            text = "Share MP4",
            primary = false,
            onClick = { viewModel.runVideoExport(share = true) },
          )
        }
      }
    }
  }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}

@Composable
private fun SheetButton(
  text: String,
  primary: Boolean,
  onClick: () -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(14.dp))
      .background(if (primary) SsTheme.accent else SsTheme.surfaceCard)
      .then(
        if (primary) Modifier else Modifier.border(1.dp, SsTheme.border, RoundedCornerShape(14.dp)),
      )
      .clickable(role = Role.Button, onClick = onClick)
      .padding(vertical = 13.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = text,
      color = if (primary) SsTheme.accentContent else SsTheme.textPrimary,
      fontSize = 14.sp,
      fontWeight = FontWeight.Medium,
    )
  }
}
