package app.colorcrop.editor

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.colorcrop.editor.engine.io.SharedImageImporter
import app.colorcrop.editor.engine.video.MediaUriClassifier
import app.colorcrop.editor.engine.video.VideoMemoryTrim
import app.colorcrop.editor.ui.EditorScreen
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.HomeGalleryScreen
import app.colorcrop.editor.ui.MultiClipTimelineScreen
import app.colorcrop.editor.ui.ProjectThumbnailCache
import app.colorcrop.editor.ui.SheetOverlay
import app.colorcrop.editor.ui.theme.ColorCropTheme
import app.colorcrop.editor.ui.theme.SsTheme
import app.colorcrop.editor.ui.theme.ThemeMode
import app.colorcrop.editor.ui.theme.ThemePreferences

class MainActivity : ComponentActivity() {
  /** Incoming ACTION_SEND / ACTION_EDIT media URI, handled once by Compose. */
  private val incomingShareUri = mutableStateOf<PendingIncomingUri?>(null)

  /** A shared incoming media URI plus whether it is a video. */
  private data class PendingIncomingUri(val uri: Uri, val isVideo: Boolean)

  /** Current ViewModel, used by the memory-pressure hooks. */
  private var editorViewModel: EditorViewModel? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    handleIncomingIntent(intent)
    setContent {
      val appContext = applicationContext
      var themeMode by remember { mutableStateOf(ThemePreferences.load(appContext)) }
      val dark = themeMode.isDark(isSystemInDarkTheme())
      // System bar icons follow the resolved theme: light icons on dark chrome,
      // dark icons on light chrome, transparent bars over the app background.
      DisposableEffect(dark) {
        enableEdgeToEdge(
          statusBarStyle = if (dark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
          } else {
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
          },
          navigationBarStyle = if (dark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
          } else {
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
          },
        )
        onDispose {}
      }
      ColorCropTheme(dark = dark) {
        val factory = remember { EditorViewModel.Factory(applicationContext) }
        val viewModel: EditorViewModel = viewModel(factory = factory)
        DisposableEffect(viewModel) {
          editorViewModel = viewModel
          onDispose {
            if (editorViewModel === viewModel) editorViewModel = null
          }
        }
        val state by viewModel.uiState.collectAsStateWithLifecycle()
        val projects by viewModel.recentProjects.collectAsStateWithLifecycle()
        val picker = rememberLauncherForActivityResult(
          contract = ActivityResultContracts.PickVisualMedia(),
        ) { uri ->
          if (uri != null) {
            if (MediaUriClassifier.isVideo(applicationContext, uri)) viewModel.openVideo(uri) else viewModel.openUri(uri)
          }
        }
        val multiClipPicker = rememberLauncherForActivityResult(
          contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10),
        ) { uris ->
          if (uris.isNotEmpty()) viewModel.openMultiClipVideos(uris)
        }
        val addClipPicker = rememberLauncherForActivityResult(
          contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10),
        ) { uris ->
          if (uris.isNotEmpty()) viewModel.addVideoClipUris(uris)
        }
        val secondImagePicker = rememberLauncherForActivityResult(
          contract = ActivityResultContracts.PickVisualMedia(),
        ) { uri ->
          if (uri != null) viewModel.setSecondImageRef(uri.toString())
        }
        val lutPicker = rememberLauncherForActivityResult(
          contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
          if (uri != null) viewModel.importLutUri(uri)
        }
        val overlayImagePicker = rememberLauncherForActivityResult(
          contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
          if (uri != null) viewModel.importOverlayImage(uri)
        }
        val audioPicker = rememberLauncherForActivityResult(
          contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
          if (uri != null) viewModel.importVideoAudioUri(uri)
        }
        val extractAudioVideoPicker = rememberLauncherForActivityResult(
          contract = ActivityResultContracts.PickVisualMedia(),
        ) { uri ->
          if (uri != null) viewModel.extractAudioFromVideoUri(uri)
        }
        // Copy a shared image into app cache, then open it straight in the editor.
        // Shared videos open directly (no cache copy).
        val pendingShare by incomingShareUri
        LaunchedEffect(pendingShare) {
          val incoming = pendingShare ?: return@LaunchedEffect
          val uri = incoming.uri
          if (incoming.isVideo) {
            viewModel.openVideo(uri)
          } else {
            // Copy first, then clear the keyed state: clearing before the copy
            // would recompose this effect and cancel the import coroutine.
            val imported = SharedImageImporter.importToCache(applicationContext, uri)
            if (imported != null) {
              viewModel.openUri(imported.uri)
            } else {
              viewModel.showPhotoError("Could not open shared image")
            }
          }
          incomingShareUri.value = null
        }
        val openMediaPicker = {
          picker.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
          )
        }
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(SsTheme.bg)
            .safeDrawingPadding(),
        ) {
          if (state.timelineVisible) {
            BackHandler(enabled = state.canHandleBack) {
              viewModel.handleBack()
            }
            Box(modifier = Modifier.fillMaxSize()) {
              MultiClipTimelineScreen(
                state = state,
                viewModel = viewModel,
                onBack = viewModel::closeTimelineProject,
                onAddClip = {
                  addClipPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
                  )
                },
              )
              if (state.sheet != null) {
                SheetOverlay(
                  state = state,
                  catalog = viewModel.catalog,
                  viewModel = viewModel,
                  onImportAudio = {
                    audioPicker.launch(arrayOf("audio/*"))
                  },
                  onExtractAudioFromVideo = {
                    extractAudioVideoPicker.launch(
                      PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
                    )
                  },
                )
              }
            }
          } else if (state.photo == null && state.pendingVideoPicker == null) {
            // Recent Edits / Projects Home Gallery.
            HomeGalleryScreen(
              projects = projects,
              viewModel = viewModel,
              onOpenProject = viewModel::openProject,
              onOpenPhoto = openMediaPicker,
              onOpenMultiClipVideos = {
                multiClipPicker.launch(
                  PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
                )
              },
              onOpenSample = viewModel::loadSample,
              dark = dark,
              onToggleTheme = {
                val next = if (dark) ThemeMode.LIGHT else ThemeMode.DARK
                themeMode = next
                ThemePreferences.save(appContext, next)
              },
              errorMessage = state.photoError ?: state.videoError,
              onDismissError = viewModel::dismissError,
              loading = state.loadingPhoto,
            )
          } else {
            BackHandler(enabled = state.canHandleBack) {
              viewModel.handleBack()
            }
            EditorScreen(
              state = state,
              catalog = viewModel.catalog,
              onOpenPhoto = openMediaPicker,
              onPickSecondImage = {
                secondImagePicker.launch(
                  PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
              },
              onImportLut = {
                lutPicker.launch(arrayOf("*/*"))
              },
              onPickOverlayImage = {
                overlayImagePicker.launch(arrayOf("image/*"))
              },
              onImportAudio = {
                audioPicker.launch(arrayOf("audio/*"))
              },
              onExtractAudioFromVideo = {
                extractAudioVideoPicker.launch(
                  PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
                )
              },
              onAddClip = {
                addClipPicker.launch(
                  PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
                )
              },
              onOpenSample = viewModel::loadSample,
              viewModel = viewModel,
              themeMode = themeMode,
              onThemeModeChange = { mode: ThemeMode ->
                themeMode = mode
                ThemePreferences.save(appContext, mode)
              },
            )
          }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIncomingIntent(intent)
  }

  /** Drops non-essential video caches under system memory pressure. */
  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    if (VideoMemoryTrim.shouldTrimCaches(level)) ProjectThumbnailCache.trim()
    editorViewModel?.onTrimMemory(level)
  }

  /** Older low-memory callback: treat it as the strongest trim level. */
  override fun onLowMemory() {
    super.onLowMemory()
    editorViewModel?.onTrimMemory(VideoMemoryTrim.LEVEL_LOW_MEMORY)
  }

  /** Accepts image/video shares (ACTION_SEND) and edits (ACTION_EDIT) via EXTRA_STREAM or data. */
  private fun handleIncomingIntent(intent: Intent?) {
    intent ?: return
    val action = intent.action
    if (action != Intent.ACTION_SEND && action != Intent.ACTION_EDIT) return
    val mime = intent.type
    val isVideo = mime?.startsWith("video/") == true
    if (!isVideo && (mime == null || !mime.startsWith("image/"))) return
    val stream = extractStreamUri(intent)
    val uri = if (action == Intent.ACTION_SEND) stream ?: intent.data else intent.data ?: stream
    if (uri != null) incomingShareUri.value = PendingIncomingUri(uri, isVideo)
  }

  /** Reads EXTRA_STREAM whether a sender delivers a Parcelable Uri or a string URI. */
  private fun extractStreamUri(intent: Intent): Uri? {
    val parcelable = runCatching {
      intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    }.getOrNull()
    if (parcelable != null) return parcelable
    val asText = runCatching { intent.getStringExtra(Intent.EXTRA_STREAM) }.getOrNull()
    return asText?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
  }
}
