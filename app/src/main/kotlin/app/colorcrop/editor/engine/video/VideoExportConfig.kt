package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.gpu.StackGeometry
import app.colorcrop.editor.engine.model.EditLayer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Output resolution presets for the video export sheet. */
enum class VideoResolutionPreset(val label: String, val height: Int) {
    ORIGINAL("Original", 0),
    P1080("1080p", 1080),
    P720("720p", 720);

    companion object {
        val labels: List<String> get() = entries.map { it.label }

        fun fromLabel(label: String): VideoResolutionPreset =
            entries.firstOrNull { it.label == label } ?: ORIGINAL
    }
}

/**
 * Pure export sizing math shared by the export sheet and JVM tests.
 *
 * All dimensions here are upright/display dimensions (rotation metadata
 * already applied). Output scaling must preserve the aspect ratio: a portrait
 * source stays portrait, a square source stays square, and a landscape source
 * stays landscape for every preset, and presets never upscale.
 */
object VideoExportMath {
    /** Upright (display) size after applying rotation metadata. */
    fun displayWidth(width: Int, height: Int, rotationDegrees: Int): Int =
        if (rotationDegrees == 90 || rotationDegrees == 270) height else width

    fun displayHeight(width: Int, height: Int, rotationDegrees: Int): Int =
        if (rotationDegrees == 90 || rotationDegrees == 270) width else height

    /**
     * Output height for [preset], or null to keep the source size. Presets
     * never upscale a source that is already at or below the preset height.
     */
    fun outputHeight(preset: VideoResolutionPreset, displayHeight: Int): Int? {
        val wanted = preset.height
        if (wanted <= 0) return null
        if (displayHeight <= 0) return wanted
        return if (wanted < displayHeight) wanted else null
    }

    /**
     * Output width/height for [preset] on an upright source frame, preserving
     * aspect ratio. Width is computed as
     * `round(targetHeight * displayWidth / displayHeight)`. Returns (0, 0) when
     * the source dimensions are unknown.
     */
    fun outputSize(
        displayWidth: Int,
        displayHeight: Int,
        preset: VideoResolutionPreset,
    ): Pair<Int, Int> {
        if (displayWidth <= 0 || displayHeight <= 0) return 0 to 0
        val targetHeight = outputHeight(preset, displayHeight)
            ?: return displayWidth to displayHeight
        val targetWidth = Math.round(targetHeight.toDouble() * displayWidth / displayHeight)
            .toInt().coerceAtLeast(1)
        return targetWidth to targetHeight
    }

    /**
     * Rounds [value] down to an even integer for H.264 encoder compatibility
     * (minimum 16 when [value] is at least 16, else minimum 2).
     */
    fun toEvenDim(value: Int): Int {
        if (value <= 2) return 2
        val even = (value / 2) * 2
        return if (value >= 16) max(16, even) else max(2, even)
    }

    /**
     * Detects a sensible clip FPS: prefers positive finite [formatFps], then
     * sample-count / duration, then [fallbackFps], clamped to `15f..120f`.
     */
    fun detectFps(
        formatFps: Float?,
        sampleCount: Long = 0L,
        durationUs: Long = 0L,
        fallbackFps: Float = 30f,
    ): Float {
        val raw = when {
            formatFps != null && formatFps.isFinite() && formatFps > 0f -> formatFps
            sampleCount > 0L && durationUs > 0L -> (sampleCount.toDouble() / (durationUs.toDouble() / 1_000_000.0)).toFloat()
            fallbackFps.isFinite() && fallbackFps > 0f -> fallbackFps
            else -> 30f
        }
        if (!raw.isFinite() || raw <= 0f) return 30f
        return raw.coerceIn(15f, 120f)
    }

