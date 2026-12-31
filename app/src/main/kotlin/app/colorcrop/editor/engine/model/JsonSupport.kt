package app.colorcrop.editor.engine.model

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.floor

/**
 * Tool params are stored as an immutable-ish JSON tree: Map<String, Any?> where
 * values are Double, Boolean, String, null, List<Any?> or nested Map<String, Any?>.
 * This keeps EditLayer value-equality and deep copies cheap, while org.json is
 * only used at the edges (assets/tools.json parsing and stack copy/paste).
 */
typealias JsonMap = Map<String, Any?>

object JsonSupport {
    fun normalize(value: Any?): Any? = when (value) {
        null -> null
        JSONObject.NULL -> null
        is JSONObject -> {
            val out = LinkedHashMap<String, Any?>()
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                out[key] = normalize(value.opt(key))
            }
            out
        }
        is JSONArray -> (0 until value.length()).map { normalize(value.opt(it)) }
        is Number -> value.toDouble()
        is Boolean -> value
        is String -> value
        is SelectivePoint -> normalize(value.toJsonMap())
        is CurvePoint -> normalize(linkedMapOf<String, Any?>("x" to value.x, "y" to value.y))
        is Map<*, *> -> {
            val out = LinkedHashMap<String, Any?>()
            for ((k, v) in value) out[k.toString()] = normalize(v)
            out
        }
        is Iterable<*> -> value.map { normalize(it) }
        is Array<*> -> value.map { normalize(it) }
        else -> value.toString()
    }

    @Suppress("UNCHECKED_CAST")
    fun normalizeMap(value: Any?): JsonMap = (normalize(value) as? Map<String, Any?>) ?: emptyMap()

    fun deepCopy(value: Any?): Any? = when (value) {
        is Map<*, *> -> {
            val out = LinkedHashMap<String, Any?>()
            for ((k, v) in value) out[k.toString()] = deepCopy(v)
            out
        }
        is List<*> -> value.map { deepCopy(it) }
        is Array<*> -> value.map { deepCopy(it) }
        else -> value
    }

    @Suppress("UNCHECKED_CAST")
    fun deepCopyMap(map: JsonMap): JsonMap = deepCopy(map) as Map<String, Any?>

    fun toOrgJson(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Map<*, *> -> {
            val out = JSONObject()
            for ((k, v) in value) out.put(k.toString(), toOrgJson(v))
            out
        }
        is Iterable<*> -> {
            val out = JSONArray()
            for (v in value) out.put(toOrgJson(v))
            out
        }
        is Array<*> -> {
            val out = JSONArray()
            for (v in value) out.put(toOrgJson(v))
            out
        }
        is Boolean -> value
        is String -> value
        is SelectivePoint -> toOrgJson(value.toJsonMap())
        is CurvePoint -> toOrgJson(linkedMapOf<String, Any?>("x" to value.x, "y" to value.y))
        is Number -> numberToJson(value.toDouble())
        else -> value.toString()
    }

    private fun numberToJson(v: Double): Any {
        if (!v.isFinite()) return 0L
        return if (abs(v) < 1e15 && v == floor(v)) v.toLong() else v
    }

    fun toJsonString(value: JsonMap): String = (toOrgJson(value) as JSONObject).toString()
}

fun JsonMap.num(key: String, fallback: Double = 0.0): Double =
    (this[key] as? Number)?.toDouble() ?: fallback

fun JsonMap.intOr(key: String, fallback: Int = 0): Int =
    ((this[key] as? Number)?.toDouble() ?: fallback.toDouble()).toInt()

fun JsonMap.str(key: String, fallback: String = ""): String =
    this[key] as? String ?: fallback

fun JsonMap.bool(key: String, fallback: Boolean = false): Boolean =
    this[key] as? Boolean ?: fallback

fun JsonMap.doubleList(key: String): List<Double> =
    (this[key] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() } ?: emptyList()

fun JsonMap.mapList(key: String): List<JsonMap> =
    (this[key] as? List<*>)?.mapNotNull { item ->
        when (item) {
            is SelectivePoint -> item.toJsonMap()
            is Map<*, *> -> {
                val out = LinkedHashMap<String, Any?>()
                for ((k, v) in item) out[k.toString()] = v
                out
            }
            else -> null
        }
    } ?: emptyList()

fun JsonMap.withNumber(key: String, value: Double): JsonMap =
    LinkedHashMap(this).apply { put(key, value) }

fun JsonMap.withString(key: String, value: String): JsonMap =
    LinkedHashMap(this).apply { put(key, value) }

fun JsonMap.withBool(key: String, value: Boolean): JsonMap =
    LinkedHashMap(this).apply { put(key, value) }

fun JsonMap.withValue(key: String, value: Any?): JsonMap =
    LinkedHashMap(this).apply { put(key, value) }

fun JsonMap.without(keys: Set<String>): JsonMap =
    LinkedHashMap(this).apply { keys.forEach { remove(it) } }

fun JsonMap.patch(patch: JsonMap): JsonMap =
    LinkedHashMap(this).apply { putAll(patch) }
