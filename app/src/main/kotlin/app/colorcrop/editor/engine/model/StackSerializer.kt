package app.colorcrop.editor.engine.model

import org.json.JSONObject

/**
 * Stack copy/paste serialisation compatible with the web app:
 * `{ "app": "colorcrop", "version": 1, "layers": [{ id, tool, params, mask?, enabled }] }`
 *
 * Photo-specific raster/landmark fields are stripped on serialize, and layer ids
 * are regenerated on deserialize so pasted stacks never collide. Legacy stacks
 * tagged with the former `"softseed"` app id are still accepted on deserialize.
 */
object StackSerializer {
    const val APP = "colorcrop"

    /** Former app id accepted for backward-compatible paste of legacy stacks. */
    const val LEGACY_APP = "softseed"
    const val VERSION = 1

    val droppedFields: Set<String> get() = CanonicalSpecs.DROPPED_STACK_FIELDS

    fun serialize(layers: List<EditLayer>): String {
        val payload = LinkedHashMap<String, Any?>()
        payload["app"] = APP
        payload["version"] = VERSION
        payload["layers"] = layers.map { layerToMap(it, stripRasters = true) }
        return JsonSupport.toJsonString(payload)
    }

    fun deserialize(raw: String): List<EditLayer>? {
        return try {
            val root = JSONObject(raw)
            val appId = root.optString("app")
            if (appId != APP && appId != LEGACY_APP) return null
            if (root.optInt("version", -1) != VERSION) return null
            val arr = root.optJSONArray("layers") ?: return null
            val out = ArrayList<EditLayer>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: return null
                val tool = obj.optString("tool", "")
                if (tool.isEmpty()) return null
                val paramsObj = if (obj.has("params") && !obj.isNull("params")) obj.optJSONObject("params") else null
                val rawParams = JsonSupport.deepCopyMap(
                    paramsObj?.let { JsonSupport.normalizeMap(it) } ?: emptyMap(),
                )
                val params = if (tool == "selective") normalizeSelectiveParams(rawParams) else rawParams
                val maskObj = if (obj.has("mask") && !obj.isNull("mask")) obj.optJSONObject("mask") else null
                val mask = maskObj?.let { maskFromMap(JsonSupport.normalizeMap(it)) }
                val enabledVal = if (obj.has("enabled") && !obj.isNull("enabled")) {
                    JsonSupport.normalize(obj.opt("enabled"))
                } else {
                    null
                }
                out.add(
                    EditLayer(
                        id = createLayerId(),
                        tool = tool,
                        params = params,
                        mask = mask,
                        enabled = enabledVal != false,
                    ),
                )
            }
            out
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Backward-compatible selective params: stacks written before temperature/tint
     * existed get 0 defaults for both per-point fields (and the top-level mirror).
     */
    private fun normalizeSelectiveParams(params: JsonMap): JsonMap {
        val out = LinkedHashMap<String, Any?>(params)
        if (!out.containsKey("temperature")) out["temperature"] = 0.0
        if (!out.containsKey("tint")) out["tint"] = 0.0
        val points = params["points"] as? List<*>
        if (points != null) {
            out["points"] = points.map { item ->
                selectivePointFromAny(item)?.toJsonMap() ?: item
            }
        }
        return out
    }

    fun layerToMap(layer: EditLayer, stripRasters: Boolean): LinkedHashMap<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        out["id"] = layer.id
        out["tool"] = layer.tool
        val params = LinkedHashMap(JsonSupport.deepCopyMap(layer.params))
        if (stripRasters) {
            for (key in droppedFields) params.remove(key)
        }
        out["params"] = params
        layer.mask?.let { out["mask"] = maskToMap(it) }
        out["enabled"] = layer.enabled
        return out
    }

    fun maskToMap(mask: LayerMask): JsonMap = linkedMapOf<String, Any?>(
        "type" to mask.type,
        "strokes" to mask.strokes.map { strokeToMap(it) },
        "inverted" to mask.inverted,
        "showOverlay" to mask.showOverlay,
    ).apply {
        if (mask.offsetX != 0.0) put("offsetX", mask.offsetX)
        if (mask.offsetY != 0.0) put("offsetY", mask.offsetY)
    }

    fun strokeToMap(stroke: BrushStroke): JsonMap = linkedMapOf(
        "points" to stroke.points.map { linkedMapOf<String, Any?>("x" to it.x, "y" to it.y) },
        "size" to stroke.size,
        "flow" to stroke.flow,
        "hardness" to stroke.hardness,
        "eraser" to stroke.eraser,
    )

    fun maskFromMap(map: JsonMap): LayerMask = LayerMask(
        type = map.str("type", "brush"),
        strokes = (map["strokes"] as? List<*>)?.mapNotNull { item ->
            (item as? Map<*, *>)?.let { m ->
                val normalized = LinkedHashMap<String, Any?>()
                for ((k, v) in m) normalized[k.toString()] = v
                strokeFromMap(normalized)
            }
        } ?: emptyList(),
        inverted = map.bool("inverted", false),
        showOverlay = map.bool("showOverlay", false),
        offsetX = map.num("offsetX", 0.0),
        offsetY = map.num("offsetY", 0.0),
    )

    fun strokeFromMap(map: JsonMap): BrushStroke? {
        val points = (map["points"] as? List<*>)?.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            val x = (m["x"] as? Number)?.toDouble() ?: return@mapNotNull null
            val y = (m["y"] as? Number)?.toDouble() ?: return@mapNotNull null
            Point2D(x, y)
        } ?: return null
        return BrushStroke(
            points = points,
            size = map.num("size", 0.05),
            flow = map.num("flow", 0.65),
            hardness = map.num("hardness", 0.35),
            eraser = map.bool("eraser", false),
        )
    }
}
