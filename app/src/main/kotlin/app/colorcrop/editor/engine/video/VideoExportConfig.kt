package app.colorcrop.editor.engine.video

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
     * aspect ratio. Matches Media3 `Presentation.createForHeight`: the width is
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
