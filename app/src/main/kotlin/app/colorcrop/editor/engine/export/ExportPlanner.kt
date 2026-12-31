package app.colorcrop.editor.engine.export

import app.colorcrop.editor.engine.gpu.StackGeometry
import app.colorcrop.editor.engine.gpu.ToolRenderContext
import app.colorcrop.editor.engine.math.SizeI
import app.colorcrop.editor.engine.model.EditLayer
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin export planning math (JVM-testable, no Android runtime deps).
 *
 * Port of `web/src/engine/export.ts` tiling logic adapted to Android's
 * stage-by-stage `HardwareRenderer` + `ImageReader` exporter.
 *
 * Planning rules:
 * - `maxSafe` = min(device max texture size, 4096) — hard cap for every GPU
 *   surface (stage node bounds and ImageReader buffers).
 * - **Direct path**: source and every intermediate layer output (including the
 *   final output) fit inside `maxSafe`. Every stage renders sequentially at
 *   exact full resolution, geometry layers included.
 * - **Tiled path**: the frame is split into overlapping tiles over the final
 *   output dimensions. Tile pad = 64 px on every interior edge; `tileBody` is
 *   the inner tile area (`max(256, maxSafe - 2 * pad)` when it fits, otherwise
 *   `maxSafe`).
 *   - All layers up to and including the last geometry-prefix layer
 *     (`crop`, `perspective`, `expand`, `headPose`) are pre-baked once into a
 *     prefix bitmap. When the source and every prefix intermediate dimension
 *     fit `maxSafe` the prefix is baked at `EXACT` full resolution; otherwise
 *     the source is uniformly downscaled (`PROXY`) so every prefix stage fits
 *     `maxSafe`, and the suffix tiles sample the proxy proportionally.
 *   - When there is no geometry-prefix layer the tile source is the decoded
 *     full-resolution source itself (`NONE`).
 *   - Every remaining (`suffix`) layer is non-geometry and is rendered per tile
 *     with `ToolRenderContext` whose pass dimensions are the tile
 *     (`sourceWidth × sourceHeight`), full frame = output size and tile origin
 *     = tile source origin, matching the tile-aware Batch A/B shaders.
 */
object ExportPlanner {

    /** Overlap on each tile edge (px) — matches web export. */
    const val TILE_PAD = 64

    /** Minimum inner tile body (px) to avoid degenerate tiny tiles. */
    const val MIN_TILE_BODY = 256

    /** Absolute GPU texture size cap (safeguard against 8192+ limits and OOM). */
    const val MAX_SAFE_TEXTURE = 4096

    /**
     * Tools that must be pre-baked full-frame before tiling: dimension-changing
     * tools plus full-frame warps/homographies whose coordinates span the whole
     * frame.
     */
    val PREFIX_GEOMETRY_TOOLS: Set<String> = setOf("crop", "perspective", "expand", "headPose")

    /** How the pre-baked prefix bitmap relates to the full-resolution frame. */
    enum class PrefixMode {
        /** No prefix layers; tiles sample the full-res source directly. */
        NONE,
        /** Prefix baked at exact full resolution (prefix size == output frame). */
        EXACT,
        /** Source/proxy downscaled so every prefix stage fits [ExportPlan.maxSafe]. */
        PROXY,
    }

