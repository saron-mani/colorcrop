package app.colorcrop.editor.ui.overlays

import app.colorcrop.editor.ui.theme.SsTheme

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.bool
import app.colorcrop.editor.engine.model.intOr
import app.colorcrop.editor.engine.model.selectivePoints
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.StageInteractions
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Local draw-phase override for the point currently being dragged. */
private data class LivePoint(val index: Int, val x: Float, val y: Float)

/**
 * Stage overlay for the Selective tool.
 *
 * - All touch coordinates are mapped strictly onto the fitted image canvas with
 *   UV clamped to `0.02..0.98` (the canvas itself is the fitted image rect).
 * - Auto-add: with zero points a single blank tap places Point 1 and leaves add
 *   mode; the `+` dock action re-arms add mode (max 8 points).
 * - Single-finger drag moves a point with a 44 dp hit target; the loupe is
 *   drawn above the finger from the original preview bitmap (never the edited
 *   output) with an amber border and red crosshair.
 * - Two-finger pinch anywhere resizes the active point radius (5..80 raw /
 *   0.05..0.80 normalized), automatically showing the live red mask + radius
 *   guide and hiding both on release.
 * - Tapping the selected point opens a quick Reset/Delete pill.
 *
 * In-progress drag visuals live in local state read only by the Canvas draw
 * lambda so the proofing overlays update in the draw phase without waiting on
 * composition/layout.
 */
