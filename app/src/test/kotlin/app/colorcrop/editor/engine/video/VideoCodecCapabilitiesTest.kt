package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for P2 4K capability detection, automatic 4K -> 1080p export
 * fallback (landscape, portrait, rotated, cropped), software decoder fallback
 * ordering, and bounded decode target sizing.
 */
class VideoCodecCapabilitiesTest {

    private class FakeQuery(
        private val maxEncLong: Int,
        private val maxEncShort: Int,
        private val allowPortrait1080: Boolean = true,
        private val hwDecoder: String? = null,
        private val swDecoder: String? = "c2.android.hevc.decoder",
        private val swHevcEncoder: String? = null,
        private val swAvcEncoder: String? = null,
    ) : CodecSupportQuery {
        override fun supportsHardwareEncoder(mime: String, width: Int, height: Int, fps: Float): Boolean {
            if (!allowPortrait1080 && height > width && height > 1080) return false
            val longEdge = maxOf(width, height)
            val shortEdge = minOf(width, height)
            return longEdge <= maxEncLong && shortEdge <= maxEncShort
        }

        override fun findEncoderName(mime: String, width: Int, height: Int, fps: Float): String? =
            if (supportsHardwareEncoder(mime, width, height, fps)) "c2.hw.avc.encoder" else null

        override fun findSoftwareEncoderName(mime: String, width: Int, height: Int): String? = when (mime) {
            "video/hevc" -> swHevcEncoder
            "video/avc" -> swAvcEncoder
            else -> null
        }

        override fun findHardwareDecoderName(mime: String, width: Int, height: Int, fps: Float): String? =
            hwDecoder

        override fun findSoftwareDecoderName(mime: String, width: Int, height: Int, fps: Float): String? =
            swDecoder
    }

    @Test
    fun resolveExportSize_keeps4kWhenDeviceSupports4kEncoding() {
        val query4k = FakeQuery(maxEncLong = 4096, maxEncShort = 2160)
        val landscape = VideoCodecCapabilities.resolveExportSize(
            srcDisplayWidth = 3840,
            srcDisplayHeight = 2160,
            layers = emptyList(),
            preset = VideoResolutionPreset.ORIGINAL,
            fps = 30f,
            query = query4k,
        )
        assertEquals(3840, landscape.width)
        assertEquals(2160, landscape.height)
        assertFalse(landscape.cappedFrom4kTo1080p)
        assertNull(landscape.fallbackNote)

        val portrait = VideoCodecCapabilities.resolveExportSize(
            srcDisplayWidth = 2160,
            srcDisplayHeight = 3840,
            layers = emptyList(),
            preset = VideoResolutionPreset.ORIGINAL,
            fps = 30f,
            query = query4k,
        )
        assertEquals(2160, portrait.width)
        assertEquals(3840, portrait.height)
        assertFalse(portrait.cappedFrom4kTo1080p)
        assertNull(portrait.fallbackNote)
    }

