package app.colorcrop.editor.engine.export

import app.colorcrop.editor.engine.export.ExportPlanner.PixelRect
import app.colorcrop.editor.engine.export.ExportPlanner.PrefixMode
import app.colorcrop.editor.engine.export.ExportPlanner.TileRect
import app.colorcrop.editor.engine.math.SizeI
import app.colorcrop.editor.engine.model.CompactFixtures
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.JsonMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max

class ExportPlannerTest {

    private fun layer(
        tool: String,
        params: JsonMap = emptyMap(),
        enabled: Boolean = true,
    ): EditLayer = CompactFixtures.layer(tool = tool, params = params, enabled = enabled)

    private fun crop(
        right: Double = 1.0,
        bottom: Double = 1.0,
        rotate90: Int = 0,
        enabled: Boolean = true,
    ): EditLayer = layer(
        "crop",
        mapOf(
            "left" to 0.0,
            "top" to 0.0,
            "right" to right,
            "bottom" to bottom,
            "rotate90" to rotate90,
        ),
        enabled = enabled,
    )

    private fun expand(
        left: Double = 0.0,
        right: Double = 0.0,
        top: Double = 0.0,
        bottom: Double = 0.0,
        enabled: Boolean = true,
    ): EditLayer = layer(
        "expand",
        mapOf("left" to left, "right" to right, "top" to top, "bottom" to bottom),
        enabled = enabled,
    )

    @Test
    fun directPathWhenEveryStageFits() {
        val plan = ExportPlanner.plan(
            sourceWidth = 1000,
            sourceHeight = 800,
            layers = listOf(layer("tuneImage"), layer("vignette")),
        )
        assertTrue(plan.directPath)
        assertFalse(plan.isTiled)
        assertEquals(PrefixMode.NONE, plan.prefixMode)
        assertEquals(0, plan.prefixLayerCount)
        assertEquals(SizeI(1000, 800), plan.outputSize)
        assertEquals(SizeI(1000, 800), plan.prefixInputSize)
        assertEquals(SizeI(1000, 800), plan.prefixOutputSize)
        assertEquals(1.0, plan.prefixScale, 0.0)
        assertEquals(ExportPlanner.MAX_SAFE_TEXTURE, plan.maxSafe)
        assertTrue(plan.tiles.isEmpty())
    }

    @Test
    fun directPathHonoursDeviceTextureLimit() {
        // Exactly at the limit still takes the direct path.
        val atLimit = ExportPlanner.plan(4096, 4096, listOf(layer("tuneImage")), deviceMaxTextureSize = 4096)
        assertTrue(atLimit.directPath)
        assertEquals(4096, atLimit.maxSafe)

        // Lower device limit forces tiling even for a modest source.
        val capped = ExportPlanner.plan(1200, 900, listOf(layer("tuneImage")), deviceMaxTextureSize = 1024)
        assertFalse(capped.directPath)
        assertEquals(1024, capped.maxSafe)
        assertTrue(capped.tiles.isNotEmpty())
        assertEquals(SizeI(1200, 900), capped.outputSize)
    }

    @Test
    fun maxSafeIsCappedAtSafeguard() {
        val plan = ExportPlanner.plan(1000, 800, emptyList(), deviceMaxTextureSize = 16384)
        assertEquals(ExportPlanner.MAX_SAFE_TEXTURE, plan.maxSafe)
        assertTrue(plan.directPath)

        val tiny = ExportPlanner.plan(1000, 800, listOf(layer("tuneImage")), deviceMaxTextureSize = 512)
        assertEquals(512, tiny.maxSafe)
        assertFalse(tiny.directPath)
    }

