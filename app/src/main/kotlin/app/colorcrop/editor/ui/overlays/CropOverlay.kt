package app.colorcrop.editor.ui.overlays

import app.colorcrop.editor.ui.theme.SsTheme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.input.pointer.pointerInput
import app.colorcrop.editor.engine.math.CropHandle
import app.colorcrop.editor.engine.math.CropMath
import app.colorcrop.editor.engine.math.CropRect
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.bool
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.model.str
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/**
 * Interactive crop overlay drawn over the live (uncropped) preview.
 *
 * Visual spec (`UI_REF_SPEC.md` §4):
 * - outside the crop frame: `#000000` scrim at ~65% opacity;
 * - inside: 2 dp white border (85% opacity), 1 dp rule-of-thirds grid (35%),
 *   thick L-shaped corner brackets (26 dp arms, 3.5 dp stroke) that turn amber
 *   while dragged;
 * - 40 dp hit targets on the four corners and four edges, plus pan inside.
 *
 * Gesture performance: the in-progress rect lives in a local `liveRect` state
 * that is only read inside the Canvas draw lambda, so drags invalidate the draw
 * phase (not composition/layout) and never wait on the ViewModel. The final
 * rect commits once on finger lift; `liveRect` is cleared once params catch up.
 */
@Composable
fun CropOverlay(
  params: JsonMap,
  inputWidth: Int,
  inputHeight: Int,
  widthPx: Float,
  heightPx: Float,
  density: Float,
  onRectChange: (CropRect) -> Unit,
  modifier: Modifier = Modifier,
  straightenDeg: Double = params.num("straighten", 0.0),
  straightenActive: Boolean = false,
) {
  val paramsRect = CropMath.rectFromParams(params)
  val latestParams = rememberUpdatedState(params)
  val latestRect = rememberUpdatedState(paramsRect)
  val latestOnRectChange = rememberUpdatedState(onRectChange)
  val latestInput = rememberUpdatedState(inputWidth to inputHeight)

  var liveRect by remember { mutableStateOf<CropRect?>(null) }
  var activeHandle by remember { mutableStateOf(CropHandle.NONE) }

  // Once the committed params equal the last live rect, drop the transient
  // copy so the overlay reads straight from params again.
  LaunchedEffect(paramsRect) {
    val live = liveRect
    if (live != null && rectsNear(live, paramsRect)) liveRect = null
  }

  val d = if (density > 0.01f) density else 1f
  val halfHitPx = CropMath.HANDLE_HIT_DP * 0.5f * d

  val ssAccent = SsTheme.accent
  val anglePaint = remember(d) {
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      textAlign = Paint.Align.CENTER
      textSize = 13f * d
      typeface = Typeface.DEFAULT_BOLD
    }
  }
  Canvas(
    modifier = modifier.pointerInput(widthPx, heightPx, d, inputWidth, inputHeight) {
      if (widthPx <= 0f || heightPx <= 0f) return@pointerInput
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        // Crop owns all stage touches: outside taps are inert (scrim is
        // non-interactive) and must not fall through to param scrub/menu.
        down.consume()

        val startParams = latestParams.value
        val storedStart = CropMath.rectFromParams(startParams)
        val flipH = startParams.bool("flipH", false)
        val flipV = startParams.bool("flipV", false)
        val displayStart = CropMath.mirrorRect(storedStart, flipH, flipV)
        val handle = CropMath.hitTest(
          rect = displayStart,
          touchX = down.position.x,
          touchY = down.position.y,
          widthPx = widthPx,
          heightPx = heightPx,
          hitPx = halfHitPx,
        )
        if (handle == CropHandle.NONE) return@awaitEachGesture

        activeHandle = handle
        val aspect = startParams.str("aspect", "free")
        val rot = (startParams["rotate90"] as? Number)?.toInt() ?: 0
        val (inW, inH) = latestInput.value
        val lockedAspectPx = CropMath.lockedAspect(aspect, inW, inH, rot)
        val frameAspectPx = (widthPx / heightPx).toDouble()
        var latestStored = storedStart

        try {
          while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
              change.consume()
              break
            }
            val dxNorm = ((change.position.x - down.position.x) / widthPx).toDouble()
            val dyNorm = ((change.position.y - down.position.y) / heightPx).toDouble()
            val nextDisplay = CropMath.resizeRect(
              start = displayStart,
              handle = handle,
              dxNorm = dxNorm,
              dyNorm = dyNorm,
              lockedAspectPx = lockedAspectPx,
              frameAspect = frameAspectPx,
            )
            latestStored = CropMath.mirrorRect(nextDisplay, flipH, flipV)
            liveRect = latestStored
            change.consume()
          }
        } finally {
          activeHandle = CropHandle.NONE
          if (!rectsNear(latestStored, storedStart)) {
            // Keep liveRect until the committed params echo back (avoids flicker).
            latestOnRectChange.value(latestStored)
          } else {
            liveRect = null
          }
        }
      }
    },
  ) {
    val stored = liveRect ?: latestRect.value
    val p = latestParams.value
    val flipH = p.bool("flipH", false)
    val flipV = p.bool("flipV", false)
    val rect = CropMath.mirrorRect(stored, flipH, flipV)
    val active = activeHandle

    val l = rect.left.toFloat() * size.width
    val t = rect.top.toFloat() * size.height
    val r = rect.right.toFloat() * size.width
    val b = rect.bottom.toFloat() * size.height
    val w = r - l
    val h = b - t

    // Scrim outside the crop frame (all four bands).
    val scrim = Color.Black.copy(alpha = SCRIM_ALPHA)
    if (t > 0f) drawRect(scrim, Offset(0f, 0f), Size(size.width, t))
    if (b < size.height) drawRect(scrim, Offset(0f, b), Size(size.width, size.height - b))
    if (l > 0f) drawRect(scrim, Offset(0f, t), Size(l, h))
    if (r < size.width) drawRect(scrim, Offset(r, t), Size(size.width - r, h))

    // Rule-of-thirds grid (always visible).
    val straightening = abs(straightenDeg) >= 0.05
    val fineGrid = straightening || straightenActive
    val gridColor = Color.White.copy(alpha = if (straightenActive) 0.6f else 0.35f)
    val gridStroke = GRID_DP * d
    for (i in 1..2) {
      val fx = l + w * i / 3f
      drawLine(gridColor, Offset(fx, t), Offset(fx, b), strokeWidth = gridStroke)
      val fy = t + h * i / 3f
      drawLine(gridColor, Offset(l, fy), Offset(r, fy), strokeWidth = gridStroke)
    }

    // While straightening: a finer 9x9 alignment grid plus a horizon line
    // through the frame centre so a tilted horizon is easy to line up.
    if (fineGrid) {
      val fineColor = Color.White.copy(alpha = if (straightenActive) 0.4f else 0.22f)
      for (i in 1..8) {
        if (i % 3 == 0) continue
        val fx = l + w * i / 9f
        drawLine(fineColor, Offset(fx, t), Offset(fx, b), strokeWidth = 0.75f * d)
        val fy = t + h * i / 9f
        drawLine(fineColor, Offset(l, fy), Offset(r, fy), strokeWidth = 0.75f * d)
      }
      val horizonColor = (if (straightenActive) ssAccent else Color.White)
        .copy(alpha = if (straightenActive) 0.95f else 0.7f)
      val horizonY = t + h / 2f
      drawLine(
        horizonColor,
        Offset(l, horizonY),
        Offset(r, horizonY),
        strokeWidth = (if (straightenActive) 1.6f else 1.2f) * d,
      )
      // Small centre tick marks on the horizon line.
      val tick = 7f * d
      val cx = l + w / 2f
      drawLine(horizonColor, Offset(cx, horizonY - tick), Offset(cx, horizonY + tick), strokeWidth = 1.4f * d)
    }

    // 2 dp white frame border.
    drawRect(
      color = Color.White.copy(alpha = 0.88f),
      topLeft = Offset(l, t),
      size = Size(w, h),
      style = Stroke(width = BORDER_DP * d),
    )

    // L-shaped corner brackets, amber while that corner is being dragged.
    val arm = CORNER_ARM_DP * d
    val bracketStroke = CORNER_STROKE_DP * d
    val white = Color.White
    fun bracket(color: Color, x: Float, y: Float, dirX: Float, dirY: Float) {
      drawLine(
        color = color,
        start = Offset(x, y),
        end = Offset(x + dirX * arm, y),
        strokeWidth = bracketStroke,
        cap = StrokeCap.Square,
      )
      drawLine(
        color = color,
        start = Offset(x, y),
        end = Offset(x, y + dirY * arm),
        strokeWidth = bracketStroke,
        cap = StrokeCap.Square,
      )
    }
    bracket(if (active == CropHandle.TOP_LEFT) ssAccent else white, l, t, 1f, 1f)
    bracket(if (active == CropHandle.TOP_RIGHT) ssAccent else white, r, t, -1f, 1f)
    bracket(if (active == CropHandle.BOTTOM_LEFT) ssAccent else white, l, b, 1f, -1f)
    bracket(if (active == CropHandle.BOTTOM_RIGHT) ssAccent else white, r, b, -1f, -1f)

    // Live straighten angle pill (e.g. +3.5°) while straighten is non-zero or
    // being dragged, positioned just inside the top of the frame.
    if (fineGrid) {
      val label = formatStraightenAngle(straightenDeg)
      anglePaint.textSize = 13f * d
      val textWidth = anglePaint.measureText(label)
      val pillPad = 10f * d
      val pillHeight = 26f * d
      val pillWidth = textWidth + pillPad * 2f
      val pillLeft = (l + w / 2f - pillWidth / 2f).coerceIn(4f * d, (size.width - pillWidth - 4f * d).coerceAtLeast(4f * d))
      val pillTop = (t + 10f * d).coerceAtMost((b - pillHeight - 4f * d).coerceAtLeast(4f * d))
      drawRoundRect(
        color = Color(0xCC000000),
        topLeft = Offset(pillLeft, pillTop),
        size = Size(pillWidth, pillHeight),
        cornerRadius = CornerRadius(pillHeight / 2f),
      )
      anglePaint.color = ssAccent.toArgb()
      drawContext.canvas.nativeCanvas.drawText(
        label,
        pillLeft + pillWidth / 2f,
        pillTop + pillHeight / 2f + anglePaint.textSize * 0.36f,
        anglePaint,
      )
    }

    // Edge handle highlight (midpoint of each side) while dragging near it.
    val edgeHalf = EDGE_HANDLE_DP * 0.5f * d
    when (active) {
      CropHandle.LEFT -> drawLine(
        ssAccent, Offset(l, (t + b) / 2f - edgeHalf), Offset(l, (t + b) / 2f + edgeHalf),
        strokeWidth = bracketStroke, cap = StrokeCap.Square,
      )
      CropHandle.RIGHT -> drawLine(
        ssAccent, Offset(r, (t + b) / 2f - edgeHalf), Offset(r, (t + b) / 2f + edgeHalf),
        strokeWidth = bracketStroke, cap = StrokeCap.Square,
      )
      CropHandle.TOP -> drawLine(
        ssAccent, Offset((l + r) / 2f - edgeHalf, t), Offset((l + r) / 2f + edgeHalf, t),
        strokeWidth = bracketStroke, cap = StrokeCap.Square,
      )
      CropHandle.BOTTOM -> drawLine(
        ssAccent, Offset((l + r) / 2f - edgeHalf, b), Offset((l + r) / 2f + edgeHalf, b),
        strokeWidth = bracketStroke, cap = StrokeCap.Square,
      )
      else -> Unit
    }
  }
}

/** Formats a straighten angle as a signed, one-decimal readout: "+3.5°", "0°". */
internal fun formatStraightenAngle(deg: Double): String {
  val rounded = round(deg * 10.0) / 10.0
  if (abs(rounded) < 0.05) return "0°"
  val sign = if (rounded > 0) "+" else "−"
  return sign + String.format(Locale.US, "%.1f°", abs(rounded))
}

private fun rectsNear(a: CropRect, b: CropRect): Boolean =
  abs(a.left - b.left) < 1e-9 &&
    abs(a.top - b.top) < 1e-9 &&
    abs(a.right - b.right) < 1e-9 &&
    abs(a.bottom - b.bottom) < 1e-9

private const val SCRIM_ALPHA = 0.65f
private const val BORDER_DP = 2f
private const val GRID_DP = 1f
private const val CORNER_ARM_DP = 26f
private const val CORNER_STROKE_DP = 3.5f
private const val EDGE_HANDLE_DP = 20f
