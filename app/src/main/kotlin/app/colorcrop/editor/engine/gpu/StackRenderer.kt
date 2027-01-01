package app.colorcrop.editor.engine.gpu

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.FacePose
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.mapList
import app.colorcrop.editor.engine.raster.HealingPatch
import app.colorcrop.editor.engine.raster.MaskRaster
import app.colorcrop.editor.engine.raster.PortraitMask
import app.colorcrop.editor.engine.raster.TextOverlayRaster
import kotlin.math.max

/**
 * GPU effect-chain builder for the stage-based stack renderer.
 *
 * One [StagePlan] is rendered into one `RenderNode` whose bounds are the stage
 * output dimensions and whose content is the stage input bitmap stretched to
 * fill those bounds. Every pass is a distinct `RuntimeShader` slot chained via
 * `RenderEffect.createChainEffect`; `uTex` is supplied by the framework as the
 * node/previous-pass content and is never bound with `setInputShader`.
 *
 * Auxiliary bitmaps (layer/brush masks, healing patch, portrait mask, text
 * overlay, second exposure image/mask, curves LUT) are built by
 * [buildStageAux] using [AuxFrame] so tiled suffix passes stay aligned.
 */
class StackRenderer(
    private val programCache: AgslProgramCache = AgslProgramCache(),
) {
    private var fallbackBitmap: Bitmap? = null
    private var fallbackShader: BitmapShader? = null

    /** 1×1 transparent shader bound to unused shader uniforms (never released mid-render). */
    private fun fallback(): BitmapShader {
        fallbackShader?.let { return it }
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0)
        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        fallbackBitmap = bitmap
        fallbackShader = shader
        return shader
    }

    /** Releases the shared fallback bitmap. Call after all stages are rendered. */
    fun close() {
        fallbackShader = null
        fallbackBitmap?.let { if (!it.isRecycled) it.recycle() }
        fallbackBitmap = null
        programCache.clear()
    }

    /**
     * Builds the effect chain for one stage.
     *
     * @param stage planned passes with per-pass [ToolRenderContext].
     * @param auxFrame full-frame → node mapping for auxiliary rasterization.
     * @param softwareInput software copy of the stage input bitmap when the
     *   stage needs pixel access (healing/portrait); null otherwise.
     * @param provider second-exposure image provider (export decoder).
     * @param dither optional final triangular-PDF dither pass appended to the chain.
     */
    fun buildStage(
        stage: StagePlan,
        auxFrame: AuxFrame,
        softwareInput: Bitmap?,
        provider: AuxProvider = DefaultAuxProvider(),
        dither: DitherContext? = null,
        stageInput: Bitmap? = null,
        stageSrcRect: Rect? = null,
        forceMaskLayerId: String? = null,
    ): BuiltStage {
        val fallback = fallback()
        val boundPasses = ArrayList<BoundPass>(stage.passes.size)
        val shaders = ArrayList<RuntimeShader>(stage.passes.size)
        var pendingOwned: MutableList<Bitmap>? = null

        try {
            for (pass in stage.passes) {
                val toolId = pass.layer.tool
                val spec = ToolShaderRegistry.requireSpec(toolId)
                val shader = programCache.getOrCreate("stack:${pass.layerIndex}:$toolId") { spec.assemble() }
                val writer = UniformWriter(shader)
                val ctx = pass.context

                // `uSize` is always written by the renderer (never by a tool binder).
                writer.vec2("uSize", ctx.w, ctx.h)
                // Mask defaults + mandatory fallback binding for `uMask`.
                writer.input("uMask", fallback)
                writer.vec2("uMaskSize", 1f, 1f)
                writer.float("uMaskEnabled", 0f)
                writer.float("uMaskInverted", 0f)
                writer.float("uMaskShowOverlay", 0f)

                val inputNames = ArrayList<String>()
                inputNames.add("uMask")
                for (auxInput in TOOL_AUX_INPUTS[toolId].orEmpty()) {
                    writer.input(auxInput, fallback)
                    inputNames.add(auxInput)
                }

                val ownedBitmaps = ArrayList<Bitmap>()
                pendingOwned = ownedBitmaps
                val aux = buildAuxInputs(
                    layer = pass.layer,
                    ctx = ctx,
                    auxFrame = auxFrame,
                    softwareInput = softwareInput,
                    stageInput = stageInput ?: softwareInput,
                    stageSrcRect = stageSrcRect,
                    provider = provider,
                    ownedBitmaps = ownedBitmaps,
                )
                ToolShaderRegistry.bind(toolId, writer, pass.layer.params, ctx, ctx.frameSeed, aux)

                val mask = pass.layer.mask
                val forced = forceMaskLayerId != null && pass.layer.id == forceMaskLayerId
                if (mask != null && !pass.isGeometry && (mask.hasContent || forced)) {
                    val maskW = max(1, ctx.width)
                    val maskH = max(1, ctx.height)
                    val maskBitmap = MaskRaster.renderLayerMaskBitmap(maskW, maskH, mask, auxFrame)
                    ownedBitmaps.add(maskBitmap)
                    writer.input("uMask", shaderFor(maskBitmap))
                    writer.vec2("uMaskSize", maskW.toFloat(), maskH.toFloat())
                    writer.float("uMaskEnabled", 1f)
                    val effectiveInverted = if (mask.hasSecondaryBlend) false else mask.inverted
                    writer.float("uMaskInverted", if (effectiveInverted) 1f else 0f)
                    writer.float("uMaskShowOverlay", if (mask.showOverlay) 1f else 0f)
                }

                shaders.add(shader)
                boundPasses.add(BoundPass(shader, inputNames, ownedBitmaps))
                pendingOwned = null
            }

            var effect: RenderEffect? = RenderEffectChain.build(shaders)
            if (dither != null && effect != null) {
                val ditherShader = configureDitherShader(dither, fallback)
                val ditherEffect = RenderEffect.createRuntimeShaderEffect(ditherShader, "uTex")
                effect = RenderEffect.createChainEffect(ditherEffect, effect)
                boundPasses.add(BoundPass(ditherShader, listOf("uOrigTex"), emptyList()))
            }
            return BuiltStage(effect, boundPasses, fallback)
        } catch (t: Throwable) {
            // A later pass, bind or effect build failed: detach and recycle every
            // auxiliary bitmap already created so they do not leak until GC.
            for (pass in boundPasses) {
                try {
                    pass.release(fallback)
                } catch (_: Throwable) {
                    // Best-effort cleanup on the error path.
                }
            }
            pendingOwned?.forEach { if (!it.isRecycled) it.recycle() }
            throw t
        }
    }

    /**
     * Standalone output dither/compositor effect (used by the crop resize pass
     * when a dimension-changing stage is the final export stage).
     */
    fun buildDitherEffect(dither: DitherContext): RenderEffect {
        val fallback = fallback()
        val shader = configureDitherShader(dither, fallback)
        return RenderEffect.createRuntimeShaderEffect(shader, "uTex")
    }

    private fun configureDitherShader(dither: DitherContext, fallback: BitmapShader): RuntimeShader {
        val ditherShader = programCache.getOrCreate("utility:outputDither") {
            AgslUtilityPasses.OUTPUT_DITHER.source
        }
        val dw = UniformWriter(ditherShader)
        // Split compare samples the original (left of `uSplitX`); without a
        // split the pass never touches `uOrigTex`.
        dw.input("uOrigTex", dither.origShader ?: fallback)
        dw.float("uSplitX", if (dither.origShader != null) dither.splitX else -1f)
        val w = max(1, dither.outputWidth).toFloat()
        val h = max(1, dither.outputHeight).toFloat()
        dw.vec2("uSize", w, h)
        dw.vec2("uOrigSize", max(1, dither.origWidth).toFloat(), max(1, dither.origHeight).toFloat())
        dw.vec2("uOutputSize", w, h)
        dw.vec2("uTileOrigin", dither.tileOriginX.toFloat(), dither.tileOriginY.toFloat())
        dw.vec2("uFullSize", max(1, dither.fullWidth).toFloat(), max(1, dither.fullHeight).toFloat())
        return ditherShader
    }

    private fun buildAuxInputs(
        layer: app.colorcrop.editor.engine.model.EditLayer,
        ctx: ToolRenderContext,
        auxFrame: AuxFrame,
        softwareInput: Bitmap?,
        stageInput: Bitmap?,
        stageSrcRect: Rect?,
        provider: AuxProvider,
        ownedBitmaps: MutableList<Bitmap>,
    ): ToolAuxInputs {
        val toolId = layer.tool
        val params = layer.params
        val nodeW = max(1, ctx.width)
        val nodeH = max(1, ctx.height)
        return when (toolId) {
            "brush" -> {
                val strokes = params.mapList("strokes").map { BrushStroke.fromJson(it) }
                if (strokes.isEmpty()) {
                    ToolAuxInputs()
                } else {
                    val transformed = auxFrame.transformStrokes(strokes)
                    val bitmap = MaskRaster.renderBrushMaskBitmap(nodeW, nodeH, transformed)
                    ownedBitmaps.add(bitmap)
                    ToolAuxInputs(brushMask = AuxTexture(shaderFor(bitmap), nodeW, nodeH))
                }
            }

            "healing" -> {
                val strokes = params.mapList("strokes").map { BrushStroke.fromJson(it) }
                if (strokes.isEmpty()) {
                    ToolAuxInputs()
                } else {
                    val input = softwareInput
                        ?: throw IllegalStateException("healing layer requires a software stage input bitmap")
                    val transformed = auxFrame.transformStrokes(strokes)
                    val patch = HealingPatch.render(input, transformed)
                    ownedBitmaps.add(patch)
                    ToolAuxInputs(patch = AuxTexture(shaderFor(patch), patch.width, patch.height))
                }
            }

            "portrait" -> {
                val input = softwareInput
                    ?: throw IllegalStateException("portrait layer requires a software stage input bitmap")
                val face = auxFrame.transformFacePose(FacePose.fromJson(params["facePose"]))
                val mask = PortraitMask.render(input, face)
                ownedBitmaps.add(mask)
                ToolAuxInputs(faceMask = AuxTexture(shaderFor(mask), mask.width, mask.height))
            }

            "text" -> {
                val overlay = TextOverlayRaster.renderJson(
                    width = nodeW,
                    height = nodeH,
                    params = params,
                    layoutWidth = max(1, auxFrame.frameWidth),
                    layoutHeight = max(1, auxFrame.frameHeight),
                    originX = auxFrame.originX,
                    originY = auxFrame.originY,
                )
                ownedBitmaps.add(overlay)
                ToolAuxInputs(textOverlay = AuxTexture(shaderFor(overlay), nodeW, nodeH))
            }

            "doubleExposure" -> {
                val second = provider.secondImage(params)
                val maskStrokes = params.mapList("maskStrokes").map { BrushStroke.fromJson(it) }
                val secondMask = if (maskStrokes.isEmpty()) {
                    null
                } else {
                    val transformed = auxFrame.transformStrokes(maskStrokes)
                    val maskBitmap = MaskRaster.renderBrushMaskBitmap(nodeW, nodeH, transformed)
                    ownedBitmaps.add(maskBitmap)
                    AuxTexture(shaderFor(maskBitmap), nodeW, nodeH)
                }
                ToolAuxInputs(secondImage = second, secondMask = secondMask)
            }

            "curves" -> {
                val lutBitmap = CurvesLut.bitmap(params)
                ownedBitmaps.add(lutBitmap)
                ToolAuxInputs(lut = AuxTexture(shaderFor(lutBitmap), CurvesLut.SIZE, 1))
            }

            "lut" -> ToolAuxInputs(lut3d = provider.lut3d(params))

            "overlay" -> ToolAuxInputs(overlayImage = provider.overlayImage(params))

            "lensBlur" -> {
                if (stageInput != null && !stageInput.isRecycled) {
                    val pyramid = BlurPyramid.build(stageInput, stageSrcRect, nodeW, nodeH)
                    ownedBitmaps.add(pyramid.nearBitmap)
                    ownedBitmaps.add(pyramid.farBitmap)
                    ToolAuxInputs(blurNear = pyramid.near, blurFar = pyramid.far)
                } else {
                    ToolAuxInputs()
                }
            }

            else -> ToolAuxInputs()
        }
    }

    private fun shaderFor(bitmap: Bitmap): BitmapShader =
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

    /**
     * Interface for auxiliary bitmaps that require runtime decoding (the
     * double-exposure second image). Implementations own any decoded bitmaps
     * and release them in [close].
     */
    interface AuxProvider {
        fun secondImage(params: JsonMap): AuxTexture?
        fun overlayImage(params: JsonMap): AuxTexture? = null
        fun lut3d(params: JsonMap): Lut3dTexture? = null
        fun close() {}
    }

    /** Default provider: no second image. */
    class DefaultAuxProvider : AuxProvider {
        override fun secondImage(params: JsonMap): AuxTexture? = null
    }

    /** Dither pass parameters (global output pixel coordinates for tiles). */
    data class DitherContext(
        val outputWidth: Int,
        val outputHeight: Int,
        val tileOriginX: Int = 0,
        val tileOriginY: Int = 0,
        val fullWidth: Int = outputWidth,
        val fullHeight: Int = outputHeight,
        /** Split-compare divider in output UV (0..1); negative disables it. */
        val splitX: Float = -1f,
        /** Original bitmap shader sampled left of [splitX]; null disables split compare. */
        val origShader: Shader? = null,
        /** Original bitmap pixel dimensions used to map output UV onto [origShader]. */
        val origWidth: Int = outputWidth,
        val origHeight: Int = outputHeight,
    )

    /**
     * One built stage: the chained effect plus the pass shaders/bitmaps that must
     * be detached from shader inputs before the owned auxiliary bitmaps can be
     * recycled after the frame has been drawn.
     */
    class BuiltStage(
        val effect: RenderEffect?,
        private val passes: List<BoundPass>,
        private val fallbackShader: Shader,
    ) {
        /** Detaches bound aux shaders and recycles bitmaps owned by this stage. */
        fun releaseAux() {
            for (pass in passes) pass.release(fallbackShader)
        }
    }

    class BoundPass(
        private val shader: RuntimeShader,
        private val inputNames: List<String>,
        private val ownedBitmaps: List<Bitmap>,
    ) {
        fun release(fallback: Shader) {
            for (name in inputNames) {
                try {
                    shader.setInputShader(name, fallback)
                } catch (_: Throwable) {
                    // Uniform not declared for this program; nothing to detach.
                }
            }
            for (bitmap in ownedBitmaps) {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
    }

    companion object {
        /** Shader input uniforms declared per tool (bound to fallbacks when absent). */
        val TOOL_AUX_INPUTS: Map<String, List<String>> = mapOf(
            "brush" to listOf("uBrushMask"),
            "healing" to listOf("uPatch"),
            "portrait" to listOf("uFaceMask"),
            "text" to listOf("uOverlayTex"),
            "doubleExposure" to listOf("uSecondTex", "uSecondMask"),
            "curves" to listOf("uLutTex"),
            "lut" to listOf("uLut3dTex"),
            "overlay" to listOf("uOverlayImageTex"),
            "lensBlur" to listOf("uBlurNear", "uBlurFar"),
        )
    }
}
