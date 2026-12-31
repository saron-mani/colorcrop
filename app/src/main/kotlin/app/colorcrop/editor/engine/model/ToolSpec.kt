package app.colorcrop.editor.engine.model

import org.json.JSONObject

data class ParamSpec(
    val id: String,
    val label: String,
    val min: Double,
    val max: Double,
    val step: Double,
    val default: Double,
    val unit: String? = null,
) {
    fun clamp(value: Double): Double = value.coerceIn(min, max)

    fun snap(raw: Double): SnapResult = snapWithMagnet(raw, min, max, step, default)
}

data class ToolSpec(
    val id: String,
    val name: String,
    val tab: String,
    val category: String,
    val icon: String,
    val description: String,
    val params: List<ParamSpec>,
    val defaultParams: JsonMap,
    val maskLayerMask: Boolean,
    val nativeMask: String?,
    val videoCompatible: Boolean,
    val pipelineShaders: List<String>,
) {
    fun param(id: String): ParamSpec? = params.firstOrNull { it.id == id }

    fun createDefaultParams(): JsonMap = JsonSupport.deepCopyMap(defaultParams)

    /**
     * Merges [raw] over the tool's defaults and clamps every declared dial
     * parameter to its spec range (hidden params pass through untouched).
     */
    fun resolveParams(raw: JsonMap): JsonMap {
        val out = LinkedHashMap(createDefaultParams())
        out.putAll(JsonSupport.deepCopyMap(raw))
        for (p in params) {
            val value = (out[p.id] as? Number)?.toDouble() ?: p.default
            out[p.id] = p.clamp(value)
        }
        return out
    }
}

/** Parses `assets/tools.json` (vendored from canonical `shared/spec/tools.json`). */
object ToolSpecParser {
    fun parse(jsonText: String): List<ToolSpec> = parse(JSONObject(jsonText))

    fun parse(root: JSONObject): List<ToolSpec> {
        val arr = root.optJSONArray("tools") ?: return emptyList()
        val out = ArrayList<ToolSpec>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            out.add(parseTool(obj))
        }
        return out
    }

    private fun parseTool(obj: JSONObject): ToolSpec {
        val params = ArrayList<ParamSpec>()
        val pArr = obj.optJSONArray("params")
        if (pArr != null) {
            for (i in 0 until pArr.length()) {
                val po = pArr.optJSONObject(i) ?: continue
                val unit = if (po.has("unit") && !po.isNull("unit")) po.optString("unit") else null
                params.add(
                    ParamSpec(
                        id = po.optString("id"),
                        label = po.optString("label"),
                        min = po.optDouble("min", 0.0),
                        max = po.optDouble("max", 1.0),
                        step = po.optDouble("step", 1.0),
                        default = po.optDouble("default", 0.0),
                        unit = unit,
                    ),
                )
            }
        }
        val defaultParams = obj.optJSONObject("defaultParams")?.let { JsonSupport.normalizeMap(it) }
            ?: emptyMap()

        val maskObj = if (obj.has("mask") && !obj.isNull("mask")) obj.optJSONObject("mask") else null
        val nativeMask = if (maskObj != null && maskObj.has("nativeMask") && !maskObj.isNull("nativeMask")) {
            maskObj.optString("nativeMask").takeIf { it.isNotEmpty() }
        } else {
            null
        }

        val pipeline = ArrayList<String>()
        val pipelineArr = obj.optJSONArray("pipeline")
        if (pipelineArr != null) {
            for (i in 0 until pipelineArr.length()) {
                val pass = pipelineArr.optJSONObject(i) ?: continue
                val shader = pass.optString("shader", "")
                if (shader.isNotEmpty()) pipeline.add(shader)
            }
        }

        return ToolSpec(
            id = obj.optString("id"),
            name = obj.optString("name"),
            tab = obj.optString("tab", "fix"),
            category = obj.optString("category", "FIX"),
            icon = obj.optString("icon", ""),
            description = obj.optString("description", ""),
            params = params,
            defaultParams = defaultParams,
            maskLayerMask = maskObj?.optBoolean("layerMask", false) ?: false,
            nativeMask = nativeMask,
            videoCompatible = obj.optBoolean("videoCompatible", false),
            pipelineShaders = pipeline,
        )
    }
}

class ToolCatalog(val tools: List<ToolSpec>) {
    private val byId: Map<String, ToolSpec> = tools.associateBy { it.id }

    val ids: List<String> get() = tools.map { it.id }

    fun tool(id: String): ToolSpec? = byId[id]

    fun requireTool(id: String): ToolSpec =
        byId[id] ?: throw IllegalArgumentException("Unknown tool id: $id")

    fun toolsInTab(tab: String): List<ToolSpec> = tools.filter { it.tab == tab }

    fun toolsInCategory(category: String): List<ToolSpec> = tools.filter { it.category == category }

    fun createDefaultParams(id: String): JsonMap = requireTool(id).createDefaultParams()

    companion object {
        val EMPTY = ToolCatalog(emptyList())

        fun parse(jsonText: String): ToolCatalog = ToolCatalog(ToolSpecParser.parse(jsonText))
    }
}
