package app.colorcrop.editor.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Rotate90DegreesCw
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import android.view.HapticFeedbackConstants
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import app.colorcrop.editor.ui.StageInteractions
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.engine.model.CanonicalSpecs
import app.colorcrop.editor.engine.model.CurvePresets
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.AutoEnhance
import app.colorcrop.editor.engine.io.OverlayTransform
import app.colorcrop.editor.engine.lut.BuiltInLuts
import app.colorcrop.editor.engine.lut.LutPreset
import app.colorcrop.editor.engine.model.TextRangeSupport
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.engine.model.bool
import app.colorcrop.editor.engine.model.intOr
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.model.selectivePoints
import app.colorcrop.editor.engine.model.str
import app.colorcrop.editor.ui.EditorUiState
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.theme.SsDimens
import app.colorcrop.editor.ui.theme.SsTheme
import app.colorcrop.editor.ui.theme.SsType
import kotlin.math.roundToInt
// ===========================================================================
// Floating vertical parameter menu (UI_REF_SPEC §3)
// Width ~75-80% of screen, 52 dp rows, 4 dp amber bar on the active row,
// #2A2A2A active row surface, right-aligned live value.
// ===========================================================================

val ParamMenuRowHeight = 52.dp

private fun formatParamValue(param: app.colorcrop.editor.engine.model.ParamSpec, value: Double): String {
  val rounded = value.roundToInt()
  val sign = if (rounded > 0 && param.min < 0.0) "+" else ""
  return "$sign$rounded${param.unit ?: ""}"
}

@Composable
fun ParamMenuOverlay(
  state: EditorUiState,
  viewModel: EditorViewModel,
  modifier: Modifier = Modifier,
) {
  val activeTool = state.activeTool ?: return
  val spec = viewModel.catalog.tool(activeTool.tool) ?: return
  val menuIndices = viewModel.paramMenuIndices(activeTool.tool)
  val params = menuIndices.mapNotNull { spec.params.getOrNull(it) }
  if (params.isEmpty()) return
  val activeIndex = menuIndices.indexOf(viewModel.resolvedActiveParamIndex(state, activeTool.tool)).let { if (it < 0) 0 else it }
  val scrollState = rememberScrollState()
  val density = LocalDensity.current
  LaunchedEffect(activeIndex, params.size) {
    val rowPx = with(density) { ParamMenuRowHeight.toPx() }
    val target = ((activeIndex - 1).coerceAtLeast(0) * rowPx).toInt()
    scrollState.animateScrollTo(target.coerceAtMost(scrollState.maxValue))
  }
  val shape = RoundedCornerShape(12.dp)
  Column(
    modifier = modifier
      .fillMaxWidth(0.8f)
      .widthIn(min = 280.dp, max = 320.dp)
      .heightIn(max = 440.dp)
      .clip(shape)
      .background(UiRefColors.Panel)
      .border(1.dp, UiRefColors.Divider, shape)
      // Hit-test only: keeps touches on the menu from reaching the stage.
      .pointerInput(Unit) {
        awaitPointerEventScope {
          while (true) awaitPointerEvent()
        }
      }
      .verticalScroll(scrollState),
  ) {
    params.forEachIndexed { index: Int, param ->
      val isActive = index == activeIndex
      val value = viewModel.activeParamValue(param, activeTool)
      val edited = value != param.default
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .height(ParamMenuRowHeight)
          .background(if (isActive) UiRefColors.RowSelected else UiRefColors.Panel)
          .clickable(role = Role.Button) {
            viewModel.selectActiveParam(menuIndices[index])
            viewModel.closeParamMenu()
          },
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .width(4.dp)
            .fillMaxHeight()
            .background(if (isActive) UiRefColors.Accent else Color.Transparent),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
          text = param.label,
          style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal),
          color = if (isActive) UiRefColors.TextPrimary else UiRefColors.Text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = formatParamValue(param, value),
          style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
          color = when {
            isActive -> UiRefColors.TextPrimary
            edited -> UiRefColors.TextPrimary
            else -> UiRefColors.TextSecondary
          },
          maxLines = 1,
        )
        Spacer(modifier = Modifier.width(16.dp))
      }
      if (index < params.lastIndex) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(UiRefColors.Divider),
        )
      }
    }
  }
}

// ===========================================================================
// Top live param value bar + DialSlider scrub ruler (UI_REF_SPEC §3)
// 280 dp track, 4 dp #333333 rail, amber fill, 16 dp white/amber thumb.
// ===========================================================================

@Composable
private fun ActiveParamValueBar(
  state: EditorUiState,
  viewModel: EditorViewModel,
  compact: Boolean = false,
) {
  val activeTool = state.activeTool ?: return
  val spec = viewModel.catalog.tool(activeTool.tool) ?: return
  val params = spec.params
  if (params.isEmpty()) return
  val index = viewModel.resolvedActiveParamIndex(state, activeTool.tool)
  val param = params[index]
  val current = viewModel.activeParamValue(param, activeTool)
  val edited = current != param.default
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .height(if (compact) 28.dp else 36.dp)
      .padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = param.label,
      style = TextStyle(fontSize = if (compact) 12.sp else 14.sp, fontWeight = FontWeight.Medium),
      color = UiRefColors.Text,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
    Text(
      text = formatParamValue(param, current),
      style = TextStyle(
        fontSize = if (compact) 14.sp else 16.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
      ),
      color = if (edited) UiRefColors.Accent else UiRefColors.TextSecondary,
      maxLines = 1,
    )
  }
}

