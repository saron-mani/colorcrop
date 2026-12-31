package app.colorcrop.editor.engine.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import app.colorcrop.editor.engine.gpu.AuxFrame
import app.colorcrop.editor.engine.gpu.StagePlan
import app.colorcrop.editor.engine.gpu.StackFrame
import app.colorcrop.editor.engine.gpu.StackPlan
import app.colorcrop.editor.engine.gpu.StackRenderer
import app.colorcrop.editor.engine.io.FullResDecoder
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.model.EditLayer
import java.io.IOException
import kotlin.math.max

/**
 * Full-resolution export renderer.
 *
 * Pipeline shape:
 * 1. [ExportPlanner] decides the direct path or the tiled fallback and the
 *    geometry prefix mode (NONE / EXACT / PROXY) from the source dimensions and
 *    the enabled layer stack.
 * 2. The source is decoded full-resolution via [FullResDecoder] (hardware
 *    bitmap on the direct path / prefix EXACT/NONE; target-sized software decode
 *    for the PROXY prefix so an oversized source never allocates a full bitmap).
 * 3. Layers are split into stages by `StackPlan`; each stage is built by
 *    `StackRenderer` (same AGSL shaders + auxiliary rasterizers as preview) and
 *    rendered by [GpuStageRenderer] into a hardware bitmap. Intermediate stage
 *    outputs stay in hardware memory.
 * 4. The tiled path pre-bakes the geometry prefix once, then renders each
 *    overlapping tile with tile-local `ToolRenderContext` / `AuxFrame`, copies
 *    only each tile result to software memory and stitches the core regions into
 *    the final ARGB_8888 bitmap.
 * 5. Only the final result is copied to software memory for encoding.
 *
 * Call [render] from a background thread. The caller owns (and must recycle)
 * the returned bitmap.
 */
object ExportPipeline {

    data class ExportResult(
        val bitmap: Bitmap,
        val plan: ExportPlanner.ExportPlan,
    ) {
        val outputWidth: Int get() = bitmap.width
        val outputHeight: Int get() = bitmap.height
    }

    fun render(
        context: Context,
        source: ImageSource,
        sourceWidth: Int,
        sourceHeight: Int,
        layers: List<EditLayer>,
        deviceMaxTextureSize: Int = ExportPlanner.MAX_SAFE_TEXTURE,
        forceTiling: Boolean = false,
    ): ExportResult {
        val appContext = context.applicationContext
        val plan = ExportPlanner.plan(
            sourceWidth = max(1, sourceWidth),
            sourceHeight = max(1, sourceHeight),
            layers = layers,
            deviceMaxTextureSize = deviceMaxTextureSize,
            forceTiling = forceTiling,
        )
        val enabled = layers.filter { it.enabled }
        val renderer = StackRenderer()
        val provider = ExportAuxProvider(appContext)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        try {
            val bitmap = try {
                if (plan.directPath) {
                    renderDirect(appContext, source, enabled, plan, renderer, provider, paint)
                } else {
                    renderTiled(appContext, source, enabled, plan, renderer, provider, paint)
                }
            } catch (e: OutOfMemoryError) {
                throw IOException("Not enough memory to export the edited image", e)
            }
            return ExportResult(bitmap, plan)
        } finally {
            renderer.close()
            provider.close()
            // Release this worker thread's pooled ImageReader/HardwareRenderer so
            // IO dispatcher threads do not hold GPU surfaces after the export.
            GpuStageRenderer.closeCurrentThread()
        }
    }

    // ------------------------------------------------------------------
    // Direct path: full-resolution single frame, every stage <= maxSafe
    // ------------------------------------------------------------------

    private fun renderDirect(
        context: Context,
        source: ImageSource,
        enabled: List<EditLayer>,
        plan: ExportPlanner.ExportPlan,
        renderer: StackRenderer,
        provider: ExportAuxProvider,
        paint: Paint,
    ): Bitmap {
        val stages = StackPlan.planStages(
            layers = enabled,
            startWidth = plan.prefixInputSize.width,
            startHeight = plan.prefixInputSize.height,
        )
        if (stages.isEmpty()) {
            val decoded = FullResDecoder.decode(context, source, preferHardware = false)
            return copyHardwareToSoftware(decoded)
        }
        val initial = FullResDecoder.decode(context, source, preferHardware = true)
        val rendered = runFullFrameStages(stages, initial, renderer, provider, paint)
        return copyHardwareToSoftware(rendered)
    }

    // ------------------------------------------------------------------
    // Tiled path: prefix pre-bake + overlapping suffix tiles + stitch
    // ------------------------------------------------------------------

