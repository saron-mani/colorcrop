package app.softseed.editor.engine.model

import app.softseed.editor.engine.math.Spline

/**
 * The 7 canonical Curves presets from `softseed/web/src/ui/CurvesEditor.tsx`.
 * Applying a preset rewrites the four spline point arrays so the GPU LUT
 * reflects it (the old Expo app left the preset slider inert).
 */
data class CurvePreset(
    val name: String,
    val rgb: List<CurvePoint>,
    val r: List<CurvePoint>,
    val g: List<CurvePoint>,
    val b: List<CurvePoint>,
)

data class CurveChannels(
    val rgb: List<CurvePoint>,
    val r: List<CurvePoint>,
    val g: List<CurvePoint>,
    val b: List<CurvePoint>,
)

object CurvePresets {
    private val IDENTITY: List<CurvePoint> = listOf(CurvePoint(0.0, 0.0), CurvePoint(1.0, 1.0))

    val all: List<CurvePreset> = listOf(
        CurvePreset(
            name = "Linear",
            rgb = listOf(CurvePoint(0.0, 0.0), CurvePoint(1.0, 1.0)),
            r = IDENTITY, g = IDENTITY, b = IDENTITY,
        ),
        CurvePreset(
            name = "Medium S",
            rgb = listOf(
                CurvePoint(0.0, 0.0), CurvePoint(0.25, 0.2),
                CurvePoint(0.75, 0.8), CurvePoint(1.0, 1.0),
            ),
            r = IDENTITY, g = IDENTITY, b = IDENTITY,
        ),
        CurvePreset(
            name = "Strong S",
            rgb = listOf(
                CurvePoint(0.0, 0.0), CurvePoint(0.22, 0.14),
                CurvePoint(0.78, 0.86), CurvePoint(1.0, 1.0),
            ),
            r = IDENTITY, g = IDENTITY, b = IDENTITY,
        ),
        CurvePreset(
            name = "Matte Fade",
            rgb = listOf(
                CurvePoint(0.0, 0.11), CurvePoint(0.25, 0.24),
                CurvePoint(0.75, 0.78), CurvePoint(1.0, 0.94),
            ),
            r = IDENTITY, g = IDENTITY, b = IDENTITY,
        ),
        CurvePreset(
            name = "Warm Film",
            rgb = listOf(CurvePoint(0.0, 0.04), CurvePoint(0.5, 0.52), CurvePoint(1.0, 0.97)),
            r = listOf(CurvePoint(0.0, 0.0), CurvePoint(0.5, 0.54), CurvePoint(1.0, 1.0)),
            g = IDENTITY,
            b = listOf(CurvePoint(0.0, 0.04), CurvePoint(0.5, 0.45), CurvePoint(1.0, 0.92)),
        ),
        CurvePreset(
            name = "Cool Shadow",
            rgb = listOf(CurvePoint(0.0, 0.02), CurvePoint(1.0, 1.0)),
            r = listOf(CurvePoint(0.0, 0.0), CurvePoint(0.35, 0.31), CurvePoint(1.0, 1.0)),
            g = IDENTITY,
            b = listOf(CurvePoint(0.0, 0.06), CurvePoint(0.35, 0.4), CurvePoint(1.0, 0.98)),
        ),
        CurvePreset(
            name = "Cross Process",
            rgb = listOf(
                CurvePoint(0.0, 0.0), CurvePoint(0.3, 0.24),
                CurvePoint(0.7, 0.78), CurvePoint(1.0, 1.0),
            ),
            r = listOf(CurvePoint(0.0, 0.0), CurvePoint(0.5, 0.56), CurvePoint(1.0, 1.0)),
            g = listOf(CurvePoint(0.0, 0.03), CurvePoint(0.5, 0.5), CurvePoint(1.0, 0.96)),
            b = listOf(CurvePoint(0.0, 0.08), CurvePoint(0.5, 0.44), CurvePoint(1.0, 0.88)),
        ),
    )

    fun byIndex(index: Int): CurvePreset = all[index.coerceIn(0, all.lastIndex)]

    fun presetName(index: Int): String = byIndex(index).name

    fun pointsToJson(points: List<CurvePoint>): List<JsonMap> =
        points.map { linkedMapOf<String, Any?>("x" to it.x, "y" to it.y) }

    /**
     * Parses curve points from either canonical JSON maps (`{x, y}`) or typed
     * [CurvePoint] values, clamping both axes to [0, 1].
     */
    fun parseCurvePoints(value: Any?): List<CurvePoint>? {
        val list = value as? List<*> ?: return null
        val points = list.mapNotNull { item ->
            when (item) {
                is CurvePoint -> CurvePoint(
                    item.x.coerceIn(0.0, 1.0),
                    item.y.coerceIn(0.0, 1.0),
                )
                is Map<*, *> -> {
                    val x = (item["x"] as? Number)?.toDouble() ?: return@mapNotNull null
                    val y = (item["y"] as? Number)?.toDouble() ?: return@mapNotNull null
                    CurvePoint(x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0))
                }
                else -> null
            }
        }
        return points.takeIf { it.isNotEmpty() }
    }

    /** Rewrites a Curves params map for the selected preset index (0..6). */
    fun applyToParams(params: JsonMap, presetIndex: Int): JsonMap {
        val clamped = presetIndex.coerceIn(0, all.lastIndex)
        val preset = all[clamped]
        val out = LinkedHashMap(params)
        out["preset"] = clamped.toDouble()
        if (out["channel"] == null) out["channel"] = "rgb"
        out["rgbPoints"] = pointsToJson(preset.rgb)
        out["rPoints"] = pointsToJson(preset.r)
        out["gPoints"] = pointsToJson(preset.g)
        out["bPoints"] = pointsToJson(preset.b)
        return out
    }

    /** Resolves the four curves from params (falls back to identity endpoints). */
    fun pointsFor(params: JsonMap): CurveChannels = CurveChannels(
        rgb = parseCurvePoints(params["rgbPoints"]) ?: IDENTITY,
        r = parseCurvePoints(params["rPoints"]) ?: IDENTITY,
        g = parseCurvePoints(params["gPoints"]) ?: IDENTITY,
        b = parseCurvePoints(params["bPoints"]) ?: IDENTITY,
    )

    /** 256×1 RGBA8 LUT bytes for the Curves GPU pass. */
    fun buildLutRgba8(params: JsonMap): ByteArray {
        val ch = pointsFor(params)
        return Spline.buildCombinedCurveLutRgba8(ch.rgb, ch.r, ch.g, ch.b)
    }
}
