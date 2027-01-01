package app.colorcrop.editor.ui

import app.colorcrop.editor.engine.model.SelectivePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure gesture / overlay math behind Fixes 2-5: axis locking, 280 dp scrub
 * scaling, vertical parameter-menu rows, selective hit testing + radius math,
 * and lens-blur guide geometry matching the AGSL shader.
 */
class StageInteractionsTest {

  // ---- Fix 4: axis lock + scrub sensitivity -------------------------------

  @Test
  fun lockAxis_waitsFor18DpSlopAndRequires16xDirectionalBias() {
    assertEquals(18f, StageInteractions.TOUCH_SLOP_DP, 0f)
    assertEquals(1.6f, StageInteractions.AXIS_BIAS_RATIO, 0f)
    assertEquals(8f, StageInteractions.HOLD_SLOP_DP, 0f)
    assertEquals(20f, StageInteractions.SLIDER_SAFE_MARGIN_DP, 0f)

    // Under 18 dp slop stays undecided.
    assertEquals(DragAxis.UNDECIDED, StageInteractions.lockAxis(3f, 17f, 18f))
    assertEquals(DragAxis.UNDECIDED, StageInteractions.lockAxis(-17f, -5f, 18f))
    // Diagonal drags without 1.6x directional dominance stay undecided (no accidental param menu).
    assertEquals(DragAxis.UNDECIDED, StageInteractions.lockAxis(20f, 18f, 18f))
    assertEquals(DragAxis.UNDECIDED, StageInteractions.lockAxis(18f, 18f, 18f))
    assertEquals(DragAxis.UNDECIDED, StageInteractions.lockAxis(20f, 14f, 18f))
    // Clear >= 1.6x horizontal or vertical locks decisively.
    assertEquals(DragAxis.HORIZONTAL, StageInteractions.lockAxis(20f, 10f, 18f))
    assertEquals(DragAxis.HORIZONTAL, StageInteractions.lockAxis(-32f, 20f, 18f))
    assertEquals(DragAxis.VERTICAL, StageInteractions.lockAxis(10f, -20f, 18f))
    assertEquals(DragAxis.VERTICAL, StageInteractions.lockAxis(12f, 24f, 18f))
  }

  @Test
  fun snapWithZeroDetent_andKeyframeProximity() {
    // Bipolar -100..+100 snaps gently within +/-1.5.
    assertEquals(0.0 to true, StageInteractions.snapWithZeroDetent(1.4, -100.0, 100.0, 1.0))
    assertEquals(0.0 to true, StageInteractions.snapWithZeroDetent(-1.5, -100.0, 100.0, 1.0))
    assertEquals(2.0 to false, StageInteractions.snapWithZeroDetent(1.6, -100.0, 100.0, 1.0))
    assertEquals(-3.0 to false, StageInteractions.snapWithZeroDetent(-2.6, -100.0, 100.0, 1.0))
    // Unipolar 0..100 does not claim zero-detent snap.
    assertEquals(1.0 to false, StageInteractions.snapWithZeroDetent(1.2, 0.0, 100.0, 1.0))
    assertEquals(0.0 to false, StageInteractions.snapWithZeroDetent(0.2, 0.0, 100.0, 1.0))
    // Keyframe proximity detection.
    val markers = listOf(500L, 1500L, 3000L)
    assertTrue(StageInteractions.isNearKeyframe(540L, markers))
    assertTrue(StageInteractions.isNearKeyframe(1420L, markers))
    assertFalse(StageInteractions.isNearKeyframe(900L, markers))
  }

