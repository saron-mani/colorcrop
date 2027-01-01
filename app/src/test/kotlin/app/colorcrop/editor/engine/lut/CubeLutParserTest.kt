package app.colorcrop.editor.engine.lut

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CubeLutParserTest {

    private fun buildIdentityCube(
        size: Int,
        title: String = "Identity $size",
        domMin: FloatArray = floatArrayOf(0f, 0f, 0f),
        domMax: FloatArray = floatArrayOf(1f, 1f, 1f),
    ): String {
        val sb = StringBuilder()
        sb.append("# Comment header\n")
        sb.append("TITLE \"$title\"\n")
        sb.append("LUT_3D_SIZE $size\n")
        if (!domMin.contentEquals(floatArrayOf(0f, 0f, 0f))) {
            sb.append("DOMAIN_MIN ${domMin[0]} ${domMin[1]} ${domMin[2]}\n")
        }
        if (!domMax.contentEquals(floatArrayOf(1f, 1f, 1f))) {
            sb.append("DOMAIN_MAX ${domMax[0]} ${domMax[1]} ${domMax[2]}\n")
        }
        val d = (size - 1).toFloat()
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    sb.append("${r / d} ${g / d} ${b / d}\n")
                }
            }
        }
        return sb.toString()
    }

    @Test
    fun parsesValid17And33And65CubeLuts() {
        for (n in listOf(17, 33, 65)) {
            val cube = buildIdentityCube(n)
            val parsed = CubeLutParser.parseString(cube)
            assertEquals("Identity $n", parsed.title)
            assertEquals(n, parsed.size)
            assertEquals(n * n * n * 3, parsed.data.size)

            val layout = LutTexturePacker.layoutFor(n)
            assertTrue("Width must be well under 4096", layout.width <= 1024)
            assertTrue("Height must be well under 4096", layout.height <= 1024)
        }
        val l65 = LutTexturePacker.layoutFor(65)
        assertEquals(9, l65.cols)
        assertEquals(8, l65.rows)
        assertEquals(585, l65.width)
        assertEquals(520, l65.height)
    }

    @Test
    fun respectsDomainMinMaxAndBomAndComments() {
        val text = "\uFEFF# leading comment\n" +
            "TITLE \"Range Look\"\n" +
            "DOMAIN_MIN 0.1 0.2 0.3\n" +
            "DOMAIN_MAX 0.9 0.8 0.7\n" +
            "LUT_3D_SIZE 2\n" +
            "0.0 0.0 0.0 # black corner\n" +
            "1.0 0.0 0.0\n" +
            "0.0 1.0 0.0\n" +
            "1.0 1.0 0.0\n" +
            "0.0 0.0 1.0\n" +
            "1.0 0.0 1.0\n" +
            "0.0 1.0 1.0\n" +
            "1.0 1.0 1.0\n"

        val lut = CubeLutParser.parseString(text)
        assertEquals("Range Look", lut.title)
        assertEquals(2, lut.size)
        assertEquals(0.1f, lut.domainMin[0], 1e-6f)
        assertEquals(0.9f, lut.domainMax[0], 1e-6f)

        // At domain min -> maps to (0, 0, 0); at domain max -> maps to (1, 1, 1); at midpoint -> (0.5, 0.5, 0.5).
        val lo = LutTexturePacker.sampleTrilinear(lut, 0.1f, 0.2f, 0.3f)
        assertEquals(0f, lo.first, 1e-3f)
        assertEquals(0f, lo.second, 1e-3f)
        assertEquals(0f, lo.third, 1e-3f)

        val hi = LutTexturePacker.sampleTrilinear(lut, 0.9f, 0.8f, 0.7f)
        assertEquals(1f, hi.first, 1e-3f)
        assertEquals(1f, hi.second, 1e-3f)
        assertEquals(1f, hi.third, 1e-3f)

        val mid = LutTexturePacker.sampleTrilinear(lut, 0.5f, 0.5f, 0.5f)
        assertEquals(0.5f, mid.first, 1e-2f)
        assertEquals(0.5f, mid.second, 1e-2f)
        assertEquals(0.5f, mid.third, 1e-2f)
    }

    @Test
    fun rejects1dTruncatedCorruptAndOversizedFiles() {
        val cases = listOf(
            "1D" to "TITLE \"Bad\"\nLUT_1D_SIZE 16\n0 0 0\n",
            "Missing size" to "0.0 0.0 0.0\n1.0 1.0 1.0\n",
            "Size too large" to "LUT_3D_SIZE 128\n",
            "Size too small" to "LUT_3D_SIZE 1\n0 0 0\n",
            "Truncated" to "LUT_3D_SIZE 2\n0 0 0\n1 0 0\n",
            "Extra row" to buildIdentityCube(2) + "0.5 0.5 0.5\n",
            "Bad number" to "LUT_3D_SIZE 2\nNaN 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n",
            "Bad domain" to "LUT_3D_SIZE 2\nDOMAIN_MIN 0.8 0 0\nDOMAIN_MAX 0.2 1 1\n" +
                "0 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1\n",
        )
        for ((label, content) in cases) {
            try {
                CubeLutParser.parseString(content)
                fail("Expected CubeLutException for case: $label")
            } catch (_: CubeLutException) {
                // Expected.
            }
        }

        // Enforce maxBytes streaming cap.
        val bytes = buildIdentityCube(17).toByteArray(Charsets.UTF_8)
        try {
            CubeLutParser.parse(ByteArrayInputStream(bytes), maxBytes = 1024L)
            fail("Expected CubeLutException for oversized stream")
        } catch (e: CubeLutException) {
            assertTrue(e.message!!.contains("limit", ignoreCase = true))
        }
    }

    @Test
    fun identityAndChannelSwapTrilinearAccuracyZeroSliceBleed() {
        val identity = BuiltInLuts.generate(BuiltInLuts.NONE_ID, size = 17)
        val pixels = LutTexturePacker.packToArgbPixels(identity)
        val layout = LutTexturePacker.layoutFor(17)
        val zero = floatArrayOf(0f, 0f, 0f)
        val one = floatArrayOf(1f, 1f, 1f)

        // Check corners, edges, slice boundaries, and arbitrary interior points.
        for (r in listOf(0f, 0.125f, 0.37f, 0.5f, 0.88f, 1f)) {
            for (g in listOf(0f, 0.25f, 0.63f, 1f)) {
                for (b in listOf(0f, 0.0625f, 0.5f, 0.9375f, 1f)) {
                    val out = LutTexturePacker.sampleTrilinearPacked(pixels, layout, zero, one, r, g, b)
                    assertEquals("r=$r g=$g b=$b (R)", r, out.first, 0.01f)
                    assertEquals("r=$r g=$g b=$b (G)", g, out.second, 0.01f)
                    assertEquals("r=$r g=$g b=$b (B)", b, out.third, 0.01f)
                }
            }
        }

        // Custom R/B swap LUT verifies red-fastest / blue-slice packing matches trilinear sampling.
        val n = 4
        val swapData = FloatArray(n * n * n * 3)
        var idx = 0
        for (b in 0 until n) {
            for (g in 0 until n) {
                for (r in 0 until n) {
                    swapData[idx++] = b / (n - 1f)
                    swapData[idx++] = g / (n - 1f)
                    swapData[idx++] = r / (n - 1f)
                }
            }
        }
        val swapLut = CubeLut("SwapRB", n, data = swapData)
        val res = LutTexturePacker.sampleTrilinear(swapLut, 0.8f, 0.3f, 0.1f)
        assertEquals(0.1f, res.first, 0.01f)
        assertEquals(0.3f, res.second, 0.01f)
        assertEquals(0.8f, res.third, 0.01f)
    }
}
