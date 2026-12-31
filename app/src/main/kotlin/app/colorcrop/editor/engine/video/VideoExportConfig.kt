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
        get() {
            val preset = resolution.height
            if (preset <= 0) return null
            if (sourceHeight <= 0) return preset
            return if (preset < sourceHeight) preset else null
        }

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
