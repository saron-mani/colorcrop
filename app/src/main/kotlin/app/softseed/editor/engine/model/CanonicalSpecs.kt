package app.softseed.editor.engine.model

/**
 * Canonical style / filter / preset counts and option vocabularies from
 * `softseed/shared/shaders`, `web/src/ui/CurvesEditor.tsx` and
 * `MIGRATION_SPEC.md §4/§6`. These are the single Kotlin source for the UI and
 * the AGSL uniform mapping; never use the under-counted values from the old
 * `softseed/android` reference app.
 *
 * A unit test asserts these match `assets/tools.json` default params.
 */
object CanonicalSpecs {
    const val HISTORY_LIMIT = 50
    const val SELECTIVE_MAX_POINTS = 8
    const val COLOR_BAND_COUNT = 8

    /** Number of styles for tools using integer `style` (0..count-1). */
    val STYLE_COUNTS: Map<String, Int> = mapOf(
        "grainyFilm" to 8,   // 0 Classic, 1 Cool Fuji, 2 Matte, 3 Slide, 4 Tungsten, 5 Golden Pastel, 6 Teal/Amber, 7 Mono
        "vintage" to 12,
        "hdrScape" to 4,     // 0 Nature, 1 People, 2 Fine, 3 Strong
        "frames" to 6,       // 0 Clean, 1 DoubleLine, 2 Rounded, 3 Polaroid, 4 Film, 5 Rough
        "retrolux" to 8,
        "drama" to 6,
        "noir" to 6,
        "grunge" to 6,
    )

    val GRAINY_FILM_STYLE_NAMES = listOf(
        "Classic", "Cool Fuji", "Matte", "Slide", "Tungsten", "Golden Pastel", "Teal/Amber", "Mono",
    )
    val HDR_SCAPE_STYLE_NAMES = listOf("Nature", "People", "Fine", "Strong")
    val FRAMES_STYLE_NAMES = listOf("Clean", "DoubleLine", "Rounded", "Polaroid", "Film", "Rough")
    val VINTAGE_STYLE_COUNT = 12
    val RETROLUX_STYLE_COUNT = 8
    val DRAMA_STYLE_COUNT = 6
    val NOIR_STYLE_COUNT = 6
    val GRUNGE_STYLE_COUNT = 6

    val BLACK_AND_WHITE_FILTERS = listOf("neutral", "red", "orange", "yellow", "green", "blue")

    /** Luma weights per B&W filter (R, G, B), canonical from blackAndWhite.frag.glsl. */
    val BLACK_AND_WHITE_WEIGHTS: Map<String, Triple<Double, Double, Double>> = mapOf(
        "neutral" to Triple(0.299, 0.587, 0.114),
        "red" to Triple(0.68, 0.26, 0.06),
        "orange" to Triple(0.54, 0.40, 0.06),
        "yellow" to Triple(0.42, 0.52, 0.06),
        "green" to Triple(0.16, 0.72, 0.12),
        "blue" to Triple(0.12, 0.28, 0.60),
    )

    val CURVE_PRESET_COUNT = 7
    val PORTRAIT_PRESET_NAMES = listOf("Natural", "Smooth", "Glow", "Studio")
    val PORTRAIT_PRESET_COUNT = 4

    val LENS_BLUR_MODES = listOf("radial", "linear")

    /** Color tool: 8 hue bands, centres in degrees / 360 and widths in degrees / 360. */
    val COLOR_BAND_CENTERS = listOf(0, 30, 60, 120, 180, 240, 280, 320).map { it / 360.0 }
    val COLOR_BAND_WIDTHS = listOf(36, 32, 42, 52, 52, 48, 42, 42).map { it / 360.0 }

    val PERSPECTIVE_MODES = listOf("tilt", "rotate", "scale", "free")

    /** Perspective fill-mode integer mapping (verified in NativePipeline fillMap). */
    val PERSPECTIVE_FILL_MODES: Map<String, Int> = mapOf(
        "black" to 0,
        "white" to 1,
        "mirror" to 2,
        "smart" to 3,
    )

    /** Expand fill-mode integer mapping (differs from perspective on purpose). */
    val EXPAND_FILL_MODES: Map<String, Int> = mapOf(
        "smart" to 0,
        "mirror" to 1,
        "solid" to 2,
    )

    val BRUSH_MODES = listOf("dodgeBurn", "exposure", "temperature", "saturation")
    val DOUBLE_EXPOSURE_BLEND_MODES = listOf("normal", "lighten", "darken", "add", "subtract", "overlay", "screen")
    val TEXT_FONTS = listOf("Inter", "Playfair Display", "Space Mono", "Caveat", "Bebas Neue")
    val TEXT_FONT_COUNT = TEXT_FONTS.size
    val TEXT_STYLE_COUNT = 5
    val CROP_ASPECTS = listOf("free", "1:1", "4:3", "3:2", "16:9", "4:5")

    val QUICK_STRIP_TOOLS = listOf(
        "tuneImage", "grainyFilm", "selective", "crop", "healing",
        "details", "curves", "whiteBalance", "portrait", "lensBlur",
    )

    /** Photo-specific raster/landmark fields stripped when copying a stack. */
    val DROPPED_STACK_FIELDS: Set<String> = setOf(
        "secondImageDataUrl",
        "faceMaskDataUrl",
        "facePose",
        "patchDataUrl",
        "smartFillDataUrl",
    )

    val EXPORT_FORMATS = listOf("JPEG", "PNG", "WEBP")
    val EXPORT_QUALITIES = listOf(80, 92, 100)
    const val DEFAULT_EXPORT_QUALITY = 92

    fun styleCount(toolId: String): Int =
        STYLE_COUNTS[toolId] ?: error("No style count for $toolId")

    fun perspectiveFillMode(mode: String?): Int = PERSPECTIVE_FILL_MODES[mode ?: "smart"] ?: 3

    fun expandFillMode(mode: String?): Int = EXPAND_FILL_MODES[mode ?: "smart"] ?: 0
}
