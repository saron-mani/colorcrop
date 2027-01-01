package app.colorcrop.editor.engine.gpu

import android.graphics.Shader
import app.colorcrop.editor.engine.model.JsonMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for Batch A tool shaders (11 single-pass tools).
 *
 * These tests verify:
 * 1. Each shader assembles to valid AGSL (no GLSL-only tokens, balanced braces/parens, has half4 main)
 * 2. Each shader includes all required common uniforms and helpers
 * 3. Each shader includes tool-specific uniforms
 * 4. Uniform binders produce expected values for default and non-default params
 * 5. Style counts match CanonicalSpecs
 */
class ToolShadersBatchATest {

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

    // ---- Common assertions for all Batch A tools ----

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
    )

    @Test
    fun tuneImage_shaderAssemblesCorrectly() {
        val spec = ToolShaders.BATCH_A_BY_ID["tuneImage"]!!
        val source = spec.assemble()
        assertNoGlslOnly("tuneImage", source)
        assertBalanced("tuneImage", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform float uBrightness;",
            "uniform float uContrast;",
            "uniform float uSaturation;",
            "uniform float uAmbiance;",
            "uniform float uHighlights;",
            "uniform float uShadows;",
            "uniform float uWarmth;",
        ))
        assertHasHelpers(source, commonHelpers + listOf("blurDisc8("))
        assertTrue(source.contains("softHighlightRoll(c, 0.88)"))
        assertTrue(source.contains("pow(2.0, uBrightness * 0.95)"))
        assertTrue(source.contains("uBrightness * 0.04"))
        assertTrue(source.contains("pow(1.0 - lum, 2.2)"))
        assertTrue(source.contains("pow(lum, 2.2)"))
        assertTrue(source.contains("applyContrastCurve(c, uContrast)"))
        assertTrue(source.contains("float contrastCurveScalar("))
        assertTrue(source.contains("float3 applyContrastCurve("))
    }

    @Test
    fun tuneImage_blurDisc8_isInsideAmbianceGuard() {
        val spec = ToolShaders.BATCH_A_BY_ID["tuneImage"]!!
        val source = spec.assemble()
        // The blur call only exists inside the ambiance guard.
        assertTrue(source.contains("float3 blur = blurDisc8(uv, max(8.0, min(uSize.x, uSize.y) * 0.045));"))
        val ambianceIdx = source.indexOf("if (abs(uAmbiance) > 1e-4) {")
        val blurIdx = source.indexOf("float3 blur = blurDisc8")
        assertTrue(ambianceIdx >= 0)
        assertTrue(blurIdx > ambianceIdx)
    }

    @Test
    fun tuneImage_binderDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["tuneImage"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf() // all defaults = 0
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        assertEquals(0f, writer.floats["uBrightness"]!!, 1e-6f)
        assertEquals(0f, writer.floats["uContrast"]!!, 1e-6f)
        assertEquals(0f, writer.floats["uSaturation"]!!, 1e-6f)
        assertEquals(0f, writer.floats["uAmbiance"]!!, 1e-6f)
        assertEquals(0f, writer.floats["uHighlights"]!!, 1e-6f)
        assertEquals(0f, writer.floats["uShadows"]!!, 1e-6f)
        assertEquals(0f, writer.floats["uWarmth"]!!, 1e-6f)
    }

    @Test
    fun tuneImage_binderNonDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["tuneImage"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf(
            "brightness" to 50.0,
            "contrast" to -30.0,
            "saturation" to 25.0,
            "ambiance" to -15.0,
            "highlights" to 40.0,
            "shadows" to -20.0,
            "warmth" to 10.0,
        )
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        assertEquals(0.5f, writer.floats["uBrightness"]!!, 1e-6f)
        assertEquals(-0.3f, writer.floats["uContrast"]!!, 1e-6f)
        assertEquals(0.25f, writer.floats["uSaturation"]!!, 1e-6f)
        assertEquals(-0.15f, writer.floats["uAmbiance"]!!, 1e-6f)
        assertEquals(0.4f, writer.floats["uHighlights"]!!, 1e-6f)
        assertEquals(-0.2f, writer.floats["uShadows"]!!, 1e-6f)
        assertEquals(0.1f, writer.floats["uWarmth"]!!, 1e-6f)
    }

    @Test
    fun details_shaderAssemblesCorrectly() {
        val spec = ToolShaders.BATCH_A_BY_ID["details"]!!
        val source = spec.assemble()
        assertNoGlslOnly("details", source)
        assertBalanced("details", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform float uStructure;",
            "uniform float uSharpening;",
        ))
        assertHasHelpers(source, commonHelpers + listOf("blurDisc16("))
        assertTrue(source.contains("getLuma(blurDisc16(uv, max(4.0, min(uSize.x, uSize.y) * 0.014)))"))
        assertTrue(source.contains("hp / (1.0 + abs(hp) * 4.0)"))
        assertTrue(source.contains("uSharpening > 1e-4"))
        assertTrue(source.contains("smoothstep(0.004, 0.02, abs(detail))"))
    }

    @Test
    fun details_binderDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["details"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf()
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        assertEquals(0f, writer.floats["uStructure"]!!, 1e-6f)
        assertEquals(0f, writer.floats["uSharpening"]!!, 1e-6f)
    }

    @Test
    fun details_binderNormalizesRange() {
        val spec = ToolShaders.BATCH_A_BY_ID["details"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf("structure" to -75.0, "sharpening" to 40.0)
        spec.bindUniforms(writer, params, ToolRenderContext.full(1024, 768), 0f)
        assertEquals(-0.75f, writer.floats["uStructure"]!!, 1e-6f)
        assertEquals(0.4f, writer.floats["uSharpening"]!!, 1e-6f)
    }

    @Test
    fun whiteBalance_shaderAssemblesCorrectly() {
        val spec = ToolShaders.BATCH_A_BY_ID["whiteBalance"]!!
        val source = spec.assemble()
        assertNoGlslOnly("whiteBalance", source)
        assertBalanced("whiteBalance", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform float uTemperature;",
            "uniform float uTint;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("pow(2.0, uTemperature * 0.36 + uTint * 0.14)"))
        assertTrue(source.contains("pow(2.0, -uTint * 0.24)"))
        assertTrue(source.contains("pow(2.0, -uTemperature * 0.36 + uTint * 0.14)"))
        assertTrue(source.contains("softHighlightRoll(lin, 0.92)"))
    }

    @Test
    fun whiteBalance_binderDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["whiteBalance"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf()
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        assertEquals(0f, writer.floats["uTemperature"]!!, 1e-6f)
        assertEquals(0f, writer.floats["uTint"]!!, 1e-6f)
    }

    @Test
    fun color_shaderAssemblesCorrectly() {
        val spec = ToolShaders.BATCH_A_BY_ID["color"]!!
        val source = spec.assemble()
        assertNoGlslOnly("color", source)
        assertBalanced("color", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform float uHues[8];",
            "uniform float uSats[8];",
            "uniform float uLums[8];",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("hueBandCenter"))
        assertTrue(source.contains("hueBandWidth"))
        assertTrue(source.contains("smoothstep(0.01, 0.18, hsl.y)"))
        assertTrue(source.contains("smoothstep(0.01, 0.08, hsl.z)"))
        assertTrue(source.contains("1.0 - smoothstep(0.90, 0.995, hsl.z)"))
    }

    @Test
    fun color_binderDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["color"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf()
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        for (i in 0..7) {
            assertEquals(0f, writer.floatArrays["uHues"]!![i], 1e-6f)
            assertEquals(0f, writer.floatArrays["uSats"]!![i], 1e-6f)
            assertEquals(0f, writer.floatArrays["uLums"]!![i], 1e-6f)
        }
    }

    @Test
    fun color_binderNonDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["color"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf(
            "hues" to listOf(10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 70.0, 80.0),
            "sats" to listOf(-10.0, -20.0, -30.0, -40.0, -50.0, -60.0, -70.0, -80.0),
            "lums" to listOf(5.0, 5.0, 5.0, 5.0, 5.0, 5.0, 5.0, 5.0),
        )
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        for (i in 0..7) {
            assertEquals(((i + 1) * 10.0 / 100.0).toFloat(), writer.floatArrays["uHues"]!![i], 1e-6f)
            assertEquals((-(i + 1) * 10.0 / 100.0).toFloat(), writer.floatArrays["uSats"]!![i], 1e-6f)
            assertEquals(0.05f, writer.floatArrays["uLums"]!![i], 1e-6f)
        }
    }

    @Test
    fun colorGrade_shaderAssemblesCorrectly() {
        val spec = ToolShaders.BATCH_A_BY_ID["colorGrade"]!!
        val source = spec.assemble()
        assertNoGlslOnly("colorGrade", source)
        assertBalanced("colorGrade", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec3 uShadowTint;",
            "uniform float uShadowLum;",
            "uniform vec3 uMidtoneTint;",
            "uniform float uMidtoneLum;",
            "uniform vec3 uHighlightTint;",
            "uniform float uHighlightLum;",
            "uniform float uBalance;",
            "uniform float uBlending;",
            "uniform float uIntensity;",
        ))
        assertHasHelpers(source, commonHelpers)
        assertTrue(source.contains("clamp(0.5 - uBalance * 0.22, 0.22, 0.78)"))
        assertTrue(source.contains("mix(0.14, 0.45, uBlending)"))
        assertTrue(source.contains("softHighlightRoll(max(graded, 0.0), 0.86)"))
    }

    @Test
    fun colorGrade_binderDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["colorGrade"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf()
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        // wheelTint(0, 0) = (0, 0, 0)
        assertEquals(0f, writer.vec3s["uShadowTint"]!![0], 1e-6f)
        assertEquals(0f, writer.vec3s["uShadowTint"]!![1], 1e-6f)
        assertEquals(0f, writer.vec3s["uShadowTint"]!![2], 1e-6f)
        assertEquals(0f, writer.vec3s["uMidtoneTint"]!![0], 1e-6f)
        assertEquals(0f, writer.vec3s["uHighlightTint"]!![0], 1e-6f)
        assertEquals(0f, writer.floats["uShadowLum"]!!, 1e-6f)
        assertEquals(0f, writer.floats["uMidtoneLum"]!!, 1e-6f)
        assertEquals(0f, writer.floats["uHighlightLum"]!!, 1e-6f)
        assertEquals(0f, writer.floats["uBalance"]!!, 1e-6f)
        assertEquals(0.5f, writer.floats["uBlending"]!!, 1e-6f) // 50/100
        assertEquals(1.0f, writer.floats["uIntensity"]!!, 1e-6f) // 100/100
    }

    @Test
    fun curves_shaderAssemblesCorrectly() {
        val spec = ToolShaders.BATCH_A_BY_ID["curves"]!!
        val source = spec.assemble()
        assertNoGlslOnly("curves", source)
        assertBalanced("curves", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform shader uLutTex;",
            "uniform float uHasLut;",
        ))
        assertTrue(source.contains("if (uHasLut < 0.5)"))
        assertTrue(source.contains("uLutTex.eval(float2(c.r * 255.0 + 0.5, 0.5)).r"))
        assertTrue(source.contains("uLutTex.eval(float2(c.g * 255.0 + 0.5, 0.5)).g"))
        assertTrue(source.contains("uLutTex.eval(float2(c.b * 255.0 + 0.5, 0.5)).b"))
    }

    @Test
    fun curves_binderNoScalarUniforms() {
        val spec = ToolShaders.BATCH_A_BY_ID["curves"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf("preset" to 3.0)
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        // Curves has no scalar uniforms, only the LUT texture input
        assertTrue(writer.floats.isEmpty())
        assertTrue(writer.vec3s.isEmpty())
        assertTrue(writer.floatArrays.isEmpty())
    }

    @Test
    fun vignette_shaderAssemblesCorrectly() {
        val spec = ToolShaders.BATCH_A_BY_ID["vignette"]!!
        val source = spec.assemble()
        assertNoGlslOnly("vignette", source)
        assertBalanced("vignette", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec4 uTileBounds;",
            "uniform vec2 uCenter;",
            "uniform float uAspect;",
            "uniform float uOuterBrightness;",
            "uniform float uInnerBrightness;",
            "uniform float uRoundness;",
            "uniform float uFeather;",
        ))
        assertTrue(source.contains("mix(1.0, uAspect, uRoundness)"))
        assertTrue(source.contains("length(d * aspectVec) * 1.4142"))
        assertTrue(source.contains("mix(0.28, 0.55, 1.0 - uFeather * 0.5)"))
        assertTrue(source.contains("mix(0.12, 0.85, uFeather)"))
        assertTrue(source.contains("smoothstep(edgeStart, edgeStart + edgeWidth, dist)"))
    }

    @Test
    fun vignette_binderDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["vignette"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf()
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        assertEquals(0f, writer.vec4s["uTileBounds"]!![0], 1e-6f)
        assertEquals(0f, writer.vec4s["uTileBounds"]!![1], 1e-6f)
        assertEquals(1f, writer.vec4s["uTileBounds"]!![2], 1e-6f)
        assertEquals(1f, writer.vec4s["uTileBounds"]!![3], 1e-6f)
        assertEquals(0.5f, writer.vec2s["uCenter"]!![0], 1e-6f)
        assertEquals(0.5f, writer.vec2s["uCenter"]!![1], 1e-6f) // 1 - 0.5
        assertEquals(ctx.aspect, writer.floats["uAspect"]!!, 1e-6f)
        assertEquals(-0.35f, writer.floats["uOuterBrightness"]!!, 1e-6f) // -35/100
        assertEquals(0f, writer.floats["uInnerBrightness"]!!, 1e-6f)
        assertEquals(0.5f, writer.floats["uRoundness"]!!, 1e-6f) // 50/100
        assertEquals(0.6f, writer.floats["uFeather"]!!, 1e-6f) // 60/100
    }

    @Test
    fun chromaticAberration_shaderAssemblesCorrectly() {
        val spec = ToolShaders.BATCH_A_BY_ID["chromaticAberration"]!!
        val source = spec.assemble()
        assertNoGlslOnly("chromaticAberration", source)
        assertBalanced("chromaticAberration", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec4 uTileBounds;",
            "uniform float uAmount;",
            "uniform float uFalloff;",
        ))
        assertTrue(source.contains("mix(0.6, 2.4, uFalloff)"))
        assertTrue(source.contains("pow(dist, power) * uAmount * 0.018"))
        assertTrue(source.contains("uv + dir * 0.85"))
        assertTrue(source.contains("uv + dir * 1.15"))
        assertTrue(source.contains("uv - dir * 0.85"))
        assertTrue(source.contains("uv - dir * 1.15"))
    }

    @Test
    fun chromaticAberration_binderDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["chromaticAberration"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf()
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        assertEquals(0f, writer.vec4s["uTileBounds"]!![0], 1e-6f)
        assertEquals(0.3f, writer.floats["uAmount"]!!, 1e-6f) // 30/100
        assertEquals(0.55f, writer.floats["uFalloff"]!!, 1e-6f) // 55/100
    }

    @Test
    fun blackAndWhite_shaderAssemblesCorrectly() {
        val spec = ToolShaders.BATCH_A_BY_ID["blackAndWhite"]!!
        val source = spec.assemble()
        assertNoGlslOnly("blackAndWhite", source)
        assertBalanced("blackAndWhite", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec2 uFullSize;",
            "uniform vec4 uTileBounds;",
            "uniform vec3 uWeights;",
            "uniform float uContrast;",
            "uniform float uBrightness;",
            "uniform float uGrain;",
            "uniform float uFrameSeed;",
        ))
        assertTrue(source.contains("dot(base.rgb, uWeights)"))
        assertTrue(source.contains("uBrightness * 0.32"))
        assertTrue(source.contains("contrastCurveScalar(mono, uContrast)"))
        assertTrue(source.contains("valueNoise(px * 0.65)"))
        assertTrue(source.contains("hash12(floor(px * 0.9))"))
    }

    @Test
    fun blackAndWhite_binderDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["blackAndWhite"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf()
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 1.5f)

        assertEquals(1024f, writer.vec2s["uFullSize"]!![0], 1e-6f)
        assertEquals(768f, writer.vec2s["uFullSize"]!![1], 1e-6f)
        assertEquals(0f, writer.vec4s["uTileBounds"]!![0], 1e-6f)
        // neutral weights: 0.299, 0.587, 0.114
        assertEquals(0.299f, writer.vec3s["uWeights"]!![0], 1e-6f)
        assertEquals(0.587f, writer.vec3s["uWeights"]!![1], 1e-6f)
        assertEquals(0.114f, writer.vec3s["uWeights"]!![2], 1e-6f)
        assertEquals(0.15f, writer.floats["uContrast"]!!, 1e-6f) // 15/100
        assertEquals(0f, writer.floats["uBrightness"]!!, 1e-6f)
        assertEquals(0.15f, writer.floats["uGrain"]!!, 1e-6f) // 15/100
        assertEquals(1.5f, writer.floats["uFrameSeed"]!!, 1e-6f)
    }

    @Test
    fun blackAndWhite_binderFilterWeights() {
        val spec = ToolShaders.BATCH_A_BY_ID["blackAndWhite"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf("filter" to "red")
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        assertEquals(0.68f, writer.vec3s["uWeights"]!![0], 1e-6f)
        assertEquals(0.26f, writer.vec3s["uWeights"]!![1], 1e-6f)
        assertEquals(0.06f, writer.vec3s["uWeights"]!![2], 1e-6f)
    }

    @Test
    fun grainyFilm_shaderAssemblesCorrectly() {
        val spec = ToolShaders.BATCH_A_BY_ID["grainyFilm"]!!
        val source = spec.assemble()
        assertNoGlslOnly("grainyFilm", source)
        assertBalanced("grainyFilm", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec2 uFullSize;",
            "uniform vec4 uTileBounds;",
            "uniform int uStyle;",
            "uniform float uGrain;",
            "uniform float uGrainSize;",
            "uniform float uStyleStrength;",
            "uniform float uFrameSeed;",
        ))
        assertTrue(source.contains("applyFilmStyle"))
        assertTrue(source.contains("style == 0"))
        // Last style (7) uses `} else {` in the shader, not explicit check
        assertTrue(source.contains("mix(1.2, 0.28, uGrainSize)"))
        assertTrue(source.contains("valueNoise(gCoord)"))
        assertTrue(source.contains("hash12(floor(gCoord * 1.37))"))
        assertTrue(source.contains("smoothstep(0.02, 0.25, l)"))
        assertTrue(source.contains("1.0 - smoothstep(0.72, 0.99, l)"))
    }

    @Test
    fun grainyFilm_binderDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["grainyFilm"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf()
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 2.5f)

        assertEquals(0, writer.ints["uStyle"]!!)
        assertEquals(0.3f, writer.floats["uGrain"]!!, 1e-6f) // 30/100
        assertEquals(0.35f, writer.floats["uGrainSize"]!!, 1e-6f) // 35/100
        assertEquals(0.65f, writer.floats["uStyleStrength"]!!, 1e-6f) // 65/100
        assertEquals(2.5f, writer.floats["uFrameSeed"]!!, 1e-6f)
    }

    @Test
    fun frames_shaderAssemblesCorrectly() {
        val spec = ToolShaders.BATCH_A_BY_ID["frames"]!!
        val source = spec.assemble()
        assertNoGlslOnly("frames", source)
        assertBalanced("frames", source)
        assertHasUniforms(source, commonUniforms + listOf(
            "uniform vec2 uFullSize;",
            "uniform vec4 uTileBounds;",
            "uniform int uStyle;",
            "uniform float uWidth;",
            "uniform float uRoundness;",
            "uniform vec3 uColor;",
        ))
        assertTrue(source.contains("roundedBoxSdf"))
        assertTrue(source.contains("uWidth < 1e-4"))
        assertTrue(source.contains("uStyle == 3")) // Polaroid
        assertTrue(source.contains("uStyle == 1")) // DoubleLine
        assertTrue(source.contains("uStyle == 4")) // Film sprocket
        assertTrue(source.contains("uStyle == 5")) // Rough
        assertTrue(source.contains("fbm(gUv * vec2(26.0 * aspect, 26.0))"))
    }

    @Test
    fun frames_binderDefaults() {
        val spec = ToolShaders.BATCH_A_BY_ID["frames"]!!
        val writer = RecordingUniformSink()
        val params: JsonMap = mapOf()
        val ctx = ToolRenderContext.full(1024, 768)
        spec.bindUniforms(writer, params, ctx, 0f)

        assertEquals(0, writer.ints["uStyle"]!!)
        assertEquals(0.35f, writer.floats["uWidth"]!!, 1e-6f) // 35/100
        assertEquals(0f, writer.floats["uRoundness"]!!, 1e-6f)
        // #f5f4f0 = (245, 244, 240) / 255
        assertEquals(245f/255f, writer.vec3s["uColor"]!![0], 1e-5f)
        assertEquals(244f/255f, writer.vec3s["uColor"]!![1], 1e-5f)
        assertEquals(240f/255f, writer.vec3s["uColor"]!![2], 1e-5f)
    }

    @Test
    fun allBatchAToolsHaveSpecs() {
        val batchAIds = listOf(
            "tuneImage", "details", "whiteBalance", "color", "colorGrade",
            "curves", "vignette", "chromaticAberration", "blackAndWhite",
            "grainyFilm", "frames"
        )
        for (id in batchAIds) {
            val spec = ToolShaders.BATCH_A_BY_ID[id]
            assertNotNull("Missing spec for $id", spec)
            assertEquals(id, spec!!.toolId)
            val source = spec!!.assemble()
            assertTrue("$id shader is empty", source.length > 1000)
        }
    }

    // ---- Recording sink for binder tests ----

    class RecordingUniformSink : UniformSink {
        val floats = mutableMapOf<String, Float>()
        val vec2s = mutableMapOf<String, FloatArray>()
        val vec3s = mutableMapOf<String, FloatArray>()
        val vec4s = mutableMapOf<String, FloatArray>()
        val ints = mutableMapOf<String, Int>()
        val floatArrays = mutableMapOf<String, FloatArray>()

        override fun float(name: String, value: Float) { floats[name] = value }
        override fun vec2(name: String, x: Float, y: Float) { vec2s[name] = floatArrayOf(x, y) }
        override fun vec3(name: String, x: Float, y: Float, z: Float) { vec3s[name] = floatArrayOf(x, y, z) }
        override fun vec4(name: String, x: Float, y: Float, z: Float, w: Float) { vec4s[name] = floatArrayOf(x, y, z, w) }
        override fun int(name: String, value: Int) { ints[name] = value }
        override fun floats(name: String, values: FloatArray) { floatArrays[name] = values.copyOf() }
        override fun input(name: String, input: Shader) { /* no-op for tests */ }
    }
}