package app.colorcrop.editor.engine.gpu

import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.FacePose
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.LayerMask
import app.colorcrop.editor.engine.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StackPlanTest {

    private fun layer(tool: String, params: JsonMap = emptyMap()): EditLayer =
        EditLayer(id = "l_$tool", tool = tool, params = params)

    private fun crop(right: Double = 1.0, bottom: Double = 1.0): EditLayer = layer(
        "crop",
        mapOf("left" to 0.0, "top" to 0.0, "right" to right, "bottom" to bottom),
    )

    private fun expand(right: Double, bottom: Double): EditLayer = layer(
        "expand",
        mapOf("left" to 0.0, "right" to right, "top" to 0.0, "bottom" to bottom),
    )

    @Test
    fun emptyStackProducesNoStages() {
        assertTrue(StackPlan.planStages(emptyList(), 100, 100).isEmpty())
    }

    @Test
    fun pointwiseLayersChainInOneStage() {
        val stages = StackPlan.planStages(
            layers = listOf(layer("tuneImage"), layer("vignette"), layer("grainyFilm")),
            startWidth = 1000,
            startHeight = 800,
        )
        assertEquals(1, stages.size)
        val stage = stages.single()
        assertEquals(1000, stage.inputWidth)
        assertEquals(800, stage.inputHeight)
        assertEquals(1000, stage.outputWidth)
        assertEquals(800, stage.outputHeight)
        assertEquals(1000, stage.width)
        assertEquals(800, stage.height)
        assertFalse(stage.requiresSoftwareInput)
        assertEquals(listOf(0, 1, 2), stage.passes.map { it.layerIndex })
        assertEquals(listOf("tuneImage", "vignette", "grainyFilm"), stage.passes.map { it.layer.tool })
        for (pass in stage.passes) {
            assertFalse(pass.isGeometry)
            assertEquals(1000, pass.inputWidth)
            assertEquals(800, pass.inputHeight)
            assertEquals(1000, pass.context.width)
            assertEquals(800, pass.context.height)
            assertEquals(1000, pass.context.inputWidth)
            assertEquals(800, pass.context.inputHeight)
            assertEquals(1000, pass.context.fullWidth)
            assertEquals(800, pass.context.fullHeight)
            assertEquals(0, pass.context.tileOriginX)
            assertEquals(0, pass.context.tileOriginY)
        }
    }

    @Test
    fun cropIsIsolatedBetweenPointwiseStages() {
        val stages = StackPlan.planStages(
            layers = listOf(layer("tuneImage"), crop(0.5, 0.5), layer("vignette")),
            startWidth = 1000,
            startHeight = 800,
        )
        assertEquals(3, stages.size)

        val before = stages[0]
        assertEquals(1000, before.inputWidth)
        assertEquals(1000, before.outputWidth)
        assertEquals(800, before.outputHeight)
        assertEquals(listOf(0), before.passes.map { it.layerIndex })

        val geo = stages[1]
        assertEquals(1000, geo.inputWidth)
        assertEquals(800, geo.inputHeight)
        assertEquals(500, geo.outputWidth)
        assertEquals(400, geo.outputHeight)
        assertFalse(geo.requiresSoftwareInput)
        val cropPass = geo.passes.single()
        assertEquals(1, cropPass.layerIndex)
        assertTrue(cropPass.isGeometry)
        assertEquals(1000, cropPass.inputWidth)
        assertEquals(800, cropPass.inputHeight)
        // Context: target/uv size is the crop output, input size is the pre-crop frame.
        assertEquals(500, cropPass.context.width)
        assertEquals(400, cropPass.context.height)
        assertEquals(1000, cropPass.context.inputWidth)
        assertEquals(800, cropPass.context.inputHeight)
        assertEquals(500, cropPass.context.fullWidth)
        assertEquals(400, cropPass.context.fullHeight)

        val after = stages[2]
        assertEquals(500, after.inputWidth)
        assertEquals(400, after.inputHeight)
        assertEquals(500, after.outputWidth)
        assertEquals(400, after.outputHeight)
        assertEquals(listOf(2), after.passes.map { it.layerIndex })
        assertEquals(500, after.passes.single().context.width)
        assertEquals(500, after.passes.single().context.inputWidth)
    }

    @Test
    fun expandIsIsolatedWithPreExpandInputDimensions() {
        val stages = StackPlan.planStages(
            layers = listOf(layer("tuneImage"), expand(25.0, 25.0)),
            startWidth = 400,
            startHeight = 300,
        )
        assertEquals(2, stages.size)
        val expandStage = stages[1]
        assertEquals(400, expandStage.inputWidth)
        assertEquals(300, expandStage.inputHeight)
        assertEquals(500, expandStage.outputWidth)
        assertEquals(375, expandStage.outputHeight)
        val pass = expandStage.passes.single()
        assertTrue(pass.isGeometry)
        assertEquals(400, pass.inputWidth)
        assertEquals(300, pass.inputHeight)
        assertEquals(500, pass.context.width)
        assertEquals(375, pass.context.height)
        assertEquals(400, pass.context.inputWidth)
        assertEquals(300, pass.context.inputHeight)
    }

    @Test
    fun consecutiveGeometryLayersEachGetTheirOwnStage() {
        val stages = StackPlan.planStages(
            layers = listOf(crop(0.5, 0.5), expand(20.0, 10.0)),
            startWidth = 1000,
            startHeight = 800,
        )
        assertEquals(2, stages.size)
        assertEquals(500, stages[0].outputWidth)
        assertEquals(400, stages[0].outputHeight)
        assertEquals(500, stages[1].inputWidth)
        assertEquals(400, stages[1].inputHeight)
        // 500 * 1.2 = 600, 400 * 1.1 = 440
        assertEquals(600, stages[1].outputWidth)
        assertEquals(440, stages[1].outputHeight)
    }

    @Test
    fun healingStartsNewStageAndFollowingPointwiseLayersChain() {
        val stages = StackPlan.planStages(
            layers = listOf(layer("tuneImage"), layer("healing"), layer("vignette")),
            startWidth = 1000,
            startHeight = 800,
        )
        assertEquals(2, stages.size)
        assertFalse(stages[0].requiresSoftwareInput)
        val stage = stages[1]
        assertTrue(stage.requiresSoftwareInput)
        assertEquals(1000, stage.inputWidth)
        assertEquals(800, stage.inputHeight)
        assertEquals(1000, stage.outputWidth)
        assertEquals(800, stage.outputHeight)
        assertEquals(listOf(1, 2), stage.passes.map { it.layerIndex })
        assertEquals(listOf("healing", "vignette"), stage.passes.map { it.layer.tool })
    }

    @Test
    fun portraitStartsNewStageOrMarksFirstStage() {
        val split = StackPlan.planStages(
            layers = listOf(layer("tuneImage"), layer("portrait")),
            startWidth = 640,
            startHeight = 480,
        )
        assertEquals(2, split.size)
        assertFalse(split[0].requiresSoftwareInput)
        assertTrue(split[1].requiresSoftwareInput)
        assertEquals(listOf("portrait"), split[1].passes.map { it.layer.tool })

        val leading = StackPlan.planStages(
            layers = listOf(layer("portrait"), layer("tuneImage")),
            startWidth = 640,
            startHeight = 480,
        )
        assertEquals(1, leading.size)
        assertTrue(leading[0].requiresSoftwareInput)
        assertEquals(listOf(0, 1), leading[0].passes.map { it.layerIndex })
    }

    @Test
    fun softwareInputToolsAfterGeometrySeeGeometryOutputDimensions() {
        val stages = StackPlan.planStages(
            layers = listOf(crop(0.5, 0.5), layer("healing")),
            startWidth = 1000,
            startHeight = 800,
        )
        assertEquals(2, stages.size)
        val healingStage = stages[1]
        assertTrue(healingStage.requiresSoftwareInput)
        assertEquals(500, healingStage.inputWidth)
        assertEquals(400, healingStage.inputHeight)
        assertEquals(500, healingStage.outputWidth)
        assertEquals(400, healingStage.outputHeight)
        assertEquals(500, healingStage.passes.single().context.width)
        assertEquals(500, healingStage.passes.single().context.inputWidth)
    }

    @Test
    fun geometryAfterSoftwareInputToolBreaksStage() {
        val stages = StackPlan.planStages(
            layers = listOf(layer("healing"), crop(0.5, 0.5)),
            startWidth = 1000,
            startHeight = 800,
        )
        assertEquals(2, stages.size)
        assertTrue(stages[0].requiresSoftwareInput)
        assertFalse(stages[1].requiresSoftwareInput)
        assertTrue(stages[1].passes.single().isGeometry)
    }

    @Test
    fun fixedFrameAndLayerOffsetApplyToAllPasses() {
        val frame = StackFrame(fullWidth = 2000, fullHeight = 1600, originX = 500, originY = 400)
        val stages = StackPlan.planStages(
            layers = listOf(layer("vignette"), layer("grainyFilm")),
            startWidth = 500,
            startHeight = 400,
            frameSeed = 0.25f,
            fixedFrame = frame,
            layerIndexOffset = 3,
        )
        assertEquals(1, stages.size)
        val stage = stages.single()
        assertEquals(500, stage.outputWidth)
        assertEquals(400, stage.outputHeight)
        assertEquals(listOf(3, 4), stage.passes.map { it.layerIndex })
        for (pass in stage.passes) {
            val ctx = pass.context
            assertEquals(500, ctx.width)
            assertEquals(400, ctx.height)
            assertEquals(2000, ctx.fullWidth)
            assertEquals(1600, ctx.fullHeight)
            assertEquals(500, ctx.tileOriginX)
            assertEquals(400, ctx.tileOriginY)
            assertEquals(0.25f, ctx.frameSeed, 0f)
            val bounds = ctx.tileBounds()
            assertEquals(0.25f, bounds[0], 1e-6f)
            assertEquals(0.25f, bounds[1], 1e-6f)
            assertEquals(0.25f, bounds[2], 1e-6f)
            assertEquals(0.25f, bounds[3], 1e-6f)
        }
    }

    @Test
    fun fixedFrameDoesNotOverridePreLayerInputDimensionsForGeometry() {
        val frame = StackFrame(fullWidth = 1200, fullHeight = 900, originX = 100, originY = 50)
        val stages = StackPlan.planStages(
            layers = listOf(crop(0.5, 0.5)),
            startWidth = 400,
            startHeight = 300,
            fixedFrame = frame,
        )
        val pass = stages.single().passes.single()
        assertEquals(400, pass.context.inputWidth)
        assertEquals(300, pass.context.inputHeight)
        assertEquals(200, pass.context.width)
        assertEquals(150, pass.context.height)
        assertEquals(1200, pass.context.fullWidth)
        assertEquals(900, pass.context.fullHeight)
        assertEquals(100, pass.context.tileOriginX)
        assertEquals(50, pass.context.tileOriginY)
    }

    @Test
    fun stageSizeMatchesOutputDimensionsWithExpandThenTune() {
        val stages = StackPlan.planStages(
            layers = listOf(expand(50.0, 50.0), layer("tuneImage")),
            startWidth = 200,
            startHeight = 100,
        )
        assertEquals(2, stages.size)
        assertEquals(300, stages[0].outputWidth)
        assertEquals(150, stages[0].outputHeight)
        assertEquals(300, stages[1].inputWidth)
        assertEquals(150, stages[1].inputHeight)
        assertEquals(300, stages[1].outputWidth)
        assertEquals(150, stages[1].outputHeight)
    }

    @Test
    fun fullFrameForReturnsIdentityAuxFrame() {
        val stage = StagePlan(
            passes = emptyList(),
            inputWidth = 100,
            inputHeight = 80,
            outputWidth = 200,
            outputHeight = 160,
            requiresSoftwareInput = false,
        )
        val frame = StackPlan.fullFrameFor(stage)
        assertEquals(AuxFrame.identity(200, 160), frame)
        assertTrue(frame.isIdentity)
    }

    @Test
    fun identityAuxFrameLeavesStrokesAndPosesUntouched() {
        val frame = AuxFrame.identity(640, 480)
        assertTrue(frame.isIdentity)
        val stroke = BrushStroke(
            points = listOf(Point2D(0.25, 0.75)),
            size = 0.08,
            flow = 0.6,
            hardness = 0.4,
            eraser = true,
        )
        val sameStroke = frame.transformStroke(stroke)
        assertEquals(stroke, sameStroke)
        assertEquals(listOf(stroke), frame.transformStrokes(listOf(stroke)))
        val pose = FacePose(cx = 0.4, cy = 0.45, rx = 0.2, ry = 0.28)
        assertEquals(pose, frame.transformFacePose(pose))
        assertNull(frame.transformFacePose(null))
    }

    @Test
    fun tileAuxFrameRemapsNormalizedStrokesIntoLocalTileSpace() {
        val frame = AuxFrame.tile(
            frameWidth = 1000,
            frameHeight = 800,
            originX = 200,
            originY = 100,
            tileWidth = 400,
            tileHeight = 300,
        )
        assertEquals(AuxFrame(1000, 800, 200, 100, 400, 300), frame)
        assertFalse(frame.isIdentity)

        val stroke = BrushStroke(
            points = listOf(Point2D(0.5, 0.5), Point2D(0.25, 0.75)),
            size = 0.1,
            flow = 0.8,
            hardness = 0.5,
            eraser = false,
        )
        val mapped = frame.transformStroke(stroke)
        assertEquals(2, mapped.points.size)
        // x = (0.5 * 1000 - 200) / 400 = 0.75; y = (0.5 * 800 - 100) / 300 = 1.0
        assertEquals(0.75, mapped.points[0].x, 1e-9)
        assertEquals(1.0, mapped.points[0].y, 1e-9)
        // x = (0.25 * 1000 - 200) / 400 = 0.125; y = (0.75 * 800 - 100) / 300 = 1.666...
        assertEquals(0.125, mapped.points[1].x, 1e-9)
        assertEquals(1.6666666666666667, mapped.points[1].y, 1e-9)
        // size scales by min(frame)/min(tile) = 800 / 300.
        assertEquals(0.1 * 800.0 / 300.0, mapped.size, 1e-9)
        assertEquals(stroke.flow, mapped.flow, 0.0)
        assertEquals(stroke.hardness, mapped.hardness, 0.0)
        assertEquals(stroke.eraser, mapped.eraser)

        val mappedList = frame.transformStrokes(listOf(stroke))
        assertEquals(listOf(mapped), mappedList)
    }

    @Test
    fun tileAuxFrameRemapsFacePoseIntoLocalTileSpace() {
        val frame = AuxFrame.tile(
            frameWidth = 1000,
            frameHeight = 800,
            originX = 200,
            originY = 100,
            tileWidth = 400,
            tileHeight = 300,
        )
        val pose = FacePose(cx = 0.5, cy = 0.5, rx = 0.25, ry = 0.3)
        val mapped = frame.transformFacePose(pose)!!
        assertEquals(0.75, mapped.cx, 1e-9)
        assertEquals(1.0, mapped.cy, 1e-9)
        // rx scales by frameWidth/tileWidth = 1000 / 400; ry by 800 / 300.
        assertEquals(0.25 * 1000.0 / 400.0, mapped.rx, 1e-9)
        assertEquals(0.3 * 800.0 / 300.0, mapped.ry, 1e-9)
        assertNull(frame.transformFacePose(null))
    }

    @Test
    fun resizedNodeWithoutOriginIsStillNonIdentity() {
        val frame = AuxFrame(
            frameWidth = 1000,
            frameHeight = 800,
            originX = 0,
            originY = 0,
            nodeWidth = 500,
            nodeHeight = 400,
        )
        assertFalse(frame.isIdentity)
        val stroke = BrushStroke(
            points = listOf(Point2D(0.5, 0.5)),
            size = 0.1,
            flow = 1.0,
            hardness = 1.0,
            eraser = false,
        )
        val mapped = frame.transformStroke(stroke)
        assertEquals(1.0, mapped.points[0].x, 1e-9)
        assertEquals(1.0, mapped.points[0].y, 1e-9)
        assertEquals(0.2, mapped.size, 1e-9)
    }

    @Test
    fun maskStrokeJsonParsingMatchesAuxFrameInput() {
        val strokes = listOf(
            mapOf(
                "points" to listOf(mapOf("x" to 0.5, "y" to 0.25)),
                "size" to 0.12,
                "flow" to 0.7,
                "hardness" to 0.3,
                "eraser" to true,
            ),
            emptyMap<String, Any?>(),
        ).map { BrushStroke.fromJson(it) }
        val first = strokes[0]
        assertEquals(listOf(Point2D(0.5, 0.25)), first.points)
        assertEquals(0.12, first.size, 0.0)
        assertEquals(0.7, first.flow, 0.0)
        assertEquals(0.3, first.hardness, 0.0)
        assertTrue(first.eraser)
        val second = strokes[1]
        assertTrue(second.points.isEmpty())
        assertEquals(0.0, second.size, 0.0)
        assertEquals(0.0, second.flow, 0.0)
        assertEquals(0.0, second.hardness, 0.0)
        assertFalse(second.eraser)
    }

    @Test
    fun layerMaskDoesNotAffectStagePlanning() {
        val masked = EditLayer(
            id = "m1",
            tool = "brush",
            params = mapOf(
                "strokes" to listOf(
                    mapOf(
                        "points" to listOf(mapOf("x" to 0.5, "y" to 0.5)),
                        "size" to 0.2,
                        "flow" to 1.0,
                        "hardness" to 0.5,
                        "eraser" to false,
                    ),
                ),
            ),
            mask = LayerMask(inverted = true),
        )
        val stages = StackPlan.planStages(listOf(masked, layer("vignette")), 640, 480)
        assertEquals(1, stages.size)
        assertEquals(2, stages[0].passes.size)
        assertEquals("brush", stages[0].passes[0].layer.tool)
        assertEquals("vignette", stages[0].passes[1].layer.tool)
    }
}
