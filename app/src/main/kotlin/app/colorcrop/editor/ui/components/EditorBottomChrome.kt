package app.colorcrop.editor.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.engine.model.LookStack
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.ui.BottomTab
import app.colorcrop.editor.ui.EditorSheet
import app.colorcrop.editor.ui.EditorUiState
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.QUICK_TOOL_IDS
import app.colorcrop.editor.ui.theme.ToolIcon
import app.colorcrop.editor.ui.theme.SsTheme

@Composable
fun EditorBottomChrome(
  state: EditorUiState,
  viewModel: EditorViewModel,
  enabled: Boolean,
  compact: Boolean = false,
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(UiRefColors.Bg)
      .navigationBarsPadding(),
  ) {
    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(UiRefColors.Divider.copy(alpha = 0.55f)))
    if (enabled) {
      // Built-in presets were removed; only user-saved looks (if any) show here.
      // Saved looks are photo-only, so video hides the Styles strip entirely.
      if (state.video == null &&
        !compact &&
        state.bottomTab == BottomTab.STYLES &&
        state.customLooks.isNotEmpty()
      ) {
        LooksStrip(state = state, viewModel = viewModel)
      }
      QuickToolsStrip(state = state, viewModel = viewModel, compact = compact)
    }
    BottomTabs(state = state, viewModel = viewModel, enabled = enabled, compact = compact)
  }
}

@Composable
private fun LooksStrip(
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  val scrollState = rememberScrollState()
  val originalSelected = state.activeLookId == null
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .horizontalScroll(scrollState)
      .padding(horizontal = 16.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    OriginalLookChip(
      selected = originalSelected,
      onClick = {
        val activeId = state.activeLookId
        if (activeId != null) {
          val saved = state.customLooks.firstOrNull { LookStack.savedLookId(it.name) == activeId }
          if (saved != null) viewModel.applySavedLook(saved)
        }
      },
    )
    state.customLooks.forEach { look ->
      LookChip(
        name = look.name,
        selected = state.activeLookId == LookStack.savedLookId(look.name),
        onClick = { viewModel.applySavedLook(look) },
      )
    }
  }
}

