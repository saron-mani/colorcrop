package app.colorcrop.editor.engine.model

import app.colorcrop.editor.engine.gpu.ToolRenderContext
import app.colorcrop.editor.engine.gpu.ToolShaderRegistry
import app.colorcrop.editor.engine.gpu.ToolShadersBatchC
import app.colorcrop.editor.engine.gpu.UniformSink
import app.colorcrop.editor.engine.io.OverlayTransform
import app.colorcrop.editor.ui.LiveToolSupport
import android.graphics.Shader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OverlayAndTextToolTest {

    @Test
    fun overlayBlendModesAndTransformClamping() {
        assertEquals(listOf("normal", "screen", "multiply", "overlay", "add"), OverlayTransform.BLEND_MODES)
        assertEquals(0, OverlayTransform.blendIndex("normal"))
        assertEquals(1, OverlayTransform.blendIndex("SCREEN"))
        assertEquals(2, OverlayTransform.blendIndex("multiply"))
        assertEquals(3, OverlayTransform.blendIndex("overlay"))
        assertEquals(4, OverlayTransform.blendIndex("add"))
        assertEquals(0, OverlayTransform.blendIndex("unknown"))

        assertEquals(1.0, OverlayTransform.clampTranslate(5.0), 1e-9)
        assertEquals(-1.0, OverlayTransform.clampTranslate(-2.5), 1e-9)
        assertEquals(0.0, OverlayTransform.clampTranslate(Double.NaN), 1e-9)

        assertEquals(10.0, OverlayTransform.clampScale(1.0), 1e-9)
        assertEquals(400.0, OverlayTransform.clampScale(999.0), 1e-9)
        assertEquals(100.0, OverlayTransform.clampScale(Double.POSITIVE_INFINITY), 1e-9)

        assertEquals(-170.0, OverlayTransform.wrapRotation(190.0), 1e-9)
        assertEquals(170.0, OverlayTransform.wrapRotation(-190.0), 1e-9)
        assertEquals(0.0, OverlayTransform.wrapRotation(Double.NaN), 1e-9)
    }

    @Test
    fun overlaySizingAndFilenameValidationAndCleanup() {
        assertEquals(1, OverlayTransform.computeSampleSize(1200, 800, 2048))
        assertEquals(1, OverlayTransform.computeSampleSize(4000, 3000, 2048))
        assertEquals(2, OverlayTransform.computeSampleSize(6000, 4000, 2048))
        assertEquals(2048 to 1024, OverlayTransform.computeFitSize(4096, 2048, 2048))
        assertEquals(800 to 600, OverlayTransform.computeFitSize(800, 600, 2048))

        assertTrue(OverlayTransform.isValidOverlayFilename("ov_1234-abcd.png"))
        assertFalse(OverlayTransform.isValidOverlayFilename("../evil.png"))
        assertFalse(OverlayTransform.isValidOverlayFilename("sub/dir.png"))
        assertFalse(OverlayTransform.isValidOverlayFilename("photo.jpg"))
        assertFalse(OverlayTransform.isValidOverlayFilename(""))

        val tmpDir = kotlin.io.path.createTempDirectory("overlay_test").toFile()
        try {
            val kept = File(tmpDir, "ov_keep.png").apply { writeBytes(byteArrayOf(1)) }
            val unused = File(tmpDir, "ov_drop.png").apply { writeBytes(byteArrayOf(2)) }
            val ignored = File(tmpDir, "notes.txt").apply { writeBytes(byteArrayOf(3)) }
            val toDelete = OverlayTransform.unusedOverlayFiles(
                listOf(kept, unused, ignored),
                setOf(kept.absolutePath),
            )
            assertEquals(listOf(unused), toDelete)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun overlayShaderIsMaskableLiveAndBindsUniforms() {
        assertTrue(LayerMaskSupport.isMaskableTool("overlay"))
        assertTrue(LiveToolSupport.isLiveTool("overlay"))
        val spec = ToolShadersBatchC.BATCH_C_BY_ID["overlay"] ?: error("overlay spec missing")
        val src = spec.assemble()
        assertTrue(src.contains("uOverlayImageTex"))
        assertTrue(src.contains("overlayBlendOp"))
        val recorder = Sink()
        ToolShaderRegistry.bind(
            "overlay",
            recorder,
            mapOf("blendMode" to "multiply", "opacity" to 65.0, "scale" to 150.0, "rotation" to 30.0, "tx" to 0.2, "ty" to -0.1),
            ToolRenderContext.full(1000, 500),
            aux = null,
        )
        assertEquals(0f, recorder.floats["uHasOverlayImage"] ?: -1f, 1e-6f)
        assertEquals(2, recorder.ints["uBlendMode"])
        assertEquals(0.65f, recorder.floats["uOpacity"] ?: -1f, 1e-5f)
        assertEquals(1.5f, recorder.floats["uScale"] ?: -1f, 1e-5f)
        assertEquals(Math.toRadians(30.0).toFloat(), recorder.floats["uRotation"] ?: -99f, 1e-5f)
        assertEquals(0.2f, recorder.vec2s["uTranslate"]?.get(0) ?: -99f, 1e-5f)
        assertEquals(-0.1f, recorder.vec2s["uTranslate"]?.get(1) ?: -99f, 1e-5f)
    }

    @Test
    fun textVideoVisibleRangeAndLabels() {
        assertEquals("Sans", TextRangeSupport.fontLabel("Inter"))
        assertEquals("Serif", TextRangeSupport.fontLabel("Playfair Display"))
        assertEquals("Bold Condensed", TextRangeSupport.fontLabel("Bebas Neue"))
        assertEquals("Mono", TextRangeSupport.fontLabel("Space Mono"))
        assertEquals("Script", TextRangeSupport.fontLabel("Caveat"))
        assertEquals(listOf("Clean", "Shadow", "Pill", "Outline", "Card"), TextRangeSupport.STYLE_LABELS)

        // Default full clip (missing or negative values).
        assertTrue(TextRangeSupport.isVisibleAt(emptyMap(), 0L, 10_000L))
        assertTrue(TextRangeSupport.isVisibleAt(emptyMap(), 10_000L, 10_000L))
        assertFalse(TextRangeSupport.hasCustomRange(emptyMap(), 10_000L))
        assertEquals("Full clip", TextRangeSupport.formatRangeLabel(emptyMap(), 10_000L))

        // Custom range [1500, 4500].
        val ranged = mapOf("startMs" to 1500.0, "endMs" to 4500.0)
        assertTrue(TextRangeSupport.hasCustomRange(ranged, 10_000L))
        assertFalse(TextRangeSupport.isVisibleAt(ranged, 1499L, 10_000L))
        assertTrue(TextRangeSupport.isVisibleAt(ranged, 1500L, 10_000L))
        assertTrue(TextRangeSupport.isVisibleAt(ranged, 3000L, 10_000L))
        assertTrue(TextRangeSupport.isVisibleAt(ranged, 4500L, 10_000L))
        assertFalse(TextRangeSupport.isVisibleAt(ranged, 4501L, 10_000L))
        assertEquals("00:01.5 – 00:04.5", TextRangeSupport.formatRangeLabel(ranged, 10_000L))

        // Full-span normalizes back to (-1, -1).
        assertEquals(-1L to -1L, TextRangeSupport.normalizeRange(0L, 10_000L, 10_000L))
        assertEquals(2000L to 5000L, TextRangeSupport.normalizeRange(2000L, 5000L, 10_000L))
        assertEquals(3000L to 3000L, TextRangeSupport.normalizeRange(3000L, 1000L, 10_000L))
    }

    private class Sink : UniformSink {
        val floats = mutableMapOf<String, Float>()
        val vec2s = mutableMapOf<String, FloatArray>()
        val ints = mutableMapOf<String, Int>()
        override fun float(name: String, value: Float) { floats[name] = value }
        override fun vec2(name: String, x: Float, y: Float) { vec2s[name] = floatArrayOf(x, y) }
        override fun vec3(name: String, x: Float, y: Float, z: Float) {}
        override fun vec4(name: String, x: Float, y: Float, z: Float, w: Float) {}
        override fun int(name: String, value: Int) { ints[name] = value }
        override fun floats(name: String, values: FloatArray) {}
        override fun input(name: String, input: Shader) {}
    }
}
