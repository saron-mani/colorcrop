package app.softseed.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.RemoveRedEye
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.softseed.editor.engine.export.ExportFormat
import app.softseed.editor.engine.model.EditLayer
import app.softseed.editor.engine.model.ToolCatalog
import app.softseed.editor.engine.model.ToolSpec
import app.softseed.editor.ui.theme.SsAccent
import app.softseed.editor.ui.theme.SsAccentDim
import app.softseed.editor.ui.theme.SsBg
import app.softseed.editor.ui.theme.SsBorder
import app.softseed.editor.ui.theme.SsBorderChip
import app.softseed.editor.ui.theme.SsBorderSoft
import app.softseed.editor.ui.theme.SsDanger
import app.softseed.editor.ui.theme.SsDimens
import app.softseed.editor.ui.theme.SsScrimDialog
import app.softseed.editor.ui.theme.SsScrimExport
import app.softseed.editor.ui.theme.SsScrimTools
import app.softseed.editor.ui.theme.SsSuccess
import app.softseed.editor.ui.theme.SsSurface
import app.softseed.editor.ui.theme.SsSurfaceCard
import app.softseed.editor.ui.theme.SsSurfaceChip
import app.softseed.editor.ui.theme.SsSurfaceIcon
import app.softseed.editor.ui.theme.SsSurfaceInput
import app.softseed.editor.ui.theme.SsSurfacePrompt
import app.softseed.editor.ui.theme.SsSurfacePromptInput
import app.softseed.editor.ui.theme.SsSurfaceRaised
import app.softseed.editor.ui.theme.SsTextLabel
import app.softseed.editor.ui.theme.SsTextMuted
import app.softseed.editor.ui.theme.SsTextPrimary
import app.softseed.editor.ui.theme.SsTextSub
import app.softseed.editor.ui.theme.SsTextTabAlt
import app.softseed.editor.ui.theme.SsType
import app.softseed.editor.ui.theme.ToolIcon

@Composable
fun SheetOverlay(
  state: EditorUiState,
  catalog: ToolCatalog,
  viewModel: EditorViewModel,
) {
  val sheet = state.sheet ?: return
  val scrim = when (sheet) {
    EditorSheet.Tools, EditorSheet.Stack -> SsScrimTools
    EditorSheet.Export -> SsScrimExport
    EditorSheet.SaveLook -> SsScrimDialog
  }
  val isDialog = sheet == EditorSheet.SaveLook
  val scrimInteraction = remember { MutableInteractionSource() }
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(scrim)
      .clickable(
        interactionSource = scrimInteraction,
        indication = null,
        onClick = viewModel::closeSheet,
      ),
    contentAlignment = if (isDialog) Alignment.Center else Alignment.BottomCenter,
  ) {
    when (sheet) {
      EditorSheet.Tools -> ToolsSheet(catalog, viewModel)
      EditorSheet.Stack -> StackSheet(state, viewModel)
      EditorSheet.Export -> ExportSheet(state, viewModel)
      EditorSheet.SaveLook -> SaveLookDialog(state, viewModel)
    }
  }
}

@Composable
private fun Modifier.consumeSheetClicks(): Modifier {
  val interaction = remember { MutableInteractionSource() }
  return clickable(
    interactionSource = interaction,
    indication = null,
    onClick = {},
  )
}

@Composable
private fun BottomSheet(
  modifier: Modifier = Modifier,
  content: @Composable ColumnScope.() -> Unit,
) {
  val shape = RoundedCornerShape(
    topStart = SsDimens.RadiusSheet,
    topEnd = SsDimens.RadiusSheet,
  )
  Column(
    modifier = modifier
      .fillMaxWidth()
      .clip(shape)
      .background(SsSurface)
      .border(1.dp, SsBorder, shape)
      .consumeSheetClicks()
      .padding(
        top = SsDimens.SheetPaddingTop,
        bottom = SsDimens.SheetPaddingBottom,
      ),
    content = content,
  )
}

@Composable
private fun SheetHeader(
  title: String,
  onClose: () -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(start = SsDimens.Space16, end = SsDimens.Space10, bottom = SsDimens.Space8),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = title,
      style = SsType.SectionHeading,
      color = SsTextPrimary,
      modifier = Modifier.weight(1f),
    )
    Box(
      modifier = Modifier
        .size(SsDimens.TopIconHit)
        .clip(CircleShape)
        .clickable(role = Role.Button, onClick = onClose),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = Icons.Outlined.Close,
        contentDescription = "Close",
        tint = SsTextLabel,
        modifier = Modifier.size(20.dp),
      )
    }
  }
}

// ---------------------------------------------------------------------------
// Tools sheet
// ---------------------------------------------------------------------------

