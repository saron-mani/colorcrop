package app.colorcrop.editor.engine.gpu

import app.colorcrop.editor.engine.math.CropMath
import app.colorcrop.editor.engine.math.ExpandMath
import app.colorcrop.editor.engine.math.HeadPoseMath
import app.colorcrop.editor.engine.math.HeadPoseParams
import app.colorcrop.editor.engine.math.PortraitMath
import app.colorcrop.editor.engine.model.CanonicalSpecs
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.FacePose
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for P3.5 Batch C (9 geometry / raster / overlay tools), the
 * unified 33-tool registry, curves LUT wiring and pure CPU math helpers.
 */
class ToolShadersBatchCTest {

    private val forbiddenGlslTokens = listOf(
        "#version",
        "#include",
        "precision highp",
        "out vec4",
        "in vec2",
        "uniform sampler2D",
        "gl_FragColor",
        "texture(",
        "vUv",
    )

    private fun assertBalanced(name: String, source: String) {
        assertEquals("$name braces", source.count { it == '{' }, source.count { it == '}' })
        assertEquals("$name parens", source.count { it == '(' }, source.count { it == ')' })
    }

    private fun assertNoGlslOnly(name: String, source: String) {
        for (token in forbiddenGlslTokens) {
            assertFalse("$name must not contain GLSL-only token '$token'", source.contains(token))
        }
        assertTrue("$name needs half4 main(float2)", source.contains("half4 main(float2"))
    }

    private fun assertHasUniforms(source: String, uniforms: List<String>) {
        for (u in uniforms) assertTrue("source missing uniform: $u", source.contains(u))
    }

    private fun assertHasHelpers(source: String, helpers: List<String>) {
        for (h in helpers) assertTrue("source missing helper: $h", source.contains(h))
    }

    private val commonUniforms = listOf(
        "uniform shader uTex;",
        "uniform float2 uSize;",
        "uniform shader uMask;",
        "uniform float2 uMaskSize;",
        "uniform float uMaskEnabled;",
        "uniform float uMaskInverted;",
        "uniform float uMaskShowOverlay;",
    )

    private val commonHelpers = listOf(
        "float getLuma(",
        "softHighlightRoll(",
        "applyMaskComposite(",
        "blurDisc8(",
        "blurDisc12(",
        "blurDisc16(",
        "mirrorUv(",
    )

    private fun spec(id: String): ToolShaders.ToolShaderSpec =
        ToolShadersBatchC.BATCH_C_BY_ID[id] ?: error("missing spec $id")

    private fun ctx() = ToolRenderContext.full(1024, 768)

    // ---- crop ----

