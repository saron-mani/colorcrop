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
import androidx.compose.ui.unit.sp
import app.softseed.editor.engine.io.ImageLoader
import app.softseed.editor.engine.io.SamplePhoto
import app.softseed.editor.engine.io.SamplePhotos
import app.softseed.editor.engine.model.BrushStroke
import app.softseed.editor.engine.model.CanonicalSpecs
import app.softseed.editor.engine.model.CurvePoint
import app.softseed.editor.engine.model.CurvePresets
import app.softseed.editor.engine.model.EditLayer
import app.softseed.editor.engine.model.JsonMap
import app.softseed.editor.engine.model.QuickLooks
import app.softseed.editor.engine.model.SelectivePoint
import app.softseed.editor.engine.model.ToolCatalog
import app.softseed.editor.engine.model.bool
import app.softseed.editor.engine.model.intOr
import app.softseed.editor.engine.model.num
import app.softseed.editor.engine.model.str
import app.softseed.editor.ui.theme.SsAccent
import app.softseed.editor.ui.theme.SsBg
import app.softseed.editor.ui.theme.SsBgBottom
import app.softseed.editor.ui.theme.SsBgCanvas
import app.softseed.editor.ui.theme.SsBorder
import app.softseed.editor.ui.theme.SsBorderActive
import app.softseed.editor.ui.theme.SsBorderClose
import app.softseed.editor.ui.theme.SsBorderFaint
import app.softseed.editor.ui.theme.SsAccentSoft
import app.softseed.editor.ui.theme.SsBorderClose
import app.softseed.editor.ui.theme.SsBorderHud
import app.softseed.editor.ui.theme.SsBorderPill
import app.softseed.editor.ui.theme.SsBorderSoft
import app.softseed.editor.ui.theme.SsBorderStrong
import app.softseed.editor.ui.theme.SsDanger
import app.softseed.editor.ui.theme.SsDialBg
import app.softseed.editor.ui.theme.SsDimens
import app.softseed.editor.ui.theme.SsHudBg
import app.softseed.editor.ui.theme.SsLoupeBg
import app.softseed.editor.ui.theme.SsLoupeBorder
import app.softseed.editor.ui.theme.SsLoupeCross
import app.softseed.editor.ui.theme.SsPointBg
import app.softseed.editor.ui.theme.SsSelectPoint
import app.softseed.editor.ui.theme.SsSuccess
import app.softseed.editor.ui.theme.SsSuccessBg
import app.softseed.editor.ui.theme.SsSurface
import app.softseed.editor.ui.theme.SsSurfaceCard
import app.softseed.editor.ui.theme.SsSurfaceChip
import app.softseed.editor.ui.theme.SsSurfaceClose
import app.softseed.editor.ui.theme.SsSurfaceIcon
import app.softseed.editor.ui.theme.SsSurfaceRaised
import app.softseed.editor.ui.theme.SsTintTickMajor
import app.softseed.editor.ui.theme.SsTintTickMinor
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
import kotlin.math.max
import kotlin.math.min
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
  onPickSecondImage: (() -> Unit)? = null,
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
        EditorMode.ACTIVE_TOOL -> ActiveToolBottom(
          state = state,
          viewModel = viewModel,
          onPickSecondImage = onPickSecondImage,
        )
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

  // Active-tool canvas gestures: vertical drag > 12 px cycles parameters,
  // horizontal drag ≥ 8 px scrubs the active parameter. Tool-specific stage
  // overlays (focus ring, selective points, crop box) are drawn on top and
  // consume pointer events first when they handle the interaction.
  val activeToolGestureModifier = if (state.mode == EditorMode.ACTIVE_TOOL) {
    Modifier.pointerInput(Unit) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val startPos = down.position
        var lastCycleBand = 0
        var isScrubbing = false
        var directionLocked = false
        var lockedVertical = false
        do {
          val event = awaitPointerEvent()
          val change = event.changes.firstOrNull { it.id == down.id } ?: break
          if (!change.pressed) {
            change.consume()
            break
          }
          val dx = change.position.x - startPos.x
          val dy = change.position.y - startPos.y

          if (!directionLocked) {
            if (abs(dy) > 12f && abs(dy) > abs(dx)) {
              directionLocked = true
              lockedVertical = true
              viewModel.toggleParamMenu()
              val band = kotlin.math.round(dy / 36f).toInt()
              if (band != lastCycleBand) {
                viewModel.cycleActiveParam(band - lastCycleBand)
                lastCycleBand = band
              }
            } else if (abs(dx) >= 8f && abs(dx) > abs(dy)) {
              directionLocked = true
              lockedVertical = false
              isScrubbing = true
              viewModel.setScrubbing(true)
            }
          }

          if (isScrubbing) {
            viewModel.scrubActiveParamBy(dx, widthPx)
          }

          change.consume()
        } while (event.changes.any { it.pressed })
        if (isScrubbing) viewModel.setScrubbing(false)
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
      .then(transformModifier)
      .then(activeToolGestureModifier),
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

      // Tool-specific stage overlays (rendered on top of the preview image).
      state.activeTool?.let { activeTool ->
        ActiveToolOverlay(
          tool = activeTool,
          state = state,
          viewModel = viewModel,
          canvasWidth = width,
          canvasHeight = height,
          density = LocalDensity.current,
        )
      }
    }
  }
}

