package app.colorcrop.editor.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.util.Log
import app.colorcrop.editor.engine.gpu.AgslProgramCache
import app.colorcrop.editor.engine.gpu.AuxTexture
import app.colorcrop.editor.engine.gpu.BlurPyramid
import app.colorcrop.editor.engine.gpu.CurvesLut
import app.colorcrop.editor.engine.gpu.CurvesLutCache
import app.colorcrop.editor.engine.gpu.StackRenderer
import app.colorcrop.editor.engine.gpu.ToolAuxInputs
import app.colorcrop.editor.engine.gpu.ToolRenderContext
import app.colorcrop.editor.engine.gpu.ToolShaderRegistry
import app.colorcrop.editor.engine.gpu.UniformWriter
import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.FacePose
import app.colorcrop.editor.engine.model.mapList
import app.colorcrop.editor.engine.model.str
import app.colorcrop.editor.engine.raster.MaskRaster
import app.colorcrop.editor.engine.raster.PortraitMask
import kotlin.math.max

/**
 * Live zero-copy RenderEffect host (Step 2 of the scrub optimization).
 *
 * While a [LiveToolSupport] live tool draft is active, the stage preview is
 * no longer re-rendered offscreen (the ViewModel stops queuing redundant
 * renders). Instead the stage `Image` draws the base (prefix) frame and this
 * host applies the active draft's tool shader directly on the GPU:
 *
 * - one `RuntimeShader` per tool id is compiled once (`AgslProgramCache`) and
 *   reused; param changes only rewrite uniforms on the cached shader;
 * - auxiliary bitmaps (brush mask, curves LUT, portrait mask, doubleExposure
 *   second image/mask) are built/cached only when their inputs change;
 * - [bind] (called from the stage's `graphicsLayer` block with the layer
 *   size in pixels) re-binds the pass uniforms for the draft layer via
 *   [ToolShaderRegistry];
 * - [effectFor] wraps the cached [RuntimeShader] in a FRESH
 *   `RenderEffect.createRuntimeShaderEffect(shader, "uTex")` on every call;
 *   failures fall back to `null` so the stage cleanly reverts to the
 *   offscreen-rendered base instead of crashing or freezing.
 *
 * The wrapper is deliberately NOT cached: RenderNode / Compose graphicsLayer
 * skip invalidation when the new RenderEffect is the same instance as the
 * old one, even after uniforms on the underlying RuntimeShader change.
 * Re-creating the wrapper is virtually free and forces RenderThread to
 * redraw on every parameter tick.
 */
class LiveRenderEffect {

    private val programCache = AgslProgramCache()
    private val shaderCache = HashMap<String, RuntimeShader>()
    // One cached aux entry per tool (signature + inputs): replacing the entry
    // drops the old bitmaps so they can be collected instead of growing without
    // bound while a slider is dragged.
    private data class CachedAux(val signature: String, val inputs: ToolAuxInputs)
    private val auxCache = HashMap<String, CachedAux>()
    private var maskCache: Pair<String, Shader>? = null
    private val curvesCache = CurvesLutCache()
    @Volatile
    private var baseBitmap: Bitmap? = null
    @Volatile
    private var blurPyramidBase: Bitmap? = null
    @Volatile
    private var blurPyramid: BlurPyramid.Result? = null
    private var auxProvider: StackRenderer.AuxProvider = StackRenderer.DefaultAuxProvider()
    private var ownsAuxProvider: Boolean = true
    private var fallbackShader: BitmapShader? = null

    /** Base (prefix) bitmap; required for tools whose aux needs input pixels (portrait, lensBlur). */
    fun setBaseBitmap(bitmap: Bitmap?) {
        if (baseBitmap !== bitmap) {
            baseBitmap = bitmap
            if (blurPyramidBase !== bitmap) {
                // Drop references without recycling mid-frame (RenderThread may still read them).
                blurPyramidBase = null
                blurPyramid = null
            }
        }
    }

