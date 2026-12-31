package app.colorcrop.editor.engine.gpu

import android.graphics.RuntimeShader
import android.graphics.RenderEffect
import android.graphics.Shader
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.num

/**
 * Uniform writer around `RuntimeShader`: the only place GPU uniform names are
 * turned into framework calls. Uniforms are mutated in place on cached
 * `RuntimeShader` instances so scrubbing never allocates new GPU programs.
 */
class UniformWriter(val shader: RuntimeShader) : UniformSink {
    override fun float(name: String, value: Float) {
        shader.setFloatUniform(name, value)
    }

    fun float(name: String, value: Double) {
        shader.setFloatUniform(name, value.toFloat())
    }

    override fun vec2(name: String, x: Float, y: Float) {
        shader.setFloatUniform(name, x, y)
    }

    override fun vec3(name: String, x: Float, y: Float, z: Float) {
        shader.setFloatUniform(name, x, y, z)
    }

    override fun vec4(name: String, x: Float, y: Float, z: Float, w: Float) {
        shader.setFloatUniform(name, x, y, z, w)
    }

    override fun int(name: String, value: Int) {
        shader.setIntUniform(name, value)
    }

    override fun floats(name: String, values: FloatArray) {
        shader.setFloatUniform(name, values)
    }

    override fun input(name: String, input: Shader) {
        shader.setInputShader(name, input)
    }
}

/** Cached AGSL programs keyed by render slot + shader kind. */
class AgslProgramCache {
    private val cache = HashMap<String, RuntimeShader>()

    val size: Int get() = cache.size

    fun contains(key: String): Boolean = cache.containsKey(key)

    /**
     * Returns the cached program or compiles it with [source]. Compilation
     * failures are rethrown with the cache key for actionable device logs.
     */
    fun getOrCreate(key: String, source: () -> String): RuntimeShader {
        cache[key]?.let { return it }
        val compiled = try {
            RuntimeShader(source())
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("AGSL compile failed for '$key': ${e.message}", e)
        }
        cache[key] = compiled
        return compiled
    }

    fun invalidate(key: String) {
        cache.remove(key)
    }

    fun clear() {
        cache.clear()
    }
}

/** Builds RenderEffect chains from ordered RuntimeShader passes. */
object RenderEffectChain {
    /**
     * Composes [shaders] in order (first applied to the RenderNode content,
     * last is the outermost effect). Each pass receives the previous pass's
     * output as `uTex`.
     */
    fun build(shaders: List<RuntimeShader>, inputName: String = "uTex"): RenderEffect? {
        var effect: RenderEffect? = null
        for (shader in shaders) {
            val pass = RenderEffect.createRuntimeShaderEffect(shader, inputName)
            effect = if (effect == null) pass else RenderEffect.createChainEffect(pass, effect)
        }
        return effect
    }
}

/** Pure parameter helpers shared by GPU uniform binders. */
object GpuParamMath {
    /** Normalized param (value / 100), defaulting like the tool schema. */
    fun norm(params: JsonMap, key: String, default: Double = 0.0): Float =
        (params.num(key, default) / 100.0).toFloat()

    fun angleRadians(params: JsonMap, key: String, default: Double = 0.0): Float =
        (params.num(key, default) * Math.PI / 180.0).toFloat()

    fun jsRound(value: Float): Int = kotlin.math.floor(value + 0.5f).toInt()

    /**
     * Parses `#rrggbb` / `#rrggbbaa` colour params into linear-ish sRGB floats
     * (0..1) exactly as written; opaque black on parse failure.
     */
    fun parseHexColor(hex: String): FloatArray {
        val cleaned = hex.trim().removePrefix("#")
        if (cleaned.length != 6 && cleaned.length != 8) return floatArrayOf(0f, 0f, 0f, 1f)
        return try {
            val r = cleaned.substring(0, 2).toInt(16) / 255f
            val g = cleaned.substring(2, 4).toInt(16) / 255f
            val b = cleaned.substring(4, 6).toInt(16) / 255f
            val a = if (cleaned.length == 8) cleaned.substring(6, 8).toInt(16) / 255f else 1f
            floatArrayOf(r, g, b, a)
        } catch (_: NumberFormatException) {
            floatArrayOf(0f, 0f, 0f, 1f)
        }
    }
}
