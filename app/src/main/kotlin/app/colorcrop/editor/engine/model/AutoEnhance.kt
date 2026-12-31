package app.colorcrop.editor.engine.model

/**
 * Auto-enhance wand presets for tools that offer one.
 * (Built-in Looks/presets were removed; the wand stays a per-tool button.)
 */
object AutoEnhance {
    /** Auto-enhance wand params for [tool], or null for tools without one. */
    fun paramsFor(tool: String): JsonMap? = when (tool) {
        "tuneImage" -> linkedMapOf(
            "brightness" to 6.0, "contrast" to 12.0, "ambiance" to 18.0,
            "shadows" to 14.0, "highlights" to -10.0,
        )
        "whiteBalance" -> linkedMapOf("temperature" to 4.0, "tint" to -2.0)
        else -> null
    }
}
