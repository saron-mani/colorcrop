package app.softseed.editor.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RemoveRedEye
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.softseed.editor.engine.io.ImageLoader
import app.softseed.editor.engine.io.SamplePhoto
import app.softseed.editor.engine.io.SamplePhotos
import app.softseed.editor.engine.model.QuickLooks
import app.softseed.editor.engine.model.ToolCatalog
import app.softseed.editor.ui.theme.SsAccent
import app.softseed.editor.ui.theme.SsBg
import app.softseed.editor.ui.theme.SsBgBottom
import app.softseed.editor.ui.theme.SsBgCanvas
import app.softseed.editor.ui.theme.SsBorder
import app.softseed.editor.ui.theme.SsBorderActive
import app.softseed.editor.ui.theme.SsBorderFaint
import app.softseed.editor.ui.theme.SsBorderSoft
import app.softseed.editor.ui.theme.SsBorderStrong
import app.softseed.editor.ui.theme.SsDanger
import app.softseed.editor.ui.theme.SsDimens
import app.softseed.editor.ui.theme.SsHudBg
import app.softseed.editor.ui.theme.SsSuccess
import app.softseed.editor.ui.theme.SsSurface
import app.softseed.editor.ui.theme.SsSurfaceCard
import app.softseed.editor.ui.theme.SsSurfaceIcon
import app.softseed.editor.ui.theme.SsSurfaceRaised
import app.softseed.editor.ui.theme.SsTextDisabled
import app.softseed.editor.ui.theme.SsTextHint
import app.softseed.editor.ui.theme.SsTextLabel
import app.softseed.editor.ui.theme.SsTextMuted
import app.softseed.editor.ui.theme.SsTextPrimary
import app.softseed.editor.ui.theme.SsTextQuick
import app.softseed.editor.ui.theme.SsTextSub
import app.softseed.editor.ui.theme.SsTextTab
import app.softseed.editor.ui.theme.SsType
import app.softseed.editor.ui.theme.ToolIcon
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Idle quick-tool strip order (`MIGRATION_SPEC.md` §4). */
val QUICK_TOOL_IDS: List<String> = listOf(
  "tuneImage",
  "grainyFilm",
  "selective",
  "crop",
  "healing",
  "details",
  "curves",
  "whiteBalance",
  "portrait",
  "lensBlur",
)

@Composable
fun EditorScreen(
  state: EditorUiState,
  catalog: ToolCatalog,
  onOpenPhoto: () -> Unit,
  onOpenSample: (SamplePhoto) -> Unit,
  viewModel: EditorViewModel,
  modifier: Modifier = Modifier,
) {
  Box(modifier = modifier.fillMaxSize().background(SsBg)) {
    Column(modifier = Modifier.fillMaxSize()) {
      EditorTopBar(state = state, viewModel = viewModel, onOpenPhoto = onOpenPhoto)

      Box(
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f)
          .background(SsBg),
      ) {
        when {
          state.photo == null -> EmptyStage(
            onOpenPhoto = onOpenPhoto,
            onOpenSample = onOpenSample,
          )
          else -> PhotoStage(
            state = state,
            viewModel = viewModel,
            modifier = Modifier.fillMaxSize(),
          )
        }

        val error = state.photoError ?: state.previewError
        if (error != null) {
          ErrorHud(
            message = error,
            onDismiss = viewModel::dismissError,
            modifier = Modifier
              .align(Alignment.TopCenter)
              .padding(top = SsDimens.HudTop),
          )
        }
        if (state.loadingPhoto) {
          LoadingHud(
            modifier = Modifier
              .align(Alignment.TopCenter)
              .padding(top = SsDimens.HudTop),
          )
        }
      }

      when (state.mode) {
        EditorMode.EMPTY -> BottomTabs(state = state, viewModel = viewModel, enabled = false)
        EditorMode.IDLE -> IdleBottom(state = state, viewModel = viewModel)
        EditorMode.ACTIVE_TOOL -> ActiveToolBottom(state = state, viewModel = viewModel)
      }
    }

    if (state.sheet != null) {
      SheetOverlay(
        state = state,
        catalog = catalog,
        viewModel = viewModel,
      )
    }
  }
}

// ---------------------------------------------------------------------------
// Top bar
// ---------------------------------------------------------------------------