@Composable
private fun DialSlider(
  state: EditorUiState,
  viewModel: EditorViewModel,
  compact: Boolean = false,
) {
  val activeTool = state.activeTool ?: return
  val spec = viewModel.catalog.tool(activeTool.tool) ?: return
  val params = spec.params
  if (params.isEmpty()) return
  val index = viewModel.resolvedActiveParamIndex(state, activeTool.tool)
  val param = params[index]
  val currentParam by rememberUpdatedState(param)
  val current = viewModel.activeParamValue(param, activeTool)
  val span = param.max - param.min
  val pct = if (span > 0.0) ((current - param.min) / span).coerceIn(0.0, 1.0) else 0.0
  val density = LocalDensity.current
  val densityScale = density.density
  val view = LocalView.current
  var lastZeroSnapped by remember(activeTool.tool, param.id) { mutableStateOf(current == 0.0 && param.min < 0.0 && param.max > 0.0) }

  Column(modifier = Modifier.fillMaxWidth()) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = StageInteractions.SLIDER_SAFE_MARGIN_DP.dp, vertical = 2.dp),
      contentAlignment = Alignment.Center,
    ) {
      val ssDivider = UiRefColors.Divider
      val ssAccent = SsTheme.accent
      val ssTickMajor = SsTheme.tintTickMajor
      val ssTickMinor = SsTheme.tintTickMinor
      val ssThumb = UiRefColors.TextPrimary
      Canvas(
        modifier = Modifier
          .widthIn(max = 320.dp)
          .fillMaxWidth()
          .height(44.dp)
          .pointerInput(activeTool.tool, param.id, index, densityScale) {
            val insetPx = 8.dp.toPx()
            val trackWidthPx = size.width.toFloat()
            awaitEachGesture {
              val down = awaitFirstDown(requireUnconsumed = false)
              if (down.isConsumed) return@awaitEachGesture
              down.consume()
              val activeParamSpec = currentParam
              viewModel.setScrubbing(true)
              viewModel.beginActiveParamScrub(activeParamSpec.id)
              var moved = false
              try {
                while (true) {
                  val event = awaitPointerEvent()
                  if (event.changes.count { it.pressed } > 1) break
                  val change = event.changes.firstOrNull { it.id == down.id } ?: break
                  if (!change.pressed) {
                    change.consume()
                    break
                  }
                  val dx = change.position.x - down.position.x
                  if (kotlin.math.abs(dx) > 2f * densityScale) moved = true
                  if (dx != 0f) {
                    viewModel.scrubActiveParamBy(dx, densityScale, activeParamSpec.id)
                    val nowVal = viewModel.activeParamValue(activeParamSpec, viewModel.uiState.value.edit.activeTool)
                    val atZero = activeParamSpec.min < 0.0 && activeParamSpec.max > 0.0 && nowVal == 0.0
                    if (atZero && !lastZeroSnapped) {
                      view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    lastZeroSnapped = atZero
                  }
                  change.consume()
                }
              } finally {
                viewModel.setScrubbing(false)
                viewModel.endActiveParamScrub()
              }
              if (!moved && trackWidthPx > 2f * insetPx) {
                val localPct = ((down.position.x - insetPx) / (trackWidthPx - 2f * insetPx)).coerceIn(0f, 1f)
                val raw = activeParamSpec.min + localPct * (activeParamSpec.max - activeParamSpec.min)
                val (snappedValue, atZero) = StageInteractions.snapWithZeroDetent(
                  raw,
                  activeParamSpec.min,
                  activeParamSpec.max,
                  activeParamSpec.step,
                )
                if (atZero) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                lastZeroSnapped = atZero
                viewModel.setActiveParamValue(activeParamSpec.id, snappedValue)
              }
            }
          },
      ) {
        val centerY = size.height / 2f
        val inset = 8.dp.toPx()
        val trackStart = inset
        val trackEnd = size.width - inset
        val trackW = (trackEnd - trackStart).coerceAtLeast(1f)
        val trackH = 4.dp.toPx()
        val thumbX = trackStart + pct.toFloat() * trackW

        // Ticks: minor every step, major every 5th, 1 dp #666666.
        for (i in 0 until 41) {
          val tickX = trackStart + (i / 40f) * trackW
          val isMajor = i % 5 == 0
          val tickStart = if (compact) 5.dp.toPx() else 8.dp.toPx()
          val tickEnd = if (compact) {
            if (isMajor) 9.dp.toPx() else 7.dp.toPx()
          } else {
            if (isMajor) 13.dp.toPx() else 11.dp.toPx()
          }
          drawLine(
            color = (if (isMajor) ssTickMajor else ssTickMinor).copy(alpha = if (isMajor) 1f else 0.55f),
            start = Offset(tickX, centerY + tickStart),
            end = Offset(tickX, centerY + tickEnd),
            strokeWidth = 1.dp.toPx(),
          )
        }
        drawRoundRect(
          color = ssDivider,
          topLeft = Offset(trackStart, centerY - trackH / 2f),
          size = Size(trackW, trackH),
          cornerRadius = CornerRadius(trackH / 2f),
        )
        drawRoundRect(
          color = ssAccent,
          topLeft = Offset(trackStart, centerY - trackH / 2f),
          size = Size((thumbX - trackStart).coerceAtLeast(0f), trackH),
          cornerRadius = CornerRadius(trackH / 2f),
        )
        val thumbRadius = if (compact) 6.dp.toPx() else 8.dp.toPx()
        drawCircle(
          color = ssThumb,
          center = Offset(thumbX, centerY),
          radius = thumbRadius,
        )
        drawCircle(
          color = ssAccent,
          center = Offset(thumbX, centerY),
          radius = if (compact) 2.5.dp.toPx() else 3.dp.toPx(),
        )
      }
    }
  }
}

// ===========================================================================
// Option strips (P4.4) — hidden-param chips for each tool
// ===========================================================================

private val FRAME_COLORS: List<Pair<String, String>> = listOf(
  "White" to "#ffffff", "Cream" to "#f5f4f0", "Sand" to "#e6d5b8",
  "Grey" to "#8e8e93", "Charcoal" to "#2c2c2e", "Black" to "#000000",
)

private val TEXT_COLORS: List<Pair<String, String>> = listOf(
  "White" to "#ffffff", "Black" to "#000000", "Amber" to "#f5b800",
  "Red" to "#ff3b30", "Blue" to "#2f6bff", "Green" to "#34c759",
)

private val COLOR_BAND_NAMES: List<String> = listOf(
  "Red", "Orange", "Yellow", "Green", "Aqua", "Blue", "Purple", "Magenta",
)

private val COLOR_BAND_SWATCHES: List<Color> = listOf(
  Color(0xFFFF3B30), Color(0xFFFF9500), Color(0xFFFFE600), Color(0xFF34C759),
  Color(0xFF32ADE6), Color(0xFF2F6BFF), Color(0xFFAF52DE), Color(0xFFFF2D92),
)

private val COLOR_GRADE_ZONES: List<String> = listOf("shadows", "midtones", "highlights")
private val CURVES_CHANNELS: List<String> = listOf("rgb", "r", "g", "b")
private val TEXT_SIZE_PRESETS: List<Int> = listOf(50, 75, 100, 150, 200)