    @Test
    fun tiledWithoutGeometryPrefixSamplesFullResSource() {
        val plan = ExportPlanner.plan(6000, 4000, listOf(layer("tuneImage"), layer("vignette")))
        assertFalse(plan.directPath)
        assertEquals(PrefixMode.NONE, plan.prefixMode)
        assertEquals(0, plan.prefixLayerCount)
        assertEquals(SizeI(6000, 4000), plan.outputSize)
        assertEquals(SizeI(6000, 4000), plan.prefixInputSize)
        assertEquals(SizeI(6000, 4000), plan.prefixOutputSize)
        assertEquals(1.0, plan.prefixScale, 0.0)
        assertTrue(plan.tiles.size > 1)
        assertTilesCoverOutput(plan)
        for (tile in plan.tiles) {
            assertTrue(tile.sourceX >= 0 && tile.sourceY >= 0)
            assertTrue(tile.sourceX + tile.sourceWidth <= plan.outputSize.width)
            assertTrue(tile.sourceY + tile.sourceHeight <= plan.outputSize.height)
            assertTrue(tile.sourceWidth <= plan.maxSafe)
            assertTrue(tile.sourceHeight <= plan.maxSafe)
            assertTrue(tile.coreCropX >= 0 && tile.coreCropY >= 0)
            assertTrue(tile.coreCropX + tile.outputWidth <= tile.sourceWidth)
            assertTrue(tile.coreCropY + tile.outputHeight <= tile.sourceHeight)
        }
        // NONE mode maps tile frame coordinates straight to source pixels.
        assertEquals(PixelRect(0, 0, 4032, 4000), plan.prefixSourceRect(plan.tiles.first()))
    }

    @Test
    fun forceTilingUsesNoprefixSingleTileForFullFrame() {
        val plan = ExportPlanner.plan(
            sourceWidth = 800,
            sourceHeight = 600,
            layers = listOf(layer("tuneImage")),
            deviceMaxTextureSize = 4096,
            forceTiling = true,
        )
        assertFalse(plan.directPath)
        assertEquals(PrefixMode.NONE, plan.prefixMode)
        assertEquals(1, plan.tiles.size)
        val tile = plan.tiles.first()
        assertEquals(TileRect(0, 0, 800, 600, 0, 0, 800, 600), tile)
    }

    @Test
    fun geometryPrefixIncludesLayersThroughLastGeometryTool() {
        val enabled = listOf(
            crop(right = 0.5, bottom = 0.5),
            layer("tuneImage"),
            layer("perspective"),
            layer("vignette"),
        )
        val plan = ExportPlanner.plan(
            sourceWidth = 3000,
            sourceHeight = 2000,
            layers = enabled,
            deviceMaxTextureSize = 4096,
            forceTiling = true,
        )
        assertEquals(3, plan.prefixLayerCount)
        assertEquals(PrefixMode.EXACT, plan.prefixMode)
        assertEquals(SizeI(3000, 2000), plan.prefixInputSize)
        assertEquals(SizeI(1500, 1000), plan.prefixOutputSize)
        assertEquals(SizeI(1500, 1000), plan.outputSize)
        assertEquals(1.0, plan.prefixScale, 0.0)
        assertEquals(3, ExportPlanner.geometryPrefixCount(enabled))
    }

    @Test
    fun geometryPrefixCountsDisabledLayersAway() {
        val layers = listOf(
            layer("tuneImage"),
            crop(right = 0.5, enabled = false),
            layer("perspective"),
            layer("expand", mapOf("right" to 20.0, "bottom" to 20.0)),
            layer("headPose"),
            layer("grainyFilm"),
        )
        // tuneImage, perspective, expand, headPose (disabled crop ignored, grainyFilm after last geometry).
        assertEquals(4, ExportPlanner.geometryPrefixCount(layers))

        val disabledPrefix = listOf(
            layer("tuneImage"),
            layer("perspective", enabled = false),
            layer("vignette"),
        )
        assertEquals(0, ExportPlanner.geometryPrefixCount(disabledPrefix))
        val plan = ExportPlanner.plan(
            sourceWidth = 5000,
            sourceHeight = 4000,
            layers = disabledPrefix,
        )
        // Disabled perspective is ignored entirely.
        assertEquals(PrefixMode.NONE, plan.prefixMode)
        assertEquals(0, plan.prefixLayerCount)
        assertEquals(SizeI(5000, 4000), plan.outputSize)
    }

    @Test
    fun geometryPrefixCountHandlesEveryGeometryTool() {
        assertEquals(0, ExportPlanner.geometryPrefixCount(emptyList()))
        assertEquals(0, ExportPlanner.geometryPrefixCount(listOf(layer("tuneImage"))))
        assertEquals(1, ExportPlanner.geometryPrefixCount(listOf(crop())))
        assertEquals(1, ExportPlanner.geometryPrefixCount(listOf(layer("perspective"))))
        assertEquals(1, ExportPlanner.geometryPrefixCount(listOf(expand(right = 10.0))))
        assertEquals(1, ExportPlanner.geometryPrefixCount(listOf(layer("headPose"))))
        assertEquals(
            4,
            ExportPlanner.geometryPrefixCount(
                listOf(layer("tuneImage"), layer("perspective"), crop(), layer("headPose"), layer("vignette")),
            ),
        )
        for (tool in listOf("crop", "perspective", "expand", "headPose")) {
            assertTrue(tool, ExportPlanner.PREFIX_GEOMETRY_TOOLS.contains(tool))
        }
    }