@Composable
private fun EditorTopBar(
  state: EditorUiState,
  viewModel: EditorViewModel,
  onOpenPhoto: () -> Unit,
) {
  val activeTool = state.activeTool
  val hasPhoto = state.photo != null
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .height(SsDimens.TopBarHeight)
      .background(SsBg)
      .padding(horizontal = SsDimens.TopBarPadding),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    if (activeTool == null) {
      Row(
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.RadiusSmall))
          .clickable(role = Role.Button, onClick = onOpenPhoto)
          .padding(horizontal = SsDimens.OpenPaddingH, vertical = SsDimens.OpenPaddingV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SsDimens.TopBarGap),
      ) {
        Icon(
          imageVector = Icons.Outlined.FolderOpen,
          contentDescription = "Open photo",
          tint = SsTextPrimary,
          modifier = Modifier.size(SsDimens.OpenIconSize),
        )
        Text(text = "OPEN", style = SsType.TopBarOpen, color = SsTextPrimary)
      }
    } else {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SsDimens.ToolHeaderGap),
      ) {
        Box(
          modifier = Modifier
            .size(SsDimens.BlueDot)
            .clip(CircleShape)
            .background(app.softseed.editor.ui.theme.SsInfo),
        )
        Text(
          text = state.toolName(activeTool.tool),
          style = SsType.ToolTitle,
          color = SsTextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }

    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(SsDimens.TopRightGap),
    ) {
      if (activeTool == null) {
        TopIconButton(
          icon = Icons.AutoMirrored.Outlined.Undo,
          contentDescription = "Undo",
          enabled = hasPhoto && state.canUndo,
          onClick = viewModel::undo,
        )
        LayersButton(
          count = if (hasPhoto) state.layers.size else 0,
          enabled = hasPhoto,
          onClick = viewModel::openStackSheet,
        )
        TopIconButton(
          icon = Icons.AutoMirrored.Outlined.Redo,
          contentDescription = "Redo",
          enabled = hasPhoto && state.canRedo,
          onClick = viewModel::redo,
        )
        TopIconButton(
          icon = Icons.Outlined.Compare,
          contentDescription = "Split compare",
          enabled = hasPhoto,
          active = state.splitCompareEnabled,
          onClick = viewModel::toggleSplitCompare,
        )
        HoldIconButton(
          icon = Icons.Outlined.RemoveRedEye,
          contentDescription = "Hold to compare original",
          enabled = hasPhoto,
          active = state.isComparingOriginal,
          onStart = { viewModel.setCompareOriginal(true) },
          onEnd = { viewModel.setCompareOriginal(false) },
        )
      } else {
        HoldIconButton(
          icon = Icons.Outlined.RemoveRedEye,
          contentDescription = "Hold to compare original",
          enabled = true,
          active = state.isComparingOriginal,
          onStart = { viewModel.setCompareOriginal(true) },
          onEnd = { viewModel.setCompareOriginal(false) },
        )
        TopIconButton(
          icon = Icons.AutoMirrored.Outlined.Undo,
          contentDescription = "Undo",
          enabled = state.canUndo,
          onClick = viewModel::undo,
        )
        TopIconButton(
          icon = Icons.AutoMirrored.Outlined.Redo,
          contentDescription = "Redo",
          enabled = state.canRedo,
          onClick = viewModel::redo,
        )
        TopIconButton(
          icon = Icons.Outlined.Compare,
          contentDescription = "Split compare",
          enabled = true,
          active = state.splitCompareEnabled,
          onClick = viewModel::toggleSplitCompare,
        )
      }
    }
  }
}