    /** Installs a pre-blurred GPU pyramid computed off-thread for [base]. */
    fun setBlurPyramid(base: Bitmap, pyramid: BlurPyramid.Result) {
        if (baseBitmap === base) {
            blurPyramidBase = base
            blurPyramid = pyramid
        }
    }

    fun hasBlurPyramidFor(base: Bitmap?): Boolean =
        base != null && blurPyramidBase === base && blurPyramid != null

    fun setAuxProvider(provider: StackRenderer.AuxProvider, owns: Boolean = true) {
        if (auxProvider === provider) return
        if (ownsAuxProvider) {
            runCatching { auxProvider.close() }
        }
        auxProvider = provider
        ownsAuxProvider = owns
        auxCache.remove("lut")
    }

    fun invalidateLutCache() {
        auxCache.remove("lut")
    }

    /**
     * Drops aux caches belonging to tools other than [activeToolId] (without
     * recycling bitmaps mid-frame so RenderThread stays safe). Called when
     * switching or closing tools so dead bitmaps are freed promptly.
     */
    fun retainOnlyTool(activeToolId: String?) {
        if (activeToolId == null) {
            auxCache.clear()
            maskCache = null
            curvesCache.clear()
            blurPyramidBase = null
            blurPyramid = null
            return
        }
        auxCache.keys.removeAll { it != activeToolId }
        if (activeToolId != "curves") {
            curvesCache.clear()
        }
        if (activeToolId != "lensBlur") {
            blurPyramidBase = null
            blurPyramid = null
        }
    }

    /**
     * Drops every cached shader, aux texture and bitmap reference. Called when
     * the stage leaves composition (photo switch / editor teardown). Bitmaps are
     * not recycled here because RenderThread may still be drawing the last frame;
     * releasing the references lets them be collected once that frame is done.
     */
    fun release() {
        auxCache.clear()
        maskCache = null
        curvesCache.clear()
        shaderCache.clear()
        programCache.clear()
        fallbackShader = null
        baseBitmap = null
        blurPyramidBase = null
        blurPyramid = null
        if (ownsAuxProvider) {
            try {
                auxProvider.close()
            } catch (_: Throwable) {
                // Best-effort provider cleanup.
            }
        }
        auxProvider = StackRenderer.DefaultAuxProvider()
        ownsAuxProvider = true
    }

    /**
     * Cached [RuntimeShader] for [toolId], or null when the tool is unknown
     * or the AGSL compile fails.
     */
    fun shaderFor(toolId: String): RuntimeShader? {
        shaderCache[toolId]?.let { return it }
        return try {
            val spec = ToolShaderRegistry.requireSpec(toolId)
            val compiled = programCache.getOrCreate("live:$toolId") { spec.assemble() }
            shaderCache[toolId] = compiled
            compiled
        } catch (t: Throwable) {
            Log.e("LiveRenderEffect", "Live shader compile failed for $toolId", t)
            null
        }
    }

    /**
     * A FRESH [android.graphics.RenderEffect] wrapper around the cached
     * [RuntimeShader] for [toolId], or null on any failure. Never cached: a
     * new wrapper instance is required for RenderNode to invalidate and
     * redraw after uniform-only updates.
     */
    fun effectFor(toolId: String): RenderEffect? {
        val shader = shaderFor(toolId) ?: return null
        return try {
            RenderEffect.createRuntimeShaderEffect(shader, "uTex")
        } catch (t: Throwable) {
            Log.e("LiveRenderEffect", "Live shader failed for $toolId", t)
            null
        }
    }

