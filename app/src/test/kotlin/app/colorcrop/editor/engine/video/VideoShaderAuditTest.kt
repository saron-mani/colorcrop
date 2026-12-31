package app.colorcrop.editor.engine.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static GLSL ES 3.00 audit for the video shader sources. These checks catch
 * the compile/runtime bugs that are hard to see on-device: missing precision,
 * ES 2.0-only tokens, sampler mismatches, implicit int-to-float conversions
 * and uniform/array-size drift between the Kotlin binder and the shaders.
 */
class VideoShaderAuditTest {

    private val allFragments: List<Pair<String, String>> by lazy {
        VideoShaderSource.SUPPORTED_TOOLS.map { tool ->
            tool to (VideoShaderSource.fragmentShader(tool) ?: error("missing shader for $tool"))
        }
    }

    private fun stripComments(src: String): String {
        val noBlock = src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ")
        return noBlock.lines().joinToString("\n") { line ->
            val idx = line.indexOf("//")
            if (idx >= 0) line.substring(0, idx) else line
        }
    }

    private fun balanced(src: String, open: Char, close: Char): Boolean {
        var depth = 0
        for (ch in src) {
            if (ch == open) depth++
            else if (ch == close) {
                depth--
                if (depth < 0) return false
            }
        }
        return depth == 0
    }

    @Test
    fun headers_precisionAndVersionMatchGles3() {
        val sources = listOf(
            "vertex" to VideoShaderSource.VERTEX_SHADER,
            "blit" to VideoShaderSource.BLIT_FRAGMENT_SHADER,
        ) + allFragments
        for ((label, raw) in sources) {
            val src = stripComments(raw)
            assertTrue("$label must start with GLSL ES 3.00 header", src.startsWith("#version 300 es"))
            assertTrue("$label missing highp float precision", src.contains("precision highp float;"))
            assertTrue("$label missing highp int precision", src.contains("precision highp int;"))
            assertTrue("$label unbalanced braces", balanced(src, '{', '}'))
            assertTrue("$label unbalanced parens", balanced(src, '(', ')'))
            assertTrue("$label unbalanced brackets", balanced(src, '[', ']'))
        }
    }

    @Test
    fun noLegacyGles2TokensOrExternalSamplers() {
        val banned = listOf(
            "samplerExternalOES",
            "GL_OES_EGL_image_external",
            "texture2D",
            "gl_FragColor",
            "gl_FragData",
            "varying ",
            "attribute ",
            "#extension GL_OES_EGL_image_external",
        )
        val sources = listOf(
            "vertex" to VideoShaderSource.VERTEX_SHADER,
            "blit" to VideoShaderSource.BLIT_FRAGMENT_SHADER,
        ) + allFragments
        for ((label, raw) in sources) {
            val src = stripComments(raw)
            for (token in banned) {
                assertFalse("$label must not contain $token", src.contains(token))
            }
            // Every sampler must be a plain GLES3 sampler2D.
            val samplerDecls = Regex("""uniform\s+(\w+)\s+(\w+)\s*;""").findAll(src)
                .map { it.groupValues[1] to it.groupValues[2] }
                .filter { it.first.contains("sampler", ignoreCase = true) }
                .toList()
            for ((type, name) in samplerDecls) {
                assertEquals("$label sampler $name must be sampler2D", "sampler2D", type)
            }
        }
    }

    @Test
    fun fragmentInterfacesUseInOutAndTexture() {
        for ((tool, raw) in allFragments) {
            val src = stripComments(raw)
            assertTrue("$tool missing in vec2 vUv", src.contains("in vec2 vUv;"))
            assertTrue("$tool missing out vec4 fragColor", src.contains("out vec4 fragColor;"))
            assertTrue("$tool must use texture()", src.contains("texture("))
            // texture() may only sample declared sampler2D uniforms.
            val sampled = Regex("""texture\s*\(\s*(\w+)""").findAll(src)
                .map { it.groupValues[1] }
                .toSet()
            assertTrue("$tool samples unexpected sampler: $sampled", sampled.all { it == "uTex" || it == "uLutTex" })
        }
        val blit = stripComments(VideoShaderSource.BLIT_FRAGMENT_SHADER)
        assertTrue(blit.contains("uniform sampler2D uTex;"))
        assertTrue(blit.contains("texture(uTex, vUv)"))
        val vertex = stripComments(VideoShaderSource.VERTEX_SHADER)
        assertTrue(vertex.contains("out vec2 vUv;"))
        assertTrue(vertex.contains("gl_VertexID"))
        assertFalse(vertex.contains("uniform"))
    }