/**
 * Renders interactive stage overlays for the active tool.
 * Coordinates are in normalized image UV (0..1) mapped to canvas pixels.
 */
@Composable
private fun ActiveToolOverlay(
  tool: app.softseed.editor.engine.model.ActiveToolDraft,
  state: EditorUiState,
  viewModel: EditorViewModel,
  canvasWidth: Dp,
  canvasHeight: Dp,
  density: androidx.compose.ui.unit.Density,
) {
  val toolId = tool.tool
  val params = tool.params
  val widthPx = with(density) { canvasWidth.toPx() }
  val heightPx = with(density) { canvasHeight.toPx() }

  /** Map normalized UV (0..1) to canvas pixel offset. */
  fun uvToPx(u: Double, v: Double): Offset =
    Offset((u * widthPx).toFloat(), (v * heightPx).toFloat())

  Canvas(modifier = Modifier.fillMaxSize()) {
    when (toolId) {
      "lensBlur", "vignette" -> {
        val cx = params.num("centerX", 0.5).toFloat()
        val cy = params.num("centerY", 0.5).toFloat()
        val radius = when (toolId) {
          "lensBlur" -> params.num("radius", 28.0) / 100.0 * 0.5
          else -> params.num("roundness", 50.0) / 100.0 * 0.5 + 0.1
        }.coerceIn(0.05, 0.5).toFloat()
        val center = uvToPx(cx.toDouble(), cy.toDouble())
        drawCircle(
          color = SsAccent.copy(alpha = 0.3f),
          center = center,
          radius = (radius + 0.02f) * min(widthPx, heightPx),
        )
        drawCircle(
          color = SsAccent.copy(alpha = 0.1f),
          center = center,
          radius = (radius - 0.02f).coerceIn(0f, 0.5f) * min(widthPx, heightPx),
        )
        drawCircle(
          color = SsAccent,
          center = center,
          radius = 6f,
        )
      }
      "selective" -> {
        val points = (params["points"] as? List<SelectivePoint>) ?: emptyList()
        val activePointId = params.intOr("activePoint")
        points.forEachIndexed { index: Int, point: SelectivePoint ->
          val isActive = index == activePointId
          val pos = uvToPx(point.x, point.y)
          drawCircle(
            color = if (isActive) SsSelectPoint else SsPointBg,
            center = pos,
            radius = 14f,
          )
          drawCircle(
            color = if (isActive) SsAccent else SsTextPrimary,
            center = pos,
            radius = 16f,
          )
          drawCircle(
            color = if (isActive) SsSelectPoint else SsPointBg,
            center = pos,
            radius = 12f,
          )
          drawCircle(
            color = SsBg,
            center = pos,
            radius = 3f,
          )
        }
        state.loupePosition?.let { (lx, ly) ->
          val loupePos = uvToPx(lx.toDouble(), ly.toDouble())
          drawCircle(
            color = SsLoupeBg.copy(alpha = 0.3f),
            center = loupePos,
            radius = 62f,
          )
          drawCircle(
            color = SsLoupeBg.copy(alpha = 0.1f),
            center = loupePos,
            radius = 58f,
          )
          drawCircle(
            color = SsLoupeBorder,
            center = loupePos,
            radius = 2f,
          )
        }
      }
      "crop" -> {
        val left = params.num("left", 0.0).toFloat()
        val top = params.num("top", 0.0).toFloat()
        val right = params.num("right", 1.0).toFloat()
        val bottom = params.num("bottom", 1.0).toFloat()
        val rectLeft = left * widthPx
        val rectTop = top * heightPx
        val rectRight = right * widthPx
        val rectBottom = bottom * heightPx
        drawLine(
          color = SsAccent.copy(alpha = 0.6f),
          start = Offset(rectLeft, rectTop),
          end = Offset(rectRight, rectTop),
          strokeWidth = 2f,
        )
        drawLine(
          color = SsAccent.copy(alpha = 0.6f),
          start = Offset(rectRight, rectTop),
          end = Offset(rectRight, rectBottom),
          strokeWidth = 2f,
        )
        drawLine(
          color = SsAccent.copy(alpha = 0.6f),
          start = Offset(rectRight, rectBottom),
          end = Offset(rectLeft, rectBottom),
          strokeWidth = 2f,
        )
        drawLine(
          color = SsAccent.copy(alpha = 0.6f),
          start = Offset(rectLeft, rectBottom),
          end = Offset(rectLeft, rectTop),
          strokeWidth = 2f,
        )
        (1..2).forEach { i ->
          val x = left + (right - left) * i / 3.0f
          val y = top + (bottom - top) * i / 3.0f
          drawLine(
            color = SsAccent.copy(alpha = 0.5f),
            start = Offset(x * widthPx, rectTop),
            end = Offset(x * widthPx, rectBottom),
            strokeWidth = 1f,
          )
          drawLine(
            color = SsAccent.copy(alpha = 0.5f),
            start = Offset(rectLeft, y * heightPx),
            end = Offset(rectRight, y * heightPx),
            strokeWidth = 1f,
          )
        }
        val handleSize = 12f
        listOf(
          Offset(rectLeft, rectTop),
          Offset(rectRight - handleSize, rectTop),
          Offset(rectLeft, rectBottom - handleSize),
          Offset(rectRight - handleSize, rectBottom - handleSize),
        ).forEach { corner ->
          drawRect(
            color = SsAccent,
            topLeft = corner,
            size = androidx.compose.ui.geometry.Size(handleSize, handleSize),
          )
        }
      }
      "brush", "healing" -> {
        val strokes = (params["strokes"] as? List<BrushStroke>) ?: emptyList()
        strokes.forEach { stroke: BrushStroke ->
          if (stroke.points.isNotEmpty()) {
            val path = androidx.compose.ui.graphics.Path()
            stroke.points.forEachIndexed { i: Int, p: app.softseed.editor.engine.model.Point2D ->
              val pos = uvToPx(p.x, p.y)
              if (i == 0) path.moveTo(pos.x, pos.y) else path.lineTo(pos.x, pos.y)
            }
            stroke.points.forEachIndexed { i: Int, p: app.softseed.editor.engine.model.Point2D ->
              if (i > 0) {
                val prevPos = uvToPx(stroke.points[i - 1].x, stroke.points[i - 1].y)
                val currPos = uvToPx(p.x, p.y)
                drawLine(
                  color = if (stroke.eraser) SsDanger else SsSelectPoint,
                  start = prevPos,
                  end = currPos,
                  strokeWidth = (stroke.size * 100).toFloat().coerceIn(2f, 40f),
                )
              }
            }
          }
        }
      }
      "text" -> {
        val x = params.num("x", 0.5).toFloat()
        val y = params.num("y", 0.5).toFloat()
        val pos = uvToPx(x.toDouble(), y.toDouble())
        drawCircle(
          color = SsAccent,
          center = pos,
          radius = 8f,
        )
        drawCircle(
          color = SsBg.copy(alpha = 0.5f),
          center = pos,
          radius = 10f,
        )
      }
      "curves" -> {
        val channel = state.curvesChannel
        val key = when (channel) {
          "r" -> "rPoints"
          "g" -> "gPoints"
          "b" -> "bPoints"
          else -> "rgbPoints"
        }
        val points = (params[key] as? List<CurvePoint>) ?: emptyList()
        if (points.size >= 2) {
          val graphWidth = widthPx * 0.6f
          val graphHeight = heightPx * 0.3f
          val graphX = (widthPx - graphWidth) / 2f
          val graphY = heightPx * 0.1f
          drawLine(
            color = SsBorderSoft,
            start = Offset(graphX, graphY),
            end = Offset(graphX + graphWidth, graphY),
            strokeWidth = 1f,
          )
          drawLine(
            color = SsBorderSoft,
            start = Offset(graphX + graphWidth, graphY),
            end = Offset(graphX + graphWidth, graphY + graphHeight),
            strokeWidth = 1f,
          )
          drawLine(
            color = SsBorderSoft,
            start = Offset(graphX + graphWidth, graphY + graphHeight),
            end = Offset(graphX, graphY + graphHeight),
            strokeWidth = 1f,
          )
          drawLine(
            color = SsBorderSoft,
            start = Offset(graphX, graphY + graphHeight),
            end = Offset(graphX, graphY),
            strokeWidth = 1f,
          )
          // Draw curve as line segments between points
          points.forEachIndexed { i: Int, p: CurvePoint ->
            if (i > 0) {
              val prev = points[i - 1]
              val p1x = graphX + (prev.x.toFloat() * graphWidth)
              val p1y = graphY + graphHeight - (prev.y.toFloat() * graphHeight)
              val p2x = graphX + (p.x.toFloat() * graphWidth)
              val p2y = graphY + graphHeight - (p.y.toFloat() * graphHeight)
              drawLine(
                color = SsAccent,
                start = Offset(p1x, p1y),
                end = Offset(p2x, p2y),
                strokeWidth = 2f,
              )
            }
          }
          val selectedIdx = state.curvesSelectedPoint
          if (selectedIdx >= 0 && selectedIdx < points.size) {
            val p = points[selectedIdx]
            val spx = graphX + (p.x.toFloat() * graphWidth)
            val spy = graphY + graphHeight - (p.y.toFloat() * graphHeight)
            drawCircle(
              color = SsAccent,
              center = Offset(spx, spy),
              radius = 6f,
            )
          }
        }
      }
    }
  }
}