    private fun renderTiled(
        context: Context,
        source: ImageSource,
        enabled: List<EditLayer>,
        plan: ExportPlanner.ExportPlan,
        renderer: StackRenderer,
        provider: ExportAuxProvider,
        paint: Paint,
    ): Bitmap {
        val prefixCount = plan.prefixLayerCount
        val prefixLayers = if (prefixCount > 0) enabled.subList(0, prefixCount) else emptyList()
        val suffixLayers = if (prefixCount < enabled.size) enabled.subList(prefixCount, enabled.size) else emptyList()

        // PROXY decodes straight to the scaled prefix input size (targetSize),
        // avoiding a full-resolution software allocation for oversized sources.
        val proxyTarget = if (plan.prefixMode == ExportPlanner.PrefixMode.PROXY) {
            plan.prefixInputSize
        } else {
            null
        }
        val decoded = FullResDecoder.decode(
            context = context,
            source = source,
            preferHardware = proxyTarget == null,
            targetSize = proxyTarget,
        )

        val baseBitmap = try {
            if (prefixLayers.isNotEmpty()) {
                val prefixStages = StackPlan.planStages(
                    layers = prefixLayers,
                    startWidth = plan.prefixInputSize.width,
                    startHeight = plan.prefixInputSize.height,
                )
                runFullFrameStages(prefixStages, decoded, renderer, provider, paint)
            } else {
                decoded
            }
        } catch (t: Throwable) {
            if (!decoded.isRecycled) decoded.recycle()
            throw t
        }

        val outputSize = plan.outputSize
        val stitched = Bitmap.createBitmap(outputSize.width, outputSize.height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(stitched)
            for (tile in plan.tiles) {
                val auxFrame = AuxFrame.tile(
                    frameWidth = outputSize.width,
                    frameHeight = outputSize.height,
                    originX = tile.sourceX,
                    originY = tile.sourceY,
                    tileWidth = tile.sourceWidth,
                    tileHeight = tile.sourceHeight,
                )
                val suffixStages = if (suffixLayers.isNotEmpty()) {
                    StackPlan.planStages(
                        layers = suffixLayers,
                        startWidth = tile.sourceWidth,
                        startHeight = tile.sourceHeight,
                        frameSeed = 0f,
                        fixedFrame = StackFrame(
                            fullWidth = outputSize.width,
                            fullHeight = outputSize.height,
                            originX = tile.sourceX,
                            originY = tile.sourceY,
                        ),
                        layerIndexOffset = prefixCount,
                    )
                } else {
                    emptyList()
                }
                val tileSrc = plan.prefixSourceRect(tile).toAndroidRect()
                val tileBitmap = renderTile(
                    baseBitmap = baseBitmap,
                    baseSrcRect = tileSrc,
                    tileWidth = tile.sourceWidth,
                    tileHeight = tile.sourceHeight,
                    stages = suffixStages,
                    auxFrame = auxFrame,
                    renderer = renderer,
                    provider = provider,
                    paint = paint,
                )
                try {
                    val coreSrc = Rect(
                        tile.coreCropX,
                        tile.coreCropY,
                        tile.coreCropX + tile.outputWidth,
                        tile.coreCropY + tile.outputHeight,
                    )
                    val coreDst = Rect(
                        tile.outputX,
                        tile.outputY,
                        tile.outputX + tile.outputWidth,
                        tile.outputY + tile.outputHeight,
                    )
                    canvas.drawBitmap(tileBitmap, coreSrc, coreDst, null)
                } finally {
                    if (!tileBitmap.isRecycled) tileBitmap.recycle()
                }
            }
            return stitched
        } catch (t: Throwable) {
            if (!stitched.isRecycled) stitched.recycle()
            throw t
        } finally {
            if (!baseBitmap.isRecycled) baseBitmap.recycle()
        }
    }

    // ------------------------------------------------------------------
    // Stage execution helpers
    // ------------------------------------------------------------------

    /**
     * Runs a full-frame stage chain (direct path stages or prefix stages).
     * Takes ownership of [initial] and returns an owned hardware/software
     * bitmap; all intermediate stage outputs are recycled as soon as they are
     * consumed.
     */
    private fun runFullFrameStages(
        stages: List<StagePlan>,
        initial: Bitmap,
        renderer: StackRenderer,
        provider: ExportAuxProvider,
        paint: Paint,
    ): Bitmap {
        var current = initial
        var owned = true
        try {
            for (stage in stages) {
                val auxFrame = AuxFrame.identity(stage.outputWidth, stage.outputHeight)
                var softwareInput: Bitmap? = null
                var recycleSoftwareInput = false
                if (stage.requiresSoftwareInput) {
                    if (current.config == Bitmap.Config.HARDWARE) {
                        val copy = hardwareToSoftwareCopy(current)
                        softwareInput = copy
                        recycleSoftwareInput = true
                    } else {
                        softwareInput = current
                    }
                }
                val built = try {
                    renderer.buildStage(
                        stage = stage,
                        auxFrame = auxFrame,
                        softwareInput = softwareInput,
                        provider = provider,
                        stageInput = if (stage.requiresStageInput) current else null,
                    )
                } catch (t: Throwable) {
                    if (recycleSoftwareInput) softwareInput?.let { if (!it.isRecycled) it.recycle() }
                    throw t
                }
                val output: Bitmap = try {
                    GpuStageRenderer.render(
                        input = current,
                        srcRect = null,
                        width = stage.outputWidth,
                        height = stage.outputHeight,
                        effect = built.effect,
                        paint = paint,
                    )
                } finally {
                    built.releaseAux()
                    if (recycleSoftwareInput) softwareInput?.let { if (!it.isRecycled) it.recycle() }
                }
                if (!current.isRecycled) current.recycle()
                current = output
                owned = true
            }
            owned = false
            return current
        } finally {
            if (owned && !current.isRecycled) current.recycle()
        }
    }

