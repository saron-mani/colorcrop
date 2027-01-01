package app.colorcrop.editor.engine.gpu

import android.graphics.Shader
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.TestFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static + binding invariants for the unified exporter shader registry:
 * every tool's assembled AGSL declares exactly the shader inputs the renderer
 * binds, and no tool binder overwrites renderer-owned base uniforms (`uSize`,
 * `uMask*`) or writes undeclared uniforms.
 */
class ToolShaderBindingsTest {

    private val shaderDeclRegex = Regex("""uniform\s+shader\s+(\w+)\s*;""")
    private val anyUniformDeclRegex = Regex("""uniform\s+\w+\s+(\w+)\s*(?:\[[^\]]*\])?\s*;""")

    @Test
    fun registryHasAll35Tools() {
        assertEquals(35, ToolShaderRegistry.TOOL_IDS.size)
        assertEquals(35, ToolShaderRegistry.TOOL_IDS.toSet().size)
        assertEquals(35, ToolShaderRegistry.ALL_SPECS.size)
        assertEquals(35, ToolShaderRegistry.BY_ID.size)
        assertTrue(ToolShaderRegistry.MISSING_TOOL_IDS.isEmpty())
        assertTrue(ToolShaderRegistry.EXTRA_TOOL_IDS.isEmpty())
        assertEquals(ToolShaderRegistry.TOOL_IDS.toSet(), ToolShaderRegistry.BY_ID.keys)
        val catalog = TestFixtures.catalog()
        assertEquals(catalog.ids.toSet(), ToolShaderRegistry.TOOL_IDS.toSet())
    }

    @Test
    fun everyShaderInputUniformMatchesRendererBindings() {
        val auxKeys = StackRenderer.TOOL_AUX_INPUTS.keys
        assertTrue(auxKeys.all { it in ToolShaderRegistry.TOOL_IDS })

        for (toolId in ToolShaderRegistry.TOOL_IDS) {
            val source = ToolShaderRegistry.requireSpec(toolId).assemble()
            val declared = shaderDeclRegex.findAll(source).map { it.groupValues[1] }.toSet()
            val expectedAux = StackRenderer.TOOL_AUX_INPUTS[toolId].orEmpty().toSet()
            val allowed = setOf("uTex", "uMask") + expectedAux

            assertTrue("$toolId must declare uTex", declared.contains("uTex"))
            assertTrue("$toolId must declare uMask", declared.contains("uMask"))
            for (name in declared) {
                assertTrue("$toolId declares unexpected shader input '$name' (bound: $allowed)", name in allowed)
            }
            for (name in expectedAux) {
                assertTrue("$toolId renderer binds '$name' but shader does not declare it", name in declared)
            }
        }
    }

    @Test
    fun toolBindersNeverOverwriteRendererOwnedUniforms() {
        val catalog = TestFixtures.catalog()
        val ctx = ToolRenderContext.full(1024, 768)
        for (toolId in ToolShaderRegistry.TOOL_IDS) {
            val sources = listOf(
                "defaults" to catalog.createDefaultParams(toolId),
                "empty" to emptyMap<String, Any?>(),
            )
            for ((label, params) in sources) {
                val writer = RecordingUniformSink()
                assertTrue(toolId, ToolShaderRegistry.bind(toolId, writer, params, ctx, 0f, null))
                assertFalse("$toolId ($label) writes uSize float", writer.floats.containsKey("uSize"))
                assertFalse("$toolId ($label) writes uSize vec2", writer.vec2s.containsKey("uSize"))
                assertFalse("$toolId ($label) writes uSize int", writer.ints.containsKey("uSize"))
                for (owned in listOf("uMaskEnabled", "uMaskInverted", "uMaskShowOverlay")) {
                    assertFalse("$toolId ($label) writes $owned", writer.floats.containsKey(owned))
                }
            }
        }
    }

    @Test
    fun everyBinderWritesOnlyDeclaredUniforms() {
        val catalog = TestFixtures.catalog()
        val ctx = ToolRenderContext.full(1024, 768)
        for (toolId in ToolShaderRegistry.TOOL_IDS) {
            val spec = ToolShaderRegistry.requireSpec(toolId)
            val declared = anyUniformDeclRegex.findAll(spec.assemble()).map { it.groupValues[1] }.toSet()
            for (label in listOf("defaults", "empty")) {
                val params: JsonMap = if (label == "defaults") {
                    catalog.createDefaultParams(toolId)
                } else {
                    emptyMap()
                }
                val writer = RecordingUniformSink()
                ToolShaderRegistry.bind(toolId, writer, params, ctx, 0f, null)
                val written = buildSet {
                    addAll(writer.floats.keys)
                    addAll(writer.vec2s.keys)
                    addAll(writer.vec3s.keys)
                    addAll(writer.vec4s.keys)
                    addAll(writer.ints.keys)
                    addAll(writer.floatArrays.keys)
                }
                for (name in written) {
                    assertTrue("$toolId ($label) writes undeclared uniform '$name'", declared.contains(name))
                }
            }
        }
    }

    @Test
    fun auxiliaryBindingFlagsAreDrivenByBoundTextures() {
        val ctx = ToolRenderContext.full(800, 600)
        val params = emptyMap<String, Any?>()
        // With no aux inputs, every optional presence flag must be 0.
        for (toolId in StackRenderer.TOOL_AUX_INPUTS.keys) {
            val writer = RecordingUniformSink()
            ToolShaderRegistry.bind(toolId, writer, params, ctx, 0f, null)
            val flags = when (toolId) {
                "brush" -> listOf("uHasBrush")
                "healing" -> listOf("uHasPatch")
                "portrait" -> listOf("uHasMask")
                "text" -> listOf("uHasOverlay")
                "overlay" -> listOf("uHasOverlayImage")
                "doubleExposure" -> listOf("uHasSecond", "uHasMask")
                "curves" -> listOf("uHasLut")
                "lut" -> listOf("uHasLut3d")
                "lensBlur" -> listOf("uHasBlurPyramid")
                else -> emptyList()
            }
            for (flag in flags) {
                assertEquals("$toolId $flag without aux", 0f, writer.floats[flag] ?: error("missing $flag for $toolId"))
            }
        }
    }

    private class RecordingUniformSink : UniformSink {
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