@Composable
private fun ColorPickerStrips(
  title: String,
  options: List<Pair<String, String>>,
  selected: String,
  onSelect: (String) -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Text(
      text = title,
      style = SsType.Body,
      color = SsTheme.textMuted,
      modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8),
    )
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space10),
    ) {
      options.forEach { (name, hex) ->
        val isSelected = selected.equals(hex, ignoreCase = true)
        val swatch = try {
          Color(android.graphics.Color.parseColor(hex))
        } catch (_: Throwable) {
          Color.Gray
        }
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.Space8))
            .clickable(role = Role.Button) { onSelect(hex) }
            .padding(vertical = SsDimens.Space4),
        ) {
          Box(
            modifier = Modifier
              .size(28.dp)
              .clip(CircleShape)
              .background(swatch)
              .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) SsTheme.accent else SsTheme.borderSoft,
                shape = CircleShape,
              ),
          )
          Spacer(modifier = Modifier.height(SsDimens.Space4))
          Text(
            text = name,
            style = SsType.Body,
            color = if (isSelected) SsTheme.accent else SsTheme.textMuted,
            maxLines = 1,
            softWrap = false,
          )
        }
      }
    }
  }
}

@Composable
private fun OptionStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  onPickSecondImage: (() -> Unit)?,
  onImportLut: (() -> Unit)?,
  onPickOverlayImage: (() -> Unit)?,
) {
  val activeTool = state.activeTool ?: return
  val toolId = activeTool.tool
  val params = activeTool.params

  when (toolId) {
    "color" -> ColorBandStrips(state, viewModel, params)
    "colorGrade" -> Column(modifier = Modifier.fillMaxWidth()) {
      ColorGradeZoneStrips(state, viewModel, params)
      ColorGradeWheelSliders(state, viewModel)
    }
    "blackAndWhite" -> FillModeStrips(
      title = "Colour filter",
      items = CanonicalSpecs.BLACK_AND_WHITE_FILTERS.map { it.replaceFirstChar { c -> c.uppercase() } },
      selected = params.str("filter", "neutral").replaceFirstChar { c -> c.uppercase() },
      onSelect = { label ->
        viewModel.updateDraftParams(linkedMapOf("filter" to label.lowercase()))
      },
    )
    "crop" -> CropAspectStrips(viewModel, params)
    "curves" -> CurvesStrips(state, viewModel, params)
    "lensBlur" -> FillModeStrips(
      title = "Mode",
      items = CanonicalSpecs.LENS_BLUR_MODES,
      selected = params.str("mode", "radial"),
      onSelect = { viewModel.setLensBlurMode(it) },
    )
    "grainyFilm" -> FillModeStrips(
      title = "Style",
      items = CanonicalSpecs.GRAINY_FILM_STYLE_NAMES,
      selected = CanonicalSpecs.GRAINY_FILM_STYLE_NAMES.getOrElse(params.intOr("style")) {
        CanonicalSpecs.GRAINY_FILM_STYLE_NAMES.first()
      },
      onSelect = { label ->
        viewModel.setGrainyFilmStyle(CanonicalSpecs.GRAINY_FILM_STYLE_NAMES.indexOf(label))
      },
    )
    "hdrScape", "vintage", "drama", "noir", "grunge", "retrolux" -> StyleIndexStrips(
      title = "Style",
      items = when (toolId) {
        "hdrScape" -> CanonicalSpecs.HDR_SCAPE_STYLE_NAMES
        "vintage" -> CanonicalSpecs.VINTAGE_STYLE_NAMES
        "drama" -> CanonicalSpecs.DRAMA_STYLE_NAMES
        "noir" -> CanonicalSpecs.NOIR_STYLE_NAMES
        "grunge" -> CanonicalSpecs.GRUNGE_STYLE_NAMES
        else -> CanonicalSpecs.RETROLUX_STYLE_NAMES
      },
      selectedIndex = params.intOr("style", 0),
      onSelect = { index -> viewModel.updateDraftParams(linkedMapOf("style" to index)) },
    )
    "frames" -> Column(modifier = Modifier.fillMaxWidth()) {
      StyleIndexStrips(
        title = "Style",
        items = CanonicalSpecs.FRAMES_STYLE_NAMES,
        selectedIndex = params.intOr("style", 0),
        onSelect = { index -> viewModel.updateDraftParams(linkedMapOf("style" to index)) },
      )
      ColorPickerStrips(
        title = "Frame colour",
        options = FRAME_COLORS,
        selected = params.str("color", "#f5f4f0"),
        onSelect = { hex -> viewModel.updateDraftParams(linkedMapOf("color" to hex)) },
      )
    }
    "portrait" -> StyleIndexStrips(
      title = "Style",
      items = CanonicalSpecs.PORTRAIT_PRESET_NAMES,
      selectedIndex = params.intOr("preset", 0),
      onSelect = { index -> viewModel.setPortraitPreset(index) },
    )
    "perspective" -> Column(modifier = Modifier.fillMaxWidth()) {
      FillModeStrips(
        title = "Mode",
        items = CanonicalSpecs.PERSPECTIVE_MODES,
        selected = params.str("mode", "tilt"),
        onSelect = { viewModel.updateDraftParams(linkedMapOf("mode" to it)) },
      )
      FillModeStrips(
        title = "Fill mode",
        items = CanonicalSpecs.PERSPECTIVE_FILL_MODES.keys.toList(),
        selected = params.str("fillMode"),
        onSelect = { viewModel.updateDraftParams(linkedMapOf("fillMode" to it)) },
      )
    }
    "expand" -> FillModeStrips(
      title = "Fill mode",
      items = CanonicalSpecs.EXPAND_FILL_MODES.keys.toList(),
      selected = params.str("fillMode"),
      onSelect = { viewModel.updateDraftParams(linkedMapOf("fillMode" to it)) },
    )
    "brush" -> BrushStrips(state, viewModel, params)
    "healing" -> HealingStrips(state, viewModel, params)
    "text" -> TextStrips(state, viewModel, params)
    "doubleExposure" -> DoubleExposureStrips(state, viewModel, params, onPickSecondImage)
    "lut" -> LutPresetStrips(state, viewModel, params, onImportLut)
    "overlay" -> OverlayStrips(params, viewModel, onPickOverlayImage)
    else -> Unit
  }
}

