package app.colorcrop.editor.ui.components

import app.colorcrop.editor.ui.theme.SsTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Opacity
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RemoveRedEye
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.ui.EditorUiState
import app.colorcrop.editor.ui.EditorViewModel

/** Exact surfaces/typography measured in UI_REF_SPEC.md (reference 360x800 dp). */
internal object UiRefColors {
  val Bg: Color @Composable get() = SsTheme.bg
  val Panel: Color @Composable get() = SsTheme.panel
  val PanelRaised: Color @Composable get() = SsTheme.panelRaised
  val RowSelected: Color @Composable get() = SsTheme.rowSelected
  val Divider: Color @Composable get() = SsTheme.divider
  val TextPrimary: Color @Composable get() = SsTheme.textPrimary
  val Text: Color @Composable get() = SsTheme.text
  val TextSecondary: Color @Composable get() = SsTheme.textSecondary
  val InactiveTab: Color @Composable get() = SsTheme.inactiveTab
  val IconInactive: Color @Composable get() = SsTheme.iconInactive
  val Disabled: Color @Composable get() = SsTheme.textDisabledSoft
  val Accent: Color @Composable get() = SsTheme.accent
}

@Composable
fun EditorTopBar(
  state: EditorUiState,
  viewModel: EditorViewModel,
  compact: Boolean = false,
  onAddClip: (() -> Unit)? = null,
) {
  val maskEditor = state.maskEditor
  val activeTool = state.activeTool
  val hasPhoto = state.photo != null
  val hasVideoSession = state.videoSession != null
  val multiClip = state.videoSession?.clips?.isNotEmpty() == true
  val canUndo = hasPhoto && state.canUndo
  val canRedo = hasPhoto && state.canRedo
  val layerCount = if (hasPhoto) state.layers.size else 0
  var overflowExpanded by remember { mutableStateOf(false) }

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .background(UiRefColors.Bg)
      .statusBarsPadding()
      .height(56.dp)
      .padding(horizontal = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (maskEditor != null) {
      Text(
        text = "Layer Mask",
        style = TextStyle(fontSize = if (compact) 16.sp else 18.sp, fontWeight = FontWeight.Medium),
        color = UiRefColors.TextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f).padding(start = 12.dp, end = 4.dp),
      )
      TopBarAction(
        icon = Icons.Outlined.Opacity,
        contentDescription = if (maskEditor.showOverlay) "Hide red mask overlay" else "Show red mask overlay",
        enabled = true,
        active = maskEditor.showOverlay,
        activeTint = Color(0xFFF2332E),
        onClick = viewModel::toggleMaskOverlay,
      )
      TopBarAction(
        icon = Icons.AutoMirrored.Outlined.Undo,
        contentDescription = "Undo mask stroke",
        enabled = maskEditor.canUndo,
        onClick = viewModel::undoMaskStroke,
      )
      TopBarAction(
        icon = Icons.AutoMirrored.Outlined.Redo,
        contentDescription = "Redo mask stroke",
        enabled = maskEditor.canRedo,
        onClick = viewModel::redoMaskStroke,
      )
      HoldIconButton(
        icon = Icons.Outlined.RemoveRedEye,
        contentDescription = "Hold to compare original",
        enabled = hasPhoto,
        active = state.isComparingOriginal,
        onStart = { viewModel.setCompareOriginal(true) },
        onEnd = { viewModel.setCompareOriginal(false) },
      )
    } else if (activeTool == null) {
      Box(
        modifier = Modifier
          .size(48.dp)
          .clip(RoundedCornerShape(12.dp))
          .clickable(role = Role.Button) {
            if (multiClip) viewModel.openMultiClipTimeline() else viewModel.closeProject()
          },
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
          contentDescription = if (multiClip) "Back to timeline" else "Back to projects",
          tint = UiRefColors.IconInactive,
          modifier = Modifier.size(24.dp),
        )
      }
      Row(
        modifier = Modifier.weight(1f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
      ) {
        TopBarAction(
          icon = Icons.AutoMirrored.Outlined.Undo,
          contentDescription = "Undo",
          enabled = canUndo,
          onClick = viewModel::undo,
        )
        LayersButton(
          count = layerCount,
          enabled = hasPhoto,
          onClick = viewModel::openStackSheet,
        )
        TopBarAction(
          icon = Icons.AutoMirrored.Outlined.Redo,
          contentDescription = "Redo",
          enabled = canRedo,
          onClick = viewModel::redo,
        )
        HoldIconButton(
          icon = Icons.Outlined.RemoveRedEye,
          contentDescription = "Hold to compare original",
          enabled = hasPhoto,
          active = state.isComparingOriginal,
          onStart = { viewModel.setCompareOriginal(true) },
          onEnd = { viewModel.setCompareOriginal(false) },
        )
        Box {
          TopBarAction(
            icon = Icons.Outlined.MoreVert,
            contentDescription = "More actions",
            enabled = true,
            onClick = { overflowExpanded = true },
          )
          DropdownMenu(
            expanded = overflowExpanded,
            onDismissRequest = { overflowExpanded = false },
            containerColor = SsTheme.panel,
          ) {
            if (hasVideoSession) {
              DropdownMenuItem(
                text = { Text("Clips & Timeline", color = SsTheme.textPrimary) },
                leadingIcon = {
                  Icon(Icons.Outlined.Movie, contentDescription = null, tint = SsTheme.iconInactive)
                },
                onClick = {
                  overflowExpanded = false
                  viewModel.openMultiClipTimeline()
                },
              )
              if (onAddClip != null) {
                DropdownMenuItem(
                  text = { Text("Add Clip", color = SsTheme.textPrimary) },
                  leadingIcon = {
                    Icon(Icons.Outlined.Add, contentDescription = null, tint = SsTheme.iconInactive)
                  },
                  onClick = {
                    overflowExpanded = false
                    onAddClip()
                  },
                )
              }
              DropdownMenuItem(
                text = { Text("Change Frame", color = SsTheme.textPrimary) },
                leadingIcon = {
                  Icon(Icons.Outlined.Movie, contentDescription = null, tint = SsTheme.iconInactive)
                },
                onClick = {
                  overflowExpanded = false
                  viewModel.openVideoFramePicker()
                },
              )
              val hasAudio = state.videoSession.audioTrack != null
              DropdownMenuItem(
                text = {
                  Text(
                    if (hasAudio) "Music / Audio •" else "Music / Audio",
                    color = if (hasAudio) SsTheme.accent else SsTheme.textPrimary,
                  )
                },
                leadingIcon = {
                  Icon(
                    Icons.Outlined.MusicNote,
                    contentDescription = null,
                    tint = if (hasAudio) SsTheme.accent else SsTheme.iconInactive,
                  )
                },
                onClick = {
                  overflowExpanded = false
                  viewModel.openVideoAudioSheet()
                },
              )
            }
            if (hasPhoto) {
              DropdownMenuItem(
                text = {
                  Text(
                    if (state.splitCompareEnabled) "Hide Split Compare" else "Split Compare",
                    color = if (state.splitCompareEnabled) SsTheme.accent else SsTheme.textPrimary,
                  )
                },
                leadingIcon = {
                  Icon(
                    Icons.Outlined.Compare,
                    contentDescription = null,
                    tint = if (state.splitCompareEnabled) SsTheme.accent else SsTheme.iconInactive,
                  )
                },
                onClick = {
                  overflowExpanded = false
                  viewModel.toggleSplitCompare()
                },
              )
            }
            DropdownMenuItem(
              text = { Text("Appearance", color = SsTheme.textPrimary) },
              leadingIcon = {
                Icon(Icons.Outlined.Palette, contentDescription = null, tint = SsTheme.iconInactive)
              },
              onClick = {
                overflowExpanded = false
                viewModel.openAppearanceSheet()
              },
            )
          }
        }
      }
    } else {
      Box(
        modifier = Modifier
          .size(48.dp)
          .clip(RoundedCornerShape(12.dp))
          .clickable(role = Role.Button, onClick = viewModel::cancelActiveTool),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Outlined.Close,
          contentDescription = "Cancel tool",
          tint = UiRefColors.IconInactive,
          modifier = Modifier.size(24.dp),
        )
      }
      Text(
        text = state.toolName(activeTool.tool),
        style = TextStyle(fontSize = if (compact) 16.sp else 18.sp, fontWeight = FontWeight.Medium),
        color = UiRefColors.TextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
      )
      HoldIconButton(
        icon = Icons.Outlined.RemoveRedEye,
        contentDescription = "Hold to compare original",
        enabled = hasPhoto,
        active = state.isComparingOriginal,
        onStart = { viewModel.setCompareOriginal(true) },
        onEnd = { viewModel.setCompareOriginal(false) },
      )
      Box(
        modifier = Modifier
          .size(48.dp)
          .clip(RoundedCornerShape(12.dp))
          .clickable(role = Role.Button) {
            viewModel.showHud("Drag horizontally to adjust · vertically for parameters")
          },
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Outlined.Info,
          contentDescription = "Help",
          tint = UiRefColors.IconInactive,
          modifier = Modifier.size(24.dp),
        )
      }
    }
  }
}