    @Test
    fun oversizedSourceWithGeometryPrefixUsesProxy() {
        val layers = listOf(
            crop(right = 0.5, bottom = 0.5),
            layer("tuneImage"),
            layer("perspective"),
            layer("vignette"),
        )
        val plan = ExportPlanner.plan(6000, 4000, layers)
        assertFalse(plan.directPath)
        assertEquals(PrefixMode.PROXY, plan.prefixMode)
        assertEquals(3, plan.prefixLayerCount)
        assertEquals(SizeI(3000, 2000), plan.outputSize)
        assertTrue(plan.prefixScale > 0.0 && plan.prefixScale <= 1.0)
        assertEquals(SizeI(4096, 2731), plan.prefixInputSize)
        assertEquals(SizeI(2048, 1366), plan.prefixOutputSize)
        assertTrue(plan.prefixInputSize.width <= plan.maxSafe)
        assertTrue(plan.prefixInputSize.height <= plan.maxSafe)
        assertTrue(plan.prefixOutputSize.width <= plan.maxSafe)
        assertTrue(plan.prefixOutputSize.height <= plan.maxSafe)
        assertTilesCoverOutput(plan)
    }

    @Test
    fun expandPastLimitTriggersProxyThatFitsEveryStage() {
        val layers = listOf(expand(right = 50.0, bottom = 50.0), layer("vignette"))
        val plan = ExportPlanner.plan(3000, 2000, layers)
        assertFalse(plan.directPath)
        assertEquals(PrefixMode.PROXY, plan.prefixMode)
        assertEquals(1, plan.prefixLayerCount)
        assertEquals(SizeI(4500, 3000), plan.outputSize)
        assertTrue(plan.prefixScale < 1.0)
        assertTrue(plan.prefixInputSize.width <= plan.maxSafe)
        assertTrue(plan.prefixInputSize.height <= plan.maxSafe)
        assertTrue(plan.prefixOutputSize.width <= plan.maxSafe)
        assertTrue(plan.prefixOutputSize.height <= plan.maxSafe)
        // The proxy expand output keeps the full output aspect ratio (within rounding).
        val aspectOut = plan.outputSize.width.toDouble() / plan.outputSize.height
        val aspectPre = plan.prefixOutputSize.width.toDouble() / plan.prefixOutputSize.height
        assertEquals(aspectOut, aspectPre, 0.01)
        assertTilesCoverOutput(plan)
    }

    @Test
    fun chooseProxyScaleFitsLargeExpand() {
        val prefix = listOf(expand(right = 100.0, bottom = 100.0))
        val scale = ExportPlanner.chooseProxyScale(8000, 6000, prefix, 4096)
        assertEquals(0.256, scale, 1e-9)
        val input = SizeI(
            max(1, kotlin.math.floor(8000 * scale + 0.5).toInt()),
            max(1, kotlin.math.floor(6000 * scale + 0.5).toInt()),
        )
        assertEquals(SizeI(2048, 1536), input)
        val out = ExportPlanner.dimensionsThrough(input, prefix)
        assertEquals(SizeI(4096, 3072), out)
        assertTrue(max(out.width, out.height) <= 4096)
    }

    @Test
    fun chooseProxyScaleNeverUpscalesAndFitsEveryIntermediate() {
        val prefix = listOf(
            expand(right = 400.0, bottom = 400.0),
            crop(right = 0.5, bottom = 0.5),
        )
        val scale = ExportPlanner.chooseProxyScale(4000, 3000, prefix, 500)
        assertTrue(scale > 0.0 && scale <= 1.0)
        var current = SizeI(
            max(1, kotlin.math.floor(4000 * scale + 0.5).toInt()),
            max(1, kotlin.math.floor(3000 * scale + 0.5).toInt()),
        )
        assertTrue(max(current.width, current.height) <= 500)
        for (l in prefix) {
            current = ExportPlanner.dimensionsThrough(current, listOf(l))
            assertTrue("overshoot ${current.width}x${current.height}", max(current.width, current.height) <= 500)
        }
        // A small source is never upscaled.
        assertEquals(1.0, ExportPlanner.chooseProxyScale(300, 200, prefix, 4096), 0.0)
    }

