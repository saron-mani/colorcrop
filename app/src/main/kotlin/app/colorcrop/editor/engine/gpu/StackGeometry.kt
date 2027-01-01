package app.colorcrop.editor.engine.gpu

import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.JsonSupport
import app.colorcrop.editor.engine.model.bool
import app.colorcrop.editor.engine.model.mapList
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.model.str
import app.colorcrop.editor.engine.math.SizeI
import kotlin.math.floor
import kotlin.math.max

/**
 * Output-dimension maths for a layer stack; exact port of
 * `computeOutputDimensions` in `web/src/engine/gl/Pipeline.ts`.
 *
 * Crop rotates/swaps dimensions by `rotate90` (odd swaps), then scales by the
 * rect span (minimum 0.05); Expand grows the frame by `(left + right)%` and
 * `(top + bottom)%`. Both round half-up like JS `Math.round`.
 */
object StackGeometry {
    fun computeOutputDimensions(
        baseWidth: Int,
        baseHeight: Int,
        layers: List<EditLayer>,
    ): SizeI {
        var w = max(1, jsRound(baseWidth.toDouble()))
        var h = max(1, jsRound(baseHeight.toDouble()))
        for (layer in layers) {
            if (!layer.enabled) continue
            when (layer.tool) {
                "crop" -> {
                    val p = layer.params
                    val rot = (((p.num("rotate90", 0.0).toInt()) % 4) + 4) % 4
                    if (rot == 1 || rot == 3) {
                        val tmp = w
                        w = h
                        h = tmp
                    }
                    if (!p.bool("fullFrame", false)) {
                        val left = p.num("left", 0.0)
                        val top = p.num("top", 0.0)
                        val right = p.num("right", 1.0)
                        val bottom = p.num("bottom", 1.0)
                        val spanX = max(0.05, right - left)
                        val spanY = max(0.05, bottom - top)
                        w = max(1, jsRound(w * spanX))
                        h = max(1, jsRound(h * spanY))
                    }
                }
                "expand" -> {
                    val p = layer.params
                    val addW = (p.num("left", 0.0) + p.num("right", 0.0)) / 100.0
                    val addH = (p.num("top", 0.0) + p.num("bottom", 0.0)) / 100.0
                    w = max(1, jsRound(w * (1.0 + addW)))
                    h = max(1, jsRound(h * (1.0 + addH)))
                }
            }
        }
        return SizeI(w, h)
    }

    /** Tools that change the frame dimensions (cannot be a pointwise chain pass). */
    fun changesDimensions(tool: String): Boolean = tool == "crop" || tool == "expand"

    private fun jsRound(value: Double): Int = floor(value + 0.5).toInt()
}

/** Render resolution for one preview pass. */
data class RenderSize(val width: Int, val height: Int)

/**
 * Preview-resolution policy:
 * - scrubbing (active dial drag): long edge capped at 384 px proxy;
 * - idle: long edge capped at 1920 px (decoded preview size, within the
 *   1280–2048 px idle window).
 * Never upscales; tiny crops stay at their native dimensions.
 */
object PreviewResolution {
    const val PROXY_LONG_EDGE = 384
    const val IDLE_LONG_EDGE = 1920

    fun renderSize(
        sourceWidth: Int,
        sourceHeight: Int,
        layers: List<EditLayer>,
        scrubbing: Boolean,
    ): RenderSize {
        val out = StackGeometry.computeOutputDimensions(sourceWidth, sourceHeight, layers)
        val cap = if (scrubbing) PROXY_LONG_EDGE else IDLE_LONG_EDGE
        val fit = fitLongEdge(out.width, out.height, cap)
        return RenderSize(fit.width, fit.height)
    }

    /** Fits inside `cap` long edge preserving aspect, never upscaling. */
    fun fitLongEdge(width: Int, height: Int, cap: Int): RenderSize {
        val w = max(1, width)
        val h = max(1, height)
        val edge = max(1, cap)
        val longEdge = max(w, h)
        if (longEdge <= edge) return RenderSize(w, h)
        val scale = edge.toDouble() / longEdge.toDouble()
        return RenderSize(
            width = max(1, floor(w * scale + 0.5).toInt().coerceAtMost(edge)),
            height = max(1, floor(h * scale + 0.5).toInt().coerceAtMost(edge)),
        )
    }
}

/**
 * Prefix-cache key matching `Pipeline.ts`: source dimensions plus the complete
 * serialized prefix layers. Any change to the source or a prefix layer
 * invalidates the cached GPU prefix result.
 */
object PrefixKeys {
    fun key(
        sourceKey: String,
        sourceWidth: Int,
        sourceHeight: Int,
        prefixLayers: List<EditLayer>,
    ): String {
        val layersJson = prefixLayers.map { layer ->
            linkedMapOf<String, Any?>(
                "id" to layer.id,
                "tool" to layer.tool,
                "params" to layer.params,
                "mask" to layer.mask?.let { mask ->
                    linkedMapOf<String, Any?>(
                        "type" to mask.type,
                        "strokes" to mask.strokes.map { stroke ->
                            linkedMapOf<String, Any?>(
                                "points" to stroke.points.map { linkedMapOf<String, Any?>("x" to it.x, "y" to it.y) },
                                "size" to stroke.size,
                                "flow" to stroke.flow,
                                "hardness" to stroke.hardness,
                                "eraser" to stroke.eraser,
                            )
                        },
                        "inverted" to mask.inverted,
                        "showOverlay" to mask.showOverlay,
                        "offsetX" to mask.offsetX,
                        "offsetY" to mask.offsetY,
                        "blendT" to mask.blendT,
                        "secondaryInverted" to mask.secondaryInverted,
                        "secondaryOffsetX" to mask.secondaryOffsetX,
                        "secondaryOffsetY" to mask.secondaryOffsetY,
                        "hasSecondary" to mask.hasSecondaryBlend,
                    )
                },
                "enabled" to layer.enabled,
            )
        }
        val payload = linkedMapOf<String, Any?>("layers" to layersJson)
        return "$sourceKey:${sourceWidth}x$sourceHeight:" + JsonSupport.toJsonString(payload)
    }
}

/**
 * Layer split for live scrubbing: when at least two enabled layers exist, all
 * but the last enabled layer form the cached prefix; only the last layer is
 * re-rendered per slider step.
 */
data class PrefixSplit(
    val prefix: List<EditLayer>,
    val last: EditLayer?,
    val usePrefixCache: Boolean,
)

object LayerSplit {
    fun forScrubbing(layers: List<EditLayer>): PrefixSplit {
        val enabled = layers.filter { it.enabled }
        if (enabled.isEmpty()) return PrefixSplit(emptyList(), null, false)
        if (enabled.size == 1) return PrefixSplit(emptyList(), enabled.last(), false)
        return PrefixSplit(
            prefix = enabled.dropLast(1),
            last = enabled.last(),
            usePrefixCache = true,
        )
    }
}