  @Test
  fun scrubRaw_fullRangeIs280DpScaledByDensity() {
    // Moving 280 px at density 1 covers the whole -100..100 span from 0.
    assertEquals(200.0, StageInteractions.scrubRaw(0.0, 280f, 1f, -100.0, 100.0), 1e-6)
    assertEquals(-200.0, StageInteractions.scrubRaw(0.0, -280f, 1f, -100.0, 100.0), 1e-6)
    // Quarter of the track is a quarter of the span.
    assertEquals(50.0, StageInteractions.scrubRaw(0.0, 70f, 1f, -100.0, 100.0), 1e-6)
    // Density 2 stretches the track to 560 px so 140 px is still +25% span.
    assertEquals(50.0, StageInteractions.scrubRaw(0.0, 140f, 2f, -100.0, 100.0), 1e-6)
    // Starts from the captured start value, not zero/current drift.
    assertEquals(-20.0, StageInteractions.scrubRaw(-20.0, 0f, 2.5f, -100.0, 100.0), 1e-6)
    // Non-positive density falls back to 1 so tiny touches never explode.
    assertEquals(0.5, StageInteractions.scrubRaw(0.0, 1.4f, 0f, 0.0, 100.0), 1e-6)
    // Tiny touch stays tiny (never jumps 0 -> 100).
    assertEquals(4.0, StageInteractions.scrubRaw(0.0, 5.6f, 1f, -100.0, 100.0), 1e-6)
  }

  // ---- Fix 5: vertical drag parameter menu --------------------------------

  @Test
  fun verticalParamIndex_movesOneRowPer44DpAndClamps() {
    // One row per 44 px at density 1.
    assertEquals(1, StageInteractions.verticalParamIndex(0, 43f, 1f, 5))
    assertEquals(1, StageInteractions.verticalParamIndex(0, 44f, 1f, 5))
    assertEquals(2, StageInteractions.verticalParamIndex(0, 88f, 1f, 5))
    // Going up from row 1 stays on row 1 until half a row of travel.
    assertEquals(1, StageInteractions.verticalParamIndex(1, 20f, 1f, 5))
    assertEquals(0, StageInteractions.verticalParamIndex(1, -44f, 1f, 5))
    // Clamped at both ends — never wraps around.
    assertEquals(0, StageInteractions.verticalParamIndex(1, -500f, 1f, 5))
    assertEquals(4, StageInteractions.verticalParamIndex(3, 500f, 1f, 5))
    // Density 2 doubles the row size in pixels.
    assertEquals(1, StageInteractions.verticalParamIndex(0, 88f, 2f, 5))
    assertEquals(0, StageInteractions.verticalParamIndex(0, 10f, 0f, 5))
    // Empty parameter list is safe.
    assertEquals(0, StageInteractions.verticalParamIndex(0, 100f, 1f, 0))
  }

  // ---- Fix 2: selective touch mapping, hit testing, radius ---------------

  @Test
  fun canvasToUv_mapsTouchToFittedImageRect() {
    val inside = StageInteractions.canvasToUv(500f, 250f, 1000f, 500f, 0.02, 0.98)
    assertEquals(0.5, inside.x, 1e-6)
    assertEquals(0.5, inside.y, 1e-6)
    val clamped = StageInteractions.canvasToUv(-10f, 9999f, 1000f, 500f, 0.02, 0.98)
    assertEquals(0.02, clamped.x, 1e-6)
    assertEquals(0.98, clamped.y, 1e-6)
    // Zero-size canvas never divides by zero (falls back to 1px then clamps).
    val zero = StageInteractions.canvasToUv(10f, 10f, 0f, 0f, 0.02, 0.98)
    assertEquals(0.98, zero.x, 1e-6)
    assertEquals(0.98, zero.y, 1e-6)
  }

  @Test
  fun pixelCoord_samplesCorrectSourcePixel() {
    // floor(uv * size) matches the shader's pixel grid (top-left origin, no flip).
    assertEquals(0, StageInteractions.pixelCoord(0.0, 10))
    assertEquals(9, StageInteractions.pixelCoord(1.0, 10))
    assertEquals(5, StageInteractions.pixelCoord(0.5, 10))
    assertEquals(2, StageInteractions.pixelCoord(0.25, 10))
    assertEquals(7, StageInteractions.pixelCoord(0.75, 10))
    assertEquals(9, StageInteractions.pixelCoord(0.999, 10))
    assertEquals(0, StageInteractions.pixelCoord(-3.0, 10))
    assertEquals(9, StageInteractions.pixelCoord(4.0, 10))
    assertEquals(0, StageInteractions.pixelCoord(0.5, 1))
    assertEquals(0, StageInteractions.pixelCoord(0.5, 0))
    // Non-square bitmap: each axis uses its own dimension.
    assertEquals(2, StageInteractions.pixelCoord(0.5, 5))
    assertEquals(7, StageInteractions.pixelCoord(0.5, 15))
  }

