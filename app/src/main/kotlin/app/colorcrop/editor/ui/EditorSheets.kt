package app.colorcrop.editor.ui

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
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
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
import androidx.compose.ui.platform.LocalContext
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.engine.export.ExportFormat
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.ToolCatalog
import app.colorcrop.editor.engine.model.ToolSpec
import app.colorcrop.editor.ui.components.UiRefColors
import app.colorcrop.editor.ui.video.VideoAudioSheet
import app.colorcrop.editor.ui.video.VideoExportSheet
import app.colorcrop.editor.ui.theme.SsDimens
import app.colorcrop.editor.ui.theme.SsTheme
import app.colorcrop.editor.ui.theme.ThemeMode
import app.colorcrop.editor.ui.theme.SsType
import app.colorcrop.editor.ui.theme.ToolIcon

@Composable
fun SheetOverlay(
  state: EditorUiState,
  catalog: ToolCatalog,
  viewModel: EditorViewModel,
  compact: Boolean = false,
  themeMode: ThemeMode = ThemeMode.SYSTEM,
  onThemeModeChange: (ThemeMode) -> Unit = {},
  onImportAudio: () -> Unit = {},
  onExtractAudioFromVideo: () -> Unit = {},
) {
  val sheet = state.sheet ?: return
  // Video export / audio sheets own their own scrim + player/busy lifecycle.
  if (state.videoSession != null && sheet == EditorSheet.Export) {
    VideoExportSheet(state = state, viewModel = viewModel, compact = compact)
    return
  }
  if (state.videoSession != null && sheet == EditorSheet.VideoAudio) {
    VideoAudioSheet(
      state = state,
      viewModel = viewModel,
      onImportAudio = onImportAudio,
      onExtractAudioFromVideo = onExtractAudioFromVideo,
      compact = compact,
    )
    return
  }
  val scrim = when (sheet) {
    EditorSheet.Tools, EditorSheet.Stack, EditorSheet.VideoAudio -> SsTheme.scrimTools
    EditorSheet.Export -> SsTheme.scrimExport
    EditorSheet.SaveLook, EditorSheet.Appearance -> SsTheme.scrimDialog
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
      EditorSheet.Tools -> ToolsSheet(catalog, viewModel, compact)
      EditorSheet.Stack -> StackSheet(state, viewModel, compact)
      EditorSheet.Export -> ExportSheet(state, viewModel, compact)
      EditorSheet.SaveLook -> SaveLookDialog(state, viewModel)
      EditorSheet.Appearance -> AppearanceSheet(
        themeMode = themeMode,
        onThemeModeChange = onThemeModeChange,
        onClose = viewModel::closeSheet,
        compact = compact,
      )
      EditorSheet.VideoAudio -> Unit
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
  compact: Boolean = false,
  scrollable: Boolean = false,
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
      .background(UiRefColors.Panel)
      .border(1.dp, UiRefColors.Divider, shape)
      .consumeSheetClicks()
      .navigationBarsPadding()
      .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
      .padding(
        top = if (compact) SsDimens.Space8 else SsDimens.SheetPaddingTop,
        bottom = if (compact) SsDimens.Space10 else SsDimens.SheetPaddingBottom,
      ),
    content = content,
  )
}

@Composable
private fun SheetHeader(
  title: String,
  onClose: () -> Unit,
  compact: Boolean = false,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .height(if (compact) 44.dp else 56.dp)
      .padding(start = 16.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = title,
      style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
      color = UiRefColors.TextPrimary,
      modifier = Modifier.weight(1f),
    )
    Box(
      modifier = Modifier
        .size(48.dp)
        .clip(CircleShape)
        .clickable(role = Role.Button, onClick = onClose),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = Icons.Outlined.Close,
        contentDescription = "Close",
        tint = UiRefColors.TextSecondary,
        modifier = Modifier.size(24.dp),
      )
    }
  }
}

// ---------------------------------------------------------------------------
// Tools sheet
// ---------------------------------------------------------------------------

private val TOOL_SHEET_SECTIONS: List<Pair<String, List<String>>> = listOf(
  "Essentials" to listOf("tuneImage", "crop", "whiteBalance", "curves", "details", "dehaze"),
  "Color & LUT" to listOf("lut", "selective", "vignette", "color", "colorGrade", "blackAndWhite", "hdrScape"),
  "Focus & Retouch" to listOf("lensBlur", "healing", "brush", "portrait", "headPose", "expand", "perspective"),
  "Film & Stylize" to listOf("vintage", "grainyFilm", "retrolux", "drama", "noir", "grunge", "glamourGlow", "tonalContrast"),
  "Finish & Overlay" to listOf("doubleExposure", "overlay", "text", "frames", "bloom", "halation", "chromaticAberration"),
)

