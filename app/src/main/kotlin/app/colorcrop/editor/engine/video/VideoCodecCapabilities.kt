package app.colorcrop.editor.engine.video

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import app.colorcrop.editor.engine.gpu.StackGeometry
import app.colorcrop.editor.engine.model.EditLayer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Final resolved video export size after applying rotation, crop/expand layers,
 * the chosen [VideoResolutionPreset], and device H.264 encoder capabilities.
 */
data class ResolvedExportSize(
    val width: Int,
    val height: Int,
    val cappedFrom4kTo1080p: Boolean = false,
    val fallbackNote: String? = null,
)

/** Injectable media-codec capability query so fallback logic is JVM-testable. */
interface CodecSupportQuery {
    /** True when the device has a hardware-accelerated encoder for [mime] at `(width, height, fps)`. */
    fun supportsHardwareEncoder(mime: String, width: Int, height: Int, fps: Float): Boolean

    /** Optional preferred encoder name for [mime] supporting `(width, height, fps)`. */
    fun findEncoderName(mime: String, width: Int, height: Int, fps: Float): String? = null

    /** Optional hardware decoder name for [mime] supporting `(width, height, fps)`. */
    fun findHardwareDecoderName(mime: String, width: Int, height: Int, fps: Float): String? = null

    /** Optional software decoder name for [mime] (e.g. `c2.android.*` fallback for 4K on 1080p devices). */
    fun findSoftwareDecoderName(mime: String, width: Int, height: Int, fps: Float): String? = null
}

/**
 * Device-aware video codec capability probing and 4K -> 1080p export fallback.
 *
 * Pure decision methods accept a [CodecSupportQuery] so JVM tests can verify
 * both 4K-capable and 1080p-only devices deterministically.
 */
object VideoCodecCapabilities {
    const val FALLBACK_NOTE_4K_TO_1080P = "1080p (4K export not supported on this device)"
    const val FALLBACK_NOTE_720P = "720p (higher export resolution not supported on this device)"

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
     * Resolves the safe, even H.264 export dimensions for [srcDisplayWidth]×[srcDisplayHeight].
     *
     * Rules:
     * - Applies enabled `crop` / `rotate90` / `expand` layers and [preset] without upscaling.
     * - If the resulting size exceeds 1080p (e.g. `Original` on 4K footage) and the device
     *   supports hardware 4K H.264 encoding -> keeps 4K.
     * - Otherwise caps cleanly to 1080p preserving exact upright aspect + crop + even dims,
     *   setting [ResolvedExportSize.fallbackNote] to [FALLBACK_NOTE_4K_TO_1080P].
     * - If a portrait 1080p output like `1080x1920` is rejected by an older encoder, retries
     *   the `height = 1080` preset (`608x1080`), then 720p (`<= 1280x720`).
     */
    fun resolveExportSize(
        srcDisplayWidth: Int,
        srcDisplayHeight: Int,
        layers: List<EditLayer>,
        preset: VideoResolutionPreset,
        fps: Float = 30f,
        mime: String = MediaFormat.MIMETYPE_VIDEO_AVC,
        query: CodecSupportQuery = defaultQuery,
    ): ResolvedExportSize {
        if (srcDisplayWidth <= 0 || srcDisplayHeight <= 0) {
            return ResolvedExportSize(0, 0)
        }
        val safeFps = VideoExportMath.detectFps(formatFps = fps)
        val enabledLayers = layers.filter { it.enabled }
        val (rawW, rawH) = VideoExportMath.exportOutputSize(
            srcDisplayWidth = srcDisplayWidth,
            srcDisplayHeight = srcDisplayHeight,
            layers = enabledLayers,
            preset = preset,
        )
        if (rawW <= 0 || rawH <= 0) return ResolvedExportSize(0, 0)

        val isAbove1080p = exceeds1080p(rawW, rawH)
        if (query.supportsHardwareEncoder(mime, rawW, rawH, safeFps)) {
            return ResolvedExportSize(rawW, rawH, cappedFrom4kTo1080p = false, fallbackNote = null)
        }

        val stackOut = StackGeometry.computeOutputDimensions(srcDisplayWidth, srcDisplayHeight, enabledLayers)

        // Step 1: cap cleanly to 1080p preserving portrait/landscape orientation (e.g. 2160x3840 -> 1080x1920).
        if (isAbove1080p) {
            val (capW, capH) = fitEvenWithin(stackOut.width, stackOut.height, FULL_HD_LONG_EDGE, FULL_HD_SHORT_EDGE)
            if (capW > 0 && capH > 0 && query.supportsHardwareEncoder(mime, capW, capH, safeFps)) {
                return ResolvedExportSize(
                    width = capW,
                    height = capH,
                    cappedFrom4kTo1080p = true,
                    fallbackNote = FALLBACK_NOTE_4K_TO_1080P,
                )
            }
            // Step 2: if a device rejects 1080x1920 portrait, try height=1080 (608x1080).
            val (p1080W, p1080H) = VideoExportMath.exportOutputSize(
                srcDisplayWidth,
                srcDisplayHeight,
                enabledLayers,
                VideoResolutionPreset.P1080,
            )
            if (p1080W > 0 && p1080H > 0 && query.supportsHardwareEncoder(mime, p1080W, p1080H, safeFps)) {
                return ResolvedExportSize(
                    width = p1080W,
                    height = p1080H,
                    cappedFrom4kTo1080p = true,
                    fallbackNote = FALLBACK_NOTE_4K_TO_1080P,
                )
            }
        }

        // Step 3: try 720p cap if even 1080p failed encoder capability check.
        val (cap720W, cap720H) = fitEvenWithin(stackOut.width, stackOut.height, HD_LONG_EDGE, HD_SHORT_EDGE)
        if (cap720W > 0 && cap720H > 0 && (cap720W < rawW || cap720H < rawH) &&
            query.supportsHardwareEncoder(mime, cap720W, cap720H, safeFps)
        ) {
            return ResolvedExportSize(
                width = cap720W,
                height = cap720H,
                cappedFrom4kTo1080p = isAbove1080p,
                fallbackNote = if (isAbove1080p) FALLBACK_NOTE_4K_TO_1080P else FALLBACK_NOTE_720P,
            )
        }

        // Conservative fallback when the codec query reports no match (e.g. emulator/unknown ROM):
        // cap 4K -> 1080p rather than attempting an unsupported 4K encode.
        if (isAbove1080p) {
            val (capW, capH) = fitEvenWithin(stackOut.width, stackOut.height, FULL_HD_LONG_EDGE, FULL_HD_SHORT_EDGE)
            return ResolvedExportSize(
                width = capW,
                height = capH,
                cappedFrom4kTo1080p = true,
                fallbackNote = FALLBACK_NOTE_4K_TO_1080P,
            )
        }
        return ResolvedExportSize(rawW, rawH)
    }

    /** Convenience lookup returning the ordered `(hardware, software)` decoder candidates. */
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