@Composable
private fun StyleIndexStrips(
  title: String,
  items: List<String>,
  selectedIndex: Int,
  onSelect: (Int) -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Text(
      text = title,
      style = SsType.Body,
      color = SsTheme.textMuted,
      modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8),
    )
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      items.forEachIndexed { index, label ->
        val selected = index == selectedIndex
        Box(
          modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
            .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { onSelect(index) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = label,
            style = SsType.BodyStrong,
            color = if (selected) SsTheme.accentContent else SsTheme.textLabel,
            maxLines = 1,
            softWrap = false,
          )
        }
      }
    }
  }
}

@Composable
private fun ColorBandStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.colorcrop.editor.engine.model.JsonMap,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState())
      .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
    horizontalArrangement = Arrangement.spacedBy(SsDimens.Space10),
  ) {
    (0 until CanonicalSpecs.COLOR_BAND_COUNT).forEach { band ->
      val selected = state.activeColorBand == band
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.Space8))
          .clickable(role = Role.Button) { viewModel.setColorBand(band) }
          .padding(vertical = SsDimens.Space4),
      ) {
        Box(
          modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(COLOR_BAND_SWATCHES.getOrElse(band) { Color.Gray })
            .border(
              width = if (selected) 2.dp else 1.dp,
              color = if (selected) SsTheme.accent else SsTheme.borderSoft,
              shape = CircleShape,
            ),
        )
        Spacer(modifier = Modifier.height(SsDimens.Space4))
        Text(
          text = COLOR_BAND_NAMES.getOrElse(band) { "" },
          style = SsType.Body,
          color = if (selected) SsTheme.accent else SsTheme.textMuted,
          maxLines = 1,
          softWrap = false,
        )
      }
    }
  }
}

@Composable
private fun ColorGradeWheelSliders(
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  val zone = state.colorGradeZone
  val hue = viewModel.colorGradeZoneValue("hue", zone)
  val sat = viewModel.colorGradeZoneValue("sat", zone)
  val lum = viewModel.colorGradeZoneValue("lum", zone)
  Column(modifier = Modifier.fillMaxWidth().padding(horizontal = SsDimens.Space10)) {
    WheelSliderRow("Hue", "${hue.toInt()}°", hue.toFloat(), 0f..359f) {
      viewModel.setColorGradeZoneValue("hue", it.toDouble())
    }
    WheelSliderRow("Saturation", "${sat.toInt()}", sat.toFloat(), 0f..100f) {
      viewModel.setColorGradeZoneValue("sat", it.toDouble())
    }
    WheelSliderRow("Luminance", "${lum.toInt()}", lum.toFloat(), -100f..100f) {
      viewModel.setColorGradeZoneValue("lum", it.toDouble())
    }
  }
}

@Composable
private fun WheelSliderRow(
  label: String,
  valueText: String,
  value: Float,
  range: ClosedFloatingPointRange<Float>,
  onValueChange: (Float) -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth().height(36.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = label,
      style = SsType.Body,
      color = SsTheme.textMuted,
      modifier = Modifier.width(76.dp),
      maxLines = 1,
    )
    Slider(
      value = value.coerceIn(range.start, range.endInclusive),
      onValueChange = onValueChange,
      valueRange = range,
      modifier = Modifier.weight(1f).height(32.dp),
    )
    Text(
      text = valueText,
      style = SsType.Body,
      color = SsTheme.textLabel,
      textAlign = TextAlign.End,
      modifier = Modifier.width(44.dp),
      maxLines = 1,
    )
  }
}

@Composable
private fun CropAspectStrips(
  viewModel: EditorViewModel,
  params: app.colorcrop.editor.engine.model.JsonMap,
) {
  val selected = params.str("aspect", "free")
  Column(modifier = Modifier.fillMaxWidth()) {
    Text(
      text = "Aspect ratio",
      style = SsType.Body,
      color = SsTheme.textMuted,
      modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8),
    )
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      CanonicalSpecs.CROP_ASPECTS.forEach { aspect ->
        val isSelected = aspect == selected
        Box(
          modifier = Modifier
            .height(40.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (isSelected) SsTheme.accent else SsTheme.surfaceChip)
            .border(1.dp, if (isSelected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setCropAspect(aspect) }
            .padding(horizontal = SsDimens.Space12),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = when (aspect) {
              "free" -> "Free"
              "original" -> "Original"
              else -> aspect
            },
            style = SsType.BodyStrong,
            color = if (isSelected) SsTheme.accentContent else SsTheme.textMuted,
            maxLines = 1,
          )
        }
      }
    }
  }
}

@Composable
private fun ColorGradeZoneStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.colorcrop.editor.engine.model.JsonMap,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
    horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
  ) {
    COLOR_GRADE_ZONES.forEach { zone ->
      val selected = state.colorGradeZone == zone
      Box(
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
          .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button) { viewModel.setColorGradeZone(zone) }
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      ) {
        Text(
          text = zone.replaceFirstChar { it.uppercase() },
          style = SsType.BodyStrong,
          color = if (selected) SsTheme.accentContent else SsTheme.textLabel,
        )
      }
    }
  }
}

@Composable
private fun CurvesStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.colorcrop.editor.engine.model.JsonMap,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    // Preset chips (0..6)
    Text(text = "Preset", style = SsType.Body, color = SsTheme.textMuted, modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8))
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      (0 until CanonicalSpecs.CURVE_PRESET_COUNT).forEach { preset ->
        val selected = params.intOr("preset") == preset
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
            .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setCurvesPreset(preset) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        ) {
          Text(
            text = CurvePresets.presetName(preset),
            style = SsType.BodyStrong,
            color = if (selected) SsTheme.accentContent else SsTheme.textLabel,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
          )
        }
      }
    }

    // Channel tabs (RGB / R / G / B)
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      CURVES_CHANNELS.forEach { channel ->
        val selected = state.curvesChannel == channel
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
            .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setCurvesChannel(channel) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        ) {
          Text(
            text = channel.uppercase(),
            style = SsType.BodyStrong,
            color = if (selected) SsTheme.accentContent else SsTheme.textLabel,
          )
        }
      }
    }
  }
}