    @Test
    fun tileBodyAndPadMath() {
        assertEquals(3968, ExportPlanner.tileBodyFor(4096))
        assertEquals(64, ExportPlanner.tilePadFor(4096))
        assertEquals(384, ExportPlanner.tileBodyFor(512))
        assertEquals(64, ExportPlanner.tilePadFor(512))
        // 300 - 128 < 256 so the body takes the whole limit and pad shrinks to 0.
        assertEquals(300, ExportPlanner.tileBodyFor(300))
        assertEquals(0, ExportPlanner.tilePadFor(300))
        // 400 - 128 = 272 >= 256 keeps full padding.
        assertEquals(272, ExportPlanner.tileBodyFor(400))
        assertEquals(64, ExportPlanner.tilePadFor(400))
        // 384 - 128 = 256 boundary keeps full padding.
        assertEquals(256, ExportPlanner.tileBodyFor(384))
        assertEquals(64, ExportPlanner.tilePadFor(384))
        // 383 - 128 = 255 < 256 falls back to full limit, no room for pad.
        assertEquals(383, ExportPlanner.tileBodyFor(383))
        assertEquals(0, ExportPlanner.tilePadFor(383))
    }

    @Test
    fun buildTileGridPartitionsFrameWithPaddedOverlap() {
        val tiles = ExportPlanner.buildTileGrid(1000, 700, tileBody = 400, pad = 64)
        assertEquals(6, tiles.size)
        assertEquals(
            TileRect(sourceX = 0, sourceY = 0, sourceWidth = 464, sourceHeight = 464, outputX = 0, outputY = 0, outputWidth = 400, outputHeight = 400),
            tiles[0],
        )
        // Interior tile: 64 px pad on both axes, core offset 64.
        assertEquals(
            TileRect(sourceX = 336, sourceY = 0, sourceWidth = 528, sourceHeight = 464, outputX = 400, outputY = 0, outputWidth = 400, outputHeight = 400),
            tiles[1],
        )
        assertEquals(64, tiles[1].coreCropX)
        // Edge tile is clamped to the frame.
        val lastCol = tiles[2]
        assertEquals(800, lastCol.outputX)
        assertEquals(200, lastCol.outputWidth)
        assertEquals(736, lastCol.sourceX)
        assertEquals(264, lastCol.sourceWidth)
        assertEquals(64, lastCol.coreCropX)
        assertEquals(lastCol.sourceWidth, lastCol.coreCropX + lastCol.outputWidth)
        // Last row is 300 px tall, still padded at the top edge.
        val bottomLeft = tiles[3]
        assertEquals(0, bottomLeft.outputX)
        assertEquals(400, bottomLeft.outputY)
        assertEquals(300, bottomLeft.outputHeight)
        assertEquals(336, bottomLeft.sourceY)
        assertEquals(364, bottomLeft.sourceHeight)
        assertEquals(64, bottomLeft.coreCropY)
        assertEquals(bottomLeft.sourceHeight, bottomLeft.coreCropY + bottomLeft.outputHeight)

        // Tiles cover the frame exactly once, with no overlap in core regions.
        val covered = BooleanArray(1000 * 700)
        for (tile in tiles) {
            for (y in tile.outputY until tile.outputY + tile.outputHeight) {
                for (x in tile.outputX until tile.outputX + tile.outputWidth) {
                    val idx = y * 1000 + x
                    assertFalse("pixel $x,$y covered twice", covered[idx])
                    covered[idx] = true
                }
            }
        }
        assertTrue(covered.all { it })
    }

    @Test
    fun buildTileGridClampsSmallFrames() {
        val tiles = ExportPlanner.buildTileGrid(120, 80, tileBody = 400, pad = 64)
        assertEquals(1, tiles.size)
        assertEquals(TileRect(0, 0, 120, 80, 0, 0, 120, 80), tiles.first())
        // Degenerate inputs still produce a valid one-pixel tile.
        val degenerate = ExportPlanner.buildTileGrid(0, 0, tileBody = 0, pad = -5)
        assertEquals(TileRect(0, 0, 1, 1, 0, 0, 1, 1), degenerate.first())
    }