  @Test
  fun rgbFromArgb_extractsNormalizedChannels() {
    val (r, g, b) = StageInteractions.rgbFromArgb(0xFFFF8000.toInt())
    assertEquals(1.0, r, 1e-6)
    assertEquals(128.0 / 255.0, g, 1e-6)
    assertEquals(0.0, b, 1e-6)
    val black = StageInteractions.rgbFromArgb(0xFF000000.toInt())
    assertEquals(0.0, black.first, 0.0)
    assertEquals(0.0, black.second, 0.0)
    assertEquals(0.0, black.third, 0.0)
  }

  @Test
  fun rgbFromArgb_staysNormalizedUnitRangeForEveryChannelValue() {
    for (v in 0..255) {
      val argb = (0xFF shl 24) or (v shl 16) or ((255 - v) shl 8) or v
      val (r, g, b) = StageInteractions.rgbFromArgb(argb)
      assertEquals(v / 255.0, r, 1e-12)
      assertEquals((255 - v) / 255.0, g, 1e-12)
      assertEquals(v / 255.0, b, 1e-12)
      assertTrue(r in 0.0..1.0 && g in 0.0..1.0 && b in 0.0..1.0)
    }
    // Alpha is ignored; channels are never returned on a 0..255 scale.
    val translucent = StageInteractions.rgbFromArgb(0x80FF8040.toInt())
    assertEquals(1.0, translucent.first, 1e-9)
    assertEquals(128.0 / 255.0, translucent.second, 1e-9)
    assertEquals(64.0 / 255.0, translucent.third, 1e-9)
  }

  @Test
  fun hitSelectivePoint_returnsNearestWithinRadius() {
    val points = listOf(
      SelectivePoint(id = "a", x = 0.25, y = 0.25),
      SelectivePoint(id = "b", x = 0.5, y = 0.5),
      SelectivePoint(id = "c", x = 0.75, y = 0.75),
    )
    val w = 1000f
    val h = 1000f
    // Within 22 px of "b" -> index 1.
    assertEquals(1, StageInteractions.hitSelectivePoint(points, 510f, 500f, w, h, 22f))
    // Touches near "a" win over the farther point.
    assertEquals(0, StageInteractions.hitSelectivePoint(points, 250f, 260f, w, h, 22f))
    // Nothing within radius -> null (blank tap adds a point).
    assertNull(StageInteractions.hitSelectivePoint(points, 500f, 250f, w, h, 22f))
    assertNull(StageInteractions.hitSelectivePoint(emptyList(), 500f, 250f, w, h, 22f))
  }

  @Test
  fun radiusHelpers_matchShaderNormalizationAndClamps() {
    assertEquals(0.5, StageInteractions.normalizeRadius(50.0), 1e-9)
    assertEquals(0.3, StageInteractions.normalizeRadius(0.3), 1e-9)
    assertEquals(1.0, StageInteractions.normalizeRadius(1.0), 1e-9)
    assertEquals(0.5, StageInteractions.normalizedRadius(50.0), 1e-9)
    assertEquals(0.05, StageInteractions.normalizedRadius(2.0), 1e-9) // 2% clamps to 5%
    assertEquals(0.8, StageInteractions.normalizedRadius(140.0), 1e-9)
  }

  private val samplePoint = SelectivePoint(
    id = "p",
    x = 0.5,
    y = 0.5,
    radius = 0.28,
    brightness = 0.0,
    contrast = 0.0,
    saturation = 0.0,
    structure = 0.0,
  )