@Composable
private fun FillModeStrips(
  title: String,
  items: List<String>,
  selected: String,
  onSelect: (String) -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Text(text = title, style = SsType.Body, color = SsTheme.textMuted, modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8))
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      items.forEach { item ->
        val isSelected = item == selected
        Box(
          modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (isSelected) SsTheme.accent else SsTheme.surfaceChip)
            .border(1.dp, if (isSelected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { onSelect(item) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = item.replaceFirstChar { it.uppercase() },
            style = SsType.BodyStrong,
            color = if (isSelected) SsTheme.accentContent else SsTheme.textLabel,
          )
        }
      }
    }
  }
}

@Composable
private fun BrushStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.colorcrop.editor.engine.model.JsonMap,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Text(text = "Mode", style = SsType.Body, color = SsTheme.textMuted, modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8))
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      CanonicalSpecs.BRUSH_MODES.forEach { mode ->
        val selected = params.str("mode") == mode
        Box(
          modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
            .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setBrushMode(mode) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = mode.replaceFirstChar { it.uppercase() },
            style = SsType.BodyStrong,
            color = if (selected) SsTheme.accentContent else SsTheme.textLabel,
            maxLines = 1,
            softWrap = false,
          )
        }
      }
    }

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      val eraser = params.bool("eraser")
      Box(
        modifier = Modifier
          .heightIn(min = 40.dp)
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(if (eraser) SsTheme.accent else SsTheme.surfaceChip)
          .border(1.dp, if (eraser) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button) { viewModel.toggleBrushEraser() }
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = "Eraser",
          style = SsType.BodyStrong,
          color = if (eraser) SsTheme.accentContent else SsTheme.textLabel,
        )
      }
      val showMask = params.bool("showMask")
      Box(
        modifier = Modifier
          .heightIn(min = 40.dp)
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(if (showMask) SsTheme.accent else SsTheme.surfaceChip)
          .border(1.dp, if (showMask) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button) { viewModel.toggleBrushShowMask() }
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = "Show Mask",
          style = SsType.BodyStrong,
          color = if (showMask) SsTheme.accentContent else SsTheme.textLabel,
        )
      }
    }
  }
}

@Composable
private fun HealingStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.colorcrop.editor.engine.model.JsonMap,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      val strokeCount = (params["strokes"] as? List<*>)?.size ?: 0
      Box(
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(SsTheme.surfaceChip)
          .border(1.dp, SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button, enabled = strokeCount > 0, onClick = { viewModel.healingUndoLastStroke() })
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      ) {
        Text(
          text = "Undo stroke ($strokeCount)",
          style = SsType.BodyStrong,
          color = if (strokeCount > 0) SsTheme.textLabel else SsTheme.textMuted,
        )
      }
      Box(
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(SsTheme.surfaceClose)
          .border(1.dp, SsTheme.borderClose, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button, enabled = strokeCount > 0, onClick = { viewModel.healingClearStrokes() })
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      ) {
        Text(
          text = "Clear",
          style = SsType.BodyStrong,
          color = if (strokeCount > 0) SsTheme.danger else SsTheme.textMuted,
        )
      }
    }
  }
}