    @Test
    fun resolveExportSize_caps4kTo1080pPreservingOrientationCropAndEvenDims() {
        val query1080 = FakeQuery(maxEncLong = 1920, maxEncShort = 1080)

        // Landscape 4K -> 1920x1080 with clear user-facing note.
        val land = VideoCodecCapabilities.resolveExportSize(
            3840, 2160, emptyList(), VideoResolutionPreset.ORIGINAL, 30f, query = query1080,
        )
        assertEquals(1920, land.width)
        assertEquals(1080, land.height)
        assertTrue(land.cappedFrom4kTo1080p)
        assertEquals(VideoCodecCapabilities.FALLBACK_NOTE_4K_TO_1080P, land.fallbackNote)

        // Portrait 4K -> 1080x1920 (upright preserved, even).
        val port = VideoCodecCapabilities.resolveExportSize(
            2160, 3840, emptyList(), VideoResolutionPreset.ORIGINAL, 30f, query = query1080,
        )
        assertEquals(1080, port.width)
        assertEquals(1920, port.height)
        assertTrue(port.cappedFrom4kTo1080p)
        assertEquals(VideoCodecCapabilities.FALLBACK_NOTE_4K_TO_1080P, port.fallbackNote)

        // Older encoder rejecting 1080x1920 portrait falls back to height=1080 (608x1080).
        val queryStrictPortrait = FakeQuery(maxEncLong = 1920, maxEncShort = 1080, allowPortrait1080 = false)
        val portStrict = VideoCodecCapabilities.resolveExportSize(
            2160, 3840, emptyList(), VideoResolutionPreset.ORIGINAL, 30f, query = queryStrictPortrait,
        )
        assertEquals(608, portStrict.width)
        assertEquals(1080, portStrict.height)
        assertTrue(portStrict.cappedFrom4kTo1080p)

        // Cinema 4K (4096x2160) stays even & aspect-accurate.
        val cinema = VideoCodecCapabilities.resolveExportSize(
            4096, 2160, emptyList(), VideoResolutionPreset.ORIGINAL, 24f, query = query1080,
        )
        assertEquals(1920, cinema.width)
        assertEquals(1012, cinema.height)
        assertEquals(0, cinema.width % 2)
        assertEquals(0, cinema.height % 2)

        // Cropped 4K (half width/height -> 1920x1080) already fits 1080p hardware encoder!
        val cropHalf = EditLayer(
            id = "c1",
            tool = "crop",
            params = mapOf("left" to 0.0, "top" to 0.0, "right" to 0.5, "bottom" to 0.5),
            enabled = true,
        )
        val cropped = VideoCodecCapabilities.resolveExportSize(
            3840, 2160, listOf(cropHalf), VideoResolutionPreset.ORIGINAL, 30f, query = query1080,
        )
        assertEquals(1920, cropped.width)
        assertEquals(1080, cropped.height)
        assertFalse(cropped.cappedFrom4kTo1080p)
        assertNull(cropped.fallbackNote)

        // Cropped 4K still >1080p (3840x2160 -> 2880x1620) caps to 1920x1080.
        val crop75 = EditLayer(
            id = "c2",
            tool = "crop",
            params = mapOf("left" to 0.0, "top" to 0.0, "right" to 0.75, "bottom" to 0.75),
            enabled = true,
        )
        val croppedLarge = VideoCodecCapabilities.resolveExportSize(
            3840, 2160, listOf(crop75), VideoResolutionPreset.ORIGINAL, 30f, query = query1080,
        )
        assertEquals(1920, croppedLarge.width)
        assertEquals(1080, croppedLarge.height)
        assertTrue(croppedLarge.cappedFrom4kTo1080p)
    }

    @Test
    fun decodeTargetSizeForOutput_downscales4kDirectlyTo1080pAndEvenDims() {
        val (decW, decH) = VideoExportMath.decodeTargetSizeForOutput(
            srcDisplayWidth = 3840,
            srcDisplayHeight = 2160,
            layers = emptyList(),
            outW = 1920,
            outH = 1080,
        )
        assertEquals(1920, decW)
        assertEquals(1080, decH)

        // Portrait 4K -> 1080x1920 fallback keeps bounded portrait decode buffer.
        val (pDecW, pDecH) = VideoExportMath.decodeTargetSizeForOutput(
            srcDisplayWidth = 2160,
            srcDisplayHeight = 3840,
            layers = emptyList(),
            outW = 1080,
            outH = 1920,
        )
        assertEquals(1080, pDecW)
        assertEquals(1920, pDecH)
    }