@Composable
private fun ToolsSheet(
  catalog: ToolCatalog,
  viewModel: EditorViewModel,
) {
  var category by remember { mutableStateOf("ALL") }
  BottomSheet(modifier = Modifier.fillMaxHeight(SsDimens.SheetMaxHeightFraction)) {
    SheetHeader(title = "Tools", onClose = viewModel::closeSheet)
    val tabs = listOf("ALL", "REFINE", "FIX", "STYLE")
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.SheetFilterPaddingH),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space8),
    ) {
      tabs.forEach { tab ->
        val selected = category == tab
        val pill = RoundedCornerShape(SsDimens.RadiusPill)
        Box(
          modifier = Modifier
            .clip(pill)
            .background(if (selected) SsAccent else SsSurfaceRaised)
            .border(1.dp, if (selected) SsAccent else SsBorderSoft, pill)
            .clickable(role = Role.Button) { category = tab }
            .padding(
              horizontal = SsDimens.ToolTabPillPaddingH,
              vertical = SsDimens.ToolTabPillPaddingV,
            ),
        ) {
          Text(
            text = tab,
            style = SsType.TabLabel,
            color = if (selected) SsBg else SsTextTabAlt,
          )
        }
      }
    }
    Spacer(modifier = Modifier.height(SsDimens.SheetFilterPaddingBottom))
    val tools = remember(catalog, category) {
      if (category == "ALL") catalog.tools else catalog.toolsInCategory(category)
    }
    LazyVerticalGrid(
      columns = GridCells.Fixed(SsDimens.ToolGridColumns),
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        .padding(horizontal = SsDimens.ToolGridPaddingH),
      contentPadding = PaddingValues(bottom = SsDimens.ToolGridPaddingBottom),
    ) {
      items(tools, key = { it.id }) { spec ->
        ToolGridCell(spec = spec, onClick = { viewModel.openTool(spec.id) })
      }
    }
  }
}

@Composable
private fun ToolGridCell(
  spec: ToolSpec,
  onClick: () -> Unit,
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(role = Role.Button, onClick = onClick)
      .padding(
        vertical = SsDimens.ToolGridCellPaddingV,
        horizontal = SsDimens.ToolGridCellPaddingH,
      ),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Box(
      modifier = Modifier
        .size(SsDimens.ToolIconCircle)
        .clip(CircleShape)
        .background(SsSurfaceInput),
      contentAlignment = Alignment.Center,
    ) {
      ToolIcon(
        toolId = spec.id,
        size = SsDimens.ToolIconSize,
        tint = SsTextPrimary,
      )
    }
    Spacer(modifier = Modifier.height(SsDimens.ToolIconMarginBottom))
    Text(
      text = spec.name,
      style = SsType.CellLabel,
      color = SsTextLabel,
      textAlign = TextAlign.Center,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

// ---------------------------------------------------------------------------
// Stack sheet
// ---------------------------------------------------------------------------

@Composable
private fun StackSheet(
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  val layers = state.layers
  BottomSheet {
    SheetHeader(title = "Edit Stack", onClose = viewModel::closeSheet)
    if (layers.isEmpty()) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = SsDimens.Space20, vertical = SsDimens.Space24),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = "Original photo — no layers yet",
          style = SsType.Body,
          color = SsTextMuted,
        )
      }
    } else {
      LazyColumn(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 340.dp)
          .padding(horizontal = SsDimens.Space14),
        verticalArrangement = Arrangement.spacedBy(SsDimens.Space8),
      ) {
        itemsIndexed(
          items = layers.asReversed(),
          key = { _, layer -> layer.id },
        ) { reversedIndex, layer ->
          val originalIndex = layers.lastIndex - reversedIndex
          StackLayerRow(
            layer = layer,
            name = state.toolName(layer.tool),
            layerNumber = originalIndex + 1,
            onToggle = { viewModel.toggleLayer(originalIndex) },
            onEdit = { viewModel.reopenLayer(originalIndex) },
            onDelete = { viewModel.deleteLayer(originalIndex) },
          )
        }
      }
    }
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.Space14, vertical = SsDimens.Space10),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space8),
    ) {
      StackIconButton(
        icon = Icons.AutoMirrored.Outlined.Undo,
        contentDescription = "Undo",
        enabled = state.canUndo,
        onClick = viewModel::undo,
      )
      StackIconButton(
        icon = Icons.AutoMirrored.Outlined.Redo,
        contentDescription = "Redo",
        enabled = state.canRedo,
        onClick = viewModel::redo,
      )
      Spacer(modifier = Modifier.weight(1f))
      if (layers.isNotEmpty()) {
        val pill = RoundedCornerShape(SsDimens.RadiusPill)
        Box(
          modifier = Modifier
            .clip(pill)
            .background(SsAccentDim)
            .border(1.dp, SsAccent, pill)
            .clickable(role = Role.Button) { viewModel.openSaveLookDialog() }
            .padding(horizontal = SsDimens.Space16, vertical = SsDimens.Space10),
        ) {
          Text(text = "Save as Look", style = SsType.BodyStrong, color = SsAccent)
        }
      }
    }
  }
}

