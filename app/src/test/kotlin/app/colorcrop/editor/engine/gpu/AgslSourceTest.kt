package app.colorcrop.editor.engine.gpu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgslSourceTest {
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
        assertTrue("$name needs half4 main(float2", source.contains("half4 main(float2"))
    }

    @Test
    fun utilityPassesAreCompleteUniqueAndAgslish() {
        assertTrue(AgslUtilityPasses.ALL.size >= 7)
        assertEquals(
            AgslUtilityPasses.ALL.size,
            AgslUtilityPasses.ALL.map { it.key }.toSet().size,
        )
        for (spec in AgslUtilityPasses.ALL) {
            assertEquals(spec, AgslUtilityPasses.byKey(spec.key))
            assertEquals(spec.source, AgslUtilityPasses.sourceFor(spec.key))
            assertNoGlslOnly(spec.key, spec.source)
            assertBalanced(spec.key, spec.source)
            assertFalse("${spec.key} must not use GLSL texture()", spec.source.contains("texture("))
            assertTrue("${spec.key} uses shader eval()", spec.source.contains(".eval("))
        }
        assertNull(AgslUtilityPasses.byKey("missing"))
        assertNull(AgslUtilityPasses.sourceFor("missing"))

        // Every utility input shader must declare the uniform it evaluates.
        assertTrue(AgslUtilityPasses.PASSTHROUGH.source.contains("uniform shader uTex;"))
        assertTrue(AgslUtilityPasses.GAUSS_BLUR.source.contains("uniform float2 uDirection;"))
        assertTrue(AgslUtilityPasses.GAUSS_BLUR.source.contains("uniform float uRadius;"))
        assertTrue(AgslUtilityPasses.DOWNSAMPLE.source.contains("uniform float2 uTexelSize;"))
        assertTrue(AgslUtilityPasses.BRIGHT_PASS.source.contains("uniform float uThreshold;"))
        assertTrue(AgslUtilityPasses.OUTPUT_DITHER.source.contains("uniform shader uOrigTex;"))
        assertTrue(AgslUtilityPasses.OUTPUT_DITHER.source.contains("uniform float uSplitX;"))
        assertTrue(AgslUtilityPasses.OVERLAY_ALPHA.source.contains("uniform shader uOverlayTex;"))
        assertTrue(AgslUtilityPasses.OVERLAY_ALPHA.source.contains("uniform float uOpacity;"))
        assertTrue(AgslUtilityPasses.MASK_COMPOSITE.source.contains("float3(0.95, 0.20, 0.18)"))
        assertTrue(AgslUtilityPasses.MASK_COMPOSITE.source.contains("alpha * 0.52"))
    }

    @Test
    fun ditherUsesTriangularPdfAndSplitShowsOriginal() {
        val src = AgslUtilityPasses.OUTPUT_DITHER.source
        assertTrue(src.contains("/ 255.0"))
        assertTrue(src.contains("uSplitX >= 0.0 && uv.x < uSplitX"))
        assertTrue(src.contains("uOrigTex.eval"))
        assertTrue(src.contains("0.13, 0.71"))
        assertTrue(src.contains("17.3, 43.9"))
        assertTrue(src.contains("uTileOrigin + uv * uOutputSize"))
    }

    @Test
    fun gaussBlurWeightsMatchSharedShader() {
        val src = AgslUtilityPasses.GAUSS_BLUR.source
        for (weight in listOf(
            "0.2270270270",
            "0.1945945946",
            "0.1216216216",
            "0.0540540541",
            "0.0162162162",
        )) {
            assertTrue("missing weight $weight", src.contains(weight))
        }
        assertTrue(src.contains("uDirection * (r / 4.0)"))
    }

    @Test
    fun toolShaderBuilderIncludesUniformsHelpersAndMaskComposite() {
        val shader = AgslSource.buildToolShader(
            extraUniforms = "uniform float uAmount;",
            extraFunctions = "float3 grade(float3 c) { return c * 2.0; }",
            body = "edited = float4(grade(base.rgb) * uAmount, base.a);",
        )
        assertNoGlslOnly("tool shader", shader)
        assertBalanced("tool shader", shader)
        for (uniform in listOf(
            "uniform shader uTex;",
            "uniform float2 uSize;",
            "uniform shader uMask;",
            "uniform float2 uMaskSize;",
            "uniform float uMaskEnabled;",
            "uniform float uMaskInverted;",
            "uniform float uMaskShowOverlay;",
            "uniform float uAmount;",
        )) {
            assertTrue("missing $uniform", shader.contains(uniform))
        }
        for (fn in listOf(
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
        )) {
            assertTrue("missing helper $fn", shader.contains(fn))
        }
        assertTrue(shader.contains("float3 grade(float3 c)"))
        assertTrue(shader.contains("float2 uv = fragCoord / max(uSize, float2(1.0));"))
        assertTrue(shader.contains("float4 base = float4(uTex.eval(fragCoord));"))
        assertTrue(shader.contains("edited = float4(grade(base.rgb) * uAmount, base.a);"))
        assertTrue(shader.contains("return half4(applyMaskComposite(base, edited, uv));"))
        // Common weights must match shared shader math
        assertTrue(shader.contains("0.2126, 0.7152, 0.0722"))
        assertTrue(shader.contains("0.1031"))
        assertTrue(shader.contains("0.04045"))
        assertTrue(shader.contains("0.0031308"))
        assertTrue(shader.contains("0.2270270270"))
        assertTrue(shader.contains("0.95, 0.20, 0.18"))
        assertTrue(shader.contains("alpha * 0.52"))
        // No Kotlin leftovers
        assertFalse(shader.contains("${'$'}"))
    }

    @Test
    fun toolShaderWithoutExtrasStillBuildsValidShader() {
        val shader = AgslSource.buildToolShader(body = "edited = base;")
        assertNoGlslOnly("minimal tool shader", shader)
        assertBalanced("minimal tool shader", shader)
        assertTrue(shader.contains("half4 main(float2 fragCoord)"))
        assertTrue(shader.contains("edited = base;"))
    }

    @Test
    fun utilityBuilderSupportsOptionalFunctions() {
        val source = AgslSource.buildUtilityShader(
            uniforms = "uniform shader uTex;",
            functions = "float twice(float x) { return x * 2.0; }",
            mainBody = "return uTex.eval(fragCoord);",
        )
        assertNoGlslOnly("utility", source)
        assertBalanced("utility", source)
        assertTrue(source.contains("float twice(float x)"))
        assertTrue(source.contains("half4 main(float2 fragCoord)"))
    }

    @Test
    fun programCacheBookkeepingWithoutCompilingOnJvm() {
        val cache = AgslProgramCache()
        assertEquals(0, cache.size)
        assertFalse(cache.contains("slot:tuneImage"))
        cache.invalidate("slot:tuneImage")
        cache.clear()
        assertEquals(0, cache.size)
    }

    @Test
    fun gpuParamMathHelpers() {
        assertEquals(0.3f, GpuParamMath.norm(mapOf("strength" to 30.0), "strength"), 1e-6f)
        assertEquals(-0.35f, GpuParamMath.norm(mapOf("strength" to -35.0), "strength"), 1e-6f)
        assertEquals(0.0f, GpuParamMath.norm(emptyMap<String, Any?>(), "missing"), 0f)
        assertEquals(1.25f, GpuParamMath.norm(emptyMap<String, Any?>(), "missing", 125.0), 1e-6f)

        assertEquals((Math.PI / 2.0).toFloat(), GpuParamMath.angleRadians(mapOf("a" to 90.0), "a"), 1e-6f)
        assertEquals((-Math.PI).toFloat(), GpuParamMath.angleRadians(mapOf("a" to -180.0), "a"), 1e-5f)

        assertEquals(3, GpuParamMath.jsRound(2.5f))
        assertEquals(2, GpuParamMath.jsRound(2.49f))

        val white = GpuParamMath.parseHexColor("#ffffff")
        assertEquals(1f, white[0], 0f)
        assertEquals(1f, white[1], 0f)
        assertEquals(1f, white[2], 0f)
        assertEquals(1f, white[3], 0f)

        val amber = GpuParamMath.parseHexColor("#F5B80080")
        assertEquals(245f / 255f, amber[0], 1e-5f)
        assertEquals(184f / 255f, amber[1], 1e-5f)
        assertEquals(0f, amber[2], 0f)
        assertEquals(128f / 255f, amber[3], 1e-5f)

        val bad = GpuParamMath.parseHexColor("not-a-color")
        assertNotNull(bad)
        assertEquals(4, bad.size)
        assertEquals(0f, bad[0], 0f)
        assertEquals(1f, bad[3], 0f)
    }
}