  @Test
  fun withSelectiveParam_updatesAndClampsPerField() {
    val bright = StageInteractions.withSelectiveParam(samplePoint, "brightness", 140.0)
    assertEquals(100.0, bright.brightness, 0.0)
    val contrast = StageInteractions.withSelectiveParam(samplePoint, "contrast", -250.0)
    assertEquals(-100.0, contrast.contrast, 0.0)
    val sat = StageInteractions.withSelectiveParam(samplePoint, "saturation", 40.0)
    assertEquals(40.0, sat.saturation, 0.0)
    val structure = StageInteractions.withSelectiveParam(samplePoint, "structure", -12.0)
    assertEquals(-12.0, structure.structure, 0.0)
    val temperature = StageInteractions.withSelectiveParam(samplePoint, "temperature", 130.0)
    assertEquals(100.0, temperature.temperature, 0.0)
    val tint = StageInteractions.withSelectiveParam(samplePoint, "tint", -45.0)
    assertEquals(-45.0, tint.tint, 0.0)
    // Radius accepts raw 5..80 (normalized to 0.05..0.8).
    val radius = StageInteractions.withSelectiveParam(samplePoint, "radius", 50.0)
    assertEquals(0.5, radius.radius, 1e-9)
    val small = StageInteractions.withSelectiveParam(samplePoint, "radius", 2.0)
    assertEquals(0.05, small.radius, 1e-9)
    assertEquals(samplePoint, StageInteractions.withSelectiveParam(samplePoint, "unknown", 3.0))
  }

  @Test
  fun selectiveParamValue_andTopLevelPatch_mirrorPointFields() {
    val edited = samplePoint.copy(
      brightness = 12.0,
      contrast = -34.0,
      saturation = 56.0,
      structure = -78.0,
      temperature = 23.0,
      tint = -19.0,
      radius = 0.45,
    )
    assertEquals(12.0, StageInteractions.selectiveParamValue(edited, "brightness", 0.0), 0.0)
    assertEquals(-34.0, StageInteractions.selectiveParamValue(edited, "contrast", 0.0), 0.0)
    assertEquals(56.0, StageInteractions.selectiveParamValue(edited, "saturation", 0.0), 0.0)
    assertEquals(-78.0, StageInteractions.selectiveParamValue(edited, "structure", 0.0), 0.0)
    assertEquals(23.0, StageInteractions.selectiveParamValue(edited, "temperature", 0.0), 0.0)
    assertEquals(-19.0, StageInteractions.selectiveParamValue(edited, "tint", 0.0), 0.0)
    assertEquals(45.0, StageInteractions.selectiveParamValue(edited, "radius", 0.0), 1e-9)
    assertEquals(7.5, StageInteractions.selectiveParamValue(edited, "unknown", 7.5), 0.0)

    val patch = StageInteractions.selectiveTopLevelPatch(edited)
    assertEquals(12.0, patch["brightness"] as Double, 0.0)
    assertEquals(-34.0, patch["contrast"] as Double, 0.0)
    assertEquals(56.0, patch["saturation"] as Double, 0.0)
    assertEquals(-78.0, patch["structure"] as Double, 0.0)
    assertEquals(23.0, patch["temperature"] as Double, 0.0)
    assertEquals(-19.0, patch["tint"] as Double, 0.0)
    assertEquals(45.0, patch["radius"] as Double, 1e-9)
  }

  @Test
  fun selectivePinchRadius_scalesFromStartAndClampsToRange() {
    assertEquals(40.0, StageInteractions.pinchSelectiveRadius(20.0, 100f, 200f), 1e-9)
    assertEquals(10.0, StageInteractions.pinchSelectiveRadius(20.0, 100f, 50f), 1e-9)
    assertEquals(80.0, StageInteractions.pinchSelectiveRadius(50.0, 100f, 400f), 1e-9)
    assertEquals(5.0, StageInteractions.pinchSelectiveRadius(20.0, 100f, 5f), 1e-9)
    // Degenerate start distance falls back to the clamped start value.
    assertEquals(28.0, StageInteractions.pinchSelectiveRadius(28.0, 0f, 100f), 1e-9)
  }

