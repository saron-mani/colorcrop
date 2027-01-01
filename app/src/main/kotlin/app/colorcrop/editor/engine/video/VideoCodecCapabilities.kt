package app.colorcrop.editor.engine.video

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import app.colorcrop.editor.engine.gpu.StackGeometry
import app.colorcrop.editor.engine.model.EditLayer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Encoder path chosen for a video export resolution. */
enum class EncodePath {
    /** Hardware-accelerated encoder supports the requested size and rate. */
    HARDWARE,

    /** Software encoder supports the requested 4K size offline (slower). */
    SOFTWARE,

    /** Neither hardware nor software encoder supports 4K; capped to 1080p (or 720p). */
    CAPPED_1080P,
}

/**
 * Full export resolution plan after applying rotation, crop/expand layers,
 * the chosen [VideoResolutionPreset], and device encoder capabilities.
 */
data class ExportResolutionPlan(
    val width: Int,
    val height: Int,
    val encodePath: EncodePath = EncodePath.HARDWARE,
    val encoderMime: String = MediaFormat.MIMETYPE_VIDEO_AVC,
    val encoderName: String? = null,
    val fallbackNote: String? = null,
) {
    val cappedFrom4kTo1080p: Boolean
        get() = encodePath == EncodePath.CAPPED_1080P
}

/** Compatibility alias for earlier callers expecting [ResolvedExportSize]. */
typealias ResolvedExportSize = ExportResolutionPlan

/** Injectable media-codec capability query so fallback logic is JVM-testable. */
interface CodecSupportQuery {
    /** True when the device has a hardware-accelerated encoder for [mime] at `(width, height, fps)`. */
    fun supportsHardwareEncoder(mime: String, width: Int, height: Int, fps: Float): Boolean

    /** Optional preferred hardware encoder name for [mime] supporting `(width, height, fps)`. */
    fun findEncoderName(mime: String, width: Int, height: Int, fps: Float): String? = null

    /** Optional software encoder name for [mime] supporting `(width, height)` offline (`isSizeSupported`). */
    fun findSoftwareEncoderName(mime: String, width: Int, height: Int): String? = null

    /** Optional hardware decoder name for [mime] supporting `(width, height, fps)`. */
    fun findHardwareDecoderName(mime: String, width: Int, height: Int, fps: Float): String? = null

    /** Optional software decoder name for [mime] (e.g. `c2.android.*` fallback for 4K on 1080p devices). */
    fun findSoftwareDecoderName(mime: String, width: Int, height: Int, fps: Float): String? = null
}

/**
 * Device-aware video codec capability probing, optional software 4K offline
 * encoding, and 4K -> 1080p export fallback.
 */
object VideoCodecCapabilities {
    const val FALLBACK_NOTE_4K_TO_1080P = "1080p (4K export not supported on this device)"
    const val FALLBACK_NOTE_720P = "720p (higher export resolution not supported on this device)"
    const val NOTE_SOFTWARE_4K = "Original 4K (software encode · slower)"

    private const val FULL_HD_LONG_EDGE = 1920
    private const val FULL_HD_SHORT_EDGE = 1080
    private const val HD_LONG_EDGE = 1280
    private const val HD_SHORT_EDGE = 720

    private val defaultQuery: CodecSupportQuery by lazy { AndroidCodecSupportQuery() }

    /** True when `(width, height)` exceeds standard 1080p bounds (`1920x1080` / `1080x1920`). */
    fun exceeds1080p(width: Int, height: Int): Boolean =
        max(width, height) > FULL_HD_LONG_EDGE || min(width, height) > FULL_HD_SHORT_EDGE

    /**
     * Scales `(width, height)` down to fit inside `(maxLongEdge, maxShortEdge)`
     * preserving orientation and aspect ratio, rounding down to even numbers.
     * Never upscales.
     */
    fun fitEvenWithin(width: Int, height: Int, maxLongEdge: Int, maxShortEdge: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        val srcLong = max(width, height)
        val srcShort = min(width, height)
        val scale = min(
            1.0,
            min(
                maxLongEdge.toDouble() / srcLong.toDouble(),
                maxShortEdge.toDouble() / srcShort.toDouble(),
            ),
        )
        val scaledW = VideoExportMath.toEvenDim((width * scale).roundToInt())
        val scaledH = VideoExportMath.toEvenDim((height * scale).roundToInt())
        return scaledW to scaledH
    }