@Composable
private fun TopIconButton(
  icon: ImageVector,
  contentDescription: String,
  enabled: Boolean,
  onClick: () -> Unit,
  active: Boolean = false,
) {
  val tint = when {
    !enabled -> SsTextDisabled
    active -> SsAccent
    else -> SsTextPrimary
  }
  Box(
    modifier = Modifier
      .size(SsDimens.TopIconHit)
      .clip(RoundedCornerShape(SsDimens.RadiusSmall))
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = contentDescription,
      tint = tint,
      modifier = Modifier.size(SsDimens.TopIconSize),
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
    !enabled -> SsTextDisabled
    active -> SsAccent
    else -> SsTextPrimary
  }
  val holdModifier = if (enabled) {
    Modifier.pointerInput(Unit) {
      awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false).consume()
        onStart()
        try {
          waitForUpOrCancellation()
        } finally {
          onEnd()
        }
      }
    }
  } else {
    Modifier
  }
  Box(
    modifier = Modifier
      .size(SsDimens.TopIconHit)
      .clip(RoundedCornerShape(SsDimens.RadiusSmall))
      .then(holdModifier),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = contentDescription,
      tint = tint,
      modifier = Modifier.size(SsDimens.TopIconSize),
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
      .size(SsDimens.LayersWidth, SsDimens.TopIconHit)
      .clip(RoundedCornerShape(SsDimens.RadiusSmall))
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = Icons.Outlined.Layers,
      contentDescription = "Layers",
      tint = if (enabled) SsTextPrimary else SsTextDisabled,
      modifier = Modifier.size(SsDimens.LayersIconSize),
    )
    if (count > 0) {
      Box(
        modifier = Modifier
          .align(Alignment.TopEnd)
          .offset(x = (-SsDimens.BadgeOffsetRight), y = SsDimens.BadgeOffsetTop)
          .defaultMinSize(minWidth = SsDimens.BadgeSize, minHeight = SsDimens.BadgeSize)
          .clip(RoundedCornerShape(SsDimens.BadgeRadius))
          .background(SsAccent)
          .padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = count.toString(),
          style = SsType.Badge,
          color = SsBg,
        )
      }
    }
  }
}

// ---------------------------------------------------------------------------
// EMPTY stage
// ---------------------------------------------------------------------------

@Composable
private fun EmptyStage(
  onOpenPhoto: () -> Unit,
  onOpenSample: (SamplePhoto) -> Unit,
) {
  Column(
    modifier = Modifier
      .fillMaxSize()
      .padding(horizontal = SsDimens.Space20),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Row(
      modifier = Modifier
        .clip(RoundedCornerShape(SsDimens.RadiusPill))
        .background(SsAccent)
        .clickable(role = Role.Button, onClick = onOpenPhoto)
        .padding(horizontal = SsDimens.HeroPaddingH, vertical = SsDimens.HeroPaddingV),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(SsDimens.HeroGap),
    ) {
      Icon(
        imageVector = Icons.Outlined.Add,
        contentDescription = null,
        tint = SsBg,
        modifier = Modifier.size(SsDimens.HeroIconSize),
      )
      Text(text = "Open Photo", style = SsType.HeroLabel, color = SsBg)
    }

    Spacer(modifier = Modifier.height(SsDimens.Space24))
    Text(
      text = "Or test a sample photo:",
      style = SsType.SampleHeading,
      color = SsTextMuted,
    )
    Spacer(modifier = Modifier.height(SsDimens.Space12))

    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(SsDimens.SampleGridGap),
    ) {
      SamplePhotos.ALL.chunked(2).forEach { rowSamples ->
        Row(horizontalArrangement = Arrangement.spacedBy(SsDimens.SampleGridGap)) {
          rowSamples.forEach { sample ->
            SampleCard(sample = sample, onClick = { onOpenSample(sample) })
          }
        }
      }
    }
  }
}

@Composable
private fun SampleCard(
  sample: SamplePhoto,
  onClick: () -> Unit,
) {
  val context = LocalContext.current
  val thumbnail by produceState<ImageBitmap?>(initialValue = null, sample.assetPath) {
    value = try {
      withContext(Dispatchers.IO) {
        val decoded = ImageLoader.decodeSample(
          context = context.applicationContext,
          sample = sample,
          maxLongEdge = SsDimens.SampleThumbLongEdge,
        )
        decoded.bitmap.asImageBitmap()
      }
    } catch (_: Throwable) {
      null
    }
  }
  val shape = RoundedCornerShape(SsDimens.Radius10)
  Column(
    modifier = Modifier
      .width(SsDimens.SampleCardWidth)
      .clip(shape)
      .background(SsSurface)
      .border(1.dp, SsBorder, shape)
      .clickable(role = Role.Button, onClick = onClick),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(SsDimens.SampleThumbHeight)
        .background(SsBgCanvas),
      contentAlignment = Alignment.Center,
    ) {
      val bitmap = thumbnail
      if (bitmap != null) {
        Image(
          bitmap = bitmap,
          contentDescription = sample.label,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        CircularProgressIndicator(
          modifier = Modifier.size(SsDimens.Space20),
          color = SsAccent,
          strokeWidth = 2.dp,
        )
      }
    }
    Text(
      text = sample.label,
      style = SsType.SampleLabel,
      color = SsTextLabel,
      textAlign = TextAlign.Center,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier
        .fillMaxWidth()
        .padding(SsDimens.SampleLabelPadding),
    )
  }
}