@Composable
private fun ToolsSheet(
  catalog: ToolCatalog,
  viewModel: EditorViewModel,
  compact: Boolean = false,
) {
  val byId = remember(catalog.tools) { catalog.tools.associateBy { it.id } }
  val placedIds = remember { TOOL_SHEET_SECTIONS.flatMap { it.second }.toSet() }
  val extras = remember(catalog.tools) { catalog.tools.filterNot { it.id in placedIds } }

  BottomSheet(
    modifier = Modifier.fillMaxHeight(if (compact) 0.94f else 0.84f),
    compact = compact,
  ) {
    SheetHeader(title = "Tools", onClose = viewModel::closeSheet, compact = compact)
    LazyColumn(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        .padding(horizontal = 16.dp),
      contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp),
      verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
      TOOL_SHEET_SECTIONS.forEachIndexed { idx, (sectionTitle, ids) ->
        val sectionTools = buildList {
          ids.mapNotNullTo(this) { byId[it] }
          if (idx == TOOL_SHEET_SECTIONS.lastIndex) addAll(extras)
        }
        if (sectionTools.isNotEmpty()) {
          item(key = "section_$sectionTitle") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
              Text(
                text = sectionTitle.uppercase(),
                style = TextStyle(
                  fontSize = 11.sp,
                  fontWeight = FontWeight.SemiBold,
                  letterSpacing = 1.1.sp,
                ),
                color = SsTheme.textMuted,
                modifier = Modifier.padding(start = 2.dp),
              )
              sectionTools.chunked(3).forEach { rowTools ->
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                  rowTools.forEach { spec ->
                    ToolGridCell(
                      spec = spec,
                      onClick = { viewModel.openTool(spec.id) },
                      compact = compact,
                      modifier = Modifier.weight(1f),
                    )
                  }
                  repeat(3 - rowTools.size) {
                    Spacer(modifier = Modifier.weight(1f))
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ToolGridCell(
  spec: ToolSpec,
  onClick: () -> Unit,
  compact: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val shape = RoundedCornerShape(12.dp)
  Column(
    modifier = modifier
      .heightIn(min = if (compact) 68.dp else 76.dp)
      .clip(shape)
      .background(SsTheme.surfaceCard)
      .border(1.dp, SsTheme.border, shape)
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = 6.dp, vertical = 10.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    ToolIcon(
      toolId = spec.id,
      size = 22.dp,
      tint = SsTheme.textPrimary,
    )
    Spacer(modifier = Modifier.height(6.dp))
    Text(
      text = spec.name,
      style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, lineHeight = 13.sp),
      color = SsTheme.textLabel,
      textAlign = TextAlign.Center,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.fillMaxWidth(),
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
  compact: Boolean = false,
) {
  val session = state.videoSession
  val isVideo = session != null
  val layers = state.layers
  var expandedLayerId by remember { mutableStateOf<String?>(null) }
  var pasteFeedback by remember { mutableStateOf<String?>(null) }
  val context = LocalContext.current
  val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

  BottomSheet(compact = compact) {
    SheetHeader(title = "Edit Stack", onClose = viewModel::closeSheet, compact = compact)
    if (layers.isEmpty()) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = SsDimens.Space20, vertical = SsDimens.Space24),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = if (isVideo) "Original video — no layers yet" else "Original photo — no layers yet",
          style = SsType.Body,
          color = SsTheme.textMuted,
        )
      }
    } else {
      // Original row — always first, newest-first order below.
      StackLayerRow(
        layer = EditLayer(
          id = "__original__",
          tool = "original",
          params = emptyMap(),
          enabled = true,
        ),
        name = if (isVideo) "Original video" else "Original photo",
        layerNumber = 0,
        onToggle = {},
        onEdit = {},
        onDelete = {},
        showActions = false,
      )
      LazyColumn(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = if (compact) 180.dp else 340.dp)
          .padding(horizontal = SsDimens.Space14),
        verticalArrangement = Arrangement.spacedBy(SsDimens.Space8),
      ) {
        itemsIndexed(
          items = layers.asReversed(),
          key = { _, layer -> layer.id },
        ) { reversedIndex, layer ->
          val originalIndex = layers.lastIndex - reversedIndex
          val layerNumber = originalIndex + 1
          val keyCount = if (session != null) {
            session.keyframes.filter { it.layerId == layer.id }.sumOf { it.keyframes.size } +
              session.maskKeyframes[layer.id].orEmpty().size
          } else {
            0
          }
          val layerLabel = if (isVideo && keyCount > 0) {
            if (keyCount == 1) "Layer $layerNumber · 1 keyframe" else "Layer $layerNumber · $keyCount keyframes"
          } else {
            "Layer $layerNumber"
          }
          val maskable = app.colorcrop.editor.engine.model.LayerMaskSupport.isMaskableTool(layer.tool)
          val hasMask = app.colorcrop.editor.engine.model.LayerMaskSupport.hasActiveMask(layer.mask)
          StackLayerRow(
            layer = layer,
            name = state.toolName(layer.tool),
            layerNumber = layerNumber,
            layerLabel = layerLabel,
            expanded = expandedLayerId == layer.id,
            hasMask = hasMask,
            hasKeyframes = isVideo && keyCount > 0,
            maskable = maskable,
            onRowClick = {
              expandedLayerId = if (expandedLayerId == layer.id) null else layer.id
            },
            onToggle = { viewModel.toggleLayer(originalIndex) },
            onEdit = { viewModel.reopenLayer(originalIndex) },
            onMask = { viewModel.openLayerMask(originalIndex) },
            onDelete = {
              if (expandedLayerId == layer.id) expandedLayerId = null
              viewModel.deleteLayer(originalIndex)
            },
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
      // Copy/paste stack JSON and saved Looks are photo-only features.
      if (!isVideo && layers.isNotEmpty()) {
        StackIconButton(
          icon = Icons.Outlined.ContentCopy,
          contentDescription = "Copy stack JSON",
          enabled = true,
          onClick = {
            val json = viewModel.copyStack()
            val clip = ClipData.newPlainText("colorcrop-stack", json)
            clipboard.setPrimaryClip(clip)
            pasteFeedback = "Stack copied to clipboard"
          },
          tint = SsTheme.accent,
        )
        StackIconButton(
          icon = Icons.Outlined.ContentPaste,
          contentDescription = "Paste stack JSON",
          enabled = true,
          onClick = {
            val clip = clipboard.primaryClip
            val text = clip?.getItemAt(0)?.text?.toString()
            val ok = if (text.isNullOrBlank()) false else viewModel.pasteStack(text)
            pasteFeedback = if (ok) "Stack pasted" else "Invalid stack JSON"
          },
          tint = SsTheme.accent,
        )
        val pill = RoundedCornerShape(SsDimens.RadiusPill)
        Box(
          modifier = Modifier
            .clip(pill)
            .background(SsTheme.accentDim)
            .border(1.dp, SsTheme.accent, pill)
            .clickable(role = Role.Button) { viewModel.openSaveLookDialog() }
            .padding(horizontal = SsDimens.Space16, vertical = SsDimens.Space10),
        ) {
          Text(text = "Save as Look", style = SsType.BodyStrong, color = SsTheme.accent)
        }
      }
    }
    pasteFeedback?.let { msg ->
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = SsDimens.Space14, vertical = SsDimens.Space8),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (msg == "Stack pasted") SsTheme.successBg else SsTheme.surfaceClose)
            .border(1.dp, if (msg == "Stack pasted") SsTheme.success else SsTheme.borderClose, RoundedCornerShape(SsDimens.RadiusPill))
            .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space6),
        ) {
          Text(
            text = msg,
            style = SsType.BodyStrong,
            color = if (msg == "Stack pasted") SsTheme.success else SsTheme.danger,
          )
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
  layerLabel: String = "Layer $layerNumber",
  showActions: Boolean = true,
  expanded: Boolean = false,
  hasMask: Boolean = false,
  hasKeyframes: Boolean = false,
  maskable: Boolean = true,
  onRowClick: () -> Unit = {},
  onMask: () -> Unit = {},
) {
  val shape = RoundedCornerShape(SsDimens.Radius12)
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .clip(shape)
      .background(if (expanded && showActions) SsTheme.rowSelected else SsTheme.surfaceCard)
      .border(1.dp, if (expanded && showActions) SsTheme.accent.copy(alpha = 0.55f) else SsTheme.border, shape),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .then(if (showActions) Modifier.clickable(role = Role.Button, onClick = onRowClick) else Modifier)
        .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space10),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space4),
    ) {
      ToolIcon(
        toolId = layer.tool,
        size = SsDimens.LayersIconSize,
        tint = if (layer.enabled) SsTheme.textPrimary else SsTheme.textMuted,
      )
      Column(modifier = Modifier.weight(1f).padding(start = SsDimens.Space4)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
        ) {
          Text(
            text = name,
            style = SsType.BodyStrong,
            color = if (layer.enabled) SsTheme.textPrimary else SsTheme.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (hasMask) {
            Row(
              modifier = Modifier
                .clip(RoundedCornerShape(SsDimens.RadiusPill))
                .background(SsTheme.accentDim)
                .border(0.5.dp, SsTheme.accent.copy(alpha = 0.7f), RoundedCornerShape(SsDimens.RadiusPill))
                .padding(horizontal = 6.dp, vertical = 1.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Icon(
                imageVector = Icons.Outlined.Brush,
                contentDescription = "Masked layer",
                tint = SsTheme.accent,
                modifier = Modifier.size(10.dp),
              )
              Text(
                text = "Mask",
                style = TextStyle(fontSize = 9.sp, fontWeight = FontWeight.SemiBold),
                color = SsTheme.accent,
              )
            }
          }
          if (hasKeyframes) {
            Box(
              modifier = Modifier
                .clip(RoundedCornerShape(SsDimens.RadiusPill))
                .background(SsTheme.accentDim)
                .border(0.5.dp, SsTheme.accent.copy(alpha = 0.7f), RoundedCornerShape(SsDimens.RadiusPill))
                .padding(horizontal = 6.dp, vertical = 1.dp),
            ) {
              Text(
                text = "◆",
                style = TextStyle(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                color = SsTheme.accent,
              )
            }
          }
        }
        Text(
          text = layerLabel,
          style = SsType.QuickLabel,
          color = SsTheme.textSub,
        )
      }
      if (showActions) {
        StackIconButton(
          icon = Icons.Outlined.RemoveRedEye,
          contentDescription = if (layer.enabled) "Disable layer" else "Enable layer",
          enabled = true,
          tint = if (layer.enabled) SsTheme.textPrimary else SsTheme.textMuted,
          onClick = onToggle,
        )
      }
    }
    if (showActions && expanded) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(0.5.dp)
          .background(SsTheme.divider),
      )
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = SsDimens.Space8, vertical = SsDimens.Space4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
      ) {
        StackInlineAction(
          icon = Icons.Outlined.Edit,
          label = "Edit",
          tint = SsTheme.textPrimary,
          onClick = onEdit,
        )
        if (maskable) {
          StackInlineAction(
            icon = Icons.Outlined.Brush,
            label = "Mask",
            tint = if (hasMask) SsTheme.accent else SsTheme.textPrimary,
            onClick = onMask,
          )
        }
        StackInlineAction(
          icon = Icons.Outlined.Delete,
          label = "Delete",
          tint = SsTheme.danger,
          onClick = onDelete,
        )
      }
    }
  }
}