    /**
     * Builds the full [ExportResolutionPlan]:
     * 1. Prefers a hardware encoder (`video/avc`, or `video/hevc` if HW AVC rejects 4K).
     * 2. If requested size exceeds 1080p and no hardware encoder supports it, probes
     *    software encoders (`video/hevc` / `c2.android.hevc.encoder` first, then
     *    `video/avc` / `c2.android.avc.encoder`) using offline `isSizeSupported`.
     * 3. Only if neither hardware nor software encoders support 4K does it fall back
     *    to `CAPPED_1080P` (preserving upright aspect, crop, and even dimensions).
     */
    fun planExport(
        srcDisplayWidth: Int,
        srcDisplayHeight: Int,
        layers: List<EditLayer>,
        preset: VideoResolutionPreset,
        fps: Float = 30f,
        mime: String = MediaFormat.MIMETYPE_VIDEO_AVC,
        query: CodecSupportQuery = defaultQuery,
    ): ExportResolutionPlan {
        if (srcDisplayWidth <= 0 || srcDisplayHeight <= 0) {
            return ExportResolutionPlan(0, 0, EncodePath.HARDWARE, mime)
        }
        val safeFps = VideoExportMath.detectFps(formatFps = fps)
        val enabledLayers = layers.filter { it.enabled }
        val (rawW, rawH) = VideoExportMath.exportOutputSize(
            srcDisplayWidth = srcDisplayWidth,
            srcDisplayHeight = srcDisplayHeight,
            layers = enabledLayers,
            preset = preset,
        )
        if (rawW <= 0 || rawH <= 0) {
            return ExportResolutionPlan(0, 0, EncodePath.HARDWARE, mime)
        }

        val isAbove1080p = exceeds1080p(rawW, rawH)

        // 1. Hardware encoder for the requested size (AVC first, then HEVC for 4K).
        if (query.supportsHardwareEncoder(mime, rawW, rawH, safeFps)) {
            return ExportResolutionPlan(
                width = rawW,
                height = rawH,
                encodePath = EncodePath.HARDWARE,
                encoderMime = mime,
                encoderName = query.findEncoderName(mime, rawW, rawH, safeFps),
                fallbackNote = null,
            )
        }
        if (isAbove1080p && mime != MediaFormat.MIMETYPE_VIDEO_HEVC &&
            query.supportsHardwareEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC, rawW, rawH, safeFps)
        ) {
            return ExportResolutionPlan(
                width = rawW,
                height = rawH,
                encodePath = EncodePath.HARDWARE,
                encoderMime = MediaFormat.MIMETYPE_VIDEO_HEVC,
                encoderName = query.findEncoderName(MediaFormat.MIMETYPE_VIDEO_HEVC, rawW, rawH, safeFps),
                fallbackNote = null,
            )
        }

        // 2. Optional offline software 4K encoder (HEVC preferred, then AVC).
        if (isAbove1080p) {
            val swHevc = query.findSoftwareEncoderName(MediaFormat.MIMETYPE_VIDEO_HEVC, rawW, rawH)
            if (swHevc != null) {
                return ExportResolutionPlan(
                    width = rawW,
                    height = rawH,
                    encodePath = EncodePath.SOFTWARE,
                    encoderMime = MediaFormat.MIMETYPE_VIDEO_HEVC,
                    encoderName = swHevc,
                    fallbackNote = NOTE_SOFTWARE_4K,
                )
            }
            val swAvc = query.findSoftwareEncoderName(MediaFormat.MIMETYPE_VIDEO_AVC, rawW, rawH)
            if (swAvc != null) {
                return ExportResolutionPlan(
                    width = rawW,
                    height = rawH,
                    encodePath = EncodePath.SOFTWARE,
                    encoderMime = MediaFormat.MIMETYPE_VIDEO_AVC,
                    encoderName = swAvc,
                    fallbackNote = NOTE_SOFTWARE_4K,
                )
            }
        }

        val stackOut = StackGeometry.computeOutputDimensions(srcDisplayWidth, srcDisplayHeight, enabledLayers)