// ---------------------------------------------------------------------------
// IDLE / ACTIVE photo stage
// ---------------------------------------------------------------------------

@Composable
private fun PhotoStage(
  state: EditorUiState,
  viewModel: EditorViewModel,
  modifier: Modifier = Modifier,
) {
  val photo = state.photo ?: return
  val frame = state.preview
  val frameWidth = frame?.width?.takeIf { it > 0 } ?: photo.previewWidth.coerceAtLeast(1)
  val frameHeight = frame?.height?.takeIf { it > 0 } ?: photo.previewHeight.coerceAtLeast(1)
  val aspect = frameWidth.toFloat() / frameHeight.toFloat()

  BoxWithConstraints(
    modifier = modifier.background(SsBg),
    contentAlignment = Alignment.Center,
  ) {
    val availableWidth = maxWidth - SsDimens.StageInset * 2
    val availableHeight = maxHeight - SsDimens.StageInset * 2
    val fitWidth: Dp
    val fitHeight: Dp
    if (availableWidth <= 0.dp || availableHeight <= 0.dp) {
      fitWidth = maxWidth
      fitHeight = maxHeight
    } else {
      val candidateHeight = availableWidth / aspect
      if (candidateHeight <= availableHeight) {
        fitWidth = availableWidth
        fitHeight = candidateHeight
      } else {
        fitHeight = availableHeight
        fitWidth = availableHeight * aspect
      }
    }
    key(state.sourceVersion) {
      ZoomableCanvas(
        width = fitWidth,
        height = fitHeight,
        state = state,
        viewModel = viewModel,
      )
    }
  }
}