@Composable
private fun StackInlineAction(
  icon: ImageVector,
  label: String,
  tint: Color,
  onClick: () -> Unit,
) {
  Row(
    modifier = Modifier
      .heightIn(min = 48.dp)
      .clip(RoundedCornerShape(SsDimens.Radius8))
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space8),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
  ) {
    Icon(
      imageVector = icon,
      contentDescription = label,
      tint = tint,
      modifier = Modifier.size(16.dp),
    )
    Text(
      text = label,
      style = SsType.QuickLabel,
      color = tint,
    )
  }
}

@Composable
private fun StackIconButton(
  icon: ImageVector,
  contentDescription: String,
  enabled: Boolean,
  onClick: () -> Unit,
  tint: Color = SsTheme.textLabel,
) {
  Box(
    modifier = Modifier
      .size(48.dp)
      .clip(CircleShape)
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = contentDescription,
      tint = if (enabled) tint else SsTheme.textSub,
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
  compact: Boolean = false,
) {
  val exporting = state.export is ExportUiState.Progress
  BottomSheet(compact = compact, scrollable = compact) {
    SheetHeader(title = "Export", onClose = viewModel::closeSheet, compact = compact)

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
        Text(text = "Quality", style = SsType.Body, color = SsTheme.textMuted)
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
        color = SsTheme.textSub,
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
          color = SsTheme.accent,
          strokeWidth = SsDimens.HudProgressStroke,
        )
        Text(text = export.message, style = SsType.Body, color = SsTheme.textLabel)
      }
      is ExportUiState.Success -> Text(
        text = export.message,
        style = SsType.BodyStrong,
        color = SsTheme.success,
        modifier = Modifier.padding(horizontal = SsDimens.SheetFilterPaddingH, vertical = SsDimens.Space8),
      )
      is ExportUiState.Error -> Text(
        text = export.message,
        style = SsType.BodyStrong,
        color = SsTheme.danger,
        modifier = Modifier.padding(horizontal = SsDimens.SheetFilterPaddingH, vertical = SsDimens.Space8),
      )
    }

    ExportActionRow(
      icon = Icons.Outlined.Download,
      title = "Save",
      subtitle = "Save to Pictures/colorCrop",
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
      .heightIn(min = 40.dp)
      .clip(shape)
      .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
      .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, shape)
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
      .padding(horizontal = SsDimens.Space14, vertical = SsDimens.Space6),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = label,
      style = SsType.BodyStrong,
      color = when {
        !enabled -> SsTheme.textSub
        selected -> SsTheme.accentContent
        else -> SsTheme.textLabel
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
      .background(SsTheme.surfaceCard)
      .border(1.dp, SsTheme.borderSoft, shape)
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
      .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space10),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(SsDimens.Space12),
  ) {
    Box(
      modifier = Modifier
        .size(SsDimens.ExportIconCircle)
        .clip(CircleShape)
        .background(SsTheme.accentDim),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (enabled) SsTheme.accent else SsTheme.textSub,
        modifier = Modifier.size(20.dp),
      )
    }
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = SsType.BodyStrong,
        color = if (enabled) SsTheme.textPrimary else SsTheme.textMuted,
      )
      Text(text = subtitle, style = SsType.SampleHeading, color = SsTheme.textSub)
    }
  }
}