@Composable
private fun TextStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.colorcrop.editor.engine.model.JsonMap,
) {
  val rawText = params.str("text", "")
  var caption by remember(rawText) { mutableStateOf(rawText) }
  var showEditDialog by remember { mutableStateOf(false) }
  var dialogDraft by remember { mutableStateOf(rawText) }

  if (showEditDialog) {
    AlertDialog(
      onDismissRequest = { showEditDialog = false },
      containerColor = SsTheme.panel,
      title = {
        Text(
          "Edit Text",
          style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium),
          color = SsTheme.textPrimary,
        )
      },
      text = {
        OutlinedTextField(
          value = dialogDraft,
          onValueChange = { dialogDraft = it },
          minLines = 2,
          maxLines = 5,
          modifier = Modifier.fillMaxWidth(),
          textStyle = SsType.BodyStrong.copy(color = SsTheme.textPrimary),
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            caption = dialogDraft
            viewModel.setTextParam("text", dialogDraft)
            showEditDialog = false
          },
        ) {
          Text("Done", color = SsTheme.accent, fontWeight = FontWeight.SemiBold)
        }
      },
      dismissButton = {
        TextButton(onClick = { showEditDialog = false }) {
          Text("Cancel", color = SsTheme.textSecondary)
        }
      },
    )
  }

  Column(modifier = Modifier.fillMaxWidth()) {
    Text(
      text = "Text",
      style = SsType.Body,
      color = SsTheme.textMuted,
      modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8),
    )
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space8),
    ) {
      val inputShape = RoundedCornerShape(SsDimens.Radius8)
      BasicTextField(
        value = caption,
        onValueChange = { next ->
          caption = next
          viewModel.setTextParam("text", next)
        },
        singleLine = true,
        textStyle = SsType.BodyStrong.copy(color = SsTheme.textPrimary),
        cursorBrush = SolidColor(SsTheme.accent),
        modifier = Modifier
          .weight(1f)
          .heightIn(min = 42.dp)
          .clip(inputShape)
          .background(SsTheme.surfaceChip)
          .border(1.dp, SsTheme.borderSoft, inputShape)
          .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space8),
      )
      Row(
        modifier = Modifier
          .heightIn(min = 48.dp)
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(SsTheme.surfaceChip)
          .border(1.dp, SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button) {
            dialogDraft = caption
            showEditDialog = true
          }
          .padding(horizontal = SsDimens.Space12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Icon(
          imageVector = Icons.Outlined.Edit,
          contentDescription = "Edit text dialog",
          tint = SsTheme.accent,
          modifier = Modifier.size(16.dp),
        )
        Text("Edit", style = SsType.BodyStrong, color = SsTheme.textPrimary, maxLines = 1)
      }
    }
    ColorPickerStrips(
      title = "Colour",
      options = TEXT_COLORS,
      selected = params.str("color", "#ffffff"),
      onSelect = { hex -> viewModel.setTextParam("color", hex) },
    )
    Text(
      text = "Size",
      style = SsType.Body,
      color = SsTheme.textMuted,
      modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8),
    )
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      TEXT_SIZE_PRESETS.forEach { pct ->
        val selected = kotlin.math.abs(params.num("scale", 100.0) - pct) < 0.5
        Box(
          modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
            .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setTextParam("scale", pct.toDouble()) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = "$pct%",
            style = SsType.BodyStrong,
            color = if (selected) SsTheme.accentContent else SsTheme.textLabel,
            maxLines = 1,
            softWrap = false,
          )
        }
      }
    }
    Text(
      text = "Typography",
      style = SsType.Body,
      color = SsTheme.textMuted,
      modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8),
    )
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      CanonicalSpecs.TEXT_FONTS.forEach { font ->
        val selected = params.str("font") == font
        Box(
          modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
            .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setTextParam("font", font) }
            .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space6),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = TextRangeSupport.fontLabel(font),
            style = SsType.BodyStrong,
            color = if (selected) SsTheme.accentContent else SsTheme.textLabel,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      (0 until CanonicalSpecs.TEXT_STYLE_COUNT).forEach { style ->
        val selected = params.intOr("style") == style
        Box(
          modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
            .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setTextParam("style", style.toDouble()) }
            .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space6),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = TextRangeSupport.styleLabel(style),
            style = SsType.BodyStrong,
            color = if (selected) SsTheme.accentContent else SsTheme.textLabel,
            maxLines = 1,
            softWrap = false,
          )
        }
      }
    }

    val videoSession = state.videoSession
    if (videoSession != null && videoSession.durationMs > 0L) {
      val durationMs = videoSession.durationMs
      val rawStart = params.num("startMs", -1.0).toLong()
      val rawEnd = params.num("endMs", -1.0).toLong()
      val startMs = if (rawStart >= 0L) rawStart.coerceIn(0L, durationMs) else 0L
      val endMs = if (rawEnd >= 0L) rawEnd.coerceIn(startMs, durationMs) else durationMs
      val hasCustom = TextRangeSupport.hasCustomRange(params, durationMs)
      Column(modifier = Modifier.fillMaxWidth().padding(top = SsDimens.Space6)) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = StageInteractions.SLIDER_SAFE_MARGIN_DP.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = "Visible Range",
            style = SsType.Body,
            color = SsTheme.textMuted,
          )
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
              text = TextRangeSupport.formatRangeLabel(params, durationMs),
              style = SsType.BodyStrong.copy(fontFeatureSettings = "tnum"),
              color = if (hasCustom) SsTheme.accent else SsTheme.textSecondary,
            )
            if (hasCustom) {
              Text(
                text = "Full",
                style = SsType.BodyStrong,
                color = SsTheme.accent,
                modifier = Modifier
                  .clip(RoundedCornerShape(SsDimens.RadiusPill))
                  .clickable(role = Role.Button) { viewModel.clearTextVisibleRange() }
                  .padding(horizontal = 8.dp, vertical = 4.dp),
              )
            }
          }
        }
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = StageInteractions.SLIDER_SAFE_MARGIN_DP.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text("In", style = SsType.Body, color = SsTheme.textMuted, modifier = Modifier.width(28.dp))
          Slider(
            value = startMs.toFloat(),
            onValueChange = { v ->
              val nextStart = v.toLong().coerceIn(0L, endMs)
              viewModel.setTextVisibleRange(nextStart, endMs)
            },
            valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
            modifier = Modifier.weight(1f),
          )
          Text(
            VideoModeSupport.formatVideoTimecode(startMs),
            style = SsType.Body.copy(fontFeatureSettings = "tnum"),
            color = SsTheme.textSecondary,
          )
        }
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = StageInteractions.SLIDER_SAFE_MARGIN_DP.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text("Out", style = SsType.Body, color = SsTheme.textMuted, modifier = Modifier.width(28.dp))
          Slider(
            value = endMs.toFloat(),
            onValueChange = { v ->
              val nextEnd = v.toLong().coerceIn(startMs, durationMs)
              viewModel.setTextVisibleRange(startMs, nextEnd)
            },
            valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
            modifier = Modifier.weight(1f),
          )
          Text(
            VideoModeSupport.formatVideoTimecode(endMs),
            style = SsType.Body.copy(fontFeatureSettings = "tnum"),
            color = SsTheme.textSecondary,
          )
        }
      }
    }
  }
}

@Composable
private fun OverlayStrips(
  params: JsonMap,
  viewModel: EditorViewModel,
  onPickOverlayImage: (() -> Unit)?,
) {
  val hasImage = params.str("imagePath", "").isNotBlank()
  val selectedMode = params.str("blendMode", "normal")
  Column(modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space8),
    ) {
      Row(
        modifier = Modifier
          .heightIn(min = 48.dp)
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(if (hasImage) SsTheme.surfaceChip else SsTheme.accentDim)
          .border(1.dp, if (hasImage) SsTheme.borderSoft else SsTheme.accent, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(enabled = onPickOverlayImage != null, role = Role.Button) {
            onPickOverlayImage?.invoke()
          }
          .padding(horizontal = SsDimens.Space16),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(
          imageVector = Icons.Outlined.AddPhotoAlternate,
          contentDescription = null,
          tint = SsTheme.accent,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = if (hasImage) "Replace Image" else "Import Image / PNG",
          style = SsType.BodyStrong,
          color = if (hasImage) SsTheme.textPrimary else SsTheme.accent,
          maxLines = 1,
          softWrap = false,
        )
      }
      if (hasImage) {
        Text(
          text = "Drag · Pinch · Rotate",
          style = SsType.Body,
          color = SsTheme.textMuted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
    Text(
      text = "Blend mode",
      style = SsType.Body,
      color = SsTheme.textMuted,
      modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space4),
    )
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      OverlayTransform.BLEND_MODES.forEach { mode ->
        val selected = selectedMode == mode
        Box(
          modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
            .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setOverlayBlendMode(mode) }
            .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space6),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = OverlayTransform.blendDisplayName(mode),
            style = SsType.BodyStrong,
            color = if (selected) SsTheme.accentContent else SsTheme.textLabel,
            maxLines = 1,
            softWrap = false,
          )
        }
      }
    }
  }
}