  @Test
  fun selectiveBadgeLabels_mapActiveParamAndIndex() {
    assertEquals("B", StageInteractions.selectiveParamBadge("brightness"))
    assertEquals("C", StageInteractions.selectiveParamBadge("contrast"))
    assertEquals("D", StageInteractions.selectiveParamBadge("structure"))
    assertEquals("S", StageInteractions.selectiveParamBadge("saturation"))
    assertEquals("T", StageInteractions.selectiveParamBadge("temperature"))
    assertEquals("Ti", StageInteractions.selectiveParamBadge("tint"))
    assertEquals("R", StageInteractions.selectiveParamBadge("radius"))
    assertEquals("Ti", StageInteractions.selectiveBadgeLabel(true, 3, "tint"))
    assertEquals("2", StageInteractions.selectiveBadgeLabel(false, 1, "tint"))
  }

  // ---- Fix 3: lens-blur guides matching the shader ------------------------

  private fun radialGeometry(
    centerX: Double = 0.5,
    centerY: Double = 0.4,
    rawRadius: Double = 28.0,
    transitionRaw: Double = 40.0,
    angleDeg: Double = 0.0,
    linear: Boolean = false,
    widthPx: Float = 1000f,
    heightPx: Float = 800f,
  ) = LensBlurGuides.geometry(
    centerX = centerX,
    centerY = centerY,
    rawRadius = rawRadius,
    transitionRaw = transitionRaw,
    angleDeg = angleDeg,
    linear = linear,
    widthPx = widthPx,
    heightPx = heightPx,
  )

  @Test
  fun geometry_matchesShaderRadiusAndTransitionMath() {
    val g = radialGeometry()
    assertEquals(500f, g.centerPxX, 1e-3f)
    assertEquals(320f, g.centerPxY, 1e-3f)
    // radius 28 -> 0.28 * 800 = 224 px
    assertEquals(224f, g.innerRadiusPx, 1e-3f)
    // transition 40% -> 0.04 + 0.4 * (0.52 - 0.04) = 0.232 -> outer (0.28+0.232)*800
    assertEquals(409.6f, g.outerRadiusPx, 1e-3f)
    assertFalse(g.linear)

    // Fractional radius (<= 1) passes through unchanged, like the AGSL binder.
    val fractional = radialGeometry(rawRadius = 0.3, transitionRaw = 0.0)
    assertEquals(0.3f * 800f, fractional.innerRadiusPx, 1e-3f)
    assertEquals(0.34f * 800f, fractional.outerRadiusPx, 1e-3f)

    // Transition is clamped to 0..100.
    val wide = radialGeometry(transitionRaw = 250.0)
    assertEquals((0.28 + 0.52).toFloat() * 800f, wide.outerRadiusPx, 1e-3f)
  }

  @Test
  fun linearLines_areParallelAndOffsetByRadiusAndTransition() {
    val g = radialGeometry(angleDeg = 0.0, linear = true)
    val lines = LensBlurGuides.linearLines(g)
    assertEquals(4, lines.size)
    assertEquals(2, lines.count { it.dashed })
    assertEquals(2, lines.count { !it.dashed })
    // angle 0: normal (0,1), tangent horizontal -> start/end share y.
    for (line in lines) {
      assertEquals(line.startY, line.endY, 1e-3f)
      assertTrue(kotlin.math.abs(line.endX - line.startX) > 100f)
    }
    val solidYs = lines.filter { !it.dashed }.map { it.startY }.sorted()
    val dashedYs = lines.filter { it.dashed }.map { it.startY }.sorted()
    assertEquals(320f - 224f, solidYs[0], 1e-2f)
    assertEquals(320f + 224f, solidYs[1], 1e-2f)
    assertEquals(320f - 409.6f, dashedYs[0], 1e-2f)
    assertEquals(320f + 409.6f, dashedYs[1], 1e-2f)
  }

