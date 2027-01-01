package app.colorcrop.editor.ui.overlays

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import app.colorcrop.editor.engine.model.LayerMaskSupport
import app.colorcrop.editor.ui.LayerMaskEditorState
import app.colorcrop.editor.ui.MaskBrushMode
import kotlin.math.max
import kotlin.math.min

/**
 * Interactive overlay for Layer Mask painting:
 * - 1-finger drag paints a soft-feathered brush/eraser stroke (or drags mask
 *   offset when in video `MOVE` mode);
 * - 2-finger pinch zooms and pans the canvas without painting a stroke.
 *
 * Placed inside the zoomed canvas transform box so pointer positions map
 * directly to normalized `[0, 1]` image UV space regardless of zoom/pan.
 */
@Composable
fun LayerMaskOverlay(
  editor: LayerMaskEditorState,
  scale: Float,
  onTransformChange: (zoomDelta: Float, panDelta: Offset) -> Unit,
  onStrokeStart: (Double, Double) -> Unit,
  onStrokeMove: (Double, Double) -> Unit,
  onStrokeEnd: () -> Unit,
  onStrokeCancel: () -> Unit,
  onMaskOffsetStart: () -> Unit = {},
  onMaskOffsetDelta: (Double, Double) -> Unit = { _, _ -> },
  onMaskOffsetEnd: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val latestEditor = rememberUpdatedState(editor)
  val latestScale = rememberUpdatedState(scale)
  val latestTransform = rememberUpdatedState(onTransformChange)
  val latestStart = rememberUpdatedState(onStrokeStart)
  val latestMove = rememberUpdatedState(onStrokeMove)
  val latestEnd = rememberUpdatedState(onStrokeEnd)
  val latestCancel = rememberUpdatedState(onStrokeCancel)
  val latestOffsetStart = rememberUpdatedState(onMaskOffsetStart)
  val latestOffsetDelta = rememberUpdatedState(onMaskOffsetDelta)
  val latestOffsetEnd = rememberUpdatedState(onMaskOffsetEnd)

  var cursorPos by remember { mutableStateOf<Offset?>(null) }
  val ringStroke = remember { Stroke(width = 2f) }
  val ringOutlineStroke = remember { Stroke(width = 4f) }

  Canvas(
    modifier = modifier
      .fillMaxSize()
      .pointerInput(Unit) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          val w = max(1f, size.width.toFloat())
          val h = max(1f, size.height.toFloat())
          val curEditor = latestEditor.value
          var painting = curEditor.mode != MaskBrushMode.MOVE
          var movingMask = curEditor.mode == MaskBrushMode.MOVE
          var zoomed = false
          var lastPos = down.position

          if (painting) {
            cursorPos = down.position
            latestStart.value(
              (down.position.x / w).toDouble(),
              (down.position.y / h).toDouble(),
            )
          } else if (movingMask) {
            latestOffsetStart.value()
          }
          down.consume()

          while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) break

            if (pressed.size >= 2) {
              if (painting) {
                painting = false
                cursorPos = null
                latestCancel.value()
              }
              if (movingMask) {
                movingMask = false
                latestOffsetEnd.value()
              }
              zoomed = true
              val zoomChange = event.calculateZoom()
              val panChange = event.calculatePan()
              // Multiply pan by current scale so fingers stay anchored inside the zoomed Box.
              if (zoomChange != 1f || panChange != Offset.Zero) {
                val s = latestScale.value.coerceAtLeast(1f)
                latestTransform.value(zoomChange, panChange * s)
              }
              event.changes.forEach { it.consume() }
              continue
            }

            if (zoomed) {
              event.changes.forEach { it.consume() }
              continue
            }

            val change = pressed.firstOrNull { it.id == down.id } ?: continue
            val pos = change.position
            if (painting) {
              cursorPos = pos
              latestMove.value((pos.x / w).toDouble(), (pos.y / h).toDouble())
            } else if (movingMask) {
              val dx = (pos.x - lastPos.x) / w
              val dy = (pos.y - lastPos.y) / h
              if (dx != 0f || dy != 0f) {
                latestOffsetDelta.value(dx.toDouble(), dy.toDouble())
              }
            }
            lastPos = pos
            change.consume()
          }

          cursorPos = null
          if (painting) {
            latestEnd.value()
          }
          if (movingMask) {
            latestOffsetEnd.value()
          }
        }
      },
  ) {
    val pos = cursorPos
    if (pos != null && editor.mode != MaskBrushMode.MOVE) {
      val minDim = max(1f, min(size.width, size.height))
      val radiusPx = (LayerMaskSupport.sizeToNormalized(editor.brushSize) * minDim * 0.5).toFloat().coerceAtLeast(4f)
      val isErase = editor.mode == MaskBrushMode.ERASER || editor.brushStrength == 0
      drawCircle(
        color = Color.Black.copy(alpha = 0.45f),
        radius = radiusPx,
        center = pos,
        style = ringOutlineStroke,
      )
      drawCircle(
        color = if (isErase) Color(0xFFF25C54) else Color.White,
        radius = radiusPx,
        center = pos,
        style = ringStroke,
      )
    }
  }
}