@Composable
private fun TopBarAction(
  icon: ImageVector,
  contentDescription: String,
  enabled: Boolean,
  onClick: () -> Unit,
  active: Boolean = false,
  activeTint: Color = UiRefColors.Accent,
) {
  val tint = when {
    !enabled -> UiRefColors.Disabled
    active -> activeTint
    else -> UiRefColors.IconInactive
  }
  Box(
    modifier = Modifier
      .size(48.dp)
      .clip(RoundedCornerShape(12.dp))
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = contentDescription,
      tint = tint,
      modifier = Modifier.size(22.dp),
    )
  }
}

@Composable
private fun HoldIconButton(
  icon: ImageVector,
  contentDescription: String,
  enabled: Boolean,
  active: Boolean,
  onStart: () -> Unit,
  onEnd: () -> Unit,
) {
  val tint = when {
    !enabled -> UiRefColors.Disabled
    active -> UiRefColors.Accent
    else -> UiRefColors.IconInactive
  }
  // Read the latest callbacks/state inside the gesture loop so a recomposition
  // can never leave the pointer handler bound to a stale lambda.
  val latestEnabled = rememberUpdatedState(enabled)
  val latestOnStart = rememberUpdatedState(onStart)
  val latestOnEnd = rememberUpdatedState(onEnd)
  val holdModifier = if (enabled) {
    Modifier.pointerInput(Unit) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed || !latestEnabled.value) return@awaitEachGesture
        down.consume()
        latestOnStart.value()
        try {
          // Returns on up, pointer cancel, consumption by another gesture, or
          // the pointer leaving the button bounds; always restore in finally.
          waitForUpOrCancellation()
        } finally {
          latestOnEnd.value()
        }
      }
    }
  } else {
    Modifier
  }
  Box(
    modifier = Modifier
      .size(48.dp)
      .clip(RoundedCornerShape(12.dp))
      .then(holdModifier),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = contentDescription,
      tint = tint,
      modifier = Modifier.size(22.dp),
    )
  }
}

@Composable
private fun LayersButton(
  count: Int,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  Box(
    modifier = Modifier
      .size(48.dp)
      .clip(RoundedCornerShape(12.dp))
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = Icons.Outlined.Layers,
      contentDescription = "Layers",
      tint = if (enabled) UiRefColors.IconInactive else UiRefColors.Disabled,
      modifier = Modifier.size(22.dp),
    )
    if (count > 0) {
      Box(
        modifier = Modifier
          .align(Alignment.TopEnd)
          .offset(x = (-6).dp, y = 6.dp)
          .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
          .clip(RoundedCornerShape(8.dp))
          .background(UiRefColors.Accent)
          .padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = count.toString(),
          style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Bold),
          color = SsTheme.accentContent,
        )
      }
    }
  }
}