    @Test
    fun crop_shaderAndBinder() {
        val source = spec("crop").assemble()
        assertNoGlslOnly("crop", source); assertBalanced("crop", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec2 uSrcSize;", "uniform vec4 uCropRect;", "uniform int uRotate90;",
            "uniform float uStraighten;", "uniform float uFlipH;", "uniform float uFlipV;",
            "uniform float uFullFrame;",
        ))
        // Exact singularity-free straighten: fullFrame output override, XOR
        // flip angle sign, radians clamped to ±45°, physical pixel-space
        // auto-inscribe scale (pivot to nearest image edge), and an opaque
        // out-of-frame guard.
        assertTrue(source.contains("vec4 outRect = uFullFrame > 0.5 ? vec4(0.0, 0.0, 1.0, 1.0) : uCropRect;"))
        assertTrue(source.contains("float theta = abs(uFlipH - uFlipV) > 0.5 ? -uStraighten : uStraighten;"))
        assertTrue(source.contains("theta = clamp(theta, -0.7853981634, 0.7853981634);"))
        assertTrue(source.contains("float rotHalfW = halfExtent.x * absC + halfExtent.y * absS;"))
        assertTrue(source.contains("float rotHalfH = halfExtent.x * absS + halfExtent.y * absC;"))
        assertTrue(source.contains("float availW = max(1.0, min(pivot.x, 1.0 - pivot.x) * rotSize.x);"))
        assertTrue(source.contains("float availH = max(1.0, min(pivot.y, 1.0 - pivot.y) * rotSize.y);"))
        assertTrue(source.contains("float scale = max(1.0, max(rotHalfW / availW, rotHalfH / availH));"))
        assertTrue(source.contains("float2 spun = float2(p.x * c - p.y * s, p.x * s + p.y * c) / scale;"))
        assertFalse(source.contains("rectAspect"))
        assertTrue(source.contains("edited = vec4(0.0, 0.0, 0.0, 1.0);"))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("float4 sampleBicubicSrc(float2 uv, float2 texSize)"))
        assertTrue(source.contains("float cubicWeight(float f, int idx)"))
        assertTrue(source.contains("uTex.eval(sampleUv * texSize)"))
        // The render target is the crop output; node content is stretched to
        // uSize, so the bicubic source sample must use uSize (uSrcSize stays
        // only for the straightened rotation aspect).
        assertTrue(source.contains("edited = sampleBicubicSrc(srcTopDown, uSize);"))
        assertFalse(source.contains("sampleBicubicSrc(srcTopDown, uSrcSize)"))

        val w = ToolShadersBatchCTest.recording()
        spec("crop").bindUniforms(w.sink, mapOf(
            "left" to 0.1, "top" to 0.2, "right" to 0.9, "bottom" to 0.8,
            "rotate90" to 5.0, "straighten" to 45.0, "flipH" to true, "flipV" to false,
        ), ctx(), 0f)
        assertEquals(1024f, w.sink.vec2s["uSrcSize"]!![0], 1e-6f)
        assertEquals(768f, w.sink.vec2s["uSrcSize"]!![1], 1e-6f)
        assertEquals(0.1f, w.sink.vec4s["uCropRect"]!![0], 1e-6f)
        assertEquals(0.2f, w.sink.vec4s["uCropRect"]!![1], 1e-6f)
        assertEquals(0.9f, w.sink.vec4s["uCropRect"]!![2], 1e-6f)
        assertEquals(0.8f, w.sink.vec4s["uCropRect"]!![3], 1e-6f)
        assertEquals(1, w.sink.ints["uRotate90"]!!) // 5 mod 4
        assertEquals((Math.PI / 4.0).toFloat(), w.sink.floats["uStraighten"]!!, 1e-5f)
        assertEquals(1f, w.sink.floats["uFlipH"]!!, 1e-6f)
        assertEquals(0f, w.sink.floats["uFlipV"]!!, 1e-6f)
        assertEquals(0f, w.sink.floats["uFullFrame"]!!, 1e-6f)

        // Binder clamps straighten radians to ±45°.
        val wClamp = ToolShadersBatchCTest.recording()
        spec("crop").bindUniforms(wClamp.sink, mapOf("straighten" to 90.0), ctx(), 0f)
        assertEquals((Math.PI / 4.0).toFloat(), wClamp.sink.floats["uStraighten"]!!, 1e-5f)
        val wClampNeg = ToolShadersBatchCTest.recording()
        spec("crop").bindUniforms(wClampNeg.sink, mapOf("straighten" to -90.0), ctx(), 0f)
        assertEquals((-Math.PI / 4.0).toFloat(), wClampNeg.sink.floats["uStraighten"]!!, 1e-5f)

        val wFull = ToolShadersBatchCTest.recording()
        spec("crop").bindUniforms(wFull.sink, mapOf(
            "left" to 0.2, "top" to 0.1, "right" to 0.8, "bottom" to 0.9,
            "fullFrame" to true,
        ), ctx(), 0f)
        assertEquals(1f, wFull.sink.floats["uFullFrame"]!!, 1e-6f)
        assertEquals(0.2f, wFull.sink.vec4s["uCropRect"]!![0], 1e-6f)
        assertEquals(0.8f, wFull.sink.vec4s["uCropRect"]!![2], 1e-6f)

        val w2 = ToolShadersBatchCTest.recording()
        spec("crop").bindUniforms(w2.sink, mapOf(), ctx(), 0f)
        assertEquals(0f, w2.sink.vec4s["uCropRect"]!![0], 1e-6f)
        assertEquals(1f, w2.sink.vec4s["uCropRect"]!![2], 1e-6f)
        assertEquals(0, w2.sink.ints["uRotate90"]!!)
        assertEquals(0f, w2.sink.floats["uStraighten"]!!, 1e-6f)
        assertEquals(3, CropMath.normalizeRotate90(-1))
    }

    @Test
    fun cropStraightenScale_matchesShaderFormulaAndStaysBounded() {
        // Full-frame 4:3 expected bounded values and 16:9 45° cap (the AGSL
        // shader mirrors straightenInscribeScale exactly).
        val full43 = CropMath.straightenInscribeScale(15.0, app.colorcrop.editor.engine.math.CropRect.FULL, 4000, 3000)
        assertEquals(1.31, full43, 0.01)
        val full43At45 = CropMath.straightenInscribeScale(45.0, app.colorcrop.editor.engine.math.CropRect.FULL, 4000, 3000)
        assertEquals(1.65, full43At45, 0.01)
        val full169At45 = CropMath.straightenInscribeScale(45.0, app.colorcrop.editor.engine.math.CropRect.FULL, 1600, 900)
        assertTrue("full-frame 16:9 at 45° must be <= 2.5f, was $full169At45", full169At45 <= 2.5)

        // A tiny/offset crop rect must not collapse the scale (the old
        // rectAspect formula zoomed without bound for narrow rects).
        val tiny = app.colorcrop.editor.engine.math.CropRect(0.4, 0.4, 0.42, 0.42)
        val tinyScale = CropMath.straightenInscribeScale(45.0, tiny, 4000, 3000)
        assertTrue("tiny rect scale finite and bounded: $tinyScale", tinyScale.isFinite() && tinyScale in 1.0..2.5)

        // Source carries the bounded singularity-free formula, not the old
        // rectAspect reciprocal.
        val source = spec("crop").assemble()
        assertTrue(source.contains("float scale = max(1.0, max(rotHalfW / availW, rotHalfH / availH));"))
        assertTrue(source.contains("/ scale"))
        assertFalse(source.contains("1.0 / max(absC + absS"))
    }

    // ---- perspective ----

    @Test
    fun perspective_shaderAndBinder() {
        val source = spec("perspective").assemble()
        assertNoGlslOnly("perspective", source); assertBalanced("perspective", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform float3x3 uInvHomography;", "uniform int uFillMode;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("uInvHomography * float3(uv, 1.0)"))
        assertTrue(source.contains("blurDisc12(cUv, max(8.0, min(uSize.x, uSize.y) * 0.025))"))
        assertTrue(source.contains("float4(0.0, 0.0, 0.0, 1.0)"))
        assertTrue(source.contains("float4(1.0, 1.0, 1.0, 1.0)"))

        val w = ToolShadersBatchCTest.recording()
        spec("perspective").bindUniforms(w.sink, mapOf(), ctx(), 0f)
        assertEquals(9, w.sink.floatArrays["uInvHomography"]!!.size)
        assertEquals(3, w.sink.ints["uFillMode"]!!) // smart default

        for ((mode, expected) in listOf("black" to 0, "white" to 1, "mirror" to 2, "smart" to 3, "bogus" to 3)) {
            val wf = ToolShadersBatchCTest.recording()
            spec("perspective").bindUniforms(wf.sink, mapOf("fillMode" to mode), ctx(), 0f)
            assertEquals("perspective fillMode $mode", expected, wf.sink.ints["uFillMode"]!!)
        }
    }

    // ---- expand ----

    @Test
    fun expand_shaderAndBinder() {
        val source = spec("expand").assemble()
        assertNoGlslOnly("expand", source); assertBalanced("expand", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec4 uInnerBounds;",
            "uniform int uFillMode;", "uniform vec3 uSolidColor;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("uInnerBounds.xy"))
        assertTrue(source.contains("uFillMode == 2"))
        assertTrue(source.contains("uFillMode == 1"))
        // Node content is stretched to uSize; the inner rect maps into it with
        // uSize coordinates.
        assertTrue(source.contains("clamp(rel, float2(0.0), float2(1.0)) * uSize"))
        assertTrue(source.contains("uTex.eval(m * uSize)"))
        assertFalse(source.contains("uSrcSize"))

        val outCtx = ToolRenderContext(width = 1100, height = 600, inputWidth = 1000, inputHeight = 500)
        val w = ToolShadersBatchCTest.recording()
        spec("expand").bindUniforms(w.sink, mapOf(
            "top" to 10.0, "right" to 5.0, "bottom" to 10.0, "left" to 5.0,
            "fillMode" to "solid", "solidColor" to "#336699",
        ), outCtx, 0f)
        assertFalse(w.sink.vec2s.containsKey("uSrcSize"))
        assertEquals(50f / 1100f, w.sink.vec4s["uInnerBounds"]!![0], 1e-5f)
        assertEquals(50f / 600f, w.sink.vec4s["uInnerBounds"]!![1], 1e-5f)
        assertEquals(1000f / 1100f, w.sink.vec4s["uInnerBounds"]!![2], 1e-5f)
        assertEquals(500f / 600f, w.sink.vec4s["uInnerBounds"]!![3], 1e-5f)
        assertEquals(2, w.sink.ints["uFillMode"]!!)
        assertEquals(0x33 / 255f, w.sink.vec3s["uSolidColor"]!![0], 1e-5f)
        assertEquals(0x66 / 255f, w.sink.vec3s["uSolidColor"]!![1], 1e-5f)
        assertEquals(0x99 / 255f, w.sink.vec3s["uSolidColor"]!![2], 1e-5f)

        for ((mode, expected) in listOf("smart" to 0, "mirror" to 1, "solid" to 2, "bogus" to 0)) {
            val wf = ToolShadersBatchCTest.recording()
            spec("expand").bindUniforms(wf.sink, mapOf("fillMode" to mode), ctx(), 0f)
            assertEquals("expand fillMode $mode", expected, wf.sink.ints["uFillMode"]!!)
        }

        val pads = ExpandMath.computePads(1000, 500, topPct = 10.0, rightPct = 5.0, bottomPct = 10.0, leftPct = 5.0)
        assertEquals(50, pads.left); assertEquals(50, pads.right)
        assertEquals(50, pads.top); assertEquals(50, pads.bottom)
        assertEquals(1100, pads.outputWidth(1000))
        assertEquals(600, pads.outputHeight(500))
        assertTrue(ExpandMath.computePads(100, 100, 0.0, 0.0, 0.0, 0.0).isEmpty)
        assertEquals(50, ExpandMath.computePads(100, 100, 50.0, 0.0, 0.0, 0.0).top)
    }

    // ---- brush ----

    @Test
    fun brush_shaderAndBinder() {
        val source = spec("brush").assemble()
        assertNoGlslOnly("brush", source); assertBalanced("brush", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform shader uBrushMask;", "uniform float2 uBrushMaskSize;",
            "uniform float uHasBrush;", "uniform int uMode;",
            "uniform float uStrength;", "uniform float uShowMask;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("uMode == 0"))
        assertTrue(source.contains("uMode == 1"))
        assertTrue(source.contains("uMode == 2"))
        assertTrue(source.contains("float3(0.95, 0.22, 0.25)"))

        val w = ToolShadersBatchCTest.recording()
        spec("brush").bindUniforms(w.sink, mapOf(), ctx(), 0f)
        assertEquals(1, w.sink.ints["uMode"]!!) // exposure default
        assertEquals(0.3f, w.sink.floats["uStrength"]!!, 1e-6f)
        assertEquals(0f, w.sink.floats["uShowMask"]!!, 1e-6f)

        val w2 = ToolShadersBatchCTest.recording()
        spec("brush").bindUniforms(w2.sink, mapOf(
            "mode" to "dodgeBurn", "strength" to -50.0, "showMask" to true,
        ), ctx(), 0f)
        assertEquals(0, w2.sink.ints["uMode"]!!)
        assertEquals(-0.5f, w2.sink.floats["uStrength"]!!, 1e-6f)
        assertEquals(1f, w2.sink.floats["uShowMask"]!!, 1e-6f)

        assertEquals(0, CanonicalSpecs.brushModeIndex("dodgeBurn"))
        assertEquals(1, CanonicalSpecs.brushModeIndex("exposure"))
        assertEquals(2, CanonicalSpecs.brushModeIndex("temperature"))
        assertEquals(3, CanonicalSpecs.brushModeIndex("saturation"))
        assertEquals(1, CanonicalSpecs.brushModeIndex("unknown"))
        assertEquals(1, CanonicalSpecs.brushModeIndex(null))
    }

    // ---- healing ----

    @Test
    fun healing_shaderAndBinder() {
        val source = spec("healing").assemble()
        assertNoGlslOnly("healing", source); assertBalanced("healing", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform shader uPatch;", "uniform float2 uPatchSize;",
            "uniform float uHasPatch;", "uniform float uOpacity;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("uPatch.eval("))
        assertTrue(source.contains("pa > 1e-4"))

        val empty = ToolShadersBatchCTest.recording()
        spec("healing").bindUniforms(empty.sink, mapOf(), ctx(), 0f)
        assertEquals(0f, empty.sink.floats["uHasPatch"]!!, 1e-6f)
        assertEquals(1f, empty.sink.floats["uOpacity"]!!, 1e-6f)

        val withStroke = ToolShadersBatchCTest.recording()
        spec("healing").bindUniforms(withStroke.sink, mapOf(
            "strokes" to listOf(mapOf("points" to listOf(mapOf("x" to 0.4, "y" to 0.4)))),
        ), ctx(), 0f)
        assertEquals(1f, withStroke.sink.floats["uHasPatch"]!!, 1e-6f)
    }

    // ---- portrait ----

    @Test
    fun portrait_shaderAndBinder() {
        val source = spec("portrait").assemble()
        assertNoGlslOnly("portrait", source); assertBalanced("portrait", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform shader uFaceMask;", "uniform float2 uFaceMaskSize;",
            "uniform float uHasMask;", "uniform float uSkinSmoothing;",
            "uniform float uFaceSpotlight;", "uniform float uEyeClarity;",
            "uniform vec2 uTexelSize;",
        ))
        assertHasHelpers(source, commonHelpers + listOf("float skinColorGate(vec3 c)"))
        assertTrue(source.contains("blurDisc16(uv, max(10.0, min(uSize.x, uSize.y) * 0.028))"))
        assertTrue(source.contains("blurDisc8(uv, max(3.0, min(uSize.x, uSize.y) * 0.009))"))
        assertTrue(source.contains("float edgeStop = exp(-dot(highFreq, highFreq) * 42.0)"))
        assertTrue(source.contains("irisDetail"))

        val w = ToolShadersBatchCTest.recording()
        spec("portrait").bindUniforms(w.sink, mapOf(), ctx(), 0f)
        assertEquals(1f, w.sink.floats["uHasMask"]!!, 1e-6f)
        assertEquals(0.35f, w.sink.floats["uSkinSmoothing"]!!, 1e-6f)
        assertEquals(0.2f, w.sink.floats["uFaceSpotlight"]!!, 1e-6f)
        assertEquals(0.25f, w.sink.floats["uEyeClarity"]!!, 1e-6f)
        assertEquals(1f / 1024f, w.sink.vec2s["uTexelSize"]!![0], 1e-7f)
        assertEquals(1f / 768f, w.sink.vec2s["uTexelSize"]!![1], 1e-7f)

        val w2 = ToolShadersBatchCTest.recording()
        spec("portrait").bindUniforms(w2.sink, mapOf(
            "skinSmoothing" to 80.0, "faceSpotlight" to -40.0, "eyeClarity" to 60.0,
        ), ctx(), 0f)
        assertEquals(0.8f, w2.sink.floats["uSkinSmoothing"]!!, 1e-6f)
        assertEquals(-0.4f, w2.sink.floats["uFaceSpotlight"]!!, 1e-6f)
        assertEquals(0.6f, w2.sink.floats["uEyeClarity"]!!, 1e-6f)
    }

    // ---- headPose ----

    @Test
    fun headPose_shaderAndBinder() {
        val source = spec("headPose").assemble()
        assertNoGlslOnly("headPose", source); assertBalanced("headPose", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform float uHasPose;", "uniform float uFaceCx;", "uniform float uFaceCy;",
            "uniform float uFaceRx;", "uniform float uFaceRy;", "uniform float uYaw;",
            "uniform float uPitch;", "uniform float uRoll;", "uniform float uFocal;",
        ))
        assertHasHelpers(source, commonHelpers + listOf("float2 headPoseForward(float2 g)"))
        assertTrue(source.contains("r * r * 0.72"))
        assertTrue(source.contains("uFocal / max(0.4, uFocal - (rz3 - zSphere))"))
        assertTrue(source.contains("for (int i = 0; i < 5; i++)"))

        val w = ToolShadersBatchCTest.recording()
        spec("headPose").bindUniforms(w.sink, mapOf(), ctx(), 0f)
        assertEquals(0f, w.sink.floats["uHasPose"]!!, 1e-6f)
        assertEquals(0.5f, w.sink.floats["uFaceCx"]!!, 1e-6f)
        assertEquals(0.5f, w.sink.floats["uFaceCy"]!!, 1e-6f)
        assertEquals(0.25f, w.sink.floats["uFaceRx"]!!, 1e-6f)
        assertEquals(0.3f, w.sink.floats["uFaceRy"]!!, 1e-6f)
        assertEquals(0f, w.sink.floats["uYaw"]!!, 1e-6f)
        assertEquals(2.4f, w.sink.floats["uFocal"]!!, 1e-6f) // 1.2 + 60/50

        val w2 = ToolShadersBatchCTest.recording()
        spec("headPose").bindUniforms(w2.sink, mapOf(
            "yaw" to 20.0, "pitch" to -10.0, "roll" to 5.0, "focalLength" to 100.0,
            "facePose" to mapOf("cx" to 0.4, "cy" to 0.45, "rx" to 0.2, "ry" to 0.25),
        ), ctx(), 0f)
        assertEquals(1f, w2.sink.floats["uHasPose"]!!, 1e-6f)
        assertEquals(0.4f, w2.sink.floats["uFaceCx"]!!, 1e-6f)
        assertEquals(0.45f, w2.sink.floats["uFaceCy"]!!, 1e-6f)
        assertEquals(0.2f, w2.sink.floats["uFaceRx"]!!, 1e-6f)
        assertEquals(0.25f, w2.sink.floats["uFaceRy"]!!, 1e-6f)
        assertEquals(Math.toRadians(20.0).toFloat(), w2.sink.floats["uYaw"]!!, 1e-5f)
        assertEquals(Math.toRadians(-10.0).toFloat(), w2.sink.floats["uPitch"]!!, 1e-5f)
        assertEquals(Math.toRadians(5.0).toFloat(), w2.sink.floats["uRoll"]!!, 1e-5f)
        assertEquals(3.2f, w2.sink.floats["uFocal"]!!, 1e-6f)

        // Pose is only "active" when a face box plus a non-zero rotation exist.
        val w3 = ToolShadersBatchCTest.recording()
        spec("headPose").bindUniforms(w3.sink, mapOf(
            "facePose" to mapOf("cx" to 0.5, "cy" to 0.5, "rx" to 0.25, "ry" to 0.3),
        ), ctx(), 0f)
        assertEquals(0f, w3.sink.floats["uHasPose"]!!, 1e-6f)
    }

    // ---- text ----

    @Test
    fun text_shaderAndBinder() {
        val source = spec("text").assemble()
        assertNoGlslOnly("text", source); assertBalanced("text", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform shader uOverlayTex;", "uniform float2 uOverlaySize;",
            "uniform float uHasOverlay;", "uniform float uOpacity;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("if (uHasOverlay < 0.5)"))
        assertTrue(source.contains("uOverlayTex.eval("))

        val w = ToolShadersBatchCTest.recording()
        spec("text").bindUniforms(w.sink, mapOf(), ctx(), 0f)
        assertEquals(0.95f, w.sink.floats["uOpacity"]!!, 1e-6f)

        val w2 = ToolShadersBatchCTest.recording()
        spec("text").bindUniforms(w2.sink, mapOf("opacity" to 40.0), ctx(), 0f)
        assertEquals(0.4f, w2.sink.floats["uOpacity"]!!, 1e-6f)
    }

    // ---- doubleExposure ----

    @Test
    fun doubleExposure_shaderAndBinderAndBlendModes() {
        val source = spec("doubleExposure").assemble()
        assertNoGlslOnly("doubleExposure", source); assertBalanced("doubleExposure", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform shader uSecondTex;", "uniform float2 uSecondSize;",
            "uniform shader uSecondMask;", "uniform float2 uSecondMaskSize;",
            "uniform float uHasSecond;", "uniform float uHasMask;",
            "uniform float uSecondMaskInverted;", "uniform float uAspectBase;",
            "uniform float uAspectSecond;", "uniform int uBlendMode;",
            "uniform float uOpacity;", "uniform vec2 uTranslate;",
            "uniform float uScale;", "uniform float uRotation;",
        ))
        assertHasHelpers(source, commonHelpers + listOf("vec3 blendOp(vec3 a, vec3 b, int m)"))
        assertTrue(source.contains("if (m == 1) return max(a, b);"))
        assertTrue(source.contains("if (m == 2) return min(a, b);"))
        assertTrue(source.contains("if (m == 3) return clamp(a + b, 0.0, 1.0);"))
        assertTrue(source.contains("if (m == 4) return clamp(a - b, 0.0, 1.0);"))
        assertTrue(source.contains("if (m == 5)"))
        assertTrue(source.contains("if (m == 6) return 1.0 - (1.0 - a) * (1.0 - b);"))

        val w = ToolShadersBatchCTest.recording()
        spec("doubleExposure").bindUniforms(w.sink, mapOf(), ctx(), 0f)
        assertEquals(0f, w.sink.floats["uHasSecond"]!!, 1e-6f)
        assertEquals(0f, w.sink.floats["uHasMask"]!!, 1e-6f)
        assertEquals(1024f / 768f, w.sink.floats["uAspectBase"]!!, 1e-6f)
        assertEquals(1f, w.sink.floats["uAspectSecond"]!!, 1e-6f)
        assertEquals(6, w.sink.ints["uBlendMode"]!!) // screen default
        assertEquals(0.55f, w.sink.floats["uOpacity"]!!, 1e-6f)
        assertEquals(0f, w.sink.vec2s["uTranslate"]!![0], 1e-6f)
        assertEquals(0f, w.sink.vec2s["uTranslate"]!![1], 1e-6f)
        assertEquals(1f, w.sink.floats["uScale"]!!, 1e-6f)
        assertEquals(0f, w.sink.floats["uRotation"]!!, 1e-6f)

        val w2 = ToolShadersBatchCTest.recording()
        spec("doubleExposure").bindUniforms(w2.sink, mapOf(
            "hasSecond" to true, "secondAspect" to 1.5, "blendMode" to "add",
            "opacity" to 70.0, "tx" to 0.2, "ty" to -0.1,
            "scale" to 150.0, "rotation" to 90.0,
            "maskStrokes" to listOf(mapOf("points" to listOf(mapOf("x" to 0.5, "y" to 0.5)))),
            "maskInverted" to true,
        ), ctx(), 0f)
        assertEquals(1f, w2.sink.floats["uHasSecond"]!!, 1e-6f)
        assertEquals(1f, w2.sink.floats["uHasMask"]!!, 1e-6f)
        assertEquals(1f, w2.sink.floats["uSecondMaskInverted"]!!, 1e-6f)
        assertEquals(1.5f, w2.sink.floats["uAspectSecond"]!!, 1e-6f)
        assertEquals(3, w2.sink.ints["uBlendMode"]!!)
        assertEquals(0.7f, w2.sink.floats["uOpacity"]!!, 1e-6f)
        assertEquals(0.2f, w2.sink.vec2s["uTranslate"]!![0], 1e-6f)
        assertEquals(-0.1f, w2.sink.vec2s["uTranslate"]!![1], 1e-6f)
        assertEquals(1.5f, w2.sink.floats["uScale"]!!, 1e-6f)
        assertEquals((Math.PI / 2.0).toFloat(), w2.sink.floats["uRotation"]!!, 1e-5f)

        // All seven blend mode names map to 0..6; unknown falls back to screen (6).
        val expectedModes = listOf("normal", "lighten", "darken", "add", "subtract", "overlay", "screen")
        expectedModes.forEachIndexed { index, name ->
            assertEquals(index, CanonicalSpecs.doubleExposureBlendIndex(name))
            val wb = ToolShadersBatchCTest.recording()
            spec("doubleExposure").bindUniforms(wb.sink, mapOf("blendMode" to name), ctx(), 0f)
            assertEquals(index, wb.sink.ints["uBlendMode"]!!)
        }
        assertEquals(6, CanonicalSpecs.doubleExposureBlendIndex("not-a-blend"))
        assertEquals(6, CanonicalSpecs.doubleExposureBlendIndex(null))
    }

    // ---- CPU math: head pose ----

    @Test
    fun headPoseMath_forwardAndInverseRoundTrip() {
        val identityParams = HeadPoseParams()
        assertFalse(identityParams.hasRotation)
        val p = Point2D(0.5, 0.45)
        val same = HeadPoseMath.forwardWarp(p.x, p.y, identityParams)
        assertEquals(p.x, same.x, 1e-9)
        assertEquals(p.y, same.y, 1e-9)

        // Frame boundary is pinned.
        val boundary = HeadPoseMath.forwardWarp(0.0, 0.5, HeadPoseParams(yawDeg = 20.0))
        assertEquals(0.0, boundary.x, 1e-9)
        assertEquals(0.5, boundary.y, 1e-9)
        val boundary2 = HeadPoseMath.forwardWarp(1.0, 1.0, HeadPoseParams(yawDeg = 20.0))
        assertEquals(1.0, boundary2.x, 1e-9)

        val params = HeadPoseParams(
            yawDeg = 18.0, pitchDeg = -8.0, rollDeg = 6.0, focalLength = 60.0,
            face = FacePose(cx = 0.5, cy = 0.48, rx = 0.25, ry = 0.3),
        )
        assertTrue(params.hasRotation)
        val src = Point2D(0.56, 0.44)
        val forward = HeadPoseMath.forwardWarp(src.x, src.y, params)
        assertTrue("yaw must visibly move the sampled point", kotlin.math.abs(forward.x - src.x) + kotlin.math.abs(forward.y - src.y) > 1e-3)

        val recovered = HeadPoseMath.inverseWarp(forward.x, forward.y, params, iterations = 12)
        assertEquals(src.x, recovered.x, 2e-3)
        assertEquals(src.y, recovered.y, 2e-3)

        // A point outside the envelope is untouched.
        val far = HeadPoseMath.forwardWarp(0.02, 0.02, params)
        assertEquals(0.02, far.x, 1e-9)
        assertEquals(0.02, far.y, 1e-9)
    }

    // ---- CPU math: portrait ----

    @Test
    fun portraitMath_skinGateAndEllipse() {
        val skin = PortraitMath.skinProbability(0.82f, 0.62f, 0.52f)
        val blue = PortraitMath.skinProbability(0.1f, 0.2f, 0.9f)
        assertTrue("typical skin tone should pass the YCbCr gate", skin > 0.5f)
        assertTrue("strong blue should be rejected", blue < 0.05f)

        val face = FacePose(cx = 0.5, cy = 0.5, rx = 0.25, ry = 0.3)
        assertEquals(1f, PortraitMath.ellipseWeight(0.5, 0.5, face), 1e-4f)
        assertEquals(0f, PortraitMath.ellipseWeight(0.95, 0.5, face), 1e-4f)

        val eyeY = face.cy - 0.18 * face.ry
        val leftEye = PortraitMath.eyeWeight(face.cx - 0.36 * face.rx, eyeY, face)
        val rightEye = PortraitMath.eyeWeight(face.cx + 0.36 * face.rx, eyeY, face)
        val nose = PortraitMath.eyeWeight(face.cx, eyeY + 0.1 * face.ry, face)
        assertTrue(leftEye > 0.4f && rightEye > 0.4f)
        assertEquals(leftEye, rightEye, 1e-5f)
        assertTrue(nose < leftEye)

        // Skin probability moments estimate a face box around a synthetic blob.
        val w = 20; val h = 20
        val probs = FloatArray(w * h)
        for (y in 4 until 16) for (x in 5 until 11) probs[y * w + x] = 1f
        val estimated = PortraitMath.estimateFacePose(w, h, probs)
        assertNotNull(estimated)
        assertEquals((5 + 10) / 2.0 / w, estimated!!.cx, 0.06)
        assertEquals((4 + 15) / 2.0 / h, estimated.cy, 0.08)
        assertTrue(estimated.rx in 0.08..0.45)
        assertTrue(estimated.ry in 0.08..0.5)
        assertNull(PortraitMath.estimateFacePose(w, h, FloatArray(w * h)))

        // FacePose JSON round-trip.
        val restored = FacePose.fromJson(face.toJson())
        assertEquals(face, restored)
        assertNull(FacePose.fromJson(mapOf("cx" to 0.5)))

        // Canonical 4 presets.
        assertEquals(4, CanonicalSpecs.PORTRAIT_PRESET_COUNT)
        assertEquals(listOf("Natural", "Smooth", "Glow", "Studio"), CanonicalSpecs.PORTRAIT_PRESET_NAMES)
        assertEquals("Smooth", CanonicalSpecs.portraitPreset(1).name)
        assertEquals("Studio", CanonicalSpecs.portraitPreset(99).name)
    }

    // ---- curves LUT wiring ----

    @Test
    fun curvesLut_bytesAndCacheKey() {
        val identity: JsonMap = emptyMap()
        val lut = CurvesLut.lutBytes(identity)
        assertEquals(256 * 4, lut.size)
        assertEquals(0, lut[0].toInt() and 0xFF)
        assertEquals(0, lut[1].toInt() and 0xFF)
        assertEquals(0, lut[2].toInt() and 0xFF)
        assertEquals(255, lut[3].toInt() and 0xFF) // alpha byte
        assertEquals(255, lut[255 * 4].toInt() and 0xFF)
        assertEquals(255, lut[255 * 4 + 1].toInt() and 0xFF)
        assertEquals(255, lut[255 * 4 + 2].toInt() and 0xFF)
        var prev = -1
        for (i in 0 until 256) {
            assertEquals(i, lut[i * 4].toInt() and 0xFF) // identity red ramp
            assertEquals(255, lut[i * 4 + 3].toInt() and 0xFF)
            val v = lut[i * 4].toInt() and 0xFF
            assertTrue("LUT must be non-decreasing", v >= prev)
            prev = v
        }

        val keyIdentity = CurvesLut.key(identity)
        val presetKey = CurvesLut.key(mapOf("preset" to 2.0, "rgbPoints" to listOf(
            mapOf("x" to 0.0, "y" to 0.0), mapOf("x" to 0.5, "y" to 0.7), mapOf("x" to 1.0, "y" to 1.0),
        )))
        assertTrue(keyIdentity != presetKey)
        val changed = CurvesLut.lutBytes(mapOf("rgbPoints" to listOf(
            mapOf("x" to 0.0, "y" to 0.0), mapOf("x" to 0.5, "y" to 0.7), mapOf("x" to 1.0, "y" to 1.0),
        )))
        assertTrue("custom spline must change LUT bytes", !changed.contentEquals(lut))

        // 7 canonical curve presets are exposed to the UI.
        assertEquals(7, CanonicalSpecs.CURVE_PRESET_COUNT)
    }

    // ---- dimension changes ----

    @Test
    fun stackGeometry_changesDimensionsForCropAndExpandOnly() {
        assertTrue(StackGeometry.changesDimensions("crop"))
        assertTrue(StackGeometry.changesDimensions("expand"))
        for (id in ToolShaderRegistry.TOOL_IDS) {
            if (id == "crop" || id == "expand") continue
            assertFalse("$id must not change dimensions", StackGeometry.changesDimensions(id))
        }

        val crop = EditLayer(
            id = "c1", tool = "crop",
            params = mapOf("rotate90" to 1.0, "left" to 0.0, "top" to 0.0, "right" to 0.5, "bottom" to 0.25),
        )
        val expand = EditLayer(
            id = "e1", tool = "expand",
            params = mapOf("left" to 5.0, "right" to 5.0, "top" to 10.0, "bottom" to 10.0),
        )
        val afterCrop = StackGeometry.computeOutputDimensions(4000, 3000, listOf(crop))
        assertEquals(1500, afterCrop.width) // (3000 * 0.5)
        assertEquals(1000, afterCrop.height) // (4000 * 0.25)
        val afterExpand = StackGeometry.computeOutputDimensions(4000, 3000, listOf(crop, expand))
        assertEquals(1650, afterExpand.width)
        assertEquals(1200, afterExpand.height)
        // Disabled layers are ignored.
        val disabled = StackGeometry.computeOutputDimensions(4000, 3000, listOf(crop.copy(enabled = false)))
        assertEquals(4000, disabled.width)
        assertEquals(3000, disabled.height)
    }

    // ---- unified registry ----

    @Test
    fun unifiedRegistry_hasAll35ToolsWithoutOverlap() {
        assertEquals(35, ToolShaderRegistry.TOOL_IDS.size)
        assertEquals(35, ToolShaderRegistry.TOOL_IDS.toSet().size)
        assertEquals(35, ToolShaderRegistry.ALL_SPECS.size)
        assertTrue("missing specs: ${ToolShaderRegistry.MISSING_TOOL_IDS}", ToolShaderRegistry.MISSING_TOOL_IDS.isEmpty())
        assertTrue("extra specs: ${ToolShaderRegistry.EXTRA_TOOL_IDS}", ToolShaderRegistry.EXTRA_TOOL_IDS.isEmpty())

        val batchA = ToolShaders.BATCH_A_SPECS.map { it.toolId }.toSet()
        val batchB = ToolShadersBatchB.BATCH_B_SPECS.map { it.toolId }.toSet()
        val batchC = ToolShadersBatchC.BATCH_C_SPECS.map { it.toolId }.toSet()
        assertEquals(11, batchA.size)
        assertEquals(13, batchB.size)
        assertEquals(11, batchC.size)
        assertTrue((batchA intersect batchB).isEmpty())
        assertTrue((batchA intersect batchC).isEmpty())
        assertTrue((batchB intersect batchC).isEmpty())
        assertEquals(35, (batchA + batchB + batchC).size)

        val shaderKeys = mutableSetOf<String>()
        for (id in ToolShaderRegistry.TOOL_IDS) {
            val s = ToolShaderRegistry.requireSpec(id)
            assertEquals(id, s.toolId)
            assertTrue("$id shader key should be namespaced: ${s.shaderKey}", s.shaderKey.startsWith("tool:"))
            assertTrue("duplicate shader key ${s.shaderKey}", shaderKeys.add(s.shaderKey))
            assertTrue(ToolShaderRegistry.supports(id))
            val source = s.assemble()
            assertNoGlslOnly(id, source)
            assertBalanced(id, source)
            assertTrue("$id shader is empty", source.length > 800)
        }
        assertNull(ToolShaderRegistry.spec("notATool"))
        assertFalse(ToolShaderRegistry.supports("notATool"))
        assertFalse(ToolShaderRegistry.bind("notATool", ToolShadersBatchCTest.recording().sink, emptyMap(), ctx()))
    }

    @Test
    fun unifiedRegistry_bindsAuxFlagsForBatchC() {
        fun bind(tool: String, params: JsonMap = emptyMap()): ToolShadersBatchCTest.Recorder {
            val r = ToolShadersBatchCTest.recording()
            assertTrue(ToolShaderRegistry.bind(tool, r.sink, params, ctx(), 0f, aux = null))
            return r
        }

        val brush = bind("brush")
        assertEquals(0f, brush.sink.floats["uHasBrush"]!!, 1e-6f)
        val healing = bind("healing")
        assertEquals(0f, healing.sink.floats["uHasPatch"]!!, 1e-6f)
        val portrait = bind("portrait")
        assertEquals(0f, portrait.sink.floats["uHasMask"]!!, 1e-6f)
        val text = bind("text")
        assertEquals(0f, text.sink.floats["uHasOverlay"]!!, 1e-6f)
        val overlay = bind("overlay")
        assertEquals(0f, overlay.sink.floats["uHasOverlayImage"]!!, 1e-6f)
        val de = bind("doubleExposure")
        assertEquals(0f, de.sink.floats["uHasSecond"]!!, 1e-6f)
        assertEquals(0f, de.sink.floats["uHasMask"]!!, 1e-6f)
        val curves = bind("curves")
        assertEquals(0f, curves.sink.floats["uHasLut"]!!, 1e-6f)
        assertTrue(ToolShaderRegistry.bind("tuneImage", ToolShadersBatchCTest.recording().sink, emptyMap(), ctx()))
        assertTrue(ToolShaderRegistry.bind("retrolux", ToolShadersBatchCTest.recording().sink, emptyMap(), ctx(), 2f))
    }

    // ---- helpers ----

    class Recorder(val sink: ToolShadersBatchBTest.RecordingUniformSink = ToolShadersBatchBTest.RecordingUniformSink())

    companion object {
        fun recording(): Recorder = Recorder()
    }
}