/** Distance between two offsets. */
private fun distance(a: Offset, b: Offset): Float =
  kotlin.math.sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y)).toFloat()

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

// ===========================================================================
// DialSlider (P4.3) — 41-tick ruler, 3 px #F5B800 accent bar, thumb, default
// triangle marker, tabular value in accent when ≠ default, magnetic snap.
// ===========================================================================

@Composable
private fun DialSlider(
  state: EditorUiState,
  viewModel: EditorViewModel,
) {
  val activeTool = state.activeTool ?: return
  val spec = viewModel.catalog.tool(activeTool.tool) ?: return
  val params = spec.params
  if (params.isEmpty()) return
  val index = state.activeParamIndex.coerceIn(0, params.lastIndex)
  val param = params[index]
  val current = (activeTool.params[param.id] as? Number) ?: param.default
  val span = param.max - param.min
  val pct = if (span > 0.0) ((current.toDouble() - param.min) / span).coerceIn(0.0, 1.0) else 0.0

  val density = LocalDensity.current
  val rulerHeightPx = with(density) { SsDimens.DialRulerHeight.toPx() }
  val thumbPx = with(density) { SsDimens.DialThumbSize.toPx() }
  val barHeightPx = with(density) { SsDimens.DialActiveBarHeight.toPx() }
  val barTopPx = with(density) { SsDimens.DialActiveBarTop.toPx() }

  var dragStartX by remember { mutableStateOf<Float?>(null) }
  var dragStartPct by remember { mutableStateOf<Float?>(null) }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = SsDimens.DialPaddingH, vertical = SsDimens.DialPaddingV),
  ) {
    // Header: param pill + cycle icon + value text
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .border(1.dp, SsBorderPill, RoundedCornerShape(SsDimens.RadiusPill))
          .padding(horizontal = SsDimens.DialLabelPaddingH, vertical = SsDimens.DialLabelPaddingV),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(SsDimens.Space4),
        ) {
          Text(
            text = param.label,
            style = SsType.DialLabelPill,
            color = SsTextLabel,
          )
          Icon(
            imageVector = Icons.Outlined.KeyboardArrowUp,
            contentDescription = "Cycle parameter",
            tint = SsAccent,
            modifier = Modifier
              .size(13.dp)
              .clickable(role = Role.Button, onClick = { viewModel.toggleParamMenu() }),
          )
        }
      }
      Text(
        text = current.toInt().toString(),
        style = SsType.DialValue,
        color = if (current == param.default) SsTextLabel else SsAccent,
      )
    }

    Spacer(modifier = Modifier.height(SsDimens.DialHeaderGap))

    // Ruler canvas with drag-to-scrub
    Canvas(
      modifier = Modifier
        .fillMaxWidth()
        .height(rulerHeightPx.dp)
        .background(SsDialBg)
        .clip(RoundedCornerShape(SsDimens.RadiusSmall))
        .pointerInput(Unit) {
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            dragStartX = down.position.x
            dragStartPct = pct.toFloat()
            do {
              val event = awaitPointerEvent()
              val change = event.changes.firstOrNull { it.id == down.id } ?: break
              if (!change.pressed) {
                change.consume()
                break
              }
              val dx = change.position.x - (dragStartX ?: 0f)
              val startPct = dragStartPct ?: pct.toFloat()
              val trackPx = max(with(density) { SsDimens.DialTrackMinWidth.toPx() }, 180f)
              val newPct = (startPct + dx / trackPx).coerceIn(0f, 1f)
              val raw = param.min + newPct * span
              val snapped = param.snap(raw)
              viewModel.updateDraftParam(param.id, snapped.value)
              viewModel.showHud("${param.label}  ${snapped.value.toInt()}")
              change.consume()
            } while (event.changes.any { it.pressed })
          }
        },
    ) {
      val size = size
      val trackW = size.width.toFloat()
      val midY = size.height / 2f
      val trackPx = max(with(density) { SsDimens.DialTrackMinWidth.toPx() }, 180f)

      // Ticks: 41 total, major every 5th
      for (i in 0 until SsDimens.DialTickCount) {
        val tickPct = i.toFloat() / (SsDimens.DialTickCount - 1).toFloat()
        val x = tickPct * trackW
        val isMajor = i % SsDimens.DialTickMajorEvery == 0
        drawLine(
          color = if (isMajor) SsTintTickMajor else SsTintTickMinor,
          start = Offset(x, midY),
          end = Offset(x, midY + (if (isMajor) 7.5f else 4f)),
          strokeWidth = if (isMajor) 1.5f else 0.75f,
        )
      }

      // Accent fill bar (3 px)
      val barTop = midY - barTopPx
      val fillWidth = pct.toFloat() * trackW
      drawRect(
        color = SsAccentSoft,
        topLeft = Offset(0f, barTop),
        size = androidx.compose.ui.geometry.Size(fillWidth, barHeightPx),
      )

      // Thumb (11 px dot with 1.5 px ring)
      val thumbX = pct.toFloat() * trackW
      drawCircle(
        color = SsBg,
        center = Offset(thumbX, midY),
        radius = thumbPx / 2f,
      )

      // Default triangle marker (drawn when value == default)
      if (current == param.default) {
        val triX = thumbX
        val triY = barTop - 3f
        drawLine(color = SsAccent, start = Offset(triX - 4f, triY + 2f), end = Offset(triX, triY - 3f), strokeWidth = 2f)
        drawLine(color = SsAccent, start = Offset(triX, triY - 3f), end = Offset(triX + 4f, triY + 2f), strokeWidth = 2f)
        drawLine(color = SsAccent, start = Offset(triX - 4f, triY + 2f), end = Offset(triX + 4f, triY + 2f), strokeWidth = 2f)
      }
    }

    // HUD pill (800 ms, #2E2E2E border)
    state.hudMessage?.let { message ->
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = SsDimens.DialPaddingH),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
      ) {
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(SsHudBg)
            .border(1.dp, SsBorderHud, RoundedCornerShape(SsDimens.RadiusPill))
            .padding(horizontal = SsDimens.HudPaddingH, vertical = SsDimens.HudPaddingV),
        ) {
          Text(text = message, style = SsType.HudValue, color = SsTextLabel)
        }
      }
    }
  }
}