@Composable
private fun StackLayerRow(
  layer: EditLayer,
  name: String,
  layerNumber: Int,
  onToggle: () -> Unit,
  onEdit: () -> Unit,
  onDelete: () -> Unit,
) {
  val shape = RoundedCornerShape(SsDimens.Radius10)
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(shape)
      .background(SsSurfaceIcon)
      .border(1.dp, SsBorderSoft, shape)
      .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space10),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(SsDimens.Space4),
  ) {
    ToolIcon(
      toolId = layer.tool,
      size = SsDimens.LayersIconSize,
      tint = if (layer.enabled) SsTextPrimary else SsTextMuted,
    )
    Column(modifier = Modifier.weight(1f).padding(start = SsDimens.Space4)) {
      Text(
        text = name,
        style = SsType.BodyStrong,
        color = if (layer.enabled) SsTextPrimary else SsTextMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = "Layer $layerNumber",
        style = SsType.QuickLabel,
        color = SsTextSub,
      )
    }
    StackIconButton(
      icon = Icons.Outlined.RemoveRedEye,
      contentDescription = if (layer.enabled) "Disable layer" else "Enable layer",
      enabled = true,
      tint = if (layer.enabled) SsTextPrimary else SsTextMuted,
      onClick = onToggle,
    )
    StackIconButton(
      icon = Icons.Outlined.Edit,
      contentDescription = "Edit layer",
      enabled = true,
      onClick = onEdit,
    )
    StackIconButton(
      icon = Icons.Outlined.Delete,
      contentDescription = "Delete layer",
      enabled = true,
      tint = SsDanger,
      onClick = onDelete,
    )
  }
}

@Composable
private fun StackIconButton(
  icon: ImageVector,
  contentDescription: String,
  enabled: Boolean,
  onClick: () -> Unit,
  tint: Color = SsTextLabel,
) {
  Box(
    modifier = Modifier
      .size(SsDimens.TopIconHit)
      .clip(CircleShape)
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = contentDescription,
      tint = if (enabled) tint else SsTextSub,
      modifier = Modifier.size(18.dp),
    )
  }
}

// ---------------------------------------------------------------------------
// Export sheet
// ---------------------------------------------------------------------------

@Composable
private fun ExportSheet(
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  val exporting = state.export is ExportUiState.Progress
  BottomSheet {
    SheetHeader(title = "Export", onClose = viewModel::closeSheet)

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.SheetFilterPaddingH, vertical = SsDimens.Space4),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space8),
    ) {
      ExportFormat.Format.values().forEach { format ->
        ExportChip(
          label = format.name,
          selected = state.exportFormat == format,
          enabled = !exporting,
          onClick = { viewModel.setExportFormat(format) },
        )
      }
    }

    if (state.exportFormat != ExportFormat.Format.PNG) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = SsDimens.SheetFilterPaddingH, vertical = SsDimens.Space4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SsDimens.Space8),
      ) {
        Text(text = "Quality", style = SsType.Body, color = SsTextMuted)
        ExportFormat.QUALITIES.forEach { quality ->
          ExportChip(
            label = quality.toString(),
            selected = state.exportQuality == quality,
            enabled = !exporting,
            onClick = { viewModel.setExportQuality(quality) },
          )
        }
      }
    } else {
      Text(
        text = "PNG is lossless (quality is ignored)",
        style = SsType.SampleHeading,
        color = SsTextSub,
        modifier = Modifier.padding(horizontal = SsDimens.SheetFilterPaddingH, vertical = SsDimens.Space6),
      )
    }

    when (val export = state.export) {
      ExportUiState.Idle -> Unit
      is ExportUiState.Progress -> Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = SsDimens.SheetFilterPaddingH, vertical = SsDimens.Space8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SsDimens.HudGap),
      ) {
        CircularProgressIndicator(
          modifier = Modifier.size(SsDimens.HudProgressSize),
          color = SsAccent,
          strokeWidth = SsDimens.HudProgressStroke,
        )
        Text(text = export.message, style = SsType.Body, color = SsTextLabel)
      }
      is ExportUiState.Success -> Text(
        text = export.message,
        style = SsType.BodyStrong,
        color = SsSuccess,
        modifier = Modifier.padding(horizontal = SsDimens.SheetFilterPaddingH, vertical = SsDimens.Space8),
      )
      is ExportUiState.Error -> Text(
        text = export.message,
        style = SsType.BodyStrong,
        color = SsDanger,
        modifier = Modifier.padding(horizontal = SsDimens.SheetFilterPaddingH, vertical = SsDimens.Space8),
      )
    }

    ExportActionRow(
      icon = Icons.Outlined.Download,
      title = "Save",
      subtitle = "Save to Pictures/Softseed",
      enabled = !exporting,
      onClick = { viewModel.runExport(ExportAction.SAVE) },
    )
    ExportActionRow(
      icon = Icons.Outlined.ContentCopy,
      title = "Save a copy",
      subtitle = "Keep the original and add a new copy",
      enabled = !exporting,
      onClick = { viewModel.runExport(ExportAction.SAVE_COPY) },
    )
    ExportActionRow(
      icon = Icons.Outlined.Share,
      title = "Share",
      subtitle = "Export and open the share sheet",
      enabled = !exporting,
      onClick = { viewModel.runExport(ExportAction.SHARE) },
    )
  }
}