    @Test
    fun planTilesNeverExceedMaxSafeAcrossLimits() {
        val cases = listOf(
            Triple(6000, 4000, 4096),
            Triple(1500, 1000, 512),
            Triple(1200, 900, 300),
            Triple(4097, 1000, 4096),
        )
        for ((w, h, maxSafe) in cases) {
            val plan = ExportPlanner.plan(w, h, listOf(layer("tuneImage")), deviceMaxTextureSize = maxSafe)
            assertFalse("${w}x$h@$maxSafe should tile", plan.directPath)
            assertTrue(plan.tiles.isNotEmpty())
            assertTilesCoverOutput(plan)
            for (tile in plan.tiles) {
                assertTrue("tile source w ${tile.sourceWidth} > $maxSafe", tile.sourceWidth <= plan.maxSafe)
                assertTrue("tile source h ${tile.sourceHeight} > $maxSafe", tile.sourceHeight <= plan.maxSafe)
                assertTrue(tile.sourceWidth > 0 && tile.sourceHeight > 0)
                assertTrue(tile.outputWidth > 0 && tile.outputHeight > 0)
            }
        }
    }

    @Test
    fun planOutputSizesFollowCropRotateExpand() {
        val rotated = ExportPlanner.plan(
            4000,
            3000,
            listOf(crop(right = 0.5, bottom = 0.5, rotate90 = 1)),
        )
        // Rotate swaps to 3000x4000, then 50% crop -> 1500x2000.
        assertEquals(SizeI(1500, 2000), rotated.outputSize)
        assertTrue(rotated.directPath)

        val expanded = ExportPlanner.plan(
            1000,
            800,
            listOf(expand(left = 10.0, right = 10.0, top = 5.0, bottom = 5.0)),
        )
        assertEquals(SizeI(1200, 880), expanded.outputSize)
        assertTrue(expanded.directPath)
    }

    @Test
    fun dimensionsThroughAppliesLayersInOrder() {
        val layers = listOf(
            crop(right = 0.5, bottom = 0.5),
            expand(left = 10.0, right = 10.0, top = 0.0, bottom = 0.0),
        )
        // 1000x800 -> crop 500x400 -> expand width by 20% = 600x400.
        assertEquals(SizeI(600, 400), ExportPlanner.dimensionsThrough(SizeI(1000, 800), layers))
        assertEquals(SizeI(1000, 800), ExportPlanner.dimensionsThrough(SizeI(1000, 800), emptyList()))
    }

    @Test
    fun prefixSourceRectIdentityForExactPrefix() {
        val plan = ExportPlanner.ExportPlan(
            outputSize = SizeI(1000, 500),
            maxSafe = 4096,
            directPath = false,
            prefixMode = PrefixMode.EXACT,
            prefixLayerCount = 1,
            prefixInputSize = SizeI(1000, 500),
            prefixOutputSize = SizeI(1000, 500),
            prefixScale = 1.0,
            tiles = emptyList(),
        )
        val tile = TileRect(10, 20, 300, 200, 40, 60, 200, 100)
        assertEquals(PixelRect(10, 20, 310, 220), plan.prefixSourceRect(tile))
    }

    @Test
    fun prefixSourceRectScalesProxyAndStaysInBounds() {
        val plan = ExportPlanner.ExportPlan(
            outputSize = SizeI(1000, 500),
            maxSafe = 512,
            directPath = false,
            prefixMode = PrefixMode.PROXY,
            prefixLayerCount = 1,
            prefixInputSize = SizeI(500, 250),
            prefixOutputSize = SizeI(500, 250),
            prefixScale = 0.5,
            tiles = emptyList(),
        )
        val tile = TileRect(0, 0, 333, 200, 0, 0, 333, 200)
        assertEquals(PixelRect(0, 0, 166, 100), plan.prefixSourceRect(tile))

        // Tiny regions still map to at least one prefix pixel.
        val tiny = TileRect(0, 0, 1, 1, 0, 0, 1, 1)
        assertEquals(PixelRect(0, 0, 1, 1), plan.prefixSourceRect(tiny))

        // Right/bottom edge clamps to the prefix bitmap bounds.
        val edge = TileRect(995, 495, 5, 5, 995, 495, 5, 5)
        assertEquals(PixelRect(497, 247, 500, 250), plan.prefixSourceRect(edge))
    }