// ===========================================================================
// Option strips (P4.4) — hidden-param chips for each tool
// ===========================================================================

@Composable
private fun OptionStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  onPickSecondImage: (() -> Unit)?,
) {
  val activeTool = state.activeTool ?: return
  val toolId = activeTool.tool
  val params = activeTool.params

  when (toolId) {
    "color" -> ColorBandStrips(state, viewModel, params)
    "colorGrade" -> ColorGradeZoneStrips(state, viewModel, params)
    "curves" -> CurvesStrips(state, viewModel, params)
    "perspective" -> FillModeStrips(
      title = "Fill mode",
      items = CanonicalSpecs.PERSPECTIVE_FILL_MODES.keys.toList(),
      selected = params.str("fillMode"),
      onSelect = { viewModel.updateDraftParams(linkedMapOf("fillMode" to it)) },
    )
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
    else -> Unit
  }
}

@Composable
private fun ColorBandStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.softseed.editor.engine.model.JsonMap,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState())
      .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
    horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
  ) {
    (0 until CanonicalSpecs.COLOR_BAND_COUNT).forEach { band ->
      val selected = state.activeColorBand == band
      val centerDeg = (CanonicalSpecs.COLOR_BAND_CENTERS[band] * 360).toInt()
      Box(
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(if (selected) SsAccent else SsSurfaceChip)
          .border(1.dp, if (selected) SsAccent else SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button) { viewModel.setColorBand(band) }
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      ) {
        Text(
          text = "$centerDeg°",
          style = SsType.BodyStrong,
          color = if (selected) SsBg else SsTextLabel,
        )
      }
    }
  }
}