@Composable
private fun ExportChip(
  label: String,
  selected: Boolean,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(SsDimens.RadiusPill)
  Box(
    modifier = Modifier
      .clip(shape)
      .background(if (selected) SsAccent else SsSurfaceChip)
      .border(1.dp, if (selected) SsAccent else SsBorderSoft, shape)
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
      .padding(horizontal = SsDimens.Space14, vertical = SsDimens.Space6),
  ) {
    Text(
      text = label,
      style = SsType.BodyStrong,
      color = when {
        !enabled -> SsTextSub
        selected -> SsBg
        else -> SsTextLabel
      },
    )
  }
}

@Composable
private fun ExportActionRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(SsDimens.Radius12)
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = SsDimens.SheetFilterPaddingH, vertical = SsDimens.Space4)
      .clip(shape)
      .background(SsSurfaceCard)
      .border(1.dp, SsBorderSoft, shape)
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
      .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space10),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(SsDimens.Space12),
  ) {
    Box(
      modifier = Modifier
        .size(SsDimens.ExportIconCircle)
        .clip(CircleShape)
        .background(SsAccentDim),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (enabled) SsAccent else SsTextSub,
        modifier = Modifier.size(20.dp),
      )
    }
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = SsType.BodyStrong,
        color = if (enabled) SsTextPrimary else SsTextMuted,
      )
      Text(text = subtitle, style = SsType.SampleHeading, color = SsTextSub)
    }
  }
}

// ---------------------------------------------------------------------------
// Save custom look dialog
// ---------------------------------------------------------------------------

@Composable
private fun SaveLookDialog(
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  var name by remember { mutableStateOf("Look ${state.customLooks.size + 1}") }
  val shape = RoundedCornerShape(SsDimens.Radius14)
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = SsDimens.Space24)
      .clip(shape)
      .background(SsSurfacePrompt)
      .border(1.dp, SsBorderSoft, shape)
      .consumeSheetClicks()
      .padding(SsDimens.Space18),
  ) {
    Text(text = "Save Custom Look", style = SsType.DialogTitle, color = SsTextPrimary)
    Spacer(modifier = Modifier.height(SsDimens.Space12))
    val inputShape = RoundedCornerShape(SsDimens.Radius8)
    BasicTextField(
      value = name,
      onValueChange = { name = it },
      singleLine = true,
      textStyle = SsType.DialogInput.copy(color = SsTextPrimary),
      cursorBrush = SolidColor(SsAccent),
      modifier = Modifier
        .fillMaxWidth()
        .clip(inputShape)
        .background(SsSurfacePromptInput)
        .border(1.dp, SsBorderChip, inputShape)
        .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space10),
    )
    Spacer(modifier = Modifier.height(SsDimens.Space16))
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.End,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "Cancel",
        style = SsType.DialogAction,
        color = SsTextMuted,
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.Radius8))
          .clickable(role = Role.Button, onClick = viewModel::closeSheet)
          .padding(SsDimens.Space8),
      )
      Spacer(modifier = Modifier.width(SsDimens.Space8))
      Text(
        text = "Save",
        style = SsType.DialogActionStrong,
        color = SsAccent,
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.Radius8))
          .clickable(role = Role.Button) {
            val trimmed = name.trim().ifEmpty { "Look ${state.customLooks.size + 1}" }
            viewModel.saveCustomLook(trimmed)
          }
          .padding(SsDimens.Space8),
      )
    }
  }
}
