package app.colorcrop.editor.engine.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecodeMathTest {
    @Test
    fun fitLongEdgePreservesAspectAndNeverUpscales() {
        assertEquals(DecodeSize(1920, 1440), DecodeMath.fitLongEdge(4000, 3000, 1920))
        assertEquals(DecodeSize(1440, 1920), DecodeMath.fitLongEdge(3000, 4000, 1920))
        assertEquals(DecodeSize(1280, 720), DecodeMath.fitLongEdge(1280, 720, 1920))
        assertEquals(DecodeSize(1920, 1080), DecodeMath.fitLongEdge(4000, 2250, 1920))
        assertEquals(DecodeSize(1920, 16), DecodeMath.fitLongEdge(12000, 100, 1920))
        assertEquals(DecodeSize(1, 1), DecodeMath.fitLongEdge(1, 1, 1920))
        // Already exactly at the cap
        assertEquals(DecodeSize(1920, 1080), DecodeMath.fitLongEdge(1920, 1080, 1920))
        // Just above the cap: long edge lands exactly on the cap
        val justOver = DecodeMath.fitLongEdge(1921, 1081, 1920)
        assertEquals(1920, maxOf(justOver.width, justOver.height))
        assertEquals(DecodeSize(1920, 1080), justOver)
    }

    @Test
    fun sampleSizeForBoundsDecodedLongEdge() {
        assertEquals(1, DecodeMath.sampleSizeFor(1280, 720, 1920))
        assertEquals(1, DecodeMath.sampleSizeFor(1920, 1080, 1920))
        assertEquals(1, DecodeMath.sampleSizeFor(1921, 1080, 1920))
        assertEquals(2, DecodeMath.sampleSizeFor(4000, 3000, 1920))
        assertEquals(2, DecodeMath.sampleSizeFor(3840, 2160, 1920))
        assertEquals(4, DecodeMath.sampleSizeFor(8000, 6000, 1920))
        assertEquals(6, DecodeMath.sampleSizeFor(12000, 100, 1920))
        // 48 MP general case
        assertEquals(4, DecodeMath.sampleSizeFor(8064, 6048, 1920))
        assertEquals(1, DecodeMath.sampleSizeFor(0, 0, 1920))
        // Edge is clamped to >= 1: asking for a 1 px target samples by 100
        assertEquals(100, DecodeMath.sampleSizeFor(100, 100, 0))
    }

    @Test
    fun powerOfTwoSampleForKeepsDecodeAtOrAboveCap() {
        assertEquals(1, DecodeMath.powerOfTwoSampleFor(1280, 720, 1920))
        assertEquals(1, DecodeMath.powerOfTwoSampleFor(1920, 1080, 1920))
        assertEquals(2, DecodeMath.powerOfTwoSampleFor(4000, 3000, 1920))
        // 3839 / 2 = 1919 < 1920, so a power-of-two sample cannot reach the cap: stays at 1
        assertEquals(1, DecodeMath.powerOfTwoSampleFor(3839, 1000, 1920))
        assertEquals(2, DecodeMath.powerOfTwoSampleFor(3840, 2160, 1920))
        assertEquals(4, DecodeMath.powerOfTwoSampleFor(8000, 6000, 1920))
        assertEquals(4, DecodeMath.powerOfTwoSampleFor(8064, 6048, 1920))
        assertEquals(1, DecodeMath.powerOfTwoSampleFor(10, 10, 1920))
        assertEquals(1, DecodeMath.powerOfTwoSampleFor(0, 0, 1920))

        // Property: longEdge / sample >= cap, and doubling sample drops below (or equals) cap-or-half
        for ((w, h) in listOf(4000 to 3000, 8064 to 6048, 12000 to 100, 3333 to 2222, 5000 to 5000)) {
            val sample = DecodeMath.powerOfTwoSampleFor(w, h, 1920)
            assertTrue(maxOf(w, h) / sample >= 1920 || sample == 1)
            assertTrue(sample == 1 || maxOf(w, h) / (sample / 2) >= 1920)
        }
    }

    @Test
    fun exifTransformFlagsAndOutputSize() {
        for (o in 1..4) {
            val t = ExifTransform(o)
            assertFalse("orientation $o must not swap dims", t.swapsDimensions)
            assertEquals(DecodeSize(4000, 3000), t.outSize(4000, 3000))
        }
        for (o in 5..8) {
            val t = ExifTransform(o)
            assertTrue("orientation $o swaps dims", t.swapsDimensions)
            assertEquals(DecodeSize(3000, 4000), t.outSize(4000, 3000))
        }
        assertTrue(ExifTransform(1).isIdentity)
        assertTrue(ExifTransform(0).isIdentity)
        assertTrue(ExifTransform(99).isIdentity)
        for (o in 2..8) assertFalse(ExifTransform(o).isIdentity)
        assertNull(ExifTransform(1).affine(4000, 3000))
        assertNull(ExifTransform(0).affine(4000, 3000))
    }

    private fun apply(values: FloatArray, x: Float, y: Float): Pair<Float, Float> =
        Pair(values[0] * x + values[1] * y + values[2], values[3] * x + values[4] * y + values[5])

    @Test
    fun exifAffineMatricesMatchWebCanvasTransforms() {
        val w = 4000f
        val h = 3000f

        // 2: flip horizontal — top-left -> top-right
        val o2 = ExifTransform(2).affine(4000, 3000)!!
        assertEquals(w to 0f, apply(o2, 0f, 0f))
        assertEquals(0f to h, apply(o2, w, h))
        assertEquals(w / 2 to h / 2, apply(o2, w / 2, h / 2))

        // 3: rotate 180 — top-left -> bottom-right
        val o3 = ExifTransform(3).affine(4000, 3000)!!
        assertEquals(w to h, apply(o3, 0f, 0f))
        assertEquals(0f to 0f, apply(o3, w, h))

        // 4: flip vertical — top-left -> bottom-left
        val o4 = ExifTransform(4).affine(4000, 3000)!!
        assertEquals(0f to h, apply(o4, 0f, 0f))
        assertEquals(w to 0f, apply(o4, w, h))

        // 5: transpose — top-left fixed, top-right -> bottom-left (out 3000 x 4000)
        val o5 = ExifTransform(5).affine(4000, 3000)!!
        assertEquals(0f to 0f, apply(o5, 0f, 0f))
        assertEquals(0f to w, apply(o5, w, 0f))
        assertEquals(h to 0f, apply(o5, 0f, h))
        assertEquals(h to w, apply(o5, w, h))

        // 6: rotate 90 CW — top-left -> top-right, bottom-left -> top-left
        val o6 = ExifTransform(6).affine(4000, 3000)!!
        assertEquals(h to 0f, apply(o6, 0f, 0f))
        assertEquals(h to w, apply(o6, w, 0f))
        assertEquals(0f to 0f, apply(o6, 0f, h))
        assertEquals(0f to w, apply(o6, w, h))

        // 7: transverse — top-left -> bottom-right, top-right -> top-right, bottom-left -> bottom-left
        val o7 = ExifTransform(7).affine(4000, 3000)!!
        assertEquals(h to w, apply(o7, 0f, 0f))
        assertEquals(h to 0f, apply(o7, w, 0f))
        assertEquals(0f to w, apply(o7, 0f, h))
        assertEquals(0f to 0f, apply(o7, w, h))

        // 8: rotate 270 CW (90 CCW) — top-left -> bottom-left, bottom-right -> top-right
        val o8 = ExifTransform(8).affine(4000, 3000)!!
        assertEquals(0f to w, apply(o8, 0f, 0f))
        assertEquals(0f to 0f, apply(o8, w, 0f))
        assertEquals(h to w, apply(o8, 0f, h))
        assertEquals(h to 0f, apply(o8, w, h))
    }

    @Test
    fun everyExifAffineIsBijectiveAndFitsOutputBox() {
        val w = 120f
        val h = 80f
        val corners = listOf(0f to 0f, w to 0f, 0f to h, w to h)
        for (o in 2..8) {
            val t = ExifTransform(o)
            val values = t.affine(120, 80)!!
            val out = t.outSize(120, 80)
            val mapped = corners.map { (x, y) -> apply(values, x, y) }
            // All corners land on the 4 distinct output corners
            val expected = setOf(
                0f to 0f, out.width.toFloat() to 0f,
                0f to out.height.toFloat(), out.width.toFloat() to out.height.toFloat(),
            )
            assertEquals("orientation $o corner image", expected, mapped.toSet())
            // Interior points stay inside the output box
            for (fx in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                for (fy in listOf(0f, 0.5f, 1f)) {
                    val (mx, my) = apply(values, fx * w, fy * h)
                    assertTrue("o=$o x=$mx out of [0,${out.width}]", mx in 0f..out.width.toFloat())
                    assertTrue("o=$o y=$my out of [0,${out.height}]", my in 0f..out.height.toFloat())
                }
            }
        }
    }

    @Test
    fun samplePhotosListMatchesLegacyOrderAndAssets() {
        assertEquals(listOf("portrait", "landscape", "lowlight", "sky"), SamplePhotos.ALL.map { it.id })
        assertEquals(
            listOf("Portrait", "Landscape", "Low-light", "High-Contrast Sky"),
            SamplePhotos.ALL.map { it.label },
        )
        assertEquals(
            listOf("samples/portrait.jpg", "samples/landscape.jpg", "samples/lowlight.jpg", "samples/sky.jpg"),
            SamplePhotos.ALL.map { it.assetPath },
        )
        for (photo in SamplePhotos.ALL) {
            assertEquals(photo, SamplePhotos.byId(photo.id))
            assertTrue(photo.assetPath.endsWith(photo.displayName))
        }
        assertNull(SamplePhotos.byId("nope"))
    }
}