    @Test
    fun noImplicitIntToFloatConstructors() {
        val constructorCall = Regex("""\b(vec[234]|float)\s*\(([^()]*)\)""")
        val sources = listOf(
            "vertex" to VideoShaderSource.VERTEX_SHADER,
            "blit" to VideoShaderSource.BLIT_FRAGMENT_SHADER,
        ) + allFragments
        for ((label, raw) in sources) {
            val src = stripComments(raw)
            // Strip nested float() casts inside arguments by scanning innermost groups.
            for (m in constructorCall.findAll(src)) {
                val args = m.groupValues[2].split(',')
                for (arg in args) {
                    val trimmed = arg.trim()
                    assertFalse(
                        "$label: implicit int literal in ${m.value} -> '$trimmed'",
                        Regex("""^-?\d+$""").matches(trimmed),
                    )
                }
            }
            assertFalse(
                "$label: vec constructor with missing decimal point",
                Regex("""\b(vec[234]|float)\s*\(\s*-?\d+\s*\)""").containsMatchIn(src),
            )
        }
    }

    @Test
    fun integerLiteralsOnlyAppearInIntegerContexts() {
        val sources = listOf(
            "vertex" to VideoShaderSource.VERTEX_SHADER,
            "blit" to VideoShaderSource.BLIT_FRAGMENT_SHADER,
        ) + allFragments
        for ((label, raw) in sources) {
            var src = stripComments(raw)
            // Remove array subscripts and for-loop headers (integer-only contexts).
            src = src.replace(Regex("""\[[^\]]*]"""), "[]")
            src = src.replace(Regex("""for\s*\([^)]*\)"""), "for()")
            // Remove preprocessor lines (#version 300 es) and uniform declarations
            // (array sizes live there).
            src = src.lines().filterNot { it.trimStart().startsWith("#") }.joinToString("\n")
            src = src.replace(Regex("""uniform\s+[^;]+;"""), "")
            // Match whole numeric tokens so the exponent part of a float
            // literal (1e-4) is never mistaken for an integer literal.
            val numericToken = Regex("""(?<![\w.])(?:\d+\.\d*|\.\d+|\d+)(?:[eE][+-]?\d+)?(?![\w.])""")
            for (m in numericToken.findAll(src)) {
                if (!Regex("""^\d+$""").matches(m.value)) continue
                val start = m.range.first
                val prefix = src.substring(maxOf(0, start - 3), start).trimEnd()
                val ok = prefix.endsWith("==") || prefix.endsWith("!=") ||
                    prefix.endsWith(">=") || prefix.endsWith("<=") ||
                    prefix.endsWith(">") || prefix.endsWith("<") ||
                    prefix.endsWith("=") || prefix.endsWith("&") ||
                    prefix.endsWith("|") || prefix.endsWith("^") ||
                    prefix.endsWith("<<") || prefix.endsWith(">>")
                assertTrue(
                    "$label: integer literal '${m.value}' used outside an integer context near " +
                        "'${src.substring(maxOf(0, start - 12), minOf(src.length, m.range.last + 12))}'",
                    ok,
                )
            }
        }
    }