@Composable
private fun ColorGradeZoneStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.softseed.editor.engine.model.JsonMap,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
    horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
  ) {
    listOf("shadows", "midtones", "highlights").forEach { zone ->
      val selected = state.colorGradeZone == zone
      Box(
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(if (selected) SsAccent else SsSurfaceChip)
          .border(1.dp, if (selected) SsAccent else SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button) { viewModel.setColorGradeZone(zone) }
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      ) {
        Text(
          text = zone.replaceFirstChar { it.uppercase() },
          style = SsType.BodyStrong,
          color = if (selected) SsBg else SsTextLabel,
        )
      }
    }
  }
}

@Composable
private fun CurvesStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.softseed.editor.engine.model.JsonMap,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    // Preset chips (0..6)
    Text(text = "Preset", style = SsType.Body, color = SsTextMuted, modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8))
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
            .background(if (selected) SsAccent else SsSurfaceChip)
            .border(1.dp, if (selected) SsAccent else SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setCurvesPreset(preset) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        ) {
          Text(
            text = CurvePresets.presetName(preset),
            style = SsType.BodyStrong,
            color = if (selected) SsBg else SsTextLabel,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
          )
        }
      }
    }

    // Channel tabs
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      listOf("rgb", "r", "g", "b").forEach { channel ->
        val selected = state.curvesChannel == channel
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsAccent else SsSurfaceChip)
            .border(1.dp, if (selected) SsAccent else SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setCurvesChannel(channel) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        ) {
          Text(
            text = channel.uppercase(),
            style = SsType.BodyStrong,
            color = if (selected) SsBg else SsTextLabel,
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
    Text(text = title, style = SsType.Body, color = SsTextMuted, modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8))
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      items.forEach { item ->
        val isSelected = item == selected
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (isSelected) SsAccent else SsSurfaceChip)
            .border(1.dp, if (isSelected) SsAccent else SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { onSelect(item) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        ) {
          Text(
            text = item.replaceFirstChar { it.uppercase() },
            style = SsType.BodyStrong,
            color = if (isSelected) SsBg else SsTextLabel,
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
  params: app.softseed.editor.engine.model.JsonMap,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Text(text = "Mode", style = SsType.Body, color = SsTextMuted, modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8))
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      CanonicalSpecs.BRUSH_MODES.forEach { mode ->
        val selected = params.str("mode") == mode
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsAccent else SsSurfaceChip)
            .border(1.dp, if (selected) SsAccent else SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setBrushMode(mode) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        ) {
          Text(
            text = mode.replaceFirstChar { it.uppercase() },
            style = SsType.BodyStrong,
            color = if (selected) SsBg else SsTextLabel,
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
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(if (eraser) SsAccent else SsSurfaceChip)
          .border(1.dp, if (eraser) SsAccent else SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button) { viewModel.toggleBrushEraser() }
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      ) {
        Text(
          text = "Eraser",
          style = SsType.BodyStrong,
          color = if (eraser) SsBg else SsTextLabel,
        )
      }
      val showMask = params.bool("showMask")
      Box(
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(if (showMask) SsAccent else SsSurfaceChip)
          .border(1.dp, if (showMask) SsAccent else SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button) { viewModel.toggleBrushShowMask() }
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      ) {
        Text(
          text = "Show Mask",
          style = SsType.BodyStrong,
          color = if (showMask) SsBg else SsTextLabel,
        )
      }
    }
  }
}

@Composable
private fun HealingStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.softseed.editor.engine.model.JsonMap,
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
          .background(SsSurfaceChip)
          .border(1.dp, SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button, enabled = strokeCount > 0, onClick = { viewModel.healingUndoLastStroke() })
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      ) {
        Text(
          text = "Undo stroke ($strokeCount)",
          style = SsType.BodyStrong,
          color = if (strokeCount > 0) SsTextLabel else SsTextMuted,
        )
      }
      Box(
        modifier = Modifier
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(SsSurfaceClose)
          .border(1.dp, SsBorderClose, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button, enabled = strokeCount > 0, onClick = { viewModel.healingClearStrokes() })
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      ) {
        Text(
          text = "Clear",
          style = SsType.BodyStrong,
          color = if (strokeCount > 0) SsDanger else SsTextMuted,
        )
      }
    }
  }
}