    @Test
    fun decoderCandidates_prefersHardwareThenSoftwareFallback() {
        val both = VideoCodecCapabilities.decoderCandidates(
            mime = "video/hevc",
            encodedWidth = 3840,
            encodedHeight = 2160,
            fps = 30f,
            query = FakeQuery(1920, 1080, hwDecoder = "c2.qti.hevc.decoder", swDecoder = "c2.android.hevc.decoder"),
        )
        assertEquals(2, both.size)
        assertEquals("c2.qti.hevc.decoder", both[0].name)
        assertFalse(both[0].isSoftware)
        assertEquals("c2.android.hevc.decoder", both[1].name)
        assertTrue(both[1].isSoftware)

        // 1080p-only phone: no HW 4K decoder -> straight to SW decoder!
        val swOnly = VideoCodecCapabilities.decoderCandidates(
            mime = "video/hevc",
            encodedWidth = 3840,
            encodedHeight = 2160,
            fps = 30f,
            query = FakeQuery(1920, 1080, hwDecoder = null, swDecoder = "c2.android.hevc.decoder"),
        )
        assertEquals(1, swOnly.size)
        assertTrue(swOnly[0].isSoftware)
        assertEquals("c2.android.hevc.decoder", swOnly[0].name)
    }

    @Test
    fun resolveExportSize_neverUpscales1080pOr720pSource() {
        val query1080 = FakeQuery(maxEncLong = 1920, maxEncShort = 1080)
        val hd = VideoCodecCapabilities.resolveExportSize(
            1280, 720, emptyList(), VideoResolutionPreset.ORIGINAL, 30f, query = query1080,
        )
        assertEquals(1280, hd.width)
        assertEquals(720, hd.height)
        assertFalse(hd.cappedFrom4kTo1080p)
        assertNull(hd.fallbackNote)
    }

    @Test
    fun planExport_returnsHardwareSoftwareHevcAvcAndCapped1080p() {
        // 1. Hardware 4K -> HARDWARE.
        val hw4k = VideoCodecCapabilities.planExport(
            3840, 2160, emptyList(), VideoResolutionPreset.ORIGINAL, 30f,
            query = FakeQuery(4096, 2160, swHevcEncoder = "c2.android.hevc.encoder"),
        )
        assertEquals(EncodePath.HARDWARE, hw4k.encodePath)
        assertEquals(3840, hw4k.width)
        assertEquals(2160, hw4k.height)
        assertNull(hw4k.fallbackNote)
        assertEquals(
            VideoResolutionPreset.ORIGINAL,
            VideoCodecCapabilities.defaultPresetFor(3840, 2160, 30f, FakeQuery(4096, 2160)),
        )

        // 2. No HW 4K + SW HEVC 4K -> SOFTWARE (prefers HEVC over AVC) & default chip P1080.
        val swHevcQuery = FakeQuery(
            1920, 1080,
            swHevcEncoder = "c2.android.hevc.encoder",
            swAvcEncoder = "c2.android.avc.encoder",
        )
        val swHevc = VideoCodecCapabilities.planExport(
            3840, 2160, emptyList(), VideoResolutionPreset.ORIGINAL, 30f,
            query = swHevcQuery,
        )
        assertEquals(EncodePath.SOFTWARE, swHevc.encodePath)
        assertEquals("video/hevc", swHevc.encoderMime)
        assertEquals("c2.android.hevc.encoder", swHevc.encoderName)
        assertEquals(3840, swHevc.width)
        assertEquals(2160, swHevc.height)
        assertFalse(swHevc.cappedFrom4kTo1080p)
        assertEquals(VideoCodecCapabilities.NOTE_SOFTWARE_4K, swHevc.fallbackNote)
        assertEquals(
            VideoResolutionPreset.P1080,
            VideoCodecCapabilities.defaultPresetFor(3840, 2160, 30f, swHevcQuery),
        )

        // 3. No HW 4K + SW AVC only -> SOFTWARE (video/avc).
        val swAvc = VideoCodecCapabilities.planExport(
            2160, 3840, emptyList(), VideoResolutionPreset.ORIGINAL, 30f,
            query = FakeQuery(1920, 1080, swHevcEncoder = null, swAvcEncoder = "c2.android.avc.encoder"),
        )
        assertEquals(EncodePath.SOFTWARE, swAvc.encodePath)
        assertEquals("video/avc", swAvc.encoderMime)
        assertEquals("c2.android.avc.encoder", swAvc.encoderName)
        assertEquals(2160, swAvc.width)
        assertEquals(3840, swAvc.height)

        // 4. Neither HW nor SW 4K -> CAPPED_1080P.
        val capped = VideoCodecCapabilities.planExport(
            3840, 2160, emptyList(), VideoResolutionPreset.ORIGINAL, 30f,
            query = FakeQuery(1920, 1080, swHevcEncoder = null, swAvcEncoder = null),
        )
        assertEquals(EncodePath.CAPPED_1080P, capped.encodePath)
        assertEquals(1920, capped.width)
        assertEquals(1080, capped.height)
        assertTrue(capped.cappedFrom4kTo1080p)
        assertEquals(VideoCodecCapabilities.FALLBACK_NOTE_4K_TO_1080P, capped.fallbackNote)
    }

