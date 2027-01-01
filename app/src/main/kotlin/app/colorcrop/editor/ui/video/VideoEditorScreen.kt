package app.colorcrop.editor.ui.video

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.colorcrop.editor.ui.EditorSheet
import app.colorcrop.editor.ui.EditorUiState
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.SheetOverlay
import app.colorcrop.editor.ui.components.ActiveToolDock
import app.colorcrop.editor.ui.components.EditorBottomChrome
import app.colorcrop.editor.ui.components.EditorTopBar
import app.colorcrop.editor.ui.components.ParamMenuOverlay
import app.colorcrop.editor.ui.components.UiRefColors
import app.colorcrop.editor.ui.theme.SsDimens
import app.colorcrop.editor.ui.theme.SsTheme
import app.colorcrop.editor.ui.theme.SsType
import app.colorcrop.editor.ui.theme.ThemeMode

/** Motion tools that expose the contextual keyframe timeline above the dock. */
private val KEYFRAME_VIDEO_TOOLS = setOf("selective", "vignette")

/**
 * Full-screen video editing mode unified with the photo editor shell:
 * [EditorTopBar], live [VideoStage], idle [FramePickerScrubber] +
 * [EditorBottomChrome], [ActiveToolDock] with either a slim scrub strip
 * (grading tools) or the contextual [KeyframeTimelineBar] (Selective /
 * Vignette), and the shared [SheetOverlay] (filtered Tools, video Stack,
 * Appearance, and the video Export sheet). The photo path is untouched.
 */
@Composable
fun VideoEditorScreen(
  state: EditorUiState,
  viewModel: EditorViewModel,
  onOpenPhoto: () -> Unit,
  compact: Boolean = false,
  themeMode: ThemeMode = ThemeMode.SYSTEM,
  onThemeModeChange: (ThemeMode) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val activeTool = state.activeTool
  Column(modifier = modifier.fillMaxSize().background(SsTheme.bg)) {
    EditorTopBar(
      state = state,
      viewModel = viewModel,
      onOpenPhoto = onOpenPhoto,
      compact = compact,
    )
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        .background(UiRefColors.Bg),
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
      val hud = state.hudMessage
      if (hud != null) {
        Box(
          modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = if (error != null) 68.dp else SsDimens.HudTop)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(SsTheme.hudBg)
            .border(1.dp, SsTheme.accent, RoundedCornerShape(SsDimens.RadiusPill))
            .padding(horizontal = SsDimens.HudPaddingH, vertical = SsDimens.HudPaddingV),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = hud,
            style = SsType.HudValue,
            color = SsTheme.textLabel,
            maxLines = 1,
          )
        }
      }
      if (state.showParamMenu && activeTool != null) {
        ParamMenuOverlay(
          state = state,
          viewModel = viewModel,
          modifier = Modifier.align(Alignment.Center),
        )
      }
    }
    if (activeTool == null) {
      FramePickerScrubber(
        state = state,
        viewModel = viewModel,
        compact = compact,
      )
      EditorBottomChrome(
        state = state,
        viewModel = viewModel,
        enabled = true,
        compact = compact,
      )
    } else {
      // Keyframe diamonds only for motion tools; grading tools get a slim
      // play/scrub strip above the exact same ActiveToolDock.
      if (activeTool.tool in KEYFRAME_VIDEO_TOOLS) {
        KeyframeTimelineBar(state = state, viewModel = viewModel)
      } else {
        FramePickerScrubber(
          state = state,
          viewModel = viewModel,
          compact = compact,
          slim = true,
        )
      }
      ActiveToolDock(
        state = state,
        viewModel = viewModel,
        compact = compact,
      )
    }
  }
  if (state.sheet != null) {
    SheetOverlay(
      state = state,
      catalog = viewModel.catalog,
      viewModel = viewModel,
      compact = compact,
      themeMode = themeMode,
      onThemeModeChange = onThemeModeChange,
    )
  }
}
