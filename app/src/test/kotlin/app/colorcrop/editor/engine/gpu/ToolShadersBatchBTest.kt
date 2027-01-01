package app.colorcrop.editor.engine.gpu

import android.graphics.Shader
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.SelectivePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for P3.5 Batch B tool shaders (13 styled / multi-pass / point tools).
 */
class ToolShadersBatchBTest {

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
        for (u in uniforms) {
            assertTrue("$source missing uniform: $u", source.contains(u))
        }
    }

    private fun assertHasHelpers(source: String, helpers: List<String>) {
        for (h in helpers) {
            assertTrue("$source missing helper: $h", source.contains(h))
        }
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
        "srgbToLinear(",
        "linearToSrgb(",
        "rgb2hsl(",
        "hsl2rgb(",
        "hash12(",
        "valueNoise(",
        "fbm(",
        "softHighlightRoll(",
        "sampleSrc4(",
        "sampleSrc(",
        "blur9(",
        "applyMaskComposite(",
        "blurDisc8(",
        "blurDisc12(",
        "blurDisc16(",
        "brightBlurDisc8(",
        "darkBlurDisc8(",
    )

    private fun spec(id: String): ToolShaders.ToolShaderSpec =
        ToolShadersBatchB.BATCH_B_BY_ID[id] ?: error("missing spec $id")

    private fun ctx() = ToolRenderContext.full(1024, 768)

    // ---- retrolux ----

    @Test
    fun retrolux_shaderAndBinder() {
        val source = spec("retrolux").assemble()
        assertNoGlslOnly("retrolux", source); assertBalanced("retrolux", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec2 uFullSize;", "uniform vec4 uTileBounds;", "uniform int uStyle;",
            "uniform float uBrightness;", "uniform float uSaturation;", "uniform float uContrast;",
            "uniform float uLightLeaks;", "uniform float uScratches;", "uniform float uGrain;",
            "uniform float uFrameSeed;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("vec3(0.06, 0.05, 0.04)"))
        assertTrue(source.contains("applyContrastCurve(c, uContrast)"))
        assertTrue(source.contains("hash12(vec2(floor(gUv.x * 260.0), seed))"))
        assertTrue(source.contains("uFrameSeed * 31.17"))

        val w = RecordingUniformSink()
        spec("retrolux").bindUniforms(w, mapOf(), ctx(), 3f)
        assertEquals(1024f, w.vec2s["uFullSize"]!![0], 1e-6f)
        assertEquals(768f, w.vec2s["uFullSize"]!![1], 1e-6f)
        assertEquals(0, w.ints["uStyle"]!!)
        assertEquals(0f, w.floats["uBrightness"]!!, 1e-6f)
        assertEquals(-0.1f, w.floats["uSaturation"]!!, 1e-6f)
        assertEquals(0.15f, w.floats["uContrast"]!!, 1e-6f)
        assertEquals(0.45f, w.floats["uLightLeaks"]!!, 1e-6f)
        assertEquals(0.3f, w.floats["uScratches"]!!, 1e-6f)
        assertEquals(0.25f, w.floats["uGrain"]!!, 1e-6f)
        assertEquals(3f, w.floats["uFrameSeed"]!!, 1e-6f)

        val w2 = RecordingUniformSink()
        spec("retrolux").bindUniforms(w2, mapOf(
            "style" to 5.0, "brightness" to 10.0, "saturation" to 20.0,
            "contrast" to -30.0, "lightLeaks" to 80.0, "scratches" to 0.0, "grain" to 60.0,
        ), ctx(), 1f)
        assertEquals(5, w2.ints["uStyle"]!!)
        assertEquals(0.1f, w2.floats["uBrightness"]!!, 1e-6f)
        assertEquals(0.2f, w2.floats["uSaturation"]!!, 1e-6f)
        assertEquals(-0.3f, w2.floats["uContrast"]!!, 1e-6f)
        assertEquals(0.8f, w2.floats["uLightLeaks"]!!, 1e-6f)
        assertEquals(0f, w2.floats["uScratches"]!!, 1e-6f)
        assertEquals(0.6f, w2.floats["uGrain"]!!, 1e-6f)
    }

    // ---- drama ----

    @Test
    fun drama_shaderAndBinder() {
        val source = spec("drama").assemble()
        assertNoGlslOnly("drama", source); assertBalanced("drama", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform int uStyle;", "uniform float uStrength;", "uniform float uSaturation;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("max(8.0, min(uSize.x, uSize.y) * 0.03)"))
        assertTrue(source.contains("1.2 + uStrength * 1.1"))
        assertTrue(source.contains("vec3(0.95, 0.99, 1.08)"))
        assertTrue(source.contains("vec3(1.06, 1.0, 0.92)"))

        val w = RecordingUniformSink()
        spec("drama").bindUniforms(w, mapOf(), ctx(), 0f)
        assertEquals(0, w.ints["uStyle"]!!)
        assertEquals(0.6f, w.floats["uStrength"]!!, 1e-6f)
        assertEquals(-0.2f, w.floats["uSaturation"]!!, 1e-6f)

        val w2 = RecordingUniformSink()
        spec("drama").bindUniforms(w2, mapOf("style" to 4.0, "strength" to 90.0, "saturation" to 30.0), ctx(), 0f)
        assertEquals(4, w2.ints["uStyle"]!!)
        assertEquals(0.9f, w2.floats["uStrength"]!!, 1e-6f)
        assertEquals(0.3f, w2.floats["uSaturation"]!!, 1e-6f)
    }

    // ---- noir ----

    @Test
    fun noir_shaderAndBinder() {
        val source = spec("noir").assemble()
        assertNoGlslOnly("noir", source); assertBalanced("noir", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec2 uFullSize;", "uniform vec4 uTileBounds;", "uniform int uStyle;",
            "uniform float uBrightness;", "uniform float uWash;", "uniform float uGrain;",
            "uniform float uStrength;", "uniform float uFrameSeed;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("float contrast = uStyle == 3 ? 1.55 : 1.35"))
        assertTrue(source.contains("uWash * 0.18"))
        assertTrue(source.contains("uFrameSeed * 23.41"))
        assertTrue(source.contains("vec3(1.03, 0.99, 0.94)"))

        val w = RecordingUniformSink()
        spec("noir").bindUniforms(w, mapOf(), ctx(), 2f)
        assertEquals(2f, w.floats["uFrameSeed"]!!, 1e-6f)
        assertEquals(0, w.ints["uStyle"]!!)
        assertEquals(0f, w.floats["uBrightness"]!!, 1e-6f)
        assertEquals(0.25f, w.floats["uWash"]!!, 1e-6f)
        assertEquals(0.3f, w.floats["uGrain"]!!, 1e-6f)
        assertEquals(0.75f, w.floats["uStrength"]!!, 1e-6f)
    }

    // ---- grunge ----

    @Test
    fun grunge_shaderAndBinder() {
        val source = spec("grunge").assemble()
        assertNoGlslOnly("grunge", source); assertBalanced("grunge", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec4 uTileBounds;", "uniform int uStyle;", "uniform float uTextureStr;",
            "uniform float uContrast;", "uniform float uBrightness;", "uniform float uSaturation;",
            "uniform float uSeed;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("vec2(uSeed * 1.73, uSeed * 3.11)"))
        assertTrue(source.contains("applyContrastCurve(c, uContrast)"))
        assertTrue(source.contains("float nFine = fbm(p * 4.7 + vec2(9.2, 4.1))"))
        assertTrue(source.contains("vec3(1.04, 0.98, 0.88)"))
        assertTrue(source.contains("clamp(c, 0.0, 1.0)"))

        val w = RecordingUniformSink()
        spec("grunge").bindUniforms(w, mapOf(), ctx(), 0f)
        assertEquals(0, w.ints["uStyle"]!!)
        assertEquals(0.55f, w.floats["uTextureStr"]!!, 1e-6f)
        assertEquals(0.25f, w.floats["uContrast"]!!, 1e-6f)
        assertEquals(-0.05f, w.floats["uBrightness"]!!, 1e-6f)
        assertEquals(-0.35f, w.floats["uSaturation"]!!, 1e-6f)
        assertEquals(17f, w.floats["uSeed"]!!, 1e-6f)
    }

    // ---- dehaze ----

    @Test
    fun dehaze_shaderAndBinder() {
        val source = spec("dehaze").assemble()
        assertNoGlslOnly("dehaze", source); assertBalanced("dehaze", source)
        assertHasUniforms(source, commonUniforms + listOf("uniform float uAmount;"))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("float r = max(10.0, min(uSize.x, uSize.y) * 0.035)"))
        assertTrue(source.contains("darkBlurDisc8(uv, r)"))
        assertTrue(source.contains("blurRgbDisc8(uv, r)"))
        assertTrue(source.contains("clamp(localRgb, 0.65, 1.0)"))
        assertTrue(source.contains("vec3(0.86, 0.90, 0.96)"))
        assertTrue(source.contains("float omega = uAmount * 0.85"))
        assertTrue(source.contains("float hazeAmt = -uAmount * 0.65"))
        assertTrue(source.contains("edited = base") || source.contains("if (abs(uAmount) >= 1e-4)"))

        val w = RecordingUniformSink()
        spec("dehaze").bindUniforms(w, mapOf(), ctx(), 0f)
        assertEquals(0f, w.floats["uAmount"]!!, 1e-6f)
        val w2 = RecordingUniformSink()
        spec("dehaze").bindUniforms(w2, mapOf("amount" to -35.0), ctx(), 0f)
        assertEquals(-0.35f, w2.floats["uAmount"]!!, 1e-6f)
    }

    // ---- tonalContrast ----

    @Test
    fun tonalContrast_shaderAndBinder() {
        val source = spec("tonalContrast").assemble()
        assertNoGlslOnly("tonalContrast", source); assertBalanced("tonalContrast", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform float uLowTones;", "uniform float uMidTones;",
            "uniform float uHighTones;", "uniform float uProtectSkin;",
        ))
        assertHasHelpers(source, commonHelpers + listOf("skinProbability("))
        assertTrue(source.contains("max(3.0, min(uSize.x, uSize.y) * 0.01)"))
        assertTrue(source.contains("max(12.0, min(uSize.x, uSize.y) * 0.045)"))
        assertTrue(source.contains("detailFine * 0.65 + detailMed * 0.55"))
        assertTrue(source.contains("skinProbability(c) * uProtectSkin * 0.85"))

        val w = RecordingUniformSink()
        spec("tonalContrast").bindUniforms(w, mapOf(), ctx(), 0f)
        assertEquals(0f, w.floats["uLowTones"]!!, 1e-6f)
        assertEquals(0f, w.floats["uMidTones"]!!, 1e-6f)
        assertEquals(0f, w.floats["uHighTones"]!!, 1e-6f)
        assertEquals(0.5f, w.floats["uProtectSkin"]!!, 1e-6f)
    }

    // ---- hdrScape ----

    @Test
    fun hdrScape_shaderAndBinder() {
        val source = spec("hdrScape").assemble()
        assertNoGlslOnly("hdrScape", source); assertBalanced("hdrScape", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform int uStyle;", "uniform float uStrength;",
            "uniform float uBrightness;", "uniform float uSaturation;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("max(4.0, min(uSize.x, uSize.y) * 0.014)"))
        assertTrue(source.contains("max(16.0, min(uSize.x, uSize.y) * 0.055)"))
        assertTrue(source.contains("uStyle == 3 ? 1.65"))
        assertTrue(source.contains("uStyle == 1 ? 0.65 : 1.0"))

        val w = RecordingUniformSink()
        spec("hdrScape").bindUniforms(w, mapOf(), ctx(), 0f)
        assertEquals(0, w.ints["uStyle"]!!)
        assertEquals(0.45f, w.floats["uStrength"]!!, 1e-6f)
        assertEquals(0f, w.floats["uBrightness"]!!, 1e-6f)
        assertEquals(0.2f, w.floats["uSaturation"]!!, 1e-6f)
    }

    // ---- bloom ----

    @Test
    fun bloom_shaderAndBinder() {
        val source = spec("bloom").assemble()
        assertNoGlslOnly("bloom", source); assertBalanced("bloom", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform float uThreshold;", "uniform float uIntensity;",
            "uniform float uRadius;", "uniform float uWarmth;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("brightBlurDisc8(uv, 8.0, uThreshold)"))
        assertTrue(source.contains("brightBlurDisc8(uv, 16.0, uThreshold)"))
        assertTrue(source.contains("brightBlurDisc8(uv, 32.0, uThreshold)"))
        assertTrue(source.contains("brightBlurDisc8(uv, 64.0, uThreshold)"))
        assertTrue(source.contains("1.0 + 0.53 * r"))
        assertTrue(source.contains("vec3(1.18, 0.98, 0.76)"))

        val w = RecordingUniformSink()
        spec("bloom").bindUniforms(w, mapOf(), ctx(), 0f)
        assertEquals(0.65f, w.floats["uThreshold"]!!, 1e-6f)
        assertEquals(0.45f, w.floats["uIntensity"]!!, 1e-6f)
        assertEquals(0.55f, w.floats["uRadius"]!!, 1e-6f)
        assertEquals(0.25f, w.floats["uWarmth"]!!, 1e-6f)
    }

    // ---- halation ----

    @Test
    fun halation_shaderAndBinder() {
        val source = spec("halation").assemble()
        assertNoGlslOnly("halation", source); assertBalanced("halation", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform float uThreshold;", "uniform float uIntensity;",
            "uniform float uSpread;", "uniform float uHueShift;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("brightBlurDisc8(uv, 9.0, uThreshold)"))
        assertTrue(source.contains("brightBlurDisc8(uv, 18.0, uThreshold)"))
        assertTrue(source.contains("brightBlurDisc8(uv, 36.0, uThreshold)"))
        assertTrue(source.contains("h1 * 0.25 + h2 * 0.4 + h3 * 0.35"))
        assertTrue(source.contains("clamp(0.24 + uHueShift * 0.22, 0.04, 0.58)"))
        assertTrue(source.contains("haloColor * energy * uIntensity * 1.85"))

        val w = RecordingUniformSink()
        spec("halation").bindUniforms(w, mapOf(), ctx(), 0f)
        assertEquals(0.72f, w.floats["uThreshold"]!!, 1e-6f)
        assertEquals(0.5f, w.floats["uIntensity"]!!, 1e-6f)
        assertEquals(0.5f, w.floats["uSpread"]!!, 1e-6f)
        assertEquals(0f, w.floats["uHueShift"]!!, 1e-6f)

        val w2 = RecordingUniformSink()
        spec("halation").bindUniforms(w2, mapOf("hueShift" to 15.0), ctx(), 0f)
        assertEquals(0.5f, w2.floats["uHueShift"]!!, 1e-6f) // /30, not /100
    }

    // ---- glamourGlow ----

    @Test
    fun glamourGlow_shaderAndBinder() {
        val source = spec("glamourGlow").assemble()
        assertNoGlslOnly("glamourGlow", source); assertBalanced("glamourGlow", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform float uGlow;", "uniform float uSaturation;", "uniform float uWarmth;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("max(8.0, min(uSize.x, uSize.y) * 0.035)"))
        assertTrue(source.contains("vec3 blurPop = clamp((blur - 0.45) * 1.28 + 0.5, 0.0, 1.0)"))
        assertTrue(source.contains("mix(softLight, screenGlow, 0.62)"))
        assertTrue(source.contains("uGlow * 0.92"))

        val w = RecordingUniformSink()
        spec("glamourGlow").bindUniforms(w, mapOf(), ctx(), 0f)
        assertEquals(0.4f, w.floats["uGlow"]!!, 1e-6f)
        assertEquals(0.15f, w.floats["uSaturation"]!!, 1e-6f)
        assertEquals(0.15f, w.floats["uWarmth"]!!, 1e-6f)
    }

    // ---- vintage ----

    @Test
    fun vintage_shaderAndBinder() {
        val source = spec("vintage").assemble()
        assertNoGlslOnly("vintage", source); assertBalanced("vintage", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec4 uTileBounds;", "uniform int uStyle;", "uniform float uStrength;",
            "uniform float uBrightness;", "uniform float uSaturation;", "uniform float uVignette;",
            "uniform float uBlur;",
        ))
        assertHasHelpers(source, commonHelpers + listOf("vintageGrade("))
        assertTrue(source.contains("vec3 vintageGrade(vec3 c, int s)"))
        assertTrue(source.contains("pow(c.b, 1.18)"))
        assertTrue(source.contains("max(6.0, min(uSize.x, uSize.y) * 0.025)"))
        assertTrue(source.contains("smoothstep(0.28, 1.0, dist) * uBlur * 0.85"))
        assertTrue(source.contains("smoothstep(0.32, 1.05, dist) * uVignette * 0.72"))

        val w = RecordingUniformSink()
        spec("vintage").bindUniforms(w, mapOf(), ctx(), 0f)
        assertEquals(0, w.ints["uStyle"]!!)
        assertEquals(0.7f, w.floats["uStrength"]!!, 1e-6f)
        assertEquals(0f, w.floats["uBrightness"]!!, 1e-6f)
        assertEquals(-0.1f, w.floats["uSaturation"]!!, 1e-6f)
        assertEquals(0.35f, w.floats["uVignette"]!!, 1e-6f)
        assertEquals(0.15f, w.floats["uBlur"]!!, 1e-6f)
    }

    // ---- lensBlur ----

    @Test
    fun lensBlur_shaderAndBinder() {
        val source = spec("lensBlur").assemble()
        assertNoGlslOnly("lensBlur", source); assertBalanced("lensBlur", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec4 uTileBounds;", "uniform vec2 uTexelSize;", "uniform vec2 uCenter;",
            "uniform float uAspect;", "uniform int uMode;", "uniform float uBlurStrength;",
            "uniform float uTransition;", "uniform float uVignette;", "uniform float uRadius;",
            "uniform float uAngle;",
            "uniform shader uBlurNear;", "uniform vec2 uBlurNearSize;",
            "uniform shader uBlurFar;", "uniform vec2 uBlurFarSize;",
            "uniform float uHasBlurPyramid;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("vec2 normal = vec2(sin(uAngle), cos(uAngle))"))
        assertTrue(source.contains("float microRadius = min(2.8, blurAmt * 9.0)"))
        assertTrue(source.contains("mix(nearB, farB, smoothstep(0.30, 0.96, blurAmt))"))
        assertTrue(source.contains("mix(low, pyramid, smoothstep(0.16, 0.60, blurAmt))"))
        assertTrue(source.contains("minDim * 0.012 * (0.25 + uBlurStrength)"))
        assertTrue(source.contains("minDim * 0.042 * (0.25 + uBlurStrength)"))
        assertTrue(source.contains("smoothstep(0.30, 1.05, length(gUv - 0.5) * 1.414)"))
        assertTrue(source.contains("if (uHasBlurPyramid > 0.5)"))
        assertTrue(source.contains("uBlurNear.eval("))
        assertTrue(source.contains("uBlurFar.eval("))

        val w = RecordingUniformSink()
        spec("lensBlur").bindUniforms(w, mapOf(), ctx(), 0f)
        assertEquals(1f / 1024f, w.vec2s["uTexelSize"]!![0], 1e-7f)
        assertEquals(1f / 768f, w.vec2s["uTexelSize"]!![1], 1e-7f)
        assertEquals(0.5f, w.vec2s["uCenter"]!![0], 1e-6f)
        assertEquals(0.5f, w.vec2s["uCenter"]!![1], 1e-6f) // top-left, web sends 1 - cy
        assertEquals(1024f / 768f, w.floats["uAspect"]!!, 1e-6f)
        assertEquals(0, w.ints["uMode"]!!)
        assertEquals(0.35f, w.floats["uBlurStrength"]!!, 1e-6f)
        assertEquals(0.4f, w.floats["uTransition"]!!, 1e-6f)
        assertEquals(0f, w.floats["uVignette"]!!, 1e-6f)
        assertEquals(0.28f, w.floats["uRadius"]!!, 1e-6f)
        assertEquals(0f, w.floats["uAngle"]!!, 1e-6f)

        val w2 = RecordingUniformSink()
        spec("lensBlur").bindUniforms(w2, mapOf(
            "mode" to "linear", "centerX" to 0.25, "centerY" to 0.75,
            "blurStrength" to 80.0, "transition" to 70.0, "vignette" to 50.0,
            "radius" to 40.0, "angle" to 90.0,
        ), ctx(), 0f)
        assertEquals(1, w2.ints["uMode"]!!)
        assertEquals(0.25f, w2.vec2s["uCenter"]!![0], 1e-6f)
        assertEquals(0.75f, w2.vec2s["uCenter"]!![1], 1e-6f)
        assertEquals(0.8f, w2.floats["uBlurStrength"]!!, 1e-6f)
        assertEquals(0.7f, w2.floats["uTransition"]!!, 1e-6f)
        assertEquals(0.5f, w2.floats["uVignette"]!!, 1e-6f)
        assertEquals(0.4f, w2.floats["uRadius"]!!, 1e-6f) // 40 > 1 => /100
        assertEquals((Math.PI / 2.0).toFloat(), w2.floats["uAngle"]!!, 1e-5f)

        // Fractional radius is passed through unchanged (web rawRadius > 1 check)
        val w3 = RecordingUniformSink()
        spec("lensBlur").bindUniforms(w3, mapOf("radius" to 0.65), ctx(), 0f)
        assertEquals(0.65f, w3.floats["uRadius"]!!, 1e-6f)
    }

    // ---- selective ----

    @Test
    fun selective_shaderAssemblesCorrectly() {
        val source = spec("selective").assemble()
        assertNoGlslOnly("selective", source); assertBalanced("selective", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform float uAspect;", "uniform int uCount;", "uniform int uShowMaskIndex;",
            "uniform float uPointPosRad[32];", "uniform float uPointAdj[48];",
            "uniform float uPointColor[24];",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("max(4.0, min(uSize.x, uSize.y) * 0.014)"))
        // Aspect-corrected circular spatial falloff in min-dimension units,
        // hard-capped at the U-Point radius (no bleed past the ring).
        assertTrue(source.contains("float minDim = max(1.0, min(uSize.x, uSize.y));"))
        assertTrue(source.contains("vec2 deltaPx = fragCoord - center * uSize;"))
        assertTrue(source.contains("float distNorm = length(deltaPx) / max(4.0, radius * minDim);"))
        assertTrue(source.contains("float wSpatial = smoothstep(1.0, 0.0, distNorm);"))
        // Tight perceptual luminance + BT.709 chroma similarity.
        assertTrue(source.contains("float selectiveCb(float3 c)"))
        assertTrue(source.contains("float selectiveCr(float3 c)"))
        assertTrue(source.contains("float dL = abs(getLuma(c) - getLuma(target));"))
        assertTrue(source.contains("float dCb = abs(selectiveCb(c) - selectiveCb(target));"))
        assertTrue(source.contains("float dCr = abs(selectiveCr(c) - selectiveCr(target));"))
        assertTrue(
            source.contains(
                "float colorDist = sqrt((dL * 1.35) * (dL * 1.35) + (dCb * 2.4) * (dCb * 2.4) + (dCr * 2.4) * (dCr * 2.4));",
            ),
        )
        assertTrue(source.contains("float wColor = smoothstep(0.38, 0.06, colorDist);"))
        assertTrue(source.contains("float w = wSpatial * wColor;"))
        // Old loose mask (bleeding across colors/regions) must be gone.
        assertFalse(source.contains("pow(spatial, 1.25)"))
        assertFalse(source.contains("lDiff * lDiff * 16.0"))
        assertFalse(source.contains("mix(0.12, 1.0, sim)"))
        assertTrue(source.contains("applyContrastCurve(ed, adjC)"))
        assertTrue(source.contains("adjS * 0.95"))
        assertTrue(source.contains("float adjB = uPointAdj[i * 6 + 0];"))
        assertTrue(source.contains("float adjC = uPointAdj[i * 6 + 1];"))
        assertTrue(source.contains("float adjD = uPointAdj[i * 6 + 2];"))
        assertTrue(source.contains("float adjS = uPointAdj[i * 6 + 3];"))
        assertTrue(source.contains("float adjT = uPointAdj[i * 6 + 4];"))
        assertTrue(source.contains("float adjTi = uPointAdj[i * 6 + 5];"))
        // Temperature/tint use the white-balance style chromatic adaptation.
        assertTrue(source.contains("float tAdjR = pow(2.0, adjT * 0.36 + adjTi * 0.14);"))
        assertTrue(source.contains("float tAdjG = pow(2.0, -adjTi * 0.24);"))
        assertTrue(source.contains("float tAdjB = pow(2.0, -adjT * 0.36 + adjTi * 0.14);"))
        assertTrue(source.contains("float wbNorm = 1.0 / (0.2126 * tAdjR + 0.7152 * tAdjG + 0.0722 * tAdjB);"))
        assertTrue(source.contains("ed *= vec3(tAdjR, tAdjG, tAdjB) * wbNorm;"))
        assertTrue(source.contains("vec3(0.95, 0.18, 0.22)"))
        assertTrue(source.contains("activeOverlay * 0.58"))
    }

    /**
     * Walks the AGSL source tracking brace scopes and reports local variable
     * declarations that reuse a name already declared in the same brace block.
     * Declarations inside parentheses (parameters, `for (int i = ...)` headers)
     * are ignored so loop counters are not counted in the enclosing block.
     */
    private fun duplicateLocalDeclarations(source: String): List<String> {
        val decl = Regex(
            """\b(?:float|int|bool|half|float2|float3|float4|half2|half3|half4|int2|int3|int4|vec2|vec3|vec4|mat2|mat3|mat4)\s+([A-Za-z_]\w*)\s*=""",
        )
        val scopes = ArrayDeque<MutableSet<String>>()
        val duplicates = LinkedHashSet<String>()
        var parens = 0
        var i = 0
        while (i < source.length) {
            val ch = source[i]
            when {
                ch == '/' && i + 1 < source.length && source[i + 1] == '/' -> {
                    while (i < source.length && source[i] != '\n') i++
                }
                ch == '/' && i + 1 < source.length && source[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < source.length && !(source[i] == '*' && source[i + 1] == '/')) i++
                    i = minOf(source.length, i + 2)
                }
                ch == '(' -> { parens++; i++ }
                ch == ')' -> { parens--; i++ }
                ch == '{' -> { scopes.addLast(mutableSetOf()); i++ }
                ch == '}' -> { if (scopes.isNotEmpty()) scopes.removeLast(); i++ }
                parens == 0 -> {
                    val match = decl.find(source, i)
                    if (match != null && match.range.first == i && scopes.isNotEmpty()) {
                        if (!scopes.last().add(match.groupValues[1])) duplicates.add(match.groupValues[1])
                        i += match.value.length
                    } else {
                        i++
                    }
                }
                else -> i++
            }
        }
        return duplicates.toList()
    }

    @Test
    fun selective_shaderHasEarlyOutGuards() {
        val source = spec("selective").assemble()
        // Loop early-outs must use the actual uniform (uCount), not a point
        // count alias, and must break instead of skipping via a nested if.
        assertTrue(source.contains("if (i >= uCount) break;"))
        assertFalse(source.contains("if (i < uCount)"))
        // blurDisc12 / detail only run when some point has structure.
        assertTrue(source.contains("if (anyStructure) {"))
        assertTrue(source.contains("vec3 blurC = blurDisc12(uv, max(4.0, min(uSize.x, uSize.y) * 0.014));"))
        // chromatic-adaptation pow() math only runs when a point has a
        // nonzero temperature/tint adjustment.
        assertTrue(source.contains("if (abs(adjT) >= 0.001 || abs(adjTi) >= 0.001) {"))
    }

    @Test
    fun selective_shaderDoesNotRedeclareLocalInSameScope() {
        val source = spec("selective").assemble()
        val duplicates = duplicateLocalDeclarations(source)
        assertTrue(
            "selective must not declare a local variable twice in the same scope; duplicates: $duplicates",
            duplicates.isEmpty(),
        )
        // Regression guard for the on-device AGSL error:
        // "symbol 'tNorm' was already defined" (vec3 sample-chroma vs float WB gain).
        // The chroma-normalization tNorm was replaced by YCbCr distances, and the
        // white-balance gain keeps its distinct wbNorm name.
        assertEquals(
            0,
            Regex("""\b(?:float|vec3)\s+tNorm\b""").findAll(source).count(),
        )
        assertEquals(
            1,
            Regex("""\bfloat\s+wbNorm\b""").findAll(source).count(),
        )
        assertTrue(source.contains("float wbNorm = 1.0 / (0.2126 * tAdjR"))
    }

    // Reference Kotlin mirror of the selective shader mask math, used to verify
    // the perceptual thresholds and aspect-corrected radius behave as intended.
    private fun selectiveLuma(rgb: DoubleArray): Double =
        0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2]

    private fun selectiveCb(rgb: DoubleArray): Double =
        -0.114572 * rgb[0] - 0.385428 * rgb[1] + 0.5 * rgb[2]

    private fun selectiveCr(rgb: DoubleArray): Double =
        0.5 * rgb[0] - 0.454153 * rgb[1] - 0.045847 * rgb[2]

    private fun smoothstepD(edge0: Double, edge1: Double, x: Double): Double {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }

    private fun selectiveColorWeight(pixel: DoubleArray, target: DoubleArray): Double {
        val dL = kotlin.math.abs(selectiveLuma(pixel) - selectiveLuma(target))
        val dCb = kotlin.math.abs(selectiveCb(pixel) - selectiveCb(target))
        val dCr = kotlin.math.abs(selectiveCr(pixel) - selectiveCr(target))
        val colorDist = kotlin.math.sqrt(
            (dL * 1.35) * (dL * 1.35) + (dCb * 2.4) * (dCb * 2.4) + (dCr * 2.4) * (dCr * 2.4),
        )
        return smoothstepD(0.38, 0.06, colorDist)
    }

    private fun selectiveSpatialWeight(
        uvX: Double,
        uvY: Double,
        pointX: Double,
        pointY: Double,
        radius: Double,
        width: Double,
        height: Double,
    ): Double {
        val minDim = kotlin.math.min(width, height)
        val dx = (uvX - pointX) * width
        val dy = (uvY - pointY) * height
        val distNorm = kotlin.math.hypot(dx, dy) / kotlin.math.max(4.0, radius * minDim)
        return smoothstepD(1.0, 0.0, distNorm)
    }

    @Test
    fun selective_mask_separatesBrightSkyFromDarkStoneAndHasCrispRadius() {
        val brightSky = doubleArrayOf(0.72, 0.82, 0.95)
        val darkStone = doubleArrayOf(0.18, 0.17, 0.16)

        // Exact target color is fully selected; bright sky vs dark stone is 0.
        assertEquals(1.0, selectiveColorWeight(darkStone, darkStone), 1e-9)
        assertEquals(1.0, selectiveColorWeight(brightSky, brightSky), 1e-9)
        assertEquals(0.0, selectiveColorWeight(brightSky, darkStone), 1e-9)
        assertEquals(0.0, selectiveColorWeight(darkStone, brightSky), 1e-9)

        // Small shading variation on the same stone surface still passes.
        val stoneVariant = doubleArrayOf(0.22, 0.21, 0.20)
        assertTrue(selectiveColorWeight(stoneVariant, darkStone) > 0.85)

        // Aspect-corrected circular radius: 1024x768, radius 0.28 covers
        // 0.28 * min(1024, 768) = 215.04 px in every direction.
        assertEquals(1.0, selectiveSpatialWeight(0.5, 0.5, 0.5, 0.5, 0.28, 1024.0, 768.0), 1e-9)
        val horizontal = selectiveSpatialWeight(0.5 + 150.0 / 1024.0, 0.5, 0.5, 0.5, 0.28, 1024.0, 768.0)
        val vertical = selectiveSpatialWeight(0.5, 0.5 + 150.0 / 768.0, 0.5, 0.5, 0.28, 1024.0, 768.0)
        assertEquals(horizontal, vertical, 1e-9)
        assertTrue(horizontal > 0.0 && horizontal < 0.5)
        // Just outside the radius the weight is exactly zero (strict U-Point ring).
        assertEquals(
            0.0,
            selectiveSpatialWeight(0.5 + 216.0 / 1024.0, 0.5, 0.5, 0.5, 0.28, 1024.0, 768.0),
            1e-9,
        )
        // Combined mask: a sky-colored pixel inside the ring still has w == 0
        // against a dark-stone target, so edits never bleed across objects.
        val insideRing = selectiveSpatialWeight(0.5, 0.5, 0.5, 0.5, 0.28, 1024.0, 768.0)
        assertEquals(0.0, insideRing * selectiveColorWeight(brightSky, darkStone), 1e-9)
        assertEquals(
            1.0,
            insideRing * selectiveColorWeight(darkStone, darkStone),
            1e-9,
        )
    }

    @Test
    fun selective_binderDefaults() {
        val w = RecordingUniformSink()
        spec("selective").bindUniforms(w, mapOf(), ctx(), 0f)
        assertEquals(1024f / 768f, w.floats["uAspect"]!!, 1e-6f)
        assertEquals(0, w.ints["uCount"]!!)
        assertEquals(-1, w.ints["uShowMaskIndex"]!!)
        assertEquals(32, w.floatArrays["uPointPosRad"]!!.size)
        assertEquals(48, w.floatArrays["uPointAdj"]!!.size)
        assertEquals(24, w.floatArrays["uPointColor"]!!.size)
        assertTrue(w.floatArrays["uPointPosRad"]!!.all { it == 0f })
    }

    @Test
    fun selective_binderPointsAndMask() {
        val pts = (0 until 10).map { i ->
            mapOf(
                "x" to (0.1 * (i + 1)),
                "y" to (0.05 * (i + 1)),
                "radius" to if (i == 1) 50.0 else 0.3,
                "brightness" to 20.0,
                "contrast" to -40.0,
                "saturation" to 60.0,
                "structure" to -80.0,
                "temperature" to 35.0,
                "tint" to -25.0,
                "sampleR" to 0.25,
                "sampleG" to 0.5,
                "sampleB" to 0.75,
            )
        }
        val w = RecordingUniformSink()
        spec("selective").bindUniforms(
            w,
            mapOf("points" to pts, "showMask" to true, "activePoint" to 3.0),
            ctx(), 0f,
        )
        assertEquals(8, w.ints["uCount"]!!) // capped at 8
        assertEquals(3, w.ints["uShowMaskIndex"]!!)
        val pos = w.floatArrays["uPointPosRad"]!!
        val adj = w.floatArrays["uPointAdj"]!!
        val col = w.floatArrays["uPointColor"]!!
        // point 0: top-left y is passed through (no flip)
        assertEquals(0.1f, pos[0], 1e-6f)
        assertEquals(0.05f, pos[1], 1e-6f)
        assertEquals(0.3f, pos[2], 1e-6f)
        // point 1: radius > 1 means percent
        assertEquals(50.0f / 100f, pos[4 + 2], 1e-6f)
        assertEquals(0.2f, adj[0], 1e-6f)
        assertEquals(-0.4f, adj[1], 1e-6f)
        assertEquals(-0.8f, adj[2], 1e-6f)
        assertEquals(0.6f, adj[3], 1e-6f)
        assertEquals(0.35f, adj[4], 1e-6f)
        assertEquals(-0.25f, adj[5], 1e-6f)
        assertEquals(0.25f, col[0], 1e-6f)
        assertEquals(0.5f, col[1], 1e-6f)
        assertEquals(0.75f, col[2], 1e-6f)
        // point 8/9 truncated
        for (i in 0 until 8) {
            assertEquals((0.1 * (i + 1)).toFloat(), pos[i * 4], 1e-5f)
        }
    }

    @Test
    fun selective_binderAcceptsTypedPointList() {
        val typed = listOf(
            SelectivePoint(
                id = "a",
                x = 0.25,
                y = 0.75,
                radius = 0.4,
                brightness = 30.0,
                contrast = -20.0,
                saturation = 10.0,
                structure = -10.0,
                temperature = 15.0,
                tint = 5.0,
                sampleR = 0.2,
                sampleG = 0.4,
                sampleB = 0.6,
            ),
        )
        val w = RecordingUniformSink()
        spec("selective").bindUniforms(
            w,
            mapOf("points" to typed, "showMask" to true, "activePoint" to 0.0),
            ctx(), 0f,
        )
        assertEquals(1, w.ints["uCount"]!!)
        assertEquals(0, w.ints["uShowMaskIndex"]!!)
        val pos = w.floatArrays["uPointPosRad"]!!
        val adj = w.floatArrays["uPointAdj"]!!
        val col = w.floatArrays["uPointColor"]!!
        assertEquals(0.25f, pos[0], 1e-6f)
        assertEquals(0.75f, pos[1], 1e-6f)
        assertEquals(0.4f, pos[2], 1e-6f)
        assertEquals(0.3f, adj[0], 1e-6f)
        assertEquals(-0.2f, adj[1], 1e-6f)
        assertEquals(-0.1f, adj[2], 1e-6f)
        assertEquals(0.1f, adj[3], 1e-6f)
        assertEquals(0.15f, adj[4], 1e-6f)
        assertEquals(0.05f, adj[5], 1e-6f)
        assertEquals(0.2f, col[0], 1e-6f)
        assertEquals(0.4f, col[1], 1e-6f)
        assertEquals(0.6f, col[2], 1e-6f)
    }

    @Test
    fun selective_showMaskUsesActivePointOrDefaultMinusOne() {
        val w1 = RecordingUniformSink()
        spec("selective").bindUniforms(w1, mapOf("showMask" to false, "activePoint" to 2.0), ctx(), 0f)
        assertEquals(-1, w1.ints["uShowMaskIndex"]!!)

        val w2 = RecordingUniformSink()
        spec("selective").bindUniforms(w2, mapOf("showMask" to true), ctx(), 0f)
        assertEquals(-1, w2.ints["uShowMaskIndex"]!!) // missing activePoint ?? -1

        val w3 = RecordingUniformSink()
        spec("selective").bindUniforms(w3, mapOf("showMask" to true, "activePoint" to 5.0), ctx(), 0f)
        assertEquals(5, w3.ints["uShowMaskIndex"]!!)
    }

    // ---- registry / style coverage ----

    @Test
    fun allBatchBToolsHaveSpecs() {
        val ids = listOf(
            "retrolux", "drama", "noir", "grunge", "dehaze", "tonalContrast",
            "hdrScape", "bloom", "halation", "glamourGlow", "vintage",
            "lensBlur", "selective",
        )
        assertEquals(ids.size, ToolShadersBatchB.BATCH_B_SPECS.size)
        for (id in ids) {
            val s = ToolShadersBatchB.BATCH_B_BY_ID[id]
            assertNotNull("Missing spec for $id", s)
            assertEquals(id, s!!.toolId)
            assertTrue("$id is not recognized by isBatchB", ToolShadersBatchB.isBatchB(id))
            val source = s.assemble()
            assertNoGlslOnly(id, source)
            assertBalanced(id, source)
            assertTrue("$id shader is empty", source.length > 1000)
            assertFalse("$id must not overlap Batch A", ToolShaders.isBatchA(id))
        }
    }

    // ---- recording sink ----

    class RecordingUniformSink : UniformSink {
        val floats = mutableMapOf<String, Float>()
        val vec2s = mutableMapOf<String, FloatArray>()
        val vec3s = mutableMapOf<String, FloatArray>()
        val vec4s = mutableMapOf<String, FloatArray>()
        val ints = mutableMapOf<String, Int>()
        val floatArrays = mutableMapOf<String, FloatArray>()
        val inputs = mutableListOf<String>()

        override fun float(name: String, value: Float) { floats[name] = value }
        override fun vec2(name: String, x: Float, y: Float) { vec2s[name] = floatArrayOf(x, y) }
        override fun vec3(name: String, x: Float, y: Float, z: Float) { vec3s[name] = floatArrayOf(x, y, z) }
        override fun vec4(name: String, x: Float, y: Float, z: Float, w: Float) { vec4s[name] = floatArrayOf(x, y, z, w) }
        override fun int(name: String, value: Int) { ints[name] = value }
        override fun floats(name: String, values: FloatArray) { floatArrays[name] = values.copyOf() }
        override fun input(name: String, input: Shader) { inputs.add(name) }
    }
}