        // 3. Cap cleanly to 1080p preserving portrait/landscape orientation.
        if (isAbove1080p) {
            val (capW, capH) = fitEvenWithin(stackOut.width, stackOut.height, FULL_HD_LONG_EDGE, FULL_HD_SHORT_EDGE)
            if (capW > 0 && capH > 0 && query.supportsHardwareEncoder(mime, capW, capH, safeFps)) {
                return ExportResolutionPlan(
                    width = capW,
                    height = capH,
                    encodePath = EncodePath.CAPPED_1080P,
                    encoderMime = mime,
                    encoderName = query.findEncoderName(mime, capW, capH, safeFps),
                    fallbackNote = FALLBACK_NOTE_4K_TO_1080P,
                )
            }
            val (p1080W, p1080H) = VideoExportMath.exportOutputSize(
                srcDisplayWidth,
                srcDisplayHeight,
                enabledLayers,
                VideoResolutionPreset.P1080,
            )
            if (p1080W > 0 && p1080H > 0 && query.supportsHardwareEncoder(mime, p1080W, p1080H, safeFps)) {
                return ExportResolutionPlan(
                    width = p1080W,
                    height = p1080H,
                    encodePath = EncodePath.CAPPED_1080P,
                    encoderMime = mime,
                    encoderName = query.findEncoderName(mime, p1080W, p1080H, safeFps),
                    fallbackNote = FALLBACK_NOTE_4K_TO_1080P,
                )
            }
        }

        // 4. Try 720p cap if even 1080p failed encoder capability check.
        val (cap720W, cap720H) = fitEvenWithin(stackOut.width, stackOut.height, HD_LONG_EDGE, HD_SHORT_EDGE)
        if (cap720W > 0 && cap720H > 0 && (cap720W < rawW || cap720H < rawH) &&
            query.supportsHardwareEncoder(mime, cap720W, cap720H, safeFps)
        ) {
            return ExportResolutionPlan(
                width = cap720W,
                height = cap720H,
                encodePath = if (isAbove1080p) EncodePath.CAPPED_1080P else EncodePath.HARDWARE,
                encoderMime = mime,
                encoderName = query.findEncoderName(mime, cap720W, cap720H, safeFps),
                fallbackNote = if (isAbove1080p) FALLBACK_NOTE_4K_TO_1080P else FALLBACK_NOTE_720P,
            )
        }