@Composable
private fun TextStrips(
  state: EditorUiState,
  viewModel: EditorViewModel,
  params: app.softseed.editor.engine.model.JsonMap,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Text(text = "Font", style = SsType.Body, color = SsTextMuted, modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8))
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
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsAccent else SsSurfaceChip)
            .border(1.dp, if (selected) SsAccent else SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setTextParam("font", font) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        ) {
          Text(
            text = font,
            style = SsType.BodyStrong,
            color = if (selected) SsBg else SsTextLabel,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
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
      (0 until CanonicalSpecs.TEXT_STYLE_COUNT).forEach { style ->
        val selected = params.intOr("style") == style
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsAccent else SsSurfaceChip)
            .border(1.dp, if (selected) SsAccent else SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setTextParam("style", style.toDouble()) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        ) {
          Text(
            text = "Style $style",
            style = SsType.BodyStrong,
            color = if (selected) SsBg else SsTextLabel,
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
  params: app.softseed.editor.engine.model.JsonMap,
  onPickSecondImage: (() -> Unit)?,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    // Blend mode chips
    Text(text = "Blend mode", style = SsType.Body, color = SsTextMuted, modifier = Modifier.padding(horizontal = SsDimens.Space10).padding(top = SsDimens.Space8))
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      horizontalArrangement = Arrangement.spacedBy(SsDimens.Space6),
    ) {
      CanonicalSpecs.DOUBLE_EXPOSURE_BLEND_MODES.forEach { mode ->
        val selected = params.str("blendMode") == mode
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selected) SsAccent else SsSurfaceChip)
            .border(1.dp, if (selected) SsAccent else SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) { viewModel.setBlendMode(mode) }
            .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
        ) {
          Text(
            text = mode.replaceFirstChar { it.uppercase() },
            style = SsType.BodyStrong,
            color = if (selected) SsBg else SsTextLabel,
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
          .background(SsSurfaceChip)
          .border(1.dp, SsBorderSoft, RoundedCornerShape(SsDimens.RadiusPill))
          .clickable(role = Role.Button, enabled = onPickSecondImage != null, onClick = { onPickSecondImage?.invoke() })
          .padding(horizontal = SsDimens.Space10, vertical = SsDimens.Space6),
      ) {
        Text(
          text = if (state.secondImageRef != null) "Second image: set" else "Pick second image",
          style = SsType.BodyStrong,
          color = if (state.secondImageRef != null) SsSuccess else SsTextLabel,
        )
      }
    }
  }
}