    /**
     * Binds the draft layer's uniforms on the cached shader for [layer],
     * using [width]/[height] as the pass output/input size (the stage
     * graphicsLayer size in pixels). Safe to call on every recomposition;
     * failures leave the cached shader untouched and the caller falls back
     * to the offscreen base.
     */
    fun bind(
        layer: EditLayer,
        width: Int,
        height: Int,
        frameSeed: Float = 0f,
        forceMask: Boolean = false,
    ) {
        val shader = shaderFor(layer.tool) ?: return
        try {
            val writer = UniformWriter(shader)
            // `uSize` is always written by the renderer (never by a tool binder).
            val ctx = ToolRenderContext(
                width = width,
                height = height,
                inputWidth = width,
                inputHeight = height,
                frameSeed = frameSeed,
            )
            writer.vec2("uSize", ctx.w, ctx.h)
            // Mask defaults + mandatory fallback binding for `uMask`.
            val fallback = fallback()
            writer.input("uMask", fallback)
            writer.vec2("uMaskSize", 1f, 1f)
            writer.float("uMaskEnabled", 0f)
            writer.float("uMaskInverted", 0f)
            writer.float("uMaskShowOverlay", 0f)
            // Tools that need aux bitmap inputs get the fallback bound first.
            for (auxInput in StackRenderer.TOOL_AUX_INPUTS[layer.tool].orEmpty()) {
                writer.input(auxInput, fallback)
            }
            val aux = auxFor(layer, width, height)
            ToolShaderRegistry.bind(layer.tool, writer, layer.params, ctx, frameSeed, aux)

            // Layer mask (brush mask on the layer itself), if active or forced during mask editing.
            applyLayerMask(writer, layer, width, height, forceMask)
        } catch (t: Throwable) {
            // Live pass unavailable for this layer: leave the cached shader
            // untouched and let the caller fall back to the offscreen base.
            Log.e("LiveRenderEffect", "Live shader failed for ${layer.tool}", t)
        }
    }

    /**
     * Auxiliary inputs for [layer] at [width]x[height], cached by input
     * signature so they are only rebuilt when the layer's relevant inputs
     * change. Null when the tool declares no aux inputs.
     */
    private fun auxFor(layer: EditLayer, width: Int, height: Int): ToolAuxInputs? {
        if (layer.tool !in StackRenderer.TOOL_AUX_INPUTS.keys) return ToolAuxInputs()
        if (layer.tool == "lensBlur") {
            // Keyed solely by baseBitmap identity so slider/handle drags never rebuild it.
            val pyramid = if (blurPyramidBase === baseBitmap) blurPyramid else null
            return if (pyramid != null) {
                ToolAuxInputs(blurNear = pyramid.near, blurFar = pyramid.far)
            } else {
                ToolAuxInputs()
            }
        }
        val sig = auxSignature(layer, width, height)
        val cached = auxCache[layer.tool]
        if (cached != null && cached.signature == sig) return cached.inputs
        val aux = try {
            buildAux(layer, width, height)
        } catch (t: Throwable) {
            Log.e("LiveRenderEffect", "Live aux build failed for ${layer.tool}", t)
            ToolAuxInputs()
        }
        auxCache[layer.tool] = CachedAux(sig, aux)
        return aux
    }

    private fun auxSignature(layer: EditLayer, width: Int, height: Int): String {
        // Key each aux cache strictly on the inputs that actually change the
        // auxiliary texture so slider drags and layer-mask painting stay
        // uniform-only (no unnecessary CPU mask or LUT rebuilds).
        val specific = when (layer.tool) {
            "portrait" -> "base=${System.identityHashCode(baseBitmap)}|face=${layer.params["facePose"]}"
            "curves" -> CurvesLut.key(layer.params)
            "lut" -> {
                // Key solely by lutId (+ provider identity) so intensity drags never re-upload the LUT texture.
                return "lut|${System.identityHashCode(auxProvider)}|${layer.params.str("lutId", "none")}"
            }
            "overlay" -> {
                // Key solely by imagePath (+ provider identity) so opacity/blend/transform drags never re-decode.
                return "overlay|${System.identityHashCode(auxProvider)}|${layer.params.str("imagePath", "")}"
            }
            "brush" -> "strokes=${layer.params["strokes"]}"
            "doubleExposure" -> "second=${layer.params["secondImageDataUrl"]}|mask=${layer.params["maskStrokes"]}"
            else -> layer.params.toString()
        }
        return "${layer.tool}|$specific|$width x $height"
    }