@Composable
private fun DoubleExposureStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.colorcrop.editor.engine.model.JsonMap,
  onPickSecondImage: (() -> Unit)?,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    // Blend mode chips
    Text(text = "Blend mode", style = SsType.Body, color = SsTheme.textMuted, modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8))
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      CanonicalSpecs.DOUBLE_EXPOSURE_BLEND_MODES.forEach { mode ->
        val selected = params.str("blendMode") == mode
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsTheme.accent else SsTheme.surfaceChip)
            .border(1.dp, if (selected) SsTheme.accent else SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setBlendMode(mode) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        ) {
          Text(
            text = mode.replaceFirstChar { it.uppercase() },
            style = SsType.BodyStrong,
            color = if (selected) SsTheme.accentContent else SsTheme.textLabel,
            maxLines = 1,
            softWrap = false,
          )
        }
      }
    }

    // Second image picker
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(SsTheme.surfaceChip)
          .border(1.dp, SsTheme.borderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button, enabled = onPickSecondImage != null, onClick = { onPickSecondImage?.invoke() })
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      ) {
        Text(
          text = if (state.secondImageRef != null) "Second image: set" else "Pick second image",
          style = SsType.BodyStrong,
          color = if (state.secondImageRef != null) SsTheme.success else SsTheme.textLabel,
        )
      }
    }
  }
}

// ===========================================================================
// ActiveToolDock — top param value bar, DialSlider, option strips, action bar
// ===========================================================================