// ---------------------------------------------------------------------------
// Appearance sheet (System / Light / Dark)
// ---------------------------------------------------------------------------

@Composable
private fun AppearanceSheet(
  themeMode: ThemeMode,
  onThemeModeChange: (ThemeMode) -> Unit,
  onClose: () -> Unit,
  compact: Boolean = false,
) {
  BottomSheet(compact = compact) {
    SheetHeader(title = "Appearance", onClose = onClose, compact = compact)
    Text(
      text = "Theme",
      style = SsType.Body,
      color = SsTheme.textMuted,
      modifier = Modifier.padding(horizontal = SsDimens.SheetFilterPaddingH, vertical = SsDimens.Space4),
    )
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.SheetFilterPaddingH, vertical = SsDimens.Space4),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space8),
    ) {
      ThemeMode.entries.forEach { mode ->
        ThemeChip(
          label = mode.label,
          selected = themeMode == mode,
          onClick = { onThemeModeChange(mode) },
        )
      }
    }
  }
}

@Composable
private fun ThemeChip(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(SsDimens.RadiusPill)
  Box(
    modifier = Modifier
      .heightIn(min = 40.dp)
      .clip(shape)
      .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
      .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, shape)
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = SsDimens.Space16, vertical = SsDimens.Space8),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = label,
      style = SsType.BodyStrong,
      color = if (selected) SsTheme.accentContent else SsTheme.textLabel,
    )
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
      .background(SsTheme.surfacePrompt)
      .border(1.dp, SsTheme.borderSoft, shape)
      .consumeSheetClicks()
      .padding(SsDimens.Space18),
  ) {
    Text(text = "Save Custom Look", style = SsType.DialogTitle, color = SsTheme.textPrimary)
    Spacer(modifier = Modifier.height(SsDimens.Space12))
    val inputShape = RoundedCornerShape(SsDimens.Radius8)
    BasicTextField(
      value = name,
      onValueChange = { name = it },
      singleLine = true,
      textStyle = SsType.DialogInput.copy(color = SsTheme.textPrimary),
      cursorBrush = SolidColor(SsTheme.accent),
      modifier = Modifier
        .fillMaxWidth()
        .clip(inputShape)
        .background(SsTheme.surfacePromptInput)
        .border(1.dp, SsTheme.borderChip, inputShape)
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
        color = SsTheme.textMuted,
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.Radius8))
          .clickable(role = Role.Button, onClick = viewModel::closeSheet)
          .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space12),
      )
      Spacer(modifier = Modifier.width(SsDimens.Space8))
      Text(
        text = "Save",
        style = SsType.DialogActionStrong,
        color = SsTheme.accent,
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.Radius8))
          .clickable(role = Role.Button) {
            val trimmed = name.trim().ifEmpty { "Look ${state.customLooks.size + 1}" }
            viewModel.saveCustomLook(trimmed)
          }
          .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space12),
      )
    }
  }
}
