package app.colorcrop.editor.engine.gpu

import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.FacePose
import app.colorcrop.editor.engine.model.Point2D
import kotlin.math.max
import kotlin.math.min

/**
 * Pure stage/pass planning for the GPU stack executor (JVM-testable).
 *
 * Every enabled layer becomes one pass inside a stage. A stage is a maximal run
 * of passes with a constant render-target size and a constant input bitmap:
 * - dimension-changing layers (`crop`, `expand`) are isolated in their own
 *   stage (the node bounds change before/after them);
 * - `healing` and `portrait` start a new stage because their auxiliary bitmaps
 *   need software pixels of the pre-layer stage input;
 * - all other layers chain inside one stage via `RenderEffectChain`.
 */
data class PlannedPass(
    /** Absolute index among all layers (stable shader cache slot). */
    val layerIndex: Int,
    val layer: EditLayer,
    val isGeometry: Boolean,
    val inputWidth: Int,
    val inputHeight: Int,
    val context: ToolRenderContext,
)

data class StagePlan(
    val passes: List<PlannedPass>,
    val inputWidth: Int,
    val inputHeight: Int,
    val outputWidth: Int,
    val outputHeight: Int,
    /** The first pass needs the software stage-input bitmap (healing/portrait). */
    val requiresSoftwareInput: Boolean,
    /** The first pass reads the stage-input bitmap (hardware or software) to build aux textures. */
    val requiresStageInput: Boolean = requiresSoftwareInput,
) {
    val width: Int get() = outputWidth
    val height: Int get() = outputHeight
}

/** A fixed tiled frame: node bounds vs full frame and top-down tile origin. */
data class StackFrame(
    val fullWidth: Int,
    val fullHeight: Int,
    val originX: Int = 0,
    val originY: Int = 0,
)

/**
 * Frame mapping for auxiliary rasterization. In direct/prefix stages this is
 * the identity (node bitmap == frame). In tiled suffix stages the node bitmap
 * is a tile crop: full-frame normalized strokes/poses/text are remapped into
 * the tile's local normalized coordinates so masks, patches, overlays and text
 * line up across tiles.
 */
data class AuxFrame(
    val frameWidth: Int,
    val frameHeight: Int,
    val originX: Int = 0,
    val originY: Int = 0,
    val nodeWidth: Int = frameWidth,
    val nodeHeight: Int = frameHeight,
) {
    val isIdentity: Boolean
        get() = originX == 0 && originY == 0 &&
            frameWidth == nodeWidth && frameHeight == nodeHeight

    fun transformStroke(stroke: BrushStroke): BrushStroke {
        if (isIdentity) return stroke
        val fw = max(1, frameWidth).toDouble()
        val fh = max(1, frameHeight).toDouble()
        val nw = max(1, nodeWidth).toDouble()
        val nh = max(1, nodeHeight).toDouble()
        val size = stroke.size * min(fw, fh) / min(nw, nh)
        val points = stroke.points.map { p ->
            Point2D(
                x = (p.x * fw - originX) / nw,
                y = (p.y * fh - originY) / nh,
            )
        }
        return stroke.copy(points = points, size = size)
    }

    fun transformStrokes(strokes: List<BrushStroke>): List<BrushStroke> =
        if (isIdentity) strokes else strokes.map { transformStroke(it) }

    fun transformFacePose(pose: FacePose?): FacePose? {
        if (pose == null || isIdentity) return pose
        val fw = max(1, frameWidth).toDouble()
        val fh = max(1, frameHeight).toDouble()
        val nw = max(1, nodeWidth).toDouble()
        val nh = max(1, nodeHeight).toDouble()
        return FacePose(
            cx = (pose.cx * fw - originX) / nw,
            cy = (pose.cy * fh - originY) / nh,
            rx = pose.rx * fw / nw,
            ry = pose.ry * fh / nh,
        )
    }

    companion object {
        /** Identity mapping for a stage rendered at its own full dimensions. */
        fun identity(width: Int, height: Int): AuxFrame = AuxFrame(width, height)

        /** Tile mapping for one tiled suffix tile. */
        fun tile(frameWidth: Int, frameHeight: Int, originX: Int, originY: Int, tileWidth: Int, tileHeight: Int): AuxFrame =
            AuxFrame(
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                originX = originX,
                originY = originY,
                nodeWidth = tileWidth,
                nodeHeight = tileHeight,
            )
    }
}