    /**
     * Renders one suffix tile (planar tile content from [baseBitmap]'s
     * [baseSrcRect] region) through [stages]. Returns a software ARGB_8888
     * bitmap of [tileWidth]×[tileHeight] owned by the caller.
     */
    private fun renderTile(
        baseBitmap: Bitmap,
        baseSrcRect: Rect,
        tileWidth: Int,
        tileHeight: Int,
        stages: List<StagePlan>,
        auxFrame: AuxFrame,
        renderer: StackRenderer,
        provider: ExportAuxProvider,
        paint: Paint,
    ): Bitmap {
        if (stages.isEmpty()) {
            val rendered = GpuStageRenderer.render(
                input = baseBitmap,
                srcRect = baseSrcRect,
                width = tileWidth,
                height = tileHeight,
                effect = null,
                paint = paint,
            )
            return copyHardwareToSoftware(rendered)
        }

        var nodeInput: Bitmap = baseBitmap
        var nodeSrcRect: Rect? = baseSrcRect
        var ownedNodeInput = false
        try {
            for (stage in stages) {
                var softwareInput: Bitmap? = null
                var recycleSoftwareInput = false
                if (stage.requiresSoftwareInput) {
                    if (nodeSrcRect != null) {
                        // Materialise the tile's base content on the GPU into a
                        // scratch software bitmap for HealingPatch/PortraitMask.
                        val scratch = GpuStageRenderer.render(
                            input = nodeInput,
                            srcRect = nodeSrcRect,
                            width = stage.inputWidth,
                            height = stage.inputHeight,
                            effect = null,
                            paint = paint,
                        )
                        softwareInput = copyHardwareToSoftware(scratch)
                        recycleSoftwareInput = true
                    } else if (nodeInput.config == Bitmap.Config.HARDWARE) {
                        softwareInput = hardwareToSoftwareCopy(nodeInput)
                        recycleSoftwareInput = true
                    } else {
                        softwareInput = nodeInput
                    }
                }
                val built = try {
                    renderer.buildStage(
                        stage = stage,
                        auxFrame = auxFrame,
                        softwareInput = softwareInput,
                        provider = provider,
                        stageInput = if (stage.requiresStageInput) nodeInput else null,
                        stageSrcRect = if (stage.requiresStageInput) nodeSrcRect else null,
                    )
                } catch (t: Throwable) {
                    if (recycleSoftwareInput) softwareInput?.let { if (!it.isRecycled) it.recycle() }
                    throw t
                }
                val output: Bitmap = try {
                    GpuStageRenderer.render(
                        input = nodeInput,
                        srcRect = nodeSrcRect,
                        width = stage.outputWidth,
                        height = stage.outputHeight,
                        effect = built.effect,
                        paint = paint,
                    )
                } finally {
                    built.releaseAux()
                    if (recycleSoftwareInput) softwareInput?.let { if (!it.isRecycled) it.recycle() }
                }
                if (ownedNodeInput && !nodeInput.isRecycled) nodeInput.recycle()
                nodeInput = output
                ownedNodeInput = true
                nodeSrcRect = null
            }
            val result = copyHardwareToSoftware(nodeInput)
            ownedNodeInput = false
            return result
        } finally {
            if (ownedNodeInput && !nodeInput.isRecycled) nodeInput.recycle()
        }
    }

    // ------------------------------------------------------------------
    // Bitmap conversions
    // ------------------------------------------------------------------

    /**
     * Copies a hardware bitmap to software ARGB_8888 memory. Software bitmaps
     * are returned unchanged (ownership transferred). Hardware bitmaps are
     * recycled after the copy succeeds (or on copy failure).
     */
    private fun copyHardwareToSoftware(bitmap: Bitmap): Bitmap {
        if (bitmap.config != Bitmap.Config.HARDWARE) return bitmap
        val copy = try {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } catch (e: OutOfMemoryError) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw IOException("Not enough memory to copy exported image", e)
        } catch (t: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw t
        }
        if (!bitmap.isRecycled) bitmap.recycle()
        return copy ?: throw IOException("Unable to copy hardware bitmap to software memory")
    }

    /** Always returns a fresh software copy of a hardware bitmap. */
    private fun hardwareToSoftwareCopy(bitmap: Bitmap): Bitmap {
        val copy = try {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } catch (e: OutOfMemoryError) {
            throw IOException("Not enough memory to copy GPU stage for pixel access", e)
        }
        return copy ?: throw IOException("Unable to copy GPU stage for pixel access")
    }

    private fun ExportPlanner.PixelRect.toAndroidRect(): Rect = Rect(left, top, right, bottom)
}