    /**
     * Computes final even H.264 export dimensions for an upright source frame
     * after applying any enabled `crop` / `rotate90` / `expand` layers and the
     * selected [preset] (never upscaling).
     */
    fun exportOutputSize(
        srcDisplayWidth: Int,
        srcDisplayHeight: Int,
        layers: List<EditLayer>,
        preset: VideoResolutionPreset,
    ): Pair<Int, Int> {
        if (srcDisplayWidth <= 0 || srcDisplayHeight <= 0) return 0 to 0
        val stackOut = StackGeometry.computeOutputDimensions(
            srcDisplayWidth,
            srcDisplayHeight,
            layers.filter { it.enabled },
        )
        val scaled = outputSize(stackOut.width, stackOut.height, preset)
        return toEvenDim(scaled.first) to toEvenDim(scaled.second)
    }

    /**
     * Computes decode target dimensions scaled by the same ratio as the preset
     * output size so 4K -> 1080p/720p exports avoid decoding full 4K pixels
     * while preserving exact crop/aspect detail.
     */
    fun decodeTargetSize(
        srcDisplayWidth: Int,
        srcDisplayHeight: Int,
        layers: List<EditLayer>,
        preset: VideoResolutionPreset,
    ): Pair<Int, Int> {
        if (srcDisplayWidth <= 0 || srcDisplayHeight <= 0) return 0 to 0
        val (outW, outH) = exportOutputSize(srcDisplayWidth, srcDisplayHeight, layers, preset)
        return decodeTargetSizeForOutput(srcDisplayWidth, srcDisplayHeight, layers, outW, outH)
    }

    /**
     * Computes decode target dimensions scaled to match an explicit resolved
     * `(outW, outH)` (e.g. after 4K -> 1080p hardware capability fallback) so
     * the offscreen FBO never allocates full 4K pixels when exporting 1080p.
     */
    fun decodeTargetSizeForOutput(
        srcDisplayWidth: Int,
        srcDisplayHeight: Int,
        layers: List<EditLayer>,
        outW: Int,
        outH: Int,
    ): Pair<Int, Int> {
        if (srcDisplayWidth <= 0 || srcDisplayHeight <= 0 || outW <= 0 || outH <= 0) return 0 to 0
        val stackOut = StackGeometry.computeOutputDimensions(
            srcDisplayWidth,
            srcDisplayHeight,
            layers.filter { it.enabled },
        )
        val scaleX = outW.toDouble() / stackOut.width.coerceAtLeast(1)
        val scaleY = outH.toDouble() / stackOut.height.coerceAtLeast(1)
        val decW = toEvenDim((srcDisplayWidth * scaleX).roundToInt())
        val decH = toEvenDim((srcDisplayHeight * scaleY).roundToInt())
        return decW to decH
    }

    /**
     * H.264 VBR bitrate target: ~6 Mbps at 720p, ~12 Mbps at 1080p, scaled up
     * to 25 Mbps for Original/higher resolutions (minimum 2 Mbps).
     */
    fun bitrateBps(width: Int, height: Int, fps: Float = 30f): Int {
        val pixels = width.toLong().coerceAtLeast(1L) * height.toLong().coerceAtLeast(1L)
        val fpsScale = (fps.coerceIn(15f, 120f) / 30f).coerceIn(0.8f, 1.5f)
        val p720 = 1280L * 720L
        val p1080 = 1920L * 1080L
        val base = when {
            pixels <= p720 -> (6_000_000.0 * (pixels.toDouble() / p720)).roundToInt()
            pixels <= p1080 -> {
                val t = (pixels - p720).toDouble() / (p1080 - p720).toDouble()
                (6_000_000.0 + t * 6_000_000.0).roundToInt()
            }
            else -> {
                val ratio = pixels.toDouble() / p1080.toDouble()
                (12_000_000.0 * ratio).roundToInt()
            }
        }
        return (base * fpsScale).roundToInt().coerceIn(2_000_000, 25_000_000)
    }

