package app.colorcrop.editor.engine.model

/**
 * Shared conversion between the typed [SelectivePoint] objects used by the
 * ViewModel and the JSON-map representation used by the shader binder,
 * stack copy/paste and tests.
 */
fun SelectivePoint.toJsonMap(): LinkedHashMap<String, Any?> = linkedMapOf(
    "id" to id,
    "x" to x,
    "y" to y,
    "radius" to radius,
    "brightness" to brightness,
    "contrast" to contrast,
    "saturation" to saturation,
    "structure" to structure,
    "temperature" to temperature,
    "tint" to tint,
    "sampleR" to sampleR,
    "sampleG" to sampleG,
    "sampleB" to sampleB,
)

fun selectivePointFromAny(value: Any?): SelectivePoint? = when (value) {
    is SelectivePoint -> value
    is Map<*, *> -> SelectivePoint(
        id = (value["id"] as? String) ?: newEntityId(),
        x = (value["x"] as? Number)?.toDouble() ?: 0.5,
        y = (value["y"] as? Number)?.toDouble() ?: 0.5,
        radius = (value["radius"] as? Number)?.toDouble() ?: 0.28,
        brightness = (value["brightness"] as? Number)?.toDouble() ?: 0.0,
        contrast = (value["contrast"] as? Number)?.toDouble() ?: 0.0,
        saturation = (value["saturation"] as? Number)?.toDouble() ?: 0.0,
        structure = (value["structure"] as? Number)?.toDouble() ?: 0.0,
        temperature = (value["temperature"] as? Number)?.toDouble() ?: 0.0,
        tint = (value["tint"] as? Number)?.toDouble() ?: 0.0,
        sampleR = (value["sampleR"] as? Number)?.toDouble() ?: 0.5,
        sampleG = (value["sampleG"] as? Number)?.toDouble() ?: 0.5,
        sampleB = (value["sampleB"] as? Number)?.toDouble() ?: 0.5,
    )
    else -> null
}

/** Reads `params["points"]` whether it holds typed points, JSON maps, or is absent. */
fun JsonMap.selectivePoints(): List<SelectivePoint> =
    (this["points"] as? List<*>)?.mapNotNull { selectivePointFromAny(it) } ?: emptyList()

/** Writes typed points back into a params map as a plain list. */
fun JsonMap.withSelectivePoints(points: List<SelectivePoint>): JsonMap =
    LinkedHashMap(this).apply { put("points", points) }
