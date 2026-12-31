package app.colorcrop.editor.ui.video

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.ui.EditorSheet
import app.colorcrop.editor.ui.EditorUiState
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.components.ActiveToolDock
import app.colorcrop.editor.ui.components.ParamMenuOverlay
import app.colorcrop.editor.ui.theme.SsDimens
import app.colorcrop.editor.ui.theme.SsTheme
import app.colorcrop.editor.ui.theme.SsType
import app.colorcrop.editor.ui.theme.ThemeMode

/**
 * Full-screen video editing mode: top bar, live [VideoStage], video tool strip
 * or [ActiveToolDock] for the active tool, [KeyframeTimelineBar], and the
 * [VideoExportSheet] overlay. The photo editor path is untouched.
 */
@Composable
fun VideoEditorScreen(
  state: EditorUiState,
  viewModel: EditorViewModel,
  compact: Boolean = false,
  themeMode: ThemeMode = ThemeMode.SYSTEM,
  onThemeModeChange: (ThemeMode) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val video = state.video ?: return
  Column(modifier = modifier.fillMaxSize().background(SsTheme.bg)) {
    VideoTopBar(
      title = video.video?.displayName ?: "Video",
      compact = compact,
      onClose = viewModel::closeVideo,
      onExport = viewModel::openVideoExportSheet,
    )
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        .background(SsTheme.bg),
    ) {
      VideoStage(state = state, viewModel = viewModel, modifier = Modifier.fillMaxSize())
      val error = state.videoError
      if (error != null) {
        Box(
          modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = SsDimens.HudTop)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(SsTheme.hudBg)
            .border(1.dp, SsTheme.borderHud, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(onClick = viewModel::dismissVideoError)
            .padding(horizontal = SsDimens.HudPaddingH, vertical = SsDimens.HudPaddingV),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = error,
            style = SsType.HudLabel,
            color = SsTheme.danger,
            maxLines = 2,
          )
        }
      }
      if (state.showParamMenu && state.edit.activeTool != null) {
        ParamMenuOverlay(
          state = state,
          viewModel = viewModel,
          modifier = Modifier.align(Alignment.Center),
        )
      }
    }
    if (state.edit.activeTool != null) {
      ActiveToolDock(
        state = state,
        viewModel = viewModel,
        compact = compact,
      )
    } else {
      VideoToolStrip(state = state, viewModel = viewModel)
    }
    KeyframeTimelineBar(state = state, viewModel = viewModel)
  }
  if (state.sheet == EditorSheet.Export) {
    VideoExportSheet(state = state, viewModel = viewModel, compact = compact)
  }
}

@Composable
private fun VideoTopBar(
  title: String,
  compact: Boolean,
  onClose: () -> Unit,
  onExport: () -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .background(SsTheme.bg)
      .height(if (compact) 48.dp else 56.dp)
      .padding(horizontal = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Box(
      modifier = Modifier
        .size(48.dp)
        .clip(RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClick = onClose),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = Icons.Outlined.Close,
        contentDescription = "Close video",
        tint = SsTheme.iconInactive,
        modifier = Modifier.size(24.dp),
      )
    }
    Text(
      text = title,
      color = SsTheme.textPrimary,
      fontSize = if (compact) 15.sp else 17.sp,
      fontWeight = FontWeight.Medium,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
    Box(
      modifier = Modifier
        .size(48.dp)
        .clip(RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClick = onExport),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = Icons.Outlined.Download,
        contentDescription = "Export video",
        tint = SsTheme.accent,
        modifier = Modifier.size(24.dp),
      )
    }
  }
}