  @Test
  fun linearLines_rotateWithAngle() {
    val g = radialGeometry(angleDeg = 90.0, linear = true)
    // angle 90 deg: normal (sin 90, cos 90) = (1, 0), tangent vertical.
    assertEquals(1f, g.normalX, 1e-5f)
    assertEquals(0f, g.normalY, 1e-5f)
    val lines = LensBlurGuides.linearLines(g)
    for (line in lines) {
      assertEquals(line.startX, line.endX, 1e-2f)
      assertTrue(kotlin.math.abs(line.endY - line.startY) > 100f)
    }
    val solidXs = lines.filter { !it.dashed }.map { it.startX }.sorted()
    val dashedXs = lines.filter { it.dashed }.map { it.startX }.sorted()
    assertEquals(500f - 224f, solidXs[0], 1e-2f)
    assertEquals(500f + 224f, solidXs[1], 1e-2f)
    assertEquals(500f - 409.6f, dashedXs[0], 1e-2f)
    assertEquals(500f + 409.6f, dashedXs[1], 1e-2f)
  }

  @Test
  fun lensHandle_liesOnNormalBoundary() {
    // Radial handle sits on the +normal boundary: angle 0 -> normal (0,1).
    val radial = radialGeometry(angleDeg = 0.0)
    val (rx, ry) = StageInteractions.lensHandlePx(radial)
    assertEquals(500f, rx, 1e-2f)
    assertEquals(320f + 224f, ry, 1e-2f)

    val linear = radialGeometry(angleDeg = 90.0, linear = true)
    val (lx, ly) = StageInteractions.lensHandlePx(linear)
    assertEquals(500f + 224f, lx, 1e-2f)
    assertEquals(320f, ly, 1e-2f)

    val tilted = radialGeometry(angleDeg = 30.0, linear = true)
    val (tx, ty) = StageInteractions.lensHandlePx(tilted)
    assertEquals(500f + 224f * 0.5f, tx, 1e-2f)
    assertEquals(320f + 224f * 0.8660254f, ty, 1e-2f)
  }

  @Test
  fun angleFromTouch_mapsToShaderNormalAndMagnetSnapsAxes() {
    val g = radialGeometry(centerX = 0.5, centerY = 0.5, linear = true)
    // Straight right of center -> normal (1, 0) -> 90 degrees.
    assertEquals(90.0, StageInteractions.lensAngleDegFromTouch(700f, 400f, g), 1e-6)
    // Straight left -> -90.
    assertEquals(-90.0, StageInteractions.lensAngleDegFromTouch(300f, 400f, g), 1e-6)
    // Directly above -> normal (0,-1) is the same line as 0 deg -> snaps to 0.
    assertEquals(0.0, StageInteractions.lensAngleDegFromTouch(500f, 250f, g), 1e-6)
    // Directly below -> 0.
    assertEquals(0.0, StageInteractions.lensAngleDegFromTouch(500f, 550f, g), 1e-6)
    // Slight tilt near the vertical axis magnet-snaps to 0.
    assertEquals(0.0, StageInteractions.lensAngleDegFromTouch(501f, 280f, g), 1e-6)
    // Diagonal is rounded to whole degrees (-45 is the same line family as 135).
    val diagonal = StageInteractions.lensAngleDegFromTouch(600f, 300f, g)
    assertEquals(-45.0, diagonal, 1e-6)
  }

  @Test
  fun hitTests_coverCenterRingHandleAndRadiusBoundaries() {
    val g = radialGeometry(centerX = 0.5, centerY = 0.5, widthPx = 1000f, heightPx = 800f)
    // center (500, 400), inner 224, outer 409.6
    assertTrue(StageInteractions.hitFocusCenter(510f, 405f, g, 20f))
    assertFalse(StageInteractions.hitFocusCenter(530f, 405f, g, 20f))
    // radial handle sits on the inner circle at (500, 400 + 224)
    assertTrue(StageInteractions.hitFocusRingHandle(505f, 630f, g, 20f))
    assertFalse(StageInteractions.hitFocusRingHandle(500f, 400f, g, 20f))
    // Any touch within tolerance of either boundary hits a radius handle.
    assertTrue(StageInteractions.hitFocusRadius(500f + 224f, 400f, g, 12f))
    assertTrue(StageInteractions.hitFocusRadius(500f, 400f + 409.6f, g, 12f))
    assertFalse(StageInteractions.hitFocusRadius(500f + 300f, 400f, g, 12f))

    // Linear geometry uses perpendicular distance to the rotated normal.
    val linear = radialGeometry(centerX = 0.5, centerY = 0.5, angleDeg = 90.0, linear = true)
    // normal = (1,0) -> distance to boundary is |dx|.
    assertTrue(StageInteractions.hitFocusRadius(500f + 224f, 900f, linear, 10f))
    assertFalse(StageInteractions.hitFocusRadius(500f, 400f + 224f, linear, 10f))
  }

