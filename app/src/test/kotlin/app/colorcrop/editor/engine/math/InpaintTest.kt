package app.colorcrop.editor.engine.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InpaintTest {
    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun channels(px: Int): IntArray =
        intArrayOf((px ushr 24) and 0xFF, (px ushr 16) and 0xFF, (px ushr 8) and 0xFF, px and 0xFF)

    @Test
    fun emptyMaskReturnsUnchangedPixels() {
        val w = 4
        val h = 3
        val src = IntArray(w * h) { argb(255, it * 10, 100, 50) }
        val out = Inpaint.inpaintArgb(w, h, src, BooleanArray(w * h))
        assertEquals(src.toList(), out.toList())
    }

    @Test
    fun fillsSinglePixelHoleFromNeighbours() {
        val w = 3
        val h = 3
        val src = IntArray(w * h) { i ->
            // Surround hole at (1,1) with red-ish pixels except right neighbour is blue
            if (i == 4) argb(255, 0, 0, 0) else argb(255, 200, 100, 0)
        }
        val mask = BooleanArray(w * h) { it == 4 }
        val out = Inpaint.inpaintArgb(w, h, src, mask)
        // Neighbours all share (200,100,0) except await; all 8 neighbours unchanged values
        assertEquals(argb(255, 200, 100, 0), out[4])
        // Other pixels untouched
        for (i in 0 until w * h) if (i != 4) assertEquals(src[i], out[i])
    }

    @Test
    fun fillsRegionWithBlendedNeighbourColours() {
        val w = 5
        val h = 5
        // Left half red, right half green, vertical hole column x=2
        val src = IntArray(w * h) { i ->
            val x = i % w
            if (x < 2) argb(255, 200, 0, 0) else argb(255, 0, 200, 0)
        }
        val mask = BooleanArray(w * h) { i -> i % w == 2 }
        val out = Inpaint.inpaintArgb(w, h, src, mask)
        for (y in 0 until h) {
            val c = channels(out[y * w + 2])
            assertEquals(255, c[0])
            // Mix of red and green sides, roughly balanced; red channel > 0 and green channel > 0
            assertTrue("r=${c[1]} g=${c[2]}", c[1] > 20 && c[1] < 180)
            assertTrue("r=${c[1]} g=${c[2]}", c[2] > 20 && c[2] < 180)
            assertTrue(c[3] == 0)
            // Never pure black hole (the old code's behaviour when unfilled)
            assertNotEquals(0, out[y * w + 2])
        }
    }

    @Test
    fun fillsMultiPixelInteriorHoleAndPreservesAlpha() {
        val w = 6
        val h = 6
        val src = IntArray(w * h) { i -> argb(200, 10 + (i % w) * 20, 80, 160) }
        val mask = BooleanArray(w * h) { i ->
            val x = i % w
            val y = i / w
            x in 2..3 && y in 2..3
        }
        val out = Inpaint.inpaintArgb(w, h, src, mask)
        for (y in 2..3) {
            for (x in 2..3) {
                val c = channels(out[y * w + x])
                assertEquals("alpha preserved", 200, c[0])
                assertTrue("r filled", c[1] in 20..100)
                assertTrue("g filled", c[2] in 40..100)
                assertTrue("b filled", c[3] in 120..180)
            }
        }
        // Mask outside untouched
        assertEquals(src[0], out[0])
    }

    @Test
    fun handlesWholeImageHoleWithoutCrashing() {
        val w = 3
        val h = 2
        val src = IntArray(w * h) { argb(255, 10, 20, 30) }
        val mask = BooleanArray(w * h) { true }
        val out = Inpaint.inpaintArgb(w, h, src, mask)
        assertEquals(w * h, out.size)
        // Degenerate: filled with fallback opaque black; must be finite/opaque
        for (px in out) {
            val c = channels(px)
            assertEquals(255, c[0])
        }
    }

    @Test
    fun validatesInputSizes() {
        try {
            Inpaint.inpaintArgb(2, 2, IntArray(3), BooleanArray(4))
            throw AssertionError("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("width * height"))
        }
        try {
            Inpaint.inpaintArgb(0, 1, IntArray(0), BooleanArray(0))
            throw AssertionError("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("positive"))
        }
    }
}