    private fun buildAux(layer: EditLayer, width: Int, height: Int): ToolAuxInputs {
        val nodeW = max(1, width)
        val nodeH = max(1, height)
        return when (layer.tool) {
            "brush" -> {
                val strokes = layer.params.mapList("strokes").map { BrushStroke.fromJson(it) }
                if (strokes.isEmpty()) {
                    ToolAuxInputs()
                } else {
                    val bitmap = MaskRaster.renderBrushMaskBitmap(nodeW, nodeH, strokes)
                    ToolAuxInputs(brushMask = AuxTexture(shaderForBitmap(bitmap), nodeW, nodeH))
                }
            }

            "curves" -> {
                val lut = curvesCache.textureFor(layer.params)
                ToolAuxInputs(lut = lut)
            }

            "lut" -> ToolAuxInputs(lut3d = auxProvider.lut3d(layer.params))

            "overlay" -> ToolAuxInputs(overlayImage = auxProvider.overlayImage(layer.params))

            "portrait" -> {
                val input = baseBitmap
                    ?: throw IllegalStateException("portrait live pass requires the base bitmap")
                val face = FacePose.fromJson(layer.params["facePose"])
                val mask = PortraitMask.render(input, face)
                ToolAuxInputs(faceMask = AuxTexture(shaderForBitmap(mask), mask.width, mask.height))
            }

            "doubleExposure" -> {
                val second = auxProvider.secondImage(layer.params)
                val maskStrokes = layer.params.mapList("maskStrokes").map { BrushStroke.fromJson(it) }
                val secondMask = if (maskStrokes.isEmpty()) {
                    null
                } else {
                    val bitmap = MaskRaster.renderBrushMaskBitmap(nodeW, nodeH, maskStrokes)
                    AuxTexture(shaderForBitmap(bitmap), nodeW, nodeH)
                }
                ToolAuxInputs(secondImage = second, secondMask = secondMask)
            }

            else -> ToolAuxInputs()
        }
    }

    /**
     * Binds a layer's own brush mask (when [EditLayer.mask] has content) to
     * the `uMask` input, mirroring the offscreen pass setup.
     */
    private fun applyLayerMask(
        writer: UniformWriter,
        layer: EditLayer,
        width: Int,
        height: Int,
        forceMask: Boolean,
    ) {
        val mask = layer.mask ?: return
        if (!mask.hasContent && !forceMask) return
        val maxEdge = max(1, max(width, height))
        val scale = if (maxEdge > LIVE_MASK_MAX_EDGE) LIVE_MASK_MAX_EDGE.toFloat() / maxEdge.toFloat() else 1f
        val maskW = max(1, (width * scale).toInt())
        val maskH = max(1, (height * scale).toInt())
        val sig = "$maskW x $maskH|${mask.strokes}|${mask.inverted}|${mask.offsetX}|${mask.offsetY}|" +
            "${mask.secondaryStrokes}|${mask.secondaryOffsetX}|${mask.secondaryOffsetY}|${mask.secondaryInverted}|${(mask.blendT * 255f).toInt()}"
        val cached = maskCache
        val shader = if (cached != null && cached.first == sig) {
            cached.second
        } else {
            val maskBitmap = MaskRaster.renderLayerMaskBitmap(maskW, maskH, mask)
            shaderForBitmap(maskBitmap).also { maskCache = sig to it }
        }
        writer.input("uMask", shader)
        writer.vec2("uMaskSize", maskW.toFloat(), maskH.toFloat())
        writer.float("uMaskEnabled", 1f)
        val effectiveInverted = if (mask.hasSecondaryBlend) false else mask.inverted
        writer.float("uMaskInverted", if (effectiveInverted) 1f else 0f)
        writer.float("uMaskShowOverlay", if (mask.showOverlay) 1f else 0f)
    }

    companion object {
        private const val LIVE_MASK_MAX_EDGE = 768
    }

    /** 1×1 transparent shader bound to unused shader uniforms (never released mid-bind). */
    private fun fallback(): BitmapShader {
        fallbackShader?.let { return it }
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0)
        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        fallbackShader = shader
        return shader
    }

    private fun shaderForBitmap(bitmap: Bitmap): Shader =
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
}