@Composable
private fun ZoomableCanvas(
  width: Dp,
  height: Dp,
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  val frame = state.preview
  val density = LocalDensity.current
  val widthPx = with(density) { width.toPx() }
  val splitEnabled = state.splitX != null
  val zoomEnabled = state.mode == EditorMode.IDLE

  var scale by remember { mutableStateOf(1f) }
  var tx by remember { mutableStateOf(0f) }
  var ty by remember { mutableStateOf(0f) }
  val animationJob = remember { arrayOfNulls<Job>(1) }
  val animationScope = rememberCoroutineScope()
  val latestSplitX = rememberUpdatedState(state.splitCompareX)

  val imageBitmap = remember(frame) { frame?.bitmap?.asImageBitmap() }

  val transformModifier = if (zoomEnabled) {
    Modifier.pointerInput(Unit) {
      awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        animationJob[0]?.cancel()
        var canceled = false
        do {
          val event = awaitPointerEvent()
          if (event.changes.any { it.isConsumed }) {
            canceled = true
            break
          }
          val zoomChange = event.calculateZoom()
          val panChange = event.calculatePan()
          if (zoomChange != 1f || panChange != Offset.Zero) {
            val newScale = (scale * zoomChange).coerceIn(1f, 5f)
            scale = newScale
            if (newScale > 1.02f) {
              tx += panChange.x
              ty += panChange.y
            } else {
              tx = 0f
              ty = 0f
            }
            event.changes.forEach { it.consume() }
          }
        } while (event.changes.any { it.pressed })
        if (!canceled && scale <= 1.05f) {
          animationJob[0]?.cancel()
          animationJob[0] = animationScope.launch {
            val startScale = scale
            val startTx = tx
            val startTy = ty
            val spec = spring<Float>(
              stiffness = Spring.StiffnessMediumLow,
              dampingRatio = Spring.DampingRatioNoBouncy,
            )
            launch { animate(startScale, 1f, 0f, spec) { value, _ -> scale = value } }
            launch { animate(startTx, 0f, 0f, spec) { value, _ -> tx = value } }
            launch { animate(startTy, 0f, 0f, spec) { value, _ -> ty = value } }
          }
        }
      }
    }.pointerInput(Unit) {
      detectTapGestures(
        onDoubleTap = {
          animationJob[0]?.cancel()
          if (scale > 1.05f) {
            animationJob[0] = animationScope.launch {
              val startScale = scale
              val startTx = tx
              val startTy = ty
              val spec = spring<Float>(
                stiffness = Spring.StiffnessMediumLow,
                dampingRatio = Spring.DampingRatioNoBouncy,
              )
              launch { animate(startScale, 1f, 0f, spec) { value, _ -> scale = value } }
              launch { animate(startTx, 0f, 0f, spec) { value, _ -> tx = value } }
              launch { animate(startTy, 0f, 0f, spec) { value, _ -> ty = value } }
            }
          } else {
            animationJob[0] = animationScope.launch {
              val spec = spring<Float>(
                stiffness = Spring.StiffnessMediumLow,
                dampingRatio = Spring.DampingRatioNoBouncy,
              )
              animate(scale, 2.2f, 0f, spec) { value, _ -> scale = value }
              tx = 0f
              ty = 0f
            }
          }
        },
      )
    }
  } else {
    Modifier
  }

  val dividerModifier = if (splitEnabled) {
    Modifier.pointerInput(widthPx) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        val contentX = (down.position.x - widthPx / 2f - tx) / scale + widthPx / 2f
        val dividerX = latestSplitX.value * widthPx
        val hitHalf = SsDimens.SplitHandleSize.toPx() / 2f
        if (abs(contentX - dividerX) <= hitHalf) {
          down.consume()
          var lastRawX = down.position.x
          while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
              change.consume()
              break
            }
            val rawDx = change.position.x - lastRawX
            lastRawX = change.position.x
            if (rawDx != 0f) {
              viewModel.dragSplitCompareBy((rawDx / scale) / widthPx)
            }
            change.consume()
          }
        }
      }
    }
  } else {
    Modifier
  }

  Box(
    modifier = Modifier
      .size(width, height)
      .clip(RoundedCornerShape(0.dp))
      .background(SsBgCanvas)
      .then(dividerModifier)
      .then(transformModifier),
  ) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .graphicsLayer {
          scaleX = scale
          scaleY = scale
          translationX = tx
          translationY = ty
        },
    ) {
      if (imageBitmap != null) {
        Image(
          bitmap = imageBitmap,
          contentDescription = state.photo?.displayName ?: "Photo preview",
          contentScale = ContentScale.FillBounds,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        Box(
          modifier = Modifier.fillMaxSize().background(SsBgCanvas),
          contentAlignment = Alignment.Center,
        ) {
          if (state.previewError == null) {
            CircularProgressIndicator(
              modifier = Modifier.size(SsDimens.Space20),
              color = SsAccent,
              strokeWidth = 2.dp,
            )
          }
        }
      }

      val splitX = state.splitX
      if (splitX != null) {
        Canvas(modifier = Modifier.fillMaxSize()) {
          val x = size.width * splitX.toFloat()
          drawLine(
            color = SsAccent,
            start = Offset(x, 0f),
            end = Offset(x, size.height),
            strokeWidth = SsDimens.SplitDividerWidth.toPx(),
          )
        }
        Box(
          modifier = Modifier
            .align(Alignment.CenterStart)
            .offset(x = width * splitX.toFloat() - SsDimens.SplitHandleSize / 2)
            .size(SsDimens.SplitHandleSize)
            .clip(CircleShape)
            .background(SsBg.copy(alpha = 0.72f))
            .border(1.5.dp, SsAccent, CircleShape),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Outlined.DragHandle,
            contentDescription = null,
            tint = SsAccent,
            modifier = Modifier.size(SsDimens.SplitHandleIcon),
          )
        }
      }
    }
  }
}

@Composable
private fun LoadingHud(modifier: Modifier = Modifier) {
  Row(
    modifier = modifier
      .clip(RoundedCornerShape(SsDimens.RadiusPill))
      .background(SsHudBg)
      .border(1.dp, app.softseed.editor.ui.theme.SsBorderHud, RoundedCornerShape(SsDimens.RadiusPill))
      .padding(horizontal = SsDimens.HudPaddingH, vertical = SsDimens.HudPaddingV),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(SsDimens.HudGap),
  ) {
    CircularProgressIndicator(
      modifier = Modifier.size(SsDimens.HudProgressSize),
      color = SsAccent,
      strokeWidth = SsDimens.HudProgressStroke,
    )
    Text(text = "Preparing photo...", style = SsType.HudLabel, color = SsTextLabel)
  }
}

