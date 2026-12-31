package app.colorcrop.editor.engine.gpu

import android.graphics.Shader
import kotlin.math.max
import kotlin.math.min

/**
 * Uniform sink used by tool binders. [UniformWriter] is the production sink
 * (writes to a cached `RuntimeShader`); JVM tests use a recording sink so every
 * uniform value can be asserted without an Android runtime.
 */
interface UniformSink {
    fun float(name: String, value: Float)
    fun vec2(name: String, x: Float, y: Float)
    fun vec3(name: String, x: Float, y: Float, z: Float)
    fun vec4(name: String, x: Float, y: Float, z: Float, w: Float)
    fun int(name: String, value: Int)
    fun floats(name: String, values: FloatArray)
    fun input(name: String, input: Shader)
}

/**
 * Geometry for one tool layer pass.
 *
 * [width]/[height] are the output (render target) dimensions of the pass and
 * the extent of `fragCoord` (`uSize`). [inputWidth]/[inputHeight] are the
 * dimensions of the incoming texture (differs only for dimension-changing tools
 * `crop` and `expand`). [fullWidth]/[fullHeight] plus [tileOriginX]/[tileOriginY]
 * describe where the pass sits inside the full output frame (used for grain
 * coordinates, tile bounds and the scale of smart-fill frames); for an untiled
 * preview/export they equal the pass dimensions and origin (0, 0), giving
 * `uTileBounds = (0, 0, 1, 1)` in top-left coordinates.
 */
data class ToolRenderContext(
    val width: Int,
    val height: Int,
    val inputWidth: Int = width,
    val inputHeight: Int = height,
    val fullWidth: Int = width,
    val fullHeight: Int = height,
    val tileOriginX: Int = 0,
    val tileOriginY: Int = 0,
    val frameSeed: Float = 0f,
) {
    val w: Float get() = max(1, width).toFloat()
    val h: Float get() = max(1, height).toFloat()
    val iw: Float get() = max(1, inputWidth).toFloat()
    val ih: Float get() = max(1, inputHeight).toFloat()
    val fw: Float get() = max(1, fullWidth).toFloat()
    val fh: Float get() = max(1, fullHeight).toFloat()

    /** Min dimension of the layer input (web blur radii use `(w, h)` of the input). */
    val inputMinDim: Float get() = min(iw, ih)

    val aspect: Float get() = iw / ih

    /** Top-left tile bounds `(x, y, w, h)` in global top-down UV space. */
    fun tileBounds(): FloatArray = floatArrayOf(
        tileOriginX / fw,
        tileOriginY / fh,
        width / fw,
        height / fh,
    )

    companion object {
        /** Convenience context for a full-frame, untiled pass. */
        fun full(width: Int, height: Int): ToolRenderContext = ToolRenderContext(width, height)
    }
}