object StackPlan {

    /** Tools whose auxiliary raster needs software pixels of the stage input. */
    val SOFTWARE_INPUT_TOOLS: Set<String> = setOf("healing", "portrait")

    /** Tools whose auxiliary texture reads the stage input bitmap directly (GPU or CPU). */
    val STAGE_INPUT_TOOLS: Set<String> = setOf("healing", "portrait", "lensBlur")

    /** Splits [layers] into stages and computes every pass context. */
    fun planStages(
        layers: List<EditLayer>,
        startWidth: Int,
        startHeight: Int,
        frameSeed: Float = 0f,
        fixedFrame: StackFrame? = null,
        layerIndexOffset: Int = 0,
    ): List<StagePlan> {
        if (layers.isEmpty()) return emptyList()
        val groups = mutableListOf<MutableList<Pair<Int, EditLayer>>>()
        var current = mutableListOf<Pair<Int, EditLayer>>()

        for ((offset, layer) in layers.withIndex()) {
            val tool = layer.tool
            val geo = StackGeometry.changesDimensions(tool)
            val needsStageInput = tool in STAGE_INPUT_TOOLS
            val prev = current.lastOrNull()?.second
            val prevGeo = prev != null && StackGeometry.changesDimensions(prev.tool)
            val mustBreak = current.isNotEmpty() && (geo || prevGeo || needsStageInput)
            if (mustBreak) {
                groups.add(current)
                current = mutableListOf()
            }
            current.add((layerIndexOffset + offset) to layer)
        }
        if (current.isNotEmpty()) groups.add(current)

        var curW = max(1, startWidth)
        var curH = max(1, startHeight)
        val stages = ArrayList<StagePlan>(groups.size)
        for (group in groups) {
            val stageInputW = curW
            val stageInputH = curH
            var passW = curW
            var passH = curH
            var lastW = curW
            var lastH = curH
            for ((_, layer) in group) {
                val out = StackGeometry.computeOutputDimensions(passW, passH, listOf(layer))
                lastW = out.width
                lastH = out.height
                passW = lastW
                passH = lastH
            }
            val stageOutW = lastW
            val stageOutH = lastH
            val frame = fixedFrame ?: StackFrame(stageOutW, stageOutH, 0, 0)

            var inW = stageInputW
            var inH = stageInputH
            val passes = ArrayList<PlannedPass>(group.size)
            for ((layerIndex, layer) in group) {
                val out = StackGeometry.computeOutputDimensions(inW, inH, listOf(layer))
                val ctx = ToolRenderContext(
                    width = stageOutW,
                    height = stageOutH,
                    inputWidth = inW,
                    inputHeight = inH,
                    fullWidth = frame.fullWidth,
                    fullHeight = frame.fullHeight,
                    tileOriginX = frame.originX,
                    tileOriginY = frame.originY,
                    frameSeed = frameSeed,
                )
                passes.add(
                    PlannedPass(
                        layerIndex = layerIndex,
                        layer = layer,
                        isGeometry = StackGeometry.changesDimensions(layer.tool),
                        inputWidth = inW,
                        inputHeight = inH,
                        context = ctx,
                    ),
                )
                inW = out.width
                inH = out.height
            }
            stages.add(
                StagePlan(
                    passes = passes,
                    inputWidth = stageInputW,
                    inputHeight = stageInputH,
                    outputWidth = stageOutW,
                    outputHeight = stageOutH,
                    requiresSoftwareInput = group.first().second.tool in SOFTWARE_INPUT_TOOLS,
                    requiresStageInput = group.first().second.tool in STAGE_INPUT_TOOLS,
                ),
            )
            curW = stageOutW
            curH = stageOutH
        }
        return stages
    }

    /** Aux frame for a stage rendered at its own output dimensions. */
    fun fullFrameFor(stage: StagePlan): AuxFrame = AuxFrame.identity(stage.outputWidth, stage.outputHeight)
}