    @Test
    fun yuv420Converter_nv12I420AndStridedPlanesMatchBt601StudioRange() {
        // 4x2 test frame: left 2x2 pure red, right 2x2 neutral gray (128,128,128).
        val red = (0xFF shl 24) or (255 shl 16)
        val gray = (0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128
        val argb = intArrayOf(
            red, red, gray, gray,
            red, red, gray, gray,
        )
        val nv12 = ByteBuffer.allocateDirect(4 * 2 * 3 / 2)
        Yuv420Converter.argbToNv12(argb, 4, 2, nv12)
        assertEquals(12, nv12.limit())
        // BT.601 studio range: red -> Y=82, U=90, V=240; mid-gray -> Y=126, U=128, V=128.
        assertEquals(82, nv12.get(0).toInt() and 0xFF)
        assertEquals(126, nv12.get(2).toInt() and 0xFF)
        assertEquals(90, nv12.get(8).toInt() and 0xFF)
        assertEquals(240, nv12.get(9).toInt() and 0xFF)
        assertEquals(128, nv12.get(10).toInt() and 0xFF)
        assertEquals(128, nv12.get(11).toInt() and 0xFF)

        val i420 = ByteBuffer.allocateDirect(4 * 2 * 3 / 2)
        Yuv420Converter.argbToI420(argb, 4, 2, i420)
        assertEquals(12, i420.limit())
        assertEquals(82, i420.get(0).toInt() and 0xFF)
        assertEquals(126, i420.get(2).toInt() and 0xFF)
        // U plane starts at offset 8 (2 bytes), V plane starts at offset 10 (2 bytes).
        assertEquals(90, i420.get(8).toInt() and 0xFF)
        assertEquals(128, i420.get(9).toInt() and 0xFF)
        assertEquals(240, i420.get(10).toInt() and 0xFF)
        assertEquals(128, i420.get(11).toInt() and 0xFF)

        // Strided semi-planar Image.Plane style (yRowStride=6, interleaved UV pixelStride=2).
        val yPlane = ByteBuffer.allocate(12)
        val uvShared = ByteBuffer.allocate(8)
        val vView = uvShared.duplicate().apply { position(1) }.slice()
        Yuv420Converter.argbToYuv420Planes(
            argb = argb, width = 4, height = 2,
            yBuf = yPlane, yRowStride = 6, yPixelStride = 1,
            uBuf = uvShared, uRowStride = 6, uPixelStride = 2,
            vBuf = vView, vRowStride = 6, vPixelStride = 2,
        )
        assertEquals(82, yPlane.get(0).toInt() and 0xFF)
        assertEquals(126, yPlane.get(6 + 2).toInt() and 0xFF)
        assertEquals(90, uvShared.get(0).toInt() and 0xFF)
        assertEquals(240, uvShared.get(1).toInt() and 0xFF)
        assertEquals(128, uvShared.get(2).toInt() and 0xFF)
        assertEquals(128, uvShared.get(3).toInt() and 0xFF)
    }
}