    /** Integer pixel rectangle (half-open right/bottom). */
    data class PixelRect(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    /** One tile in the export grid (output/frame coordinates, top-down). */
    data class TileRect(
        /** Padded frame region rendered for this tile (input/tile-local bounds). */
        val sourceX: Int,
        val sourceY: Int,
        val sourceWidth: Int,
        val sourceHeight: Int,
        /** Core output region written into the final image (no pad). */
        val outputX: Int,
        val outputY: Int,
        val outputWidth: Int,
        val outputHeight: Int,
    ) {
        /** Core crop offset inside the rendered tile. */
        val coreCropX: Int get() = outputX - sourceX
        val coreCropY: Int get() = outputY - sourceY
    }

    /**
     * Complete render plan for one export.
     *
     * @property outputSize Final oriented output dimensions.
     * @property maxSafe Effective texture cap used by this plan.
     * @property directPath True when a single full-res pass sequence fits.
     * @property prefixMode How the tiled prefix is produced (NONE when direct).
     * @property prefixLayerCount Number of enabled layers included in the pre-baked prefix.
     * @property prefixInputSize Dimensions the source must be decoded/scaled to
     *   before the prefix stages (full source size for NONE/EXACT, scaled proxy
     *   size for PROXY; always the source size on the direct path).
     * @property prefixOutputSize Dimensions of the pre-baked prefix bitmap (full or proxy).
     * @property prefixScale Uniform proxy scale (1.0 for NONE/EXACT).
     * @property tiles Overlapping tile grid over [outputSize] (empty on direct path).
     */
    data class ExportPlan(
        val outputSize: SizeI,
        val maxSafe: Int,
        val directPath: Boolean,
        val prefixMode: PrefixMode,
        val prefixLayerCount: Int,
        val prefixInputSize: SizeI,
        val prefixOutputSize: SizeI,
        val prefixScale: Double,
        val tiles: List<TileRect>,
    ) {
        val isTiled: Boolean get() = !directPath

        /**
         * Maps a tile's padded frame region onto [prefixOutputSize] bitmap
         * pixels. For NONE/EXACT (prefix == frame) this is the identity.
         */
        fun prefixSourceRect(tile: TileRect): PixelRect {
            val outW = max(1, outputSize.width)
            val outH = max(1, outputSize.height)
            val preW = max(1, prefixOutputSize.width)
            val preH = max(1, prefixOutputSize.height)
            if (prefixMode != PrefixMode.PROXY && preW == outW && preH == outH) {
                return PixelRect(
                    left = tile.sourceX,
                    top = tile.sourceY,
                    right = tile.sourceX + tile.sourceWidth,
                    bottom = tile.sourceY + tile.sourceHeight,
                )
            }
            val left = (tile.sourceX.toLong() * preW / outW).toInt().coerceIn(0, preW - 1)
            val top = (tile.sourceY.toLong() * preH / outH).toInt().coerceIn(0, preH - 1)
            val right = ((tile.sourceX + tile.sourceWidth).toLong() * preW / outW).toInt()
                .coerceIn(left + 1, preW)
            val bottom = ((tile.sourceY + tile.sourceHeight).toLong() * preH / outH).toInt()
                .coerceIn(top + 1, preH)
            return PixelRect(left, top, right, bottom)
        }
    }

    /**
     * Plans the full-resolution export render.
     *
     * @param forceTiling force the tiled path even when every stage fits
     *   [deviceMaxTextureSize] (used for tiled-export seam tests and to verify
     *   the EXACT/NONE prefix paths on modest images).
     */
    fun plan(
        sourceWidth: Int,
        sourceHeight: Int,
        layers: List<EditLayer>,
        deviceMaxTextureSize: Int = MAX_SAFE_TEXTURE,
        forceTiling: Boolean = false,
    ): ExportPlan {
        val srcW = max(1, sourceWidth)
        val srcH = max(1, sourceHeight)
        val maxSafe = max(1, min(deviceMaxTextureSize, MAX_SAFE_TEXTURE))
        val enabled = layers.filter { it.enabled }
        val outputSize = StackGeometry.computeOutputDimensions(srcW, srcH, enabled)

        // Direct path: source, every intermediate stage output and the final
        // output fit within maxSafe.
        var curW = srcW
        var curH = srcH
        var allFit = curW <= maxSafe && curH <= maxSafe
        for (layer in enabled) {
            val next = StackGeometry.computeOutputDimensions(curW, curH, listOf(layer))
            curW = next.width
            curH = next.height
            if (curW > maxSafe || curH > maxSafe) allFit = false
        }
        if (!forceTiling && allFit && outputSize.width <= maxSafe && outputSize.height <= maxSafe) {
            return ExportPlan(
                outputSize = outputSize,
                maxSafe = maxSafe,
                directPath = true,
                prefixMode = PrefixMode.NONE,
                prefixLayerCount = 0,
                prefixInputSize = SizeI(srcW, srcH),
                prefixOutputSize = SizeI(srcW, srcH),
                prefixScale = 1.0,
                tiles = emptyList(),
            )
        }

        val prefixCount = geometryPrefixCount(enabled)
        var prefixMode = PrefixMode.NONE
        var prefixScale = 1.0
        var prefixInputSize = SizeI(srcW, srcH)
        var prefixOutputSize = SizeI(srcW, srcH)

        if (prefixCount > 0) {
            val prefixLayers = enabled.subList(0, prefixCount)
            val exact = prefixFitsExact(srcW, srcH, prefixLayers, maxSafe)
            if (exact) {
                prefixMode = PrefixMode.EXACT
                prefixOutputSize = dimensionsThrough(SizeI(srcW, srcH), prefixLayers)
            } else {
                prefixMode = PrefixMode.PROXY
                prefixScale = chooseProxyScale(srcW, srcH, prefixLayers, maxSafe)
                prefixInputSize = SizeI(
                    max(1, kotlin.math.floor(srcW * prefixScale + 0.5).toInt()),
                    max(1, kotlin.math.floor(srcH * prefixScale + 0.5).toInt()),
                )
                prefixOutputSize = dimensionsThrough(prefixInputSize, prefixLayers)
            }
        }

        val tileBody = tileBodyFor(maxSafe)
        val tilePad = tilePadFor(maxSafe, tileBody)
        val tiles = buildTileGrid(outputSize.width, outputSize.height, tileBody, tilePad)

        return ExportPlan(
            outputSize = outputSize,
            maxSafe = maxSafe,
            directPath = false,
            prefixMode = prefixMode,
            prefixLayerCount = prefixCount,
            prefixInputSize = prefixInputSize,
            prefixOutputSize = prefixOutputSize,
            prefixScale = prefixScale,
            tiles = tiles,
        )
    }

    /**
     * Number of enabled layers up through the last prefix-geometry layer.
     * Disabled layers are ignored, both in the count and when finding the last
     * geometry layer.
     */
    fun geometryPrefixCount(enabledLayers: List<EditLayer>): Int {
        val enabled = enabledLayers.filter { it.enabled }
        var last = -1
        for (i in enabled.indices) {
            if (enabled[i].tool in PREFIX_GEOMETRY_TOOLS) last = i
        }
        return last + 1
    }

    /** Dimensions after applying [layers] to [start]. */
    fun dimensionsThrough(start: SizeI, layers: List<EditLayer>): SizeI {
        var cur = start
        for (layer in layers) {
            cur = StackGeometry.computeOutputDimensions(cur.width, cur.height, listOf(layer))
        }
        return cur
    }

    private fun prefixFitsExact(srcW: Int, srcH: Int, prefixLayers: List<EditLayer>, maxSafe: Int): Boolean {
        if (srcW > maxSafe || srcH > maxSafe) return false
        var cur = SizeI(srcW, srcH)
        for (layer in prefixLayers) {
            cur = StackGeometry.computeOutputDimensions(cur.width, cur.height, listOf(layer))
            if (cur.width > maxSafe || cur.height > maxSafe) return false
        }
        return true
    }

    /**
     * Largest uniform scale in (0, 1] so that the scaled source and every
     * prefix intermediate/output dimension fit inside [maxSafe].
     */
    fun chooseProxyScale(srcW: Int, srcH: Int, prefixLayers: List<EditLayer>, maxSafe: Int): Double {
        val longEdge = max(srcW, srcH)
        var scale = min(1.0, maxSafe.toDouble() / max(1, longEdge))
        var proxyInput = scaledSize(srcW, srcH, scale)
        var dims = dimensionsListThrough(proxyInput, prefixLayers)
        var overshoot = maxOf(
            proxyInput.width, proxyInput.height,
            dims.maxOf { max(it.width, it.height) },
        )
        var guard = 0
        while (overshoot > maxSafe && guard < 12) {
            scale *= maxSafe.toDouble() / overshoot.toDouble()
            scale = scale.coerceAtLeast(1e-6)
            proxyInput = scaledSize(srcW, srcH, scale)
            dims = dimensionsListThrough(proxyInput, prefixLayers)
            val nextOvershoot = maxOf(
                proxyInput.width, proxyInput.height,
                dims.maxOf { max(it.width, it.height) },
            )
            if (nextOvershoot >= overshoot) break
            overshoot = nextOvershoot
            guard++
        }
        // Final safety: shrink until every stage actually fits (rounding can
        // leave a residual +1 px at the clamp boundary).
        while (overshoot > maxSafe && guard < 40) {
            scale *= 0.985
            proxyInput = scaledSize(srcW, srcH, scale)
            dims = dimensionsListThrough(proxyInput, prefixLayers)
            overshoot = maxOf(proxyInput.width, proxyInput.height, dims.maxOf { max(it.width, it.height) })
            guard++
        }
        return scale.coerceIn(1e-6, 1.0)
    }

    private fun scaledSize(w: Int, h: Int, scale: Double): SizeI = SizeI(
        max(1, kotlin.math.floor(w * scale + 0.5).toInt()),
        max(1, kotlin.math.floor(h * scale + 0.5).toInt()),
    )

    private fun dimensionsListThrough(start: SizeI, layers: List<EditLayer>): List<SizeI> {
        val out = ArrayList<SizeI>(layers.size + 1)
        out.add(start)
        var cur = start
        for (layer in layers) {
            cur = StackGeometry.computeOutputDimensions(cur.width, cur.height, listOf(layer))
            out.add(cur)
        }
        return out
    }

    /** Inner tile body size for [maxSafe]. */
    fun tileBodyFor(maxSafe: Int): Int {
        val withPad = maxSafe - 2 * TILE_PAD
        return if (withPad >= MIN_TILE_BODY) withPad else max(1, maxSafe)
    }

    /** Effective overlap pad so padded tiles never exceed [maxSafe]. */
    fun tilePadFor(maxSafe: Int, tileBody: Int = tileBodyFor(maxSafe)): Int {
        val room = max(0, maxSafe - tileBody)
        return min(TILE_PAD, room / 2)
    }

    /** Builds the overlapping tile grid for [frameW]×[frameH] with inner [tileBody]. */
    fun buildTileGrid(
        frameW: Int,
        frameH: Int,
        tileBody: Int,
        pad: Int = TILE_PAD,
    ): List<TileRect> {
        val tiles = mutableListOf<TileRect>()
        val body = max(1, tileBody)
        val overlap = max(0, pad)
        val w = max(1, frameW)
        val h = max(1, frameH)
        var y = 0
        while (y < h) {
            val coreH = min(body, h - y)
            val sy = max(0, y - overlap)
            val ey = min(h, y + coreH + overlap)
            val sh = ey - sy

            var x = 0
            while (x < w) {
                val coreW = min(body, w - x)
                val sx = max(0, x - overlap)
                val ex = min(w, x + coreW + overlap)
                val sw = ex - sx

                tiles.add(
                    TileRect(
                        sourceX = sx,
                        sourceY = sy,
                        sourceWidth = sw,
                        sourceHeight = sh,
                        outputX = x,
                        outputY = y,
                        outputWidth = coreW,
                        outputHeight = coreH,
                    ),
                )
                x += coreW
            }
            y += coreH
        }
        return tiles
    }

    /**
     * Creates a [ToolRenderContext] for one tiled suffix pass.
     *
     * Pass dimensions are the tile bitmap dimensions; the full frame is the
     * final output size and the tile origin is the tile's padded source origin
     * (top-down, matching `ToolRenderContext.tileBounds()`).
     */
    fun tileContext(
        tile: TileRect,
        outputSize: SizeI,
        inputWidth: Int = tile.sourceWidth,
        inputHeight: Int = tile.sourceHeight,
    ): ToolRenderContext = ToolRenderContext(
        width = tile.sourceWidth,
        height = tile.sourceHeight,
        inputWidth = inputWidth,
        inputHeight = inputHeight,
        fullWidth = outputSize.width,
        fullHeight = outputSize.height,
        tileOriginX = tile.sourceX,
        tileOriginY = tile.sourceY,
    )

    /** Full-frame untiled context for direct path / prefix pre-bake. */
    fun fullContext(
        width: Int,
        height: Int,
        inputWidth: Int = width,
        inputHeight: Int = height,
    ): ToolRenderContext = ToolRenderContext.full(width, height).copy(inputWidth = inputWidth, inputHeight = inputHeight)
}