    @Test
    fun tileContextMapsTileIntoFullFrame() {
        val tile = TileRect(64, 128, 528, 464, 128, 192, 400, 400)
        val ctx = ExportPlanner.tileContext(tile, SizeI(1000, 700))
        assertEquals(528, ctx.width)
        assertEquals(464, ctx.height)
        assertEquals(528, ctx.inputWidth)
        assertEquals(464, ctx.inputHeight)
        assertEquals(1000, ctx.fullWidth)
        assertEquals(700, ctx.fullHeight)
        assertEquals(64, ctx.tileOriginX)
        assertEquals(128, ctx.tileOriginY)
        val bounds = ctx.tileBounds()
        assertEquals(0.064f, bounds[0], 1e-6f)
        assertEquals(128f / 700f, bounds[1], 1e-6f)
        assertEquals(0.528f, bounds[2], 1e-6f)
        assertEquals(464f / 700f, bounds[3], 1e-6f)

        val resizedInput = ExportPlanner.tileContext(tile, SizeI(1000, 700), inputWidth = 300, inputHeight = 200)
        assertEquals(300, resizedInput.inputWidth)
        assertEquals(200, resizedInput.inputHeight)
    }

    @Test
    fun fullContextSupportsDistinctInputDimensions() {
        val ctx = ExportPlanner.fullContext(800, 600, inputWidth = 400, inputHeight = 300)
        assertEquals(800, ctx.width)
        assertEquals(600, ctx.height)
        assertEquals(400, ctx.inputWidth)
        assertEquals(300, ctx.inputHeight)
        assertEquals(800, ctx.fullWidth)
        assertEquals(600, ctx.fullHeight)
        assertEquals(0, ctx.tileOriginX)
        assertEquals(0, ctx.tileOriginY)
    }

    private fun assertTilesCoverOutput(plan: ExportPlanner.ExportPlan) {
        val w = plan.outputSize.width
        val h = plan.outputSize.height
        assertTrue("output must be positive", w > 0 && h > 0)
        assertEquals(
            "tile core areas must sum to output area",
            w.toLong() * h.toLong(),
            plan.tiles.sumOf { it.outputWidth.toLong() * it.outputHeight.toLong() },
        )
        for (tile in plan.tiles) {
            assertTrue(tile.outputX >= 0 && tile.outputY >= 0)
            assertTrue(tile.outputX + tile.outputWidth <= w)
            assertTrue(tile.outputY + tile.outputHeight <= h)
            assertTrue(tile.sourceX <= tile.outputX && tile.sourceY <= tile.outputY)
            assertTrue(tile.sourceX + tile.sourceWidth >= tile.outputX + tile.outputWidth)
            assertTrue(tile.sourceY + tile.sourceHeight >= tile.outputY + tile.outputHeight)
            assertEquals(tile.outputX - tile.sourceX, tile.coreCropX)
            assertEquals(tile.outputY - tile.sourceY, tile.coreCropY)
            assertTrue(tile.sourceWidth <= plan.maxSafe)
            assertTrue(tile.sourceHeight <= plan.maxSafe)
        }
        // Core rows/columns are non-overlapping and contiguous.
        val rows = plan.tiles.groupBy { it.outputY }.toSortedMap()
        var nextY = 0
        for ((y, rowTiles) in rows) {
            assertEquals(nextY, y)
            val rowHeight = rowTiles.first().outputHeight
            assertTrue(rowTiles.all { it.outputHeight == rowHeight })
            val cols = rowTiles.sortedBy { it.outputX }
            var nextX = 0
            for (tile in cols) {
                assertEquals(nextX, tile.outputX)
                nextX += tile.outputWidth
            }
            assertEquals(w, nextX)
            nextY += rowHeight
        }
        assertEquals(h, nextY)
    }

    @Test
    fun tileUnionCoversWholeOutputWithoutGaps() {
        val plan = ExportPlanner.plan(2500, 1900, listOf(layer("tuneImage")), deviceMaxTextureSize = 1024)
        val tiles = plan.tiles
        val coverage = IntArray(plan.outputSize.width * plan.outputSize.height)
        for (tile in tiles) {
            for (y in tile.outputY until tile.outputY + tile.outputHeight) {
                for (x in tile.outputX until tile.outputX + tile.outputWidth) {
                    coverage[y * plan.outputSize.width + x]++
                }
            }
        }
        assertTrue(coverage.all { it == 1 })
    }
}
