package app.colorcrop.editor.engine.gpu

import app.colorcrop.editor.engine.math.CropMath
import app.colorcrop.editor.engine.math.CropRect
import app.colorcrop.editor.engine.model.CompactFixtures.layer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StackGeometryTest {
    @Test
    fun emptyOrDisabledLayersKeepBaseDimensions() {
        assertEquals(SizeOf(4000, 3000), StackGeometry.computeOutputDimensions(4000, 3000, emptyList()))
        val disabled = listOf(layer("crop", mapOf("left" to 0.25, "right" to 0.75, "top" to 0.25, "bottom" to 0.75), enabled = false))
        assertEquals(SizeOf(4000, 3000), StackGeometry.computeOutputDimensions(4000, 3000, disabled))
    }

    @Test
    fun cropMatchesWebCropOutputSize() {
        val rect = CropRect(0.1, 0.2, 0.8, 0.9)
        val params = mapOf("left" to 0.1, "top" to 0.2, "right" to 0.8, "bottom" to 0.9)
        for (rot in 0..3) {
            val cropLayer = layer("crop", params + ("rotate90" to rot.toDouble()))
            val got = StackGeometry.computeOutputDimensions(4000, 3000, listOf(cropLayer))
            val expected = CropMath.cropOutputSize(4000, 3000, rot, rect)
            assertEquals("rot=$rot width", expected.width, got.width)
            assertEquals("rot=$rot height", expected.height, got.height)
        }
    }

    @Test
    fun cropSpanClampsToMinimumAndRotateSwaps() {
        val collapsed = layer("crop", mapOf("left" to 0.5, "right" to 0.5, "top" to 0.1, "bottom" to 0.1))
        // Minimum span 0.05 of base dimensions
        assertEquals(SizeOf(200, 150), StackGeometry.computeOutputDimensions(4000, 3000, listOf(collapsed)))
        val rotated = layer("crop", mapOf("rotate90" to 1.0))
        assertEquals(SizeOf(3000, 4000), StackGeometry.computeOutputDimensions(4000, 3000, listOf(rotated)))
        val rotatedNeg = layer("crop", mapOf("rotate90" to -1.0))
        // (-1 % 4 + 4) % 4 == 3 -> also odd
        assertEquals(SizeOf(3000, 4000), StackGeometry.computeOutputDimensions(4000, 3000, listOf(rotatedNeg)))
        val evenRot = layer("crop", mapOf("rotate90" to 2.0))
        assertEquals(SizeOf(4000, 3000), StackGeometry.computeOutputDimensions(4000, 3000, listOf(evenRot)))
    }

    @Test
    fun cropFullFramePreviewKeepsBaseDimensionsButStillRotates() {
        val rect = mapOf("left" to 0.1, "top" to 0.2, "right" to 0.8, "bottom" to 0.9)
        val preview = layer("crop", rect + ("fullFrame" to true))
        assertEquals(SizeOf(4000, 3000), StackGeometry.computeOutputDimensions(4000, 3000, listOf(preview)))
        val rotated = layer("crop", rect + ("fullFrame" to true) + ("rotate90" to 1.0))
        assertEquals(SizeOf(3000, 4000), StackGeometry.computeOutputDimensions(4000, 3000, listOf(rotated)))
        // Without the flag the same rect crops the output.
        val applied = layer("crop", rect)
        assertEquals(SizeOf(2800, 2100), StackGeometry.computeOutputDimensions(4000, 3000, listOf(applied)))
    }

    @Test
    fun expandGrowsByPercentages() {
        val expand = layer("expand", mapOf("left" to 10.0, "right" to 20.0, "top" to 5.0, "bottom" to 15.0))
        assertEquals(SizeOf(5200, 3600), StackGeometry.computeOutputDimensions(4000, 3000, listOf(expand)))
        val zero = layer("expand", mapOf("left" to 0.0, "right" to 0.0, "top" to 0.0, "bottom" to 0.0))
        assertEquals(SizeOf(4000, 3000), StackGeometry.computeOutputDimensions(4000, 3000, listOf(zero)))
        val oneSide = layer("expand", mapOf("right" to 25.0))
        assertEquals(SizeOf(5000, 3000), StackGeometry.computeOutputDimensions(4000, 3000, listOf(oneSide)))
    }

    @Test
    fun sequentialGeometryLayersComposeLikeWebPipeline() {
        val layers = listOf(
            layer("tuneImage", mapOf("brightness" to 20.0)),
            layer("crop", mapOf("left" to 0.0, "right" to 0.5, "top" to 0.0, "bottom" to 0.5, "rotate90" to 1.0)),
            layer("expand", mapOf("left" to 10.0, "right" to 10.0, "top" to 0.0, "bottom" to 0.0)),
            layer("perspective", mapOf("mode" to "tilt")),
        )
        // 4000x3000 -> crop rotate: 3000x4000 -> crop half: 1500x2000 -> expand x1.2: 1800x2000
        assertEquals(SizeOf(1800, 2000), StackGeometry.computeOutputDimensions(4000, 3000, layers))
    }

    @Test
    fun changesDimensionsOnlyForCropAndExpand() {
        assertTrue(StackGeometry.changesDimensions("crop"))
        assertTrue(StackGeometry.changesDimensions("expand"))
        assertFalse(StackGeometry.changesDimensions("perspective"))
        assertFalse(StackGeometry.changesDimensions("tuneImage"))
        assertFalse(StackGeometry.changesDimensions("brush"))
    }

    @Test
    fun previewResolutionUsesProxyAndIdleCaps() {
        val plain = listOf(layer("tuneImage"))
        val idle = PreviewResolution.renderSize(1920, 1080, plain, scrubbing = false)
        assertEquals(RenderSize(1920, 1080), idle)
        val proxy = PreviewResolution.renderSize(1920, 1080, plain, scrubbing = true)
        assertEquals(384, maxOf(proxy.width, proxy.height))
        assertEquals(384, proxy.width)
        assertEquals(216, proxy.height)

        // Never upscales small photos
        assertEquals(RenderSize(320, 240), PreviewResolution.renderSize(320, 240, plain, scrubbing = true))
        assertEquals(RenderSize(320, 240), PreviewResolution.renderSize(320, 240, plain, scrubbing = false))
    }

    @Test
    fun previewResolutionAppliesGeometryBeforeCapping() {
        val squareCrop = listOf(
            layer("crop", mapOf("left" to 0.25, "right" to 0.75, "top" to 0.0, "bottom" to 1.0)),
        )
        // 1920x1080 crop x 0.5 -> 960x1080; long edge 1080 <= idle cap 1920 so uncapped
        val idle = PreviewResolution.renderSize(1920, 1080, squareCrop, scrubbing = false)
        assertEquals(RenderSize(960, 1080), idle)
        val proxy = PreviewResolution.renderSize(1920, 1080, squareCrop, scrubbing = true)
        assertEquals(RenderSize(341, 384), proxy)

        // Expand 4000x3000 by 100% -> 8000x3000; idle cap 1920 long edge
        val huge = listOf(layer("expand", mapOf("left" to 50.0, "right" to 50.0)))
        val capped = PreviewResolution.renderSize(4000, 3000, huge, scrubbing = false)
        assertEquals(1920, capped.width)
        assertEquals(720, capped.height)
        val cappedProxy = PreviewResolution.renderSize(4000, 3000, huge, scrubbing = true)
        assertEquals(RenderSize(384, 144), cappedProxy)
    }

    @Test
    fun fitLongEdgeEdgeCases() {
        assertEquals(RenderSize(1920, 16), PreviewResolution.fitLongEdge(12000, 100, 1920))
        assertEquals(RenderSize(1, 1), PreviewResolution.fitLongEdge(1, 1, 1920))
        assertEquals(RenderSize(1920, 1080), PreviewResolution.fitLongEdge(1920, 1080, 1920))
        assertEquals(RenderSize(384, 384), PreviewResolution.fitLongEdge(384, 384, 384))
        assertEquals(RenderSize(1, 1), PreviewResolution.fitLongEdge(10, 10, 1))
    }

    private fun SizeOf(w: Int, h: Int) = app.colorcrop.editor.engine.math.SizeI(w, h)
}