@Composable
private fun LutPresetStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: JsonMap,
  onImportLut: (() -> Unit)?,
) {
  val selectedId = params.str("lutId", BuiltInLuts.NONE_ID).ifBlank { BuiltInLuts.NONE_ID }
  val presets = state.lutPresets
  val custom = presets.filter { it.isCustom }
  val builtIn = presets.filterNot { it.isCustom }
  val ordered: List<LutPreset> = custom + builtIn

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState())
      .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
    horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Row(
      modifier = Modifier
        .heightIn(min = 38.dp)
        .clip(RoundedCornerShape(SsDimens.RadiusPill))
        .background(SsTheme.accentDim)
        .border(1.dp, SsTheme.accent, RoundedCornerShape(SsDimens.RadiusPill))
        .clickable(enabled = onImportLut != null, role = Role.Button) {
          onImportLut?.invoke()
        }
        .padding(horizontal = SsDimens.Space12, vertical = SsDimens.Space6),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Icon(
        imageVector = Icons.Outlined.Add,
        contentDescription = "Import .cube LUT",
        tint = SsTheme.accent,
        modifier = Modifier.size(16.dp),
      )
      Text(
        text = "Import",
        style = SsType.BodyStrong,
        color = SsTheme.accent,
        maxLines = 1,
        softWrap = false,
      )
    }

    ordered.forEach { preset ->
      val isSelected = preset.id == selectedId
      Row(
        modifier = Modifier
          .heightIn(min = 38.dp)
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(if (isSelected) SsTheme.accent else SsTheme.surfaceChip)
          .border(
            1.dp,
            if (isSelected) SsTheme.accent else SsTheme.borderSoft,
            RoundedCornerShape(SsDimens.RadiusPill),
          )
          .clickable(role = Role.Button) { viewModel.setLutPreset(preset.id) }
          .padding(
            start = SsDimens.Space12,
            end = if (preset.isCustom) SsDimens.Space6 else SsDimens.Space12,
            top = SsDimens.Space6,
            bottom = SsDimens.Space6,
          ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(
          text = preset.name,
          style = SsType.BodyStrong,
          color = if (isSelected) SsTheme.accentContent else SsTheme.textLabel,
          maxLines = 1,
          softWrap = false,
        )
        if (preset.isCustom) {
          Box(
            modifier = Modifier
              .size(22.dp)
              .clip(CircleShape)
              .clickable(role = Role.Button) { viewModel.deleteCustomLut(preset.id) },
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Outlined.Close,
              contentDescription = "Delete ${preset.name}",
              tint = if (isSelected) SsTheme.accentContent else SsTheme.textMuted,
              modifier = Modifier.size(14.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
fun ActiveToolDock(
  state: EditorUiState,
  viewModel: EditorViewModel,
  onPickSecondImage: (() -> Unit)? = null,
  onImportLut: (() -> Unit)? = null,
  onPickOverlayImage: (() -> Unit)? = null,
  compact: Boolean = false,
) {
  val activeTool = state.activeTool ?: return
  val actionIcon = if (compact) 22.dp else 24.dp

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(SsTheme.panel)
      .navigationBarsPadding(),
  ) {
    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(SsTheme.divider))
    // Live value bar pinned above the scrub ruler.
    ActiveParamValueBar(state = state, viewModel = viewModel, compact = compact)
    // DialSlider: 280 dp ruler
    DialSlider(state = state, viewModel = viewModel, compact = compact)

    // Option strips for hidden params (color bands, curves presets, etc.).
    // In compact heights they scroll inside a bounded box so the action bar
    // never gets clipped and the photo stage keeps space.
    if (compact) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 92.dp)
          .verticalScroll(rememberScrollState()),
      ) {
        OptionStrips(
          state = state,
          viewModel = viewModel,
          onPickSecondImage = onPickSecondImage,
          onImportLut = onImportLut,
          onPickOverlayImage = onPickOverlayImage,
        )
      }
    } else {
      OptionStrips(
        state = state,
        viewModel = viewModel,
        onPickSecondImage = onPickSecondImage,
        onImportLut = onImportLut,
        onPickOverlayImage = onPickOverlayImage,
      )
    }

    // Generous breathing room between slider/options and action buttons prevents misclicks.
    Spacer(modifier = Modifier.height(10.dp))

    // Action bar — 56 dp, 48 dp min hit targets on cancel / apply / center buttons.
    val dockView = LocalView.current
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .height(56.dp)
        .padding(horizontal = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Box(
        modifier = Modifier
          .size(48.dp)
          .clip(CircleShape)
          .clickable(role = Role.Button, onClick = viewModel::cancelActiveTool),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Outlined.Close,
          contentDescription = "Cancel tool",
          tint = UiRefColors.TextSecondary,
          modifier = Modifier.size(actionIcon),
        )
      }
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(
          when {
            activeTool.tool == "crop" -> SsDimens.Space6
            compact -> SsDimens.Space6
            else -> SsDimens.CenterActionsGap
          },
        ),
      ) {
        if (activeTool.tool == "crop") {
          ActionCircleButton(
            icon = Icons.Outlined.Rotate90DegreesCw,
            contentDescription = "Rotate 90°",
            background = SsTheme.surfaceCard,
            tint = SsTheme.textPrimary,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = viewModel::rotateCrop90,
          )
          val flipH = activeTool.params.bool("flipH", false)
          ActionCircleButton(
            icon = Icons.Outlined.Flip,
            contentDescription = if (flipH) "Flip horizontal (on)" else "Flip horizontal",
            background = if (flipH) SsTheme.accent else SsTheme.surfaceCard,
            tint = if (flipH) SsTheme.accentContent else SsTheme.textPrimary,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = { viewModel.flipCrop(horizontal = true, vertical = false) },
          )
          val flipV = activeTool.params.bool("flipV", false)
          ActionCircleButton(
            icon = Icons.Outlined.Flip,
            contentDescription = if (flipV) "Flip vertical (on)" else "Flip vertical",
            background = if (flipV) SsTheme.accent else SsTheme.surfaceCard,
            tint = if (flipV) SsTheme.accentContent else SsTheme.textPrimary,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            iconRotation = 90f,
            onClick = { viewModel.flipCrop(horizontal = false, vertical = true) },
          )
          ActionCircleButton(
            icon = Icons.Outlined.SwapHoriz,
            contentDescription = "Swap aspect ratio",
            background = SsTheme.surfaceCard,
            tint = SsTheme.textPrimary,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = viewModel::swapCropRatio,
          )
          ActionCircleButton(
            icon = Icons.Outlined.Refresh,
            contentDescription = "Reset tool",
            background = SsTheme.surfaceCard,
            tint = SsTheme.textPrimary,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = viewModel::resetActiveTool,
          )
        } else if (activeTool.tool == "selective") {
          // Selective dock: + add point, hide/show points, mask, reset.
          val addMode = state.selectiveAddMode || activeTool.params.bool("addMode", true)
          ActionCircleButton(
            icon = Icons.Outlined.Add,
            contentDescription = "Add point",
            background = if (addMode) SsTheme.accent else SsTheme.successBg,
            tint = if (addMode) SsTheme.accentContent else SsTheme.success,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = { viewModel.setSelectiveAddMode(true) },
          )
          val pointsVisible = state.showSelectivePoints
          ActionCircleButton(
            icon = if (pointsVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
            contentDescription = if (pointsVisible) "Hide points" else "Show points",
            background = SsTheme.surfaceCard,
            tint = SsTheme.textPrimary,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = viewModel::toggleSelectivePoints,
          )
          val maskOn = state.showSelectiveMask
          ActionCircleButton(
            icon = Icons.Outlined.BlurOn,
            contentDescription = if (maskOn) "Hide mask" else "Show mask",
            background = if (maskOn) SsTheme.accent else SsTheme.surfaceCard,
            tint = if (maskOn) SsTheme.accentContent else SsTheme.textPrimary,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = viewModel::toggleSelectiveMask,
          )
          ActionCircleButton(
            icon = Icons.Outlined.Refresh,
            contentDescription = "Reset tool",
            background = SsTheme.surfaceCard,
            tint = SsTheme.textPrimary,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = viewModel::resetActiveTool,
          )
        } else {
          ActionCircleButton(
            icon = Icons.Outlined.KeyboardArrowUp,
            contentDescription = "Parameter list",
            background = SsTheme.surfaceCard,
            tint = SsTheme.textPrimary,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = viewModel::toggleParamMenu,
          )
          if (activeTool.tool == "whiteBalance") {
            ActionCircleButton(
              icon = Icons.Outlined.AutoAwesome,
              contentDescription = "Auto white balance",
              background = SsTheme.surfaceCard,
              tint = SsTheme.textPrimary,
              size = SsDimens.CenterPill,
              iconSize = SsDimens.CenterPillIconSize,
              onClick = viewModel::autoWhiteBalanceActiveTool,
            )
            ActionCircleButton(
              icon = Icons.Outlined.Colorize,
              contentDescription = if (state.eyedropperActive) "Cancel eyedropper" else "Pick neutral color",
              background = if (state.eyedropperActive) SsTheme.accent else SsTheme.surfaceCard,
              tint = if (state.eyedropperActive) SsTheme.accentContent else SsTheme.textPrimary,
              size = SsDimens.CenterPill,
              iconSize = SsDimens.CenterPillIconSize,
              onClick = viewModel::toggleWhiteBalancePickMode,
            )
          } else {
            // Photo pixel Auto WB / eyedropper are unavailable on video frames;
            // video White Balance falls through to the non-destructive wand
            // values (also used by Tune Image).
            val wandParams = AutoEnhance.paramsFor(activeTool.tool)
            if (wandParams != null) {
              ActionCircleButton(
                icon = Icons.Outlined.AutoAwesome,
                contentDescription = "Auto enhance",
                background = SsTheme.surfaceCard,
                tint = SsTheme.textPrimary,
                size = SsDimens.CenterPill,
                iconSize = SsDimens.CenterPillIconSize,
                onClick = viewModel::autoWandActiveTool,
              )
            }
          }
          ActionCircleButton(
            icon = Icons.Outlined.Refresh,
            contentDescription = "Reset tool",
            background = SsTheme.surfaceCard,
            tint = SsTheme.textPrimary,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = viewModel::resetActiveTool,
          )
        }
      }
      Box(
        modifier = Modifier
          .size(48.dp)
          .clip(CircleShape)
          .clickable(role = Role.Button) {
            dockView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            viewModel.applyActiveTool()
          },
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Outlined.Check,
          contentDescription = "Apply tool",
          tint = UiRefColors.Accent,
          modifier = Modifier.size(actionIcon),
        )
      }
    }
  }
}

@Composable
private fun ActionCircleButton(
  icon: ImageVector,
  contentDescription: String,
  background: Color,
  tint: Color,
  onClick: () -> Unit,
  size: Dp = 48.dp,
  iconSize: Dp = SsDimens.ActionIconSize,
  iconRotation: Float = 0f,
) {
  val view = LocalView.current
  val hitSize = if (size < 48.dp) 48.dp else size
  Box(
    modifier = Modifier
      .size(hitSize)
      .clip(CircleShape)
      .clickable(role = Role.Button) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onClick()
      },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .size(size)
        .clip(CircleShape)
        .background(background),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        tint = tint,
        modifier = Modifier.size(iconSize).rotate(iconRotation),
      )
    }
  }
}
