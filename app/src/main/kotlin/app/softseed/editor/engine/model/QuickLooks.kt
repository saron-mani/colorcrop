package app.softseed.editor.engine.model

/**
 * The 8 built-in Styles-strip looks (exact params from MIGRATION_SPEC §4 /
 * legacy-rn App.tsx QUICK_LOOKS) and the two Auto-enhance wand presets.
 * Layers are rebuilt with fresh ids on every call.
 */
data class QuickLook(val name: String, val layers: List<EditLayer>)

object QuickLooks {
    val names: List<String> = listOf(
        "Portrait", "Smooth", "Pop", "Accentuate", "Faded Glow", "Morning", "Fine Art", "Silhouette",
    )

    private fun layer(tool: String, params: JsonMap): EditLayer =
        EditLayer(id = createLayerId(), tool = tool, params = params, enabled = true)

    fun all(): List<QuickLook> = listOf(
        QuickLook(
            "Portrait",
            listOf(
                layer(
                    "tuneImage",
                    linkedMapOf(
                        "brightness" to 8.0, "contrast" to 6.0, "saturation" to 5.0, "ambiance" to 18.0,
                        "highlights" to -12.0, "shadows" to 14.0, "warmth" to 8.0,
                    ),
                ),
            ),
        ),
        QuickLook(
            "Smooth",
            listOf(
                layer("glamourGlow", linkedMapOf("glow" to 28.0, "saturation" to 8.0, "warmth" to 10.0)),
            ),
        ),
        QuickLook(
            "Pop",
            listOf(
                layer(
                    "tuneImage",
                    linkedMapOf(
                        "brightness" to 4.0, "contrast" to 18.0, "saturation" to 22.0, "ambiance" to 28.0,
                        "highlights" to -10.0, "shadows" to 10.0, "warmth" to 4.0,
                    ),
                ),
                layer("details", linkedMapOf("structure" to 24.0, "sharpening" to 18.0)),
            ),
        ),
        QuickLook(
            "Accentuate",
            listOf(
                layer(
                    "hdrScape",
                    linkedMapOf("style" to 0.0, "strength" to 32.0, "brightness" to 0.0, "saturation" to 18.0),
                ),
            ),
        ),
        QuickLook(
            "Faded Glow",
            listOf(
                layer(
                    "vintage",
                    linkedMapOf(
                        "style" to 2.0, "strength" to 55.0, "brightness" to 4.0,
                        "saturation" to -12.0, "vignette" to 20.0, "blur" to 0.0,
                    ),
                ),
                layer(
                    "bloom",
                    linkedMapOf("threshold" to 68.0, "intensity" to 35.0, "radius" to 55.0, "warmth" to 35.0),
                ),
            ),
        ),
        QuickLook(
            "Morning",
            listOf(
                layer("whiteBalance", linkedMapOf("temperature" to 16.0, "tint" to 4.0)),
                layer("glamourGlow", linkedMapOf("glow" to 30.0, "saturation" to 10.0, "warmth" to 20.0)),
            ),
        ),
        QuickLook(
            "Fine Art",
            listOf(
                layer(
                    "blackAndWhite",
                    linkedMapOf(
                        "filter" to "orange", "contrast" to 28.0, "brightness" to 4.0, "grain" to 14.0,
                    ),
                ),
            ),
        ),
        QuickLook(
            "Silhouette",
            listOf(
                layer("drama", linkedMapOf("style" to 2.0, "strength" to 70.0, "saturation" to -15.0)),
            ),
        ),
    )

    fun byName(name: String): QuickLook? = all().firstOrNull { it.name == name }

    /** Clones a look's layers with fresh ids for appending to the stack. */
    fun cloneWithFreshIds(layers: List<EditLayer>): List<EditLayer> =
        layers.map { it.deepCopy().copy(id = createLayerId()) }

    /** Auto-enhance wand button presets; null for tools without one. */
    fun autoWandParams(tool: String): JsonMap? = when (tool) {
        "tuneImage" -> linkedMapOf(
            "brightness" to 6.0, "contrast" to 12.0, "ambiance" to 18.0,
            "shadows" to 14.0, "highlights" to -10.0,
        )
        "whiteBalance" -> linkedMapOf("temperature" to 4.0, "tint" to -2.0)
        else -> null
    }
}