@Composable
private fun ErrorHud(
  message: String,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier = modifier
      .clip(RoundedCornerShape(SsDimens.RadiusPill))
      .background(SsHudBg)
      .border(1.dp, app.softseed.editor.ui.theme.SsBorderHud, RoundedCornerShape(SsDimens.RadiusPill))
      .clickable(onClick = onDismiss)
      .padding(horizontal = SsDimens.HudPaddingH, vertical = SsDimens.HudPaddingV),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = message,
      style = SsType.HudLabel,
      color = SsDanger,
      maxLines = 2,
      textAlign = TextAlign.Center,
    )
  }
}

// ---------------------------------------------------------------------------
// Bottom controls
// ---------------------------------------------------------------------------

@Composable
private fun IdleBottom(
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(SsBg)
      .border(width = 1.dp, color = SsBorderFaint)
      .background(SsBg),
  ) {
    if (state.bottomTab == BottomTab.STYLES) {
      LooksStrip(state = state, viewModel = viewModel)
    }
    QuickToolsStrip(state = state, viewModel = viewModel)
    BottomTabs(state = state, viewModel = viewModel, enabled = true)
  }
}

@Composable
private fun LooksStrip(
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  val scrollState = rememberScrollState()
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .horizontalScroll(scrollState)
      .padding(
        start = SsDimens.StylesStripPaddingH,
        end = SsDimens.StylesStripPaddingH,
        top = SsDimens.StylesStripPaddingTop,
        bottom = SsDimens.StylesStripPaddingBottom,
      ),
    horizontalArrangement = Arrangement.spacedBy(SsDimens.StylesStripGap),
  ) {
    QuickLooks.all().forEach { look ->
      LookCard(
        name = look.name,
        custom = false,
        onClick = { viewModel.applyQuickLook(look.name) },
      )
    }
    state.customLooks.forEach { look ->
      LookCard(
        name = look.name,
        custom = true,
        onClick = { viewModel.applySavedLook(look) },
      )
    }
  }
}

