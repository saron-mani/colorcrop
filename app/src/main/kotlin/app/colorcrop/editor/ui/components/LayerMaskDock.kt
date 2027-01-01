package app.colorcrop.editor.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import android.view.HapticFeedbackConstants
import androidx.compose.ui.platform.LocalView
import app.colorcrop.editor.ui.StageInteractions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.InvertColors
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.ui.LayerMaskEditorState
import app.colorcrop.editor.ui.MaskBrushMode
import app.colorcrop.editor.ui.theme.SsTheme

/**
 * Bottom dock for the Layer Mask (Stack Brush) editor:
 * - Brush Strength slider (0–100) with explicit `0 · Eraser` feedback;
 * - Brush Size slider (5–100);
 * - Action row: Cancel, segmented Brush / Eraser (plus Move in video mode),
 *   Invert, and Apply.
 */
@Composable
fun LayerMaskDock(
  editor: LayerMaskEditorState,
  showMoveMode: Boolean,
  onStrengthChange: (Int) -> Unit,
  onSizeChange: (Int) -> Unit,
  onModeChange: (MaskBrushMode) -> Unit,
  onInvert: () -> Unit,
  onCancel: () -> Unit,
  onApply: () -> Unit,
  compact: Boolean = false,
) {
  val strengthLabel = when {
    editor.mode == MaskBrushMode.MOVE -> "Move"
    editor.brushStrength == 0 -> "0 · Eraser"
    editor.mode == MaskBrushMode.ERASER -> "Eraser · ${editor.brushStrength}%"
    else -> "${editor.brushStrength}%"
  }
  val sliderColors = SliderDefaults.colors(
    thumbColor = SsTheme.accent,
    activeTrackColor = SsTheme.accent,
    inactiveTrackColor = SsTheme.divider,
  )

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(SsTheme.panel)
      .navigationBarsPadding(),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(0.5.dp)
        .background(SsTheme.divider),
    )

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = StageInteractions.SLIDER_SAFE_MARGIN_DP.dp, vertical = if (compact) 4.dp else 8.dp),
      verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Strength",
          style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
          color = SsTheme.textSecondary,
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
          text = strengthLabel,
          style = TextStyle(
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
          ),
          color = if (editor.brushStrength == 0 || editor.mode == MaskBrushMode.ERASER) {
            Color(0xFFF25C54)
          } else {
            SsTheme.accent
          },
        )
      }
      Slider(
        value = editor.brushStrength.toFloat(),
        onValueChange = { onStrengthChange(it.toInt()) },
        valueRange = 0f..100f,
        enabled = editor.mode != MaskBrushMode.MOVE,
        colors = sliderColors,
        modifier = Modifier.fillMaxWidth().height(if (compact) 26.dp else 30.dp),
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Brush Size",
          style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
          color = SsTheme.textSecondary,
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
          text = "${editor.brushSize}",
          style = TextStyle(
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
          ),
          color = SsTheme.textPrimary,
        )
      }
      Slider(
        value = editor.brushSize.toFloat(),
        onValueChange = { onSizeChange(it.toInt()) },
        valueRange = 5f..100f,
        enabled = editor.mode != MaskBrushMode.MOVE,
        colors = sliderColors,
        modifier = Modifier.fillMaxWidth().height(if (compact) 32.dp else 36.dp),
      )
    }

    Spacer(modifier = Modifier.height(10.dp))

    val view = LocalView.current
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .height(56.dp)
        .padding(horizontal = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      DockIconAction(
        icon = Icons.Outlined.Close,
        contentDescription = "Cancel mask",
        tint = SsTheme.iconInactive,
        onClick = onCancel,
      )

      Row(
        modifier = Modifier
          .weight(1f)
          .padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val segShape = RoundedCornerShape(10.dp)
        Row(
          modifier = Modifier
            .clip(segShape)
            .background(SsTheme.panelRaised)
            .border(1.dp, SsTheme.divider, segShape)
            .padding(2.dp),
          horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          ModeSegment(
            label = "Brush",
            icon = Icons.Outlined.Brush,
            selected = editor.mode == MaskBrushMode.BRUSH,
            onClick = { onModeChange(MaskBrushMode.BRUSH) },
          )
          ModeSegment(
            label = "Eraser",
            icon = Icons.Outlined.AutoFixHigh,
            selected = editor.mode == MaskBrushMode.ERASER,
            onClick = { onModeChange(MaskBrushMode.ERASER) },
          )
          if (showMoveMode) {
            ModeSegment(
              label = "Move",
              icon = Icons.Outlined.OpenWith,
              selected = editor.mode == MaskBrushMode.MOVE,
              onClick = { onModeChange(MaskBrushMode.MOVE) },
            )
          }
        }
      }

      DockIconAction(
        icon = Icons.Outlined.InvertColors,
        contentDescription = "Invert mask",
        tint = if (editor.draftMask.inverted) SsTheme.accent else SsTheme.iconInactive,
        onClick = onInvert,
      )

      DockIconAction(
        icon = Icons.Outlined.Check,
        contentDescription = "Apply mask",
        tint = SsTheme.accent,
        onClick = {
          view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
          onApply()
        },
      )
    }
  }
}

@Composable
private fun ModeSegment(
  label: String,
  icon: ImageVector,
  selected: Boolean,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(8.dp)
  Row(
    modifier = Modifier
      .heightIn(min = 48.dp)
      .clip(shape)
      .background(if (selected) SsTheme.accent else Color.Transparent)
      .clickable(role = Role.Tab, onClick = onClick)
      .padding(horizontal = 10.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Icon(
      imageVector = icon,
      contentDescription = label,
      tint = if (selected) SsTheme.accentContent else SsTheme.textSecondary,
      modifier = Modifier.size(16.dp),
    )
    Text(
      text = label,
      style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
      color = if (selected) SsTheme.accentContent else SsTheme.textSecondary,
      maxLines = 1,
      softWrap = false,
      overflow = TextOverflow.Clip,
    )
  }
}

@Composable
private fun DockIconAction(
  icon: ImageVector,
  contentDescription: String,
  tint: Color,
  onClick: () -> Unit,
) {
  Box(
    modifier = Modifier
      .size(48.dp)
      .clip(RoundedCornerShape(12.dp))
      .clickable(role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = contentDescription,
      tint = tint,
      modifier = Modifier.size(24.dp),
    )
  }
}