    /** True when two orientation-sensitive dimensions match within 1 px or swapped state. */
    fun decoderBakedRotation(
        srcRotationDegrees: Int,
        srcDisplayWidth: Int,
        srcDisplayHeight: Int,
        decoderOutWidth: Int,
        decoderOutHeight: Int,
    ): Boolean {
        val rot = ((srcRotationDegrees % 360) + 360) % 360
        if (rot != 90 && rot != 270) return false
        if (srcDisplayWidth == srcDisplayHeight) return false
        val expectPortrait = srcDisplayHeight > srcDisplayWidth
        val gotPortrait = decoderOutHeight > decoderOutWidth
        return expectPortrait == gotPortrait && abs(decoderOutWidth - decoderOutHeight) > 0
    }
}

/**
 * Pure export configuration for one MP4 export. Kept free of Android types so
 * JVM tests can cover trim clamping, output height selection, file naming and
 * the share caption.
 */
data class VideoExportConfig(
    val inputUri: String,
    val displayName: String = "video.mp4",
    val resolution: VideoResolutionPreset = VideoResolutionPreset.ORIGINAL,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val durationMs: Long = 0L,
    /** Upright display height of the source (rotation already applied). */
    val sourceHeight: Int = 0,
    /** Upright display width of the source (optional, used by preview/export sizing). */
    val sourceWidth: Int = 0,
    /** Source rotation metadata in degrees (0, 90, 180, 270). */
    val rotationDegrees: Int = 0,
    /** Detected clip frame rate (0 means auto-detect from container/samples). */
    val fps: Float = 0f,
    /** Full edit stack (all 33 AGSL tools supported). */
    val layers: List<EditLayer> = emptyList(),
    /** Keyframe tracks evaluated per frame against source presentationTimeUs. */
    val keyframes: List<KeyframeTrack> = emptyList(),
    /** Keyframed per-layer mask snapshots evaluated per frame against source presentationTimeUs. */
    val maskKeyframes: Map<String, List<MaskStrokeKeyframe>> = emptyMap(),
    /** Optional attached/extracted music track trimmed & mixed on export. */
    val audioTrack: VideoAudioTrack? = null,
) {
    /** Trim start clamped into the clip range. */
    val effectiveTrimStartMs: Long
        get() {
            val raw = trimStartMs.coerceAtLeast(0L)
            return if (durationMs > 0L) raw.coerceAtMost(durationMs) else raw
        }

    /** Trim end clamped to the clip end; 0 or past duration means "end". */
    val effectiveTrimEndMs: Long
        get() {
            val start = effectiveTrimStartMs
            val rawEnd = when {
                trimEndMs > 0L -> trimEndMs
                durationMs > 0L -> durationMs
                else -> start
            }
            val bounded = if (durationMs > 0L) rawEnd.coerceAtMost(durationMs) else rawEnd
            return bounded.coerceAtLeast(start)
        }

    /** True when a real trim range (not the full clip) should be applied. */
    val hasTrim: Boolean
        get() {
            val start = effectiveTrimStartMs
            val end = effectiveTrimEndMs
            if (end <= start) return false
            return start > 0L || (durationMs > 0L && end < durationMs)
        }

    /**
     * Output height for the resolution preset, or null to keep the source
     * resolution. Presets never upscale a smaller source clip.
     */
    val effectiveOutputHeight: Int?
        get() = VideoExportMath.outputHeight(resolution, sourceHeight)

    /** Base display name with extension/unsafe characters stripped. */
    val baseName: String
        get() {
            val noExt = displayName.substringBeforeLast('.', displayName).trim()
            val cleaned = noExt.map { ch ->
                if (ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == ' ') ch else '_'
            }.joinToString("").trim().trim('_')
            return cleaned.ifEmpty { "video" }
        }

    /** Output MediaStore display name; deterministic and MP4. */
    val outputFileName: String
        get() = "${baseName}_colorCrop.mp4"

    /** Share caption that accompanies a shared export. */
    fun shareCaption(name: String = outputFileName): String = "Edited with colorCrop ($name)"

    companion object {
        const val RELATIVE_PATH = "Movies/colorCrop"
        const val MIME_TYPE = "video/mp4"
        const val SHARE_INTENT_TYPE = "video/mp4"
    }
}