@Composable
private fun LookCard(
  name: String,
  custom: Boolean,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(SsDimens.Radius10)
  Column(
    modifier = Modifier
      .defaultMinSize(minWidth = SsDimens.LookCardMinWidth)
      .clip(shape)
      .background(SsSurfaceIcon)
      .border(1.dp, SsBorderSoft, shape)
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = SsDimens.LookCardPaddingH, vertical = SsDimens.LookCardPaddingV),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(SsDimens.LookCardGap),
  ) {
    Icon(
      imageVector = Icons.Outlined.AutoAwesome,
      contentDescription = null,
      tint = if (custom) SsSuccess else SsAccent,
      modifier = Modifier.size(SsDimens.LookIconSize),
    )
    Text(
      text = name,
      style = SsType.LookName,
      color = SsTextLabel,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun QuickToolsStrip(
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  val scrollState = rememberScrollState()
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .horizontalScroll(scrollState)
      .padding(horizontal = SsDimens.QuickStripPaddingH, vertical = SsDimens.QuickStripPaddingV),
    horizontalArrangement = Arrangement.spacedBy(SsDimens.QuickStripGap),
  ) {
    QUICK_TOOL_IDS.forEach { toolId ->
      Column(
        modifier = Modifier
          .width(SsDimens.QuickItemWidth)
          .clip(RoundedCornerShape(SsDimens.Radius10))
          .clickable(role = Role.Button) { viewModel.openTool(toolId) }
          .padding(vertical = SsDimens.Space2),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(SsDimens.QuickItemGap),
      ) {
        Box(
          modifier = Modifier
            .size(SsDimens.QuickIconCircle)
            .clip(CircleShape)
            .background(SsSurfaceIcon),
          contentAlignment = Alignment.Center,
        ) {
          ToolIcon(
            toolId = toolId,
            size = SsDimens.QuickIconSize,
            tint = SsTextPrimary,
          )
        }
        Text(
          text = state.toolName(toolId),
          style = SsType.QuickLabel,
          color = SsTextQuick,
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
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .height(SsDimens.BottomTabsHeight)
      .background(SsBgBottom)
      .border(width = 1.dp, color = SsSurfaceRaised),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceEvenly,
  ) {
    val stylesSelected = state.bottomTab == BottomTab.STYLES
    Row(
      modifier = Modifier
        .clip(RoundedCornerShape(SsDimens.RadiusPill))
        .clickable(enabled = enabled, role = Role.Button) { viewModel.toggleStylesTab() }
        .padding(horizontal = SsDimens.TabPaddingH, vertical = SsDimens.TabPaddingV),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(SsDimens.TabGap),
    ) {
      Icon(
        imageVector = Icons.Outlined.AutoAwesome,
        contentDescription = null,
        tint = when {
          !enabled -> SsTextDisabled
          stylesSelected -> SsAccent
          else -> SsTextTab
        },
        modifier = Modifier.size(SsDimens.LookIconSize),
      )
      Text(
        text = "Styles",
        style = SsType.TabLabel,
        color = when {
          !enabled -> SsTextDisabled
          stylesSelected -> SsAccent
          else -> SsTextTab
        },
      )
    }

    Row(
      modifier = Modifier
        .clip(RoundedCornerShape(SsDimens.RadiusPill))
        .background(SsSurfaceCard)
        .border(1.dp, SsBorderStrong, RoundedCornerShape(SsDimens.RadiusPill))
        .clickable(enabled = enabled, role = Role.Button) { viewModel.openToolsSheet() }
        .padding(horizontal = SsDimens.ToolsTriggerPaddingH, vertical = SsDimens.ToolsTriggerPaddingV),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(SsDimens.ToolsTriggerGap),
    ) {
      Icon(
        imageVector = Icons.Outlined.KeyboardArrowUp,
        contentDescription = null,
        tint = if (enabled) SsAccent else SsTextDisabled,
        modifier = Modifier.size(SsDimens.LookIconSize),
      )
      Text(
        text = "Tools",
        style = SsType.ToolsTrigger,
        color = if (enabled) SsTextPrimary else SsTextDisabled,
      )
    }

    Row(
      modifier = Modifier
        .clip(RoundedCornerShape(SsDimens.RadiusPill))
        .clickable(enabled = enabled, role = Role.Button) { viewModel.openExportSheet() }
        .padding(horizontal = SsDimens.TabPaddingH, vertical = SsDimens.TabPaddingV),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(SsDimens.TabGap),
    ) {
      Icon(
        imageVector = Icons.Outlined.Share,
        contentDescription = null,
        tint = if (enabled) SsTextTab else SsTextDisabled,
        modifier = Modifier.size(SsDimens.LookIconSize),
      )
      Text(
        text = "Export",
        style = SsType.TabLabel,
        color = if (enabled) SsTextTab else SsTextDisabled,
      )
    }
  }
}

@Composable
private fun ActiveToolBottom(
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  if (state.activeTool == null) return
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(SsBg)
      .border(width = 1.dp, color = SsBorderActive),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .height(SsDimens.ActionBarHeight)
        .padding(horizontal = SsDimens.ActionBarPadding),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      ActionCircleButton(
        icon = Icons.Outlined.Close,
        contentDescription = "Cancel tool",
        background = Color.Transparent,
        tint = SsTextPrimary,
        onClick = viewModel::cancelActiveTool,
      )
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SsDimens.CenterActionsGap),
      ) {
        ActionCircleButton(
          icon = Icons.Outlined.Refresh,
          contentDescription = "Reset tool",
          background = SsSurfaceCard,
          tint = SsTextPrimary,
          size = SsDimens.CenterPill,
          iconSize = SsDimens.CenterPillIconSize,
          onClick = viewModel::resetActiveTool,
        )
      }
      ActionCircleButton(
        icon = Icons.Outlined.Check,
        contentDescription = "Apply tool",
        background = SsAccent,
        tint = SsBg,
        onClick = { viewModel.applyActiveTool() },
      )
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
  size: Dp = SsDimens.ActionCircle,
  iconSize: Dp = SsDimens.ActionIconSize,
) {
  Box(
    modifier = Modifier
      .size(size)
      .clip(CircleShape)
      .background(background)
      .clickable(role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = contentDescription,
      tint = tint,
      modifier = Modifier.size(iconSize),
    )
  }
}