@Composable
fun SelectiveOverlay(
  params: JsonMap,
  activeParamKey: String,
  showMask: Boolean,
  showPoints: Boolean,
  loupePosition: Pair<Float, Float>?,
  sourceBitmap: Bitmap?,
  widthPx: Float,
  heightPx: Float,
  density: Float,
  viewModel: EditorViewModel,
  modifier: Modifier = Modifier,
) {
  val d = if (density > 0.01f) density else 1f
  val sourceImage: ImageBitmap? = remember(sourceBitmap) { sourceBitmap?.asImageBitmap() }

  var quickPillIndex by remember { mutableStateOf<Int?>(null) }
  var livePoint by remember { mutableStateOf<LivePoint?>(null) }
  var liveRadiusNorm by remember { mutableStateOf<Float?>(null) }
  var liveLoupeUv by remember { mutableStateOf<Pair<Float, Float>?>(null) }
  val currentShowPoints by rememberUpdatedState(showPoints)
  val currentShowMask by rememberUpdatedState(showMask)
  val currentParams = rememberUpdatedState(params)

  // Number/letter paint for the selective point badges (active param B/C/D/S/T/Ti).
  val badgePaint = remember(d) {
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      textAlign = Paint.Align.CENTER
      textSize = 10f * d
      typeface = Typeface.DEFAULT_BOLD
    }
  }
  val parsedPoints = remember(params) { params.selectivePoints() }
  val loupeClipPath = remember { Path() }
  val guideStroke = remember(d) { Stroke(width = 2f * d) }

  Box(modifier = modifier) {
    val ssAccent = SsTheme.accent
    val ssBg = SsTheme.bg
    val ssPointBg = SsTheme.pointBg
    val ssLoupeBg = SsTheme.loupeBg
    val ssLoupeCross = SsTheme.loupeCross
    Canvas(
      modifier = Modifier
        .fillMaxSize()
        .pointerInput(widthPx, heightPx, d) {
          if (widthPx <= 0f || heightPx <= 0f) return@pointerInput
          val hitPx = StageInteractions.SELECTIVE_HIT_RADIUS_DP * d
          val slopPx = StageInteractions.TOUCH_SLOP_DP * d
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.isConsumed) return@awaitEachGesture
            val draft = viewModel.uiState.value.edit.activeTool ?: return@awaitEachGesture
            if (draft.tool != "selective") return@awaitEachGesture
            // Geometry comes from the keyframe-evaluated params so hit tests
            // and handles match what is drawn during playback/scrubbing.
            val liveParams = currentParams.value
            val draftParams = draft.params
            val startParams = liveParams
            val pts = startParams.selectivePoints()
            val activeIdx = draftParams.intOr("activePoint")
            val activePoint = pts.getOrNull(activeIdx)

            // Any fresh stage touch dismisses the quick pill.
            quickPillIndex = null

            // 0 none, 1 radius handle, 2 point drag, 3 add point
            var mode = 0
            var hitIndex = -1
            var wasActiveTap = false
            var dragging = false
            var pinching = false
            var addValid = true
            var pinchStartRaw = 0.0
            var pinchStartDist = 1f

            if (activePoint != null && currentShowPoints && currentShowMask) {
              val rPx = StageInteractions.normalizedRadius(activePoint.radius).toFloat() * min(widthPx, heightPx)
              val handleX = (activePoint.x.toFloat() * widthPx + rPx)
                .coerceIn(0.03f * widthPx, 0.97f * widthPx)
              val handleY = activePoint.y.toFloat() * heightPx
              if (hypot(down.position.x - handleX, down.position.y - handleY) <= hitPx) {
                mode = 1
                hitIndex = activeIdx
                down.consume()
                viewModel.beginSelectivePointDrag(activeIdx)
                liveLoupeUv = Pair(activePoint.x.toFloat(), activePoint.y.toFloat())
              }
            }

            if (mode == 0) {
              val hit = StageInteractions.hitSelectivePoint(
                points = pts,
                touchX = down.position.x,
                touchY = down.position.y,
                widthPx = widthPx,
                heightPx = heightPx,
                hitRadiusPx = hitPx,
              )
              if (hit != null) {
                mode = 2
                hitIndex = hit
                wasActiveTap = hit == activeIdx
                down.consume()
                viewModel.beginSelectivePointDrag(hit)
                liveLoupeUv = Pair(pts[hit].x.toFloat(), pts[hit].y.toFloat())
              } else if (pts.isEmpty() || draftParams.bool("addMode", true)) {
                // Defer the add until release so a two-finger pinch that starts
                // with one finger down never creates a stray point.
                mode = 3
                addValid = true
                down.consume()
              }
            }

            try {
              while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) break

                if (pressed.size >= 2) {
                  // Two-finger pinch anywhere on the stage resizes the active radius.
                  addValid = false
                  val curDraft = viewModel.uiState.value.edit.activeTool ?: break
                  if (curDraft.tool != "selective") break
                  val curPts = currentParams.value.selectivePoints()
                  val curIdx = curDraft.params.intOr("activePoint").coerceIn(0, max(0, curPts.lastIndex))
                  val pt = curPts.getOrNull(curIdx)
                  if (pt != null) {
                    if (!pinching) {
                      pinching = true
                      dragging = true
                      pinchStartRaw = StageInteractions.normalizedRadius(pt.radius) * 100.0
                      val a = pressed[0].position
                      val b = pressed[1].position
                      pinchStartDist = max(1f, hypot(b.x - a.x, b.y - a.y))
                      viewModel.setSelectiveMaskVisible(true)
                      liveLoupeUv = null
                    }
                    val a = pressed[0].position
                    val b = pressed[1].position
                    val dist = max(1f, hypot(b.x - a.x, b.y - a.y))
                    val raw = StageInteractions.pinchSelectiveRadius(pinchStartRaw, pinchStartDist, dist)
                    liveRadiusNorm = (raw / 100.0).toFloat()
                    viewModel.pinchActiveSelectiveRadius(pinchStartRaw, pinchStartDist, dist)
                  }
                  event.changes.forEach { if (it.pressed) it.consume() }
                  continue
                }

                if (pinching) {
                  // Wait for all fingers to lift; keep the mask until release.
                  event.changes.forEach { if (it.pressed) it.consume() }
                  continue
                }

                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                  if (mode != 0) change.consume()
                  break
                }

                when (mode) {
                  1 -> {
                    val cur = viewModel.uiState.value.edit.activeTool ?: break
                    val curPts = currentParams.value.selectivePoints()
                    val curIdx = cur.params.intOr("activePoint")
                    val pt = curPts.getOrNull(curIdx) ?: break
                    val dx = change.position.x - pt.x.toFloat() * widthPx
                    val dy = change.position.y - pt.y.toFloat() * heightPx
                    val raw = hypot(dx, dy) / min(widthPx, heightPx) * 100.0
                    liveRadiusNorm = StageInteractions.normalizedRadius(raw).toFloat()
                    viewModel.setActiveSelectiveRadius(raw)
                    change.consume()
                  }
                  2 -> {
                    if (!dragging && hypot(change.position.x - down.position.x, change.position.y - down.position.y) > slopPx) {
                      dragging = true
                    }
                    if (dragging) {
                      val uv = StageInteractions.canvasToUv(
                        change.position.x,
                        change.position.y,
                        widthPx,
                        heightPx,
                        StageInteractions.SELECTIVE_MIN_UV,
                        StageInteractions.SELECTIVE_MAX_UV,
                      )
                      val fx = uv.x.toFloat()
                      val fy = uv.y.toFloat()
                      livePoint = LivePoint(hitIndex, fx, fy)
                      liveLoupeUv = Pair(fx, fy)
                      viewModel.moveActiveSelectivePointTo(fx, fy)
                    }
                    change.consume()
                  }
                  3 -> {
                    if (hypot(change.position.x - down.position.x, change.position.y - down.position.y) > slopPx) {
                      addValid = false
                    }
                    change.consume()
                  }
                  else -> {
                    // Blank single-finger drag: leave it to the stage's axis-locked
                    // scrub / parameter-menu gesture. Stop observing if it was consumed.
                    if (change.isConsumed) break
                  }
                }
              }
            } finally {
              if (mode == 2 && wasActiveTap && !dragging && !pinching) {
                quickPillIndex = hitIndex
              }
              if (mode == 3 && addValid && !pinching) {
                val uv = StageInteractions.canvasToUv(
                  down.position.x,
                  down.position.y,
                  widthPx,
                  heightPx,
                  StageInteractions.SELECTIVE_MIN_UV,
                  StageInteractions.SELECTIVE_MAX_UV,
                )
                viewModel.addSelectivePoint(uv.x.toFloat(), uv.y.toFloat())
              }
              if (mode != 0 || pinching) {
                livePoint = null
                liveRadiusNorm = null
                liveLoupeUv = null
                if (mode == 1 || mode == 2 || pinching) {
                  viewModel.endSelectiveDrag()
                }
              }
            }
          }
        },
    ) {
      val points = parsedPoints
      val activeIndex = params.intOr("activePoint")
      val live = livePoint
      val liveRadius = liveRadiusNorm
      val loupeAnchorUv = liveLoupeUv ?: loupePosition

      if (showPoints) {
        points.forEachIndexed { index, point ->
          val override = if (live?.index == index) live else null
          val px = if (override != null) override.x * size.width else (point.x * size.width).toFloat()
          val py = if (override != null) override.y * size.height else (point.y * size.height).toFloat()
          val pos = Offset(px, py)
          val isActive = index == activeIndex
          if (isActive) {
            val radiusNorm = liveRadius
              ?: StageInteractions.normalizedRadius(point.radius).toFloat()
            val rPx = radiusNorm * min(size.width, size.height)
            val guideVisible = showMask || liveRadius != null || liveLoupeUv != null
            if (guideVisible) {
              drawCircle(color = ssAccent.copy(alpha = 0.16f), center = pos, radius = rPx)
              drawCircle(
                color = ssAccent,
                center = pos,
                radius = rPx,
                style = guideStroke,
              )
              // Right-edge radius handle.
              val handleX = (pos.x + rPx).coerceIn(0.03f * size.width, 0.97f * size.width)
              val handle = Offset(handleX, pos.y)
              drawCircle(color = ssBg.copy(alpha = 0.6f), center = handle, radius = 9f * d)
              drawCircle(color = Color.White, center = handle, radius = 8f * d)
              drawCircle(color = ssAccent, center = handle, radius = 3.5f * d)
            }
          }
          val badgeR = 12f * d
          drawCircle(color = ssBg.copy(alpha = 0.75f), center = pos, radius = badgeR + 2f * d)
          drawCircle(
            color = if (isActive) ssAccent else ssPointBg,
            center = pos,
            radius = badgeR,
          )
          badgePaint.color = (if (isActive) ssBg else Color.White).toArgb()
          val label = StageInteractions.selectiveBadgeLabel(isActive, index, activeParamKey)
          drawContext.canvas.nativeCanvas.drawText(
            label,
            pos.x,
            pos.y + badgePaint.textSize * 0.36f,
            badgePaint,
          )
        }
      }

      // Magnifier loupe: circular crop of the original source preview, offset
      // above the finger, with an amber border and red crosshair.
      if (loupeAnchorUv != null) {
        val loupeRadius = 56f * d
        val anchorX = loupeAnchorUv.first * size.width
        val anchorY = loupeAnchorUv.second * size.height
        val minCenter = loupeRadius + 4f
        val maxX = (size.width - minCenter).coerceAtLeast(minCenter)
        val maxY = (size.height - minCenter).coerceAtLeast(minCenter)
        val loupePos = Offset(
          anchorX.coerceIn(minCenter, maxX),
          (anchorY - StageInteractions.SELECTIVE_LOUPE_OFFSET_DP * d).coerceIn(minCenter, maxY),
        )
        drawCircle(color = ssLoupeBg.copy(alpha = 0.92f), center = loupePos, radius = loupeRadius)
        if (sourceImage != null) {
          val imgW = sourceImage.width
          val imgH = sourceImage.height
          if (imgW > 0 && imgH > 0) {
            val srcW = (0.22 * imgW).roundToInt().coerceIn(1, imgW)
            val srcH = (0.22 * imgH).roundToInt().coerceIn(1, imgH)
            val sx = StageInteractions.pixelCoord(loupeAnchorUv.first.toDouble(), imgW)
            val sy = StageInteractions.pixelCoord(loupeAnchorUv.second.toDouble(), imgH)
            val srcX = (sx - srcW / 2).coerceIn(0, max(0, imgW - srcW))
            val srcY = (sy - srcH / 2).coerceIn(0, max(0, imgH - srcH))
            loupeClipPath.reset()
            loupeClipPath.addOval(
              Rect(
                loupePos.x - loupeRadius,
                loupePos.y - loupeRadius,
                loupePos.x + loupeRadius,
                loupePos.y + loupeRadius,
              ),
            )
            clipPath(loupeClipPath) {
              drawImage(
                image = sourceImage,
                srcOffset = IntOffset(srcX, srcY),
                srcSize = IntSize(srcW, srcH),
                dstOffset = IntOffset(
                  (loupePos.x - loupeRadius).roundToInt(),
                  (loupePos.y - loupeRadius).roundToInt(),
                ),
                dstSize = IntSize(
                  (loupeRadius * 2f).roundToInt().coerceAtLeast(1),
                  (loupeRadius * 2f).roundToInt().coerceAtLeast(1),
                ),
              )
            }
          }
        }
        drawCircle(
          color = ssAccent,
          center = loupePos,
          radius = loupeRadius,
          style = guideStroke,
        )
        drawLine(
          color = ssLoupeCross,
          start = Offset(loupePos.x - loupeRadius * 0.35f, loupePos.y),
          end = Offset(loupePos.x + loupeRadius * 0.35f, loupePos.y),
          strokeWidth = 1.5f * d,
        )
        drawLine(
          color = ssLoupeCross,
          start = Offset(loupePos.x, loupePos.y - loupeRadius * 0.35f),
          end = Offset(loupePos.x, loupePos.y + loupeRadius * 0.35f),
          strokeWidth = 1.5f * d,
        )
      }
    }

    // Quick Reset / Delete pill for the selected point.
    quickPillIndex?.let { index ->
      val point = params.selectivePoints().getOrNull(index)
      if (point != null) {
        val pillX = ((point.x * widthPx).toFloat() - 58f * d)
          .coerceIn(4f * d, (widthPx - 124f * d).coerceAtLeast(4f * d))
        val pillY = ((point.y * heightPx).toFloat() + 26f * d)
          .coerceIn(4f * d, (heightPx - 42f * d).coerceAtLeast(4f * d))
        val pillShape = RoundedCornerShape(50)
        Row(
          modifier = Modifier
            .offset { IntOffset(pillX.roundToInt(), pillY.roundToInt()) }
            .clip(pillShape)
            .background(SsTheme.menuBg)
            .border(1.dp, SsTheme.borderPill, pillShape),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "Reset",
            color = SsTheme.textPrimary,
            fontSize = 12.sp,
            modifier = Modifier
              .clickable(role = Role.Button) {
                viewModel.resetSelectivePoint(index)
                quickPillIndex = null
              }
              .padding(horizontal = 12.dp, vertical = 8.dp),
          )
          Box(
            modifier = Modifier
              .width(1.dp)
              .height(20.dp)
              .background(SsTheme.borderPill),
          )
          Text(
            text = "Delete",
            color = SsTheme.danger,
            fontSize = 12.sp,
            modifier = Modifier
              .clickable(role = Role.Button) {
                viewModel.deleteSelectivePoint(index)
                quickPillIndex = null
              }
              .padding(horizontal = 12.dp, vertical = 8.dp),
          )
        }
      }
    }
  }
}
