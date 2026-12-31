package app.colorcrop.editor.engine.gpu

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Shader
import app.colorcrop.editor.engine.model.CurvePresets
import app.colorcrop.editor.engine.model.JsonMap

/**
 * Curves LUT live wiring.
 *
 * The CPU builds the combined 256×1 RGBA8 LUT (master curve then per-channel
 * curve, see `CurvePresets.buildLutRgba8`) and uploads it as a `BitmapShader`.
 * A BitmapShader evaluates in bitmap pixel coordinates, so the AGSL curves body
 * samples `float2(c.r * 255.0 + 0.5, 0.5)` — the same texel centres as the web
 * shader's `(c * 255 + 0.5) / 256` in normalized space.
 *
 * [cacheFor] keeps the last LUT bitmap/shader so scrubbing non-curve sliders
 * does not rebuild or re-upload the LUT every frame.
 */
object CurvesLut {
    const val SIZE = 256

    /** 256×1 RGBA8 LUT bytes for [params] (pure, JVM-testable). */
    fun lutBytes(params: JsonMap): ByteArray = CurvePresets.buildLutRgba8(params)

    /** Uploadable 256×1 ARGB bitmap; row 0 holds every LUT entry. */
    fun bitmap(params: JsonMap): Bitmap {
        val bytes = lutBytes(params)
        val pixels = IntArray(SIZE)
        for (i in 0 until SIZE) {
            val r = bytes[i * 4].toInt() and 0xFF
            val g = bytes[i * 4 + 1].toInt() and 0xFF
            val b = bytes[i * 4 + 2].toInt() and 0xFF
            val a = bytes[i * 4 + 3].toInt() and 0xFF
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        val bitmap = Bitmap.createBitmap(SIZE, 1, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, SIZE, 0, 0, SIZE, 1)
        return bitmap
    }

    fun shader(bitmap: Bitmap): BitmapShader =
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

    /** Binds `uLutTex` directly on a [UniformSink] (used by the renderer). */
    fun bind(writer: UniformSink, params: JsonMap) {
        writer.float("uHasLut", 1f)
        writer.input("uLutTex", shader(bitmap(params)))
    }

    /** Key that changes only when one of the four curve point arrays changes. */
    fun key(params: JsonMap): String {
        val channels = CurvePresets.pointsFor(params)
        fun List<app.colorcrop.editor.engine.model.CurvePoint>.encode(): String =
            joinToString(";") { "${it.x},${it.y}" }
        return channels.rgb.encode() + "|" + channels.r.encode() + "|" +
            channels.g.encode() + "|" + channels.b.encode()
    }
}

/** Caches the LUT bitmap + shader for the last curve configuration. */
class CurvesLutCache {
    private var cachedKey: String? = null
    private var cachedBitmap: Bitmap? = null
    private var cachedShader: BitmapShader? = null
    // Previous LUT bitmap: kept one extra generation because RenderThread may
    // still be sampling it from the frame that was just submitted.
    private var retiredBitmap: Bitmap? = null

    fun textureFor(params: JsonMap): AuxTexture {
        val key = CurvesLut.key(params)
        if (key != cachedKey || cachedShader == null) {
            val bitmap = CurvesLut.bitmap(params)
            retiredBitmap?.let { if (!it.isRecycled) it.recycle() }
            retiredBitmap = cachedBitmap
            cachedBitmap = bitmap
            cachedShader = CurvesLut.shader(bitmap)
            cachedKey = key
        }
        return AuxTexture(cachedShader!!, CurvesLut.SIZE, 1)
    }

    fun clear() {
        cachedShader = null
        cachedBitmap?.let { if (!it.isRecycled) it.recycle() }
        cachedBitmap = null
        retiredBitmap?.let { if (!it.isRecycled) it.recycle() }
        retiredBitmap = null
        cachedKey = null
    }
}
