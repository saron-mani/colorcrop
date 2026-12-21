package app.softseed.editor

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.softseed.editor.ui.EditorScreen
import app.softseed.editor.ui.EditorViewModel
import app.softseed.editor.ui.theme.SoftseedTheme
import app.softseed.editor.ui.theme.SsBg

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Dark-only app: transparent system bars, light icons drawn over the black canvas.
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
    )
    setContent {
      SoftseedTheme {
        val factory = remember { EditorViewModel.Factory(applicationContext) }
        val viewModel: EditorViewModel = viewModel(factory = factory)
        val state by viewModel.uiState.collectAsStateWithLifecycle()
        val picker = rememberLauncherForActivityResult(
          contract = ActivityResultContracts.PickVisualMedia(),
        ) { uri ->
          if (uri != null) viewModel.openUri(uri)
        }
        val secondImagePicker = rememberLauncherForActivityResult(
          contract = ActivityResultContracts.PickVisualMedia(),
        ) { uri ->
          if (uri != null) viewModel.setSecondImageRef(uri.toString())
        }
        BackHandler(enabled = state.canHandleBack) {
          viewModel.handleBack()
        }
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(SsBg)
            .safeDrawingPadding(),
        ) {
          EditorScreen(
            state = state,
            catalog = viewModel.catalog,
            onOpenPhoto = {
              picker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
              )
            },
            onPickSecondImage = {
              secondImagePicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
              )
            },
            onOpenSample = viewModel::loadSample,
            viewModel = viewModel,
          )
        }
      }
    }
  }
}