// ===========================================================================
// ActiveToolBottom (P4.3 + P4.4) — DialSlider, option strips, action bar
// ===========================================================================

@Composable
private fun ActiveToolBottom(
  state: EditorUiState,
  viewModel: EditorViewModel,
  onPickSecondImage: (() -> Unit)? = null,
) {
  val activeTool = state.activeTool ?: return

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(SsBg)
      .border(width = 1.dp, color = SsBorderActive),
  ) {
    // DialSlider: ruler + value + param pill
    DialSlider(state = state, viewModel = viewModel)

    // Option strips for hidden params (color bands, curves presets, etc.)
    OptionStrips(state = state, viewModel = viewModel, onPickSecondImage = onPickSecondImage)

    // Action bar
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
          icon = Icons.Outlined.KeyboardArrowUp,
          contentDescription = "Parameter list",
          background = SsSurfaceCard,
          tint = SsTextPrimary,
          size = SsDimens.CenterPill,
          iconSize = SsDimens.CenterPillIconSize,
          onClick = viewModel::toggleParamMenu,
        )
        val wandParams = QuickLooks.autoWandParams(activeTool.tool)
        if (wandParams != null) {
          ActionCircleButton(
            icon = Icons.Outlined.AutoAwesome,
            contentDescription = "Auto enhance",
            background = SsSurfaceCard,
            tint = SsTextPrimary,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = viewModel::autoWandActiveTool,
          )
        }
        if (activeTool.tool == "selective") {
          ActionCircleButton(
            icon = Icons.Outlined.Add,
            contentDescription = "Add point",
            background = SsSuccessBg,
            tint = SsSuccess,
            size = SsDimens.CenterPill,
            iconSize = SsDimens.CenterPillIconSize,
            onClick = { viewModel.setSelectiveAddMode(true) },
          )
        }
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