        // Conservative fallback when codec query reports no match.
        if (isAbove1080p) {
            val (capW, capH) = fitEvenWithin(stackOut.width, stackOut.height, FULL_HD_LONG_EDGE, FULL_HD_SHORT_EDGE)
            return ExportResolutionPlan(
                width = capW,
                height = capH,
                encodePath = EncodePath.CAPPED_1080P,
                encoderMime = mime,
                encoderName = null,
                fallbackNote = FALLBACK_NOTE_4K_TO_1080P,
            )
        }
        return ExportResolutionPlan(
            width = rawW,
            height = rawH,
            encodePath = EncodePath.HARDWARE,
            encoderMime = mime,
            encoderName = null,
            fallbackNote = null,
        )
    }

    /** Backwards-compatible entry point returning [ExportResolutionPlan]. */
    fun resolveExportSize(
        srcDisplayWidth: Int,
        srcDisplayHeight: Int,
        layers: List<EditLayer>,
        preset: VideoResolutionPreset,
        fps: Float = 30f,
        mime: String = MediaFormat.MIMETYPE_VIDEO_AVC,
        query: CodecSupportQuery = defaultQuery,
    ): ExportResolutionPlan = planExport(srcDisplayWidth, srcDisplayHeight, layers, preset, fps, mime, query)

    /**
     * Recommends the default resolution chip when loading a video clip:
     * picks `1080p` (fast hardware) when 4K would require slow software encode,
     * otherwise `Original`.
     */
    fun defaultPresetFor(
        srcDisplayWidth: Int,
        srcDisplayHeight: Int,
        fps: Float = 30f,
        query: CodecSupportQuery = defaultQuery,
    ): VideoResolutionPreset {
        if (!exceeds1080p(srcDisplayWidth, srcDisplayHeight)) return VideoResolutionPreset.ORIGINAL
        val originalPlan = planExport(
            srcDisplayWidth = srcDisplayWidth,
            srcDisplayHeight = srcDisplayHeight,
            layers = emptyList(),
            preset = VideoResolutionPreset.ORIGINAL,
            fps = fps,
            query = query,
        )
        return if (originalPlan.encodePath == EncodePath.SOFTWARE) {
            VideoResolutionPreset.P1080
        } else {
            VideoResolutionPreset.ORIGINAL
        }
    }

    /** Ordered `(hardware, software)` decoder candidates for [mime]. */
    fun decoderCandidates(
        mime: String,
        encodedWidth: Int,
        encodedHeight: Int,
        fps: Float,
        query: CodecSupportQuery = defaultQuery,
    ): List<DecoderChoice> {
        val out = ArrayList<DecoderChoice>(2)
        query.findHardwareDecoderName(mime, encodedWidth, encodedHeight, fps)?.let {
            out += DecoderChoice(name = it, isSoftware = false)
        }
        query.findSoftwareDecoderName(mime, encodedWidth, encodedHeight, fps)?.let { swName ->
            if (out.none { it.name == swName }) {
                out += DecoderChoice(name = swName, isSoftware = true)
            }
        }
        return out
    }

    /** Preferred hardware encoder name for [mime], or null to fall back to `createEncoderByType`. */
    fun preferredEncoderName(
        mime: String,
        width: Int,
        height: Int,
        fps: Float,
        query: CodecSupportQuery = defaultQuery,
    ): String? = query.findEncoderName(mime, width, height, fps)

    data class DecoderChoice(val name: String, val isSoftware: Boolean)

    /** Android 13+ (`REGULAR_CODECS`) implementation querying [MediaCodecList]. */
    private class AndroidCodecSupportQuery : CodecSupportQuery {
        private val infos: Array<MediaCodecInfo> by lazy {
            runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }
                .getOrDefault(emptyArray())
        }

        override fun supportsHardwareEncoder(mime: String, width: Int, height: Int, fps: Float): Boolean =
            findEncoderName(mime, width, height, fps) != null

        override fun findEncoderName(mime: String, width: Int, height: Int, fps: Float): String? {
            if (width <= 0 || height <= 0) return null
            for (info in infos) {
                if (!info.isEncoder || info.isAlias || !info.isHardwareAccelerated) continue
                if (!supportsMime(info, mime)) continue
                val caps = runCatching { info.getCapabilitiesForType(mime).videoCapabilities }.getOrNull() ?: continue
                if (supportsSizeAndRate(caps, width, height, fps)) return info.name
            }
            return null
        }

        override fun findSoftwareEncoderName(mime: String, width: Int, height: Int): String? {
            if (width <= 0 || height <= 0) return null
            for (info in infos) {
                if (!info.isEncoder || info.isAlias) continue
                val isSw = info.isSoftwareOnly || info.name.startsWith("c2.android.", ignoreCase = true)
                if (!isSw || !supportsMime(info, mime)) continue
                val caps = runCatching { info.getCapabilitiesForType(mime).videoCapabilities }.getOrNull() ?: continue
                // Offline software export only needs size support, not real-time 30 fps rate.
                if (runCatching { caps.isSizeSupported(width, height) }.getOrDefault(false)) {
                    return info.name
                }
            }
            return null
        }

        override fun findHardwareDecoderName(mime: String, width: Int, height: Int, fps: Float): String? {
            if (width <= 0 || height <= 0) return null
            for (info in infos) {
                if (info.isEncoder || info.isAlias || !info.isHardwareAccelerated) continue
                if (!supportsMime(info, mime)) continue
                val caps = runCatching { info.getCapabilitiesForType(mime).videoCapabilities }.getOrNull() ?: continue
                if (supportsSizeAndRate(caps, width, height, fps)) return info.name
            }
            return null
        }

        override fun findSoftwareDecoderName(mime: String, width: Int, height: Int, fps: Float): String? {
            var anyMatchingMime: String? = null
            for (info in infos) {
                if (info.isEncoder || info.isAlias) continue
                val isSw = info.isSoftwareOnly || info.name.startsWith("c2.android.", ignoreCase = true)
                if (!isSw || !supportsMime(info, mime)) continue
                if (anyMatchingMime == null) anyMatchingMime = info.name
                val caps = runCatching { info.getCapabilitiesForType(mime).videoCapabilities }.getOrNull()
                if (caps != null && supportsSizeAndRate(caps, width, height, fps)) {
                    return info.name
                }
            }
            return anyMatchingMime
        }

        private fun supportsMime(info: MediaCodecInfo, mime: String): Boolean =
            info.supportedTypes.any { it.equals(mime, ignoreCase = true) }

        private fun supportsSizeAndRate(
            caps: MediaCodecInfo.VideoCapabilities,
            width: Int,
            height: Int,
            fps: Float,
        ): Boolean {
            if (width <= 0 || height <= 0) return false
            val rate = fps.toDouble().coerceIn(15.0, 120.0)
            return runCatching { caps.areSizeAndRateSupported(width, height, rate) }.getOrDefault(false) ||
                runCatching { caps.isSizeSupported(width, height) }.getOrDefault(false)
        }
    }
}