    @Test
    fun uniformDeclarationsMatchBinderContract() {
        for ((tool, raw) in allFragments) {
            val src = stripComments(raw)
            val decls = Regex("""uniform\s+(\w+)\s+(\w+)(?:\[(\d+)])?\s*;""").findAll(src)
                .map { Triple(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
                .toList()
            val declaredNames = decls.map { it.second }
            assertEquals("$tool has duplicate uniform declarations", declaredNames.size, declaredNames.toSet().size)
            val expected = VideoShaderSource.COMMON_UNIFORM_NAMES + VideoShaderSource.toolUniformNames(tool)
            assertEquals("$tool uniform set drifted from binder", expected.toSet(), declaredNames.toSet())
            for ((type, name, arrayLen) in decls) {
                assertTrue(
                    "$tool uniform $name has unsupported type $type",
                    type in setOf("float", "int", "vec2", "vec3", "vec4", "sampler2D"),
                )
                if (arrayLen.isNotEmpty()) {
                    assertTrue("$tool array uniform $name must be float", type == "float")
                    assertTrue("$tool array uniform $name has invalid size $arrayLen", arrayLen.toInt() > 0)
                }
                // Every declared uniform must actually be referenced in the body.
                val uses = Regex("""\b${Regex.escape(name)}\b""").findAll(src).count()
                assertTrue("$tool uniform $name is declared but never used", uses >= 2)
            }
        }
    }

    @Test
    fun selectiveArraysMatchKotlinBinderStrides() {
        assertEquals(8, VideoShaderSource.SELECTIVE_MAX_POINTS)
        assertEquals(32, VideoShaderSource.SELECTIVE_POS_RAD_COUNT)
        assertEquals(48, VideoShaderSource.SELECTIVE_ADJ_COUNT)
        assertEquals(24, VideoShaderSource.SELECTIVE_COLOR_COUNT)
        assertEquals(32, VideoShaderSource.SELECTIVE_MAX_POINTS * VideoShaderSource.SELECTIVE_POS_RAD_STRIDE)
        assertEquals(48, VideoShaderSource.SELECTIVE_MAX_POINTS * VideoShaderSource.SELECTIVE_ADJ_STRIDE)
        assertEquals(24, VideoShaderSource.SELECTIVE_MAX_POINTS * VideoShaderSource.SELECTIVE_COLOR_STRIDE)

        val selective = stripComments(VideoShaderSource.fragmentShader("selective")!!)
        assertEquals(
            32,
            Regex("""uniform float uPointPosRad\[(\d+)];""").find(selective)!!.groupValues[1].toInt(),
        )
        assertEquals(
            48,
            Regex("""uniform float uPointAdj\[(\d+)];""").find(selective)!!.groupValues[1].toInt(),
        )
        assertEquals(
            24,
            Regex("""uniform float uPointColor\[(\d+)];""").find(selective)!!.groupValues[1].toInt(),
        )
        // The shader loop bound must match the maximum point count.
        assertTrue(selective.contains("for (int i = 0; i < 8; i++)"))
        // Strides used in the shader must match the binder strides.
        assertTrue(selective.contains("uPointPosRad[i * 4 + 2]"))
        assertTrue(selective.contains("uPointAdj[i * 6 + 5]"))
        assertTrue(selective.contains("uPointColor[i * 3 + 2]"))
    }

    @Test
    fun floatLiteralsUseDecimalPointsOrExponents() {
        // Spot-check the risky threshold literals used across shaders: an
        // integer literal in a float comparison would be a GLSL ES 3.00 error.
        val expo = Regex("""\b\d+(?:\.\d+)?[eE][+-]?\d+\b""")
        for ((tool, raw) in allFragments) {
            val src = stripComments(raw)
            for (m in expo.findAll(src)) {
                assertFalse("$tool has malformed exponent literal ${m.value}", m.value.endsWith("e"))
            }
            // Comparisons against constants must use float literals, not ints.
            val intCompare = Regex("""\b(abs\([^)]*\)|[a-zA-Z_]\w*)\s*(?:>=|<=|>|<)\s*(-?\d+)(?![\w.])""")
            for (m in intCompare.findAll(src)) {
                val variable = m.groupValues[1]
                val isIntContext = variable == "i" || variable == "uCount" ||
                    variable == "uStyle" || variable == "uShowMaskIndex" ||
                    variable == "style" || variable == "s"
                assertTrue(
                    "$tool compares float '$variable' with integer literal '${m.groupValues[2]}'",
                    isIntContext,
                )
            }
        }
    }
}