@Composable
private fun OriginalLookChip(
  selected: Boolean,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(10.dp)
  Column(
    modifier = Modifier
      .width(60.dp)
      .clip(RoundedCornerShape(10.dp))
      .clickable(role = Role.Button, onClick = onClick)
      .padding(vertical = 2.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Box(
      modifier = Modifier
        .size(56.dp)
        .clip(shape)
        .background(UiRefColors.Panel)
        .border(if (selected) 2.dp else 1.dp, if (selected) UiRefColors.Accent else UiRefColors.Divider, shape),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        text = "Original",
        style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium),
        color = if (selected) UiRefColors.TextPrimary else UiRefColors.TextSecondary,
        textAlign = TextAlign.Center,
        maxLines = 1,
      )
    }
    Spacer(modifier = Modifier.height(2.dp))
    Text(
      text = "None",
      style = TextStyle(fontSize = 10.sp, lineHeight = 12.sp),
      color = if (selected) UiRefColors.Accent else UiRefColors.Text,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun LookChip(
  name: String,
  selected: Boolean,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(10.dp)
  Column(
    modifier = Modifier
      .width(60.dp)
      .clip(RoundedCornerShape(10.dp))
      .clickable(role = Role.Button, onClick = onClick)
      .padding(vertical = 2.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Box(
      modifier = Modifier
        .size(56.dp)
        .clip(shape)
        .background(UiRefColors.Panel)
        .border(if (selected) 2.dp else 1.dp, if (selected) UiRefColors.Accent else UiRefColors.Divider, shape),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = Icons.Outlined.AutoAwesome,
        contentDescription = null,
        tint = if (selected) UiRefColors.Accent else UiRefColors.Text,
        modifier = Modifier.size(22.dp),
      )
    }
    Spacer(modifier = Modifier.height(2.dp))
    Text(
      text = name,
      style = TextStyle(fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Medium),
      color = if (selected) UiRefColors.Accent else UiRefColors.Text,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      textAlign = TextAlign.Center,
      modifier = Modifier.fillMaxWidth(),
    )
  }
}

@Composable
private fun QuickToolsStrip(
  state: EditorUiState,
  viewModel: EditorViewModel,
  compact: Boolean = false,
) {
  val scrollState = rememberScrollState()
  val iconBox = if (compact) 40.dp else 48.dp
  val iconSize = if (compact) 20.dp else 22.dp
  val videoMode = state.video != null
  val toolIds = if (videoMode) QUICK_TOOL_IDS.filter { VideoModeSupport.isVideoTool(it) } else QUICK_TOOL_IDS
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .horizontalScroll(scrollState)
      .padding(horizontal = 16.dp, vertical = if (compact) 2.dp else 4.dp),
    horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
  ) {
    toolIds.forEach { toolId ->
      Column(
        modifier = Modifier
          .width(if (compact) 58.dp else 64.dp)
          .clip(RoundedCornerShape(12.dp))
          .clickable(role = Role.Button) { viewModel.openTool(toolId) }
          .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
      ) {
        Box(
          modifier = Modifier
            .size(iconBox)
            .clip(RoundedCornerShape(12.dp))
            .background(UiRefColors.Panel),
          contentAlignment = Alignment.Center,
        ) {
          ToolIcon(
            toolId = toolId,
            size = iconSize,
            tint = UiRefColors.TextPrimary,
          )
        }
        Text(
          text = state.toolName(toolId),
          style = TextStyle(fontSize = 10.sp, lineHeight = 12.sp),
          color = UiRefColors.TextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          textAlign = TextAlign.Center,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }
  }
}

@Composable
private fun BottomTabs(
  state: EditorUiState,
  viewModel: EditorViewModel,
  enabled: Boolean,
  compact: Boolean = false,
) {
  val videoMode = state.video != null
  val stylesSelected = !videoMode && state.bottomTab == BottomTab.STYLES && state.sheet == null
  val toolsSelected = state.sheet == EditorSheet.Tools
  val exportSelected = state.sheet == EditorSheet.Export
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .height(if (compact) 48.dp else 56.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (!videoMode) {
      BottomTabItem(
        modifier = Modifier.weight(1f).fillMaxHeight(),
        icon = Icons.Outlined.AutoAwesome,
        label = "Styles",
        selected = stylesSelected,
        enabled = enabled,
        onClick = { viewModel.selectBottomTab(BottomTab.STYLES) },
      )
    }
    BottomTabItem(
      modifier = Modifier.weight(1f).fillMaxHeight(),
      icon = Icons.Outlined.KeyboardArrowUp,
      label = "Tools",
      selected = toolsSelected,
      enabled = enabled,
      onClick = viewModel::openToolsSheet,
    )
    BottomTabItem(
      modifier = Modifier.weight(1f).fillMaxHeight(),
      icon = Icons.Outlined.Share,
      label = "Export",
      selected = exportSelected,
      enabled = enabled,
      onClick = viewModel::openExportSheet,
    )
  }
}

@Composable
private fun BottomTabItem(
  modifier: Modifier,
  icon: ImageVector,
  label: String,
  selected: Boolean,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  val tint = when {
    !enabled -> UiRefColors.Disabled
    selected -> UiRefColors.Accent
    else -> UiRefColors.InactiveTab
  }
  Column(
    modifier = modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = tint,
      modifier = Modifier.size(24.dp),
    )
    Spacer(modifier = Modifier.height(2.dp))
    Text(
      text = label,
      style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
      color = tint,
      maxLines = 1,
    )
    Spacer(modifier = Modifier.height(2.dp))
    Box(
      modifier = Modifier
        .width(18.dp)
        .height(2.dp)
        .background(if (selected) UiRefColors.Accent else Color.Transparent),
    )
  }
}