  @Test
  fun lensRadiusFromTouch_andPinch_clampTo5to80() {
    val g = radialGeometry(centerX = 0.5, centerY = 0.5, widthPx = 1000f, heightPx = 800f)
    // 320 px from center -> 320/800*100 = 40 raw.
    assertEquals(40.0, StageInteractions.lensRadiusRawFromTouch(820f, 400f, g), 1e-6)
    // Far touch clamps to 80; near touch clamps to 5.
    assertEquals(80.0, StageInteractions.lensRadiusRawFromTouch(5000f, 400f, g), 0.0)
    assertEquals(5.0, StageInteractions.lensRadiusRawFromTouch(505f, 400f, g), 0.0)

    assertEquals(64.0, StageInteractions.pinchRadius(32.0, 100f, 200f), 0.0)
    assertEquals(16.0, StageInteractions.pinchRadius(32.0, 200f, 100f), 0.0)
    assertEquals(80.0, StageInteractions.pinchRadius(70.0, 100f, 400f), 0.0)
    assertEquals(5.0, StageInteractions.pinchRadius(10.0, 200f, 20f), 0.0)
    // Degenerate start distance returns the starting radius clamped.
    assertEquals(28.0, StageInteractions.pinchRadius(28.0, 0f, 100f), 0.0)
    assertEquals(80.0, StageInteractions.pinchRadius(200.0, 0f, 100f), 0.0)
    assertNotNull(StageInteractions.lensRadiusRawFromTouch(500f, 401f, g))
  }

  // ---- Hold-anywhere original preview ------------------------------------

  @Test
  fun canvasHold_allowedOnlyInIdleMode() {
    assertTrue(StageInteractions.allowCanvasHold(null, false, false))
    // Active tools use the dedicated top-bar Compare button instead of canvas long-press.
    assertFalse(StageInteractions.allowCanvasHold("tuneImage", false, false))
    assertFalse(StageInteractions.allowCanvasHold("lensBlur", false, false))
    assertFalse(StageInteractions.allowCanvasHold("vignette", false, false))
    assertFalse(StageInteractions.allowCanvasHold("whiteBalance", false, false))
    assertFalse(StageInteractions.allowCanvasHold("crop", false, false))
    assertFalse(StageInteractions.allowCanvasHold("selective", false, false))
    assertFalse(StageInteractions.allowCanvasHold("brush", false, false))
    assertFalse(StageInteractions.allowCanvasHold("healing", false, false))
    assertFalse(StageInteractions.allowCanvasHold("text", false, false))
    assertFalse(StageInteractions.allowCanvasHold("doubleExposure", false, false))
    assertFalse(StageInteractions.allowCanvasHold("overlay", false, false))
    assertFalse(StageInteractions.allowCanvasHold("whiteBalance", true, false))
    assertFalse(StageInteractions.allowCanvasHold(null, false, true))
    assertFalse(StageInteractions.allowCanvasHold("tuneImage", false, true))
  }

  @Test
  fun withinHoldSlop_allowsOnlyStrictSmallMovement() {
    assertTrue(StageInteractions.withinHoldSlop(100f, 100f, 100f, 100f, 8f))
    assertTrue(StageInteractions.withinHoldSlop(100f, 100f, 105f, 105f, 8f))
    assertFalse(StageInteractions.withinHoldSlop(100f, 100f, 108f, 100f, 8f))
    assertFalse(StageInteractions.withinHoldSlop(100f, 100f, 100f, 91f, 8f))
  }
}
