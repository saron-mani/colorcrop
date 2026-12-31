package app.colorcrop.editor.engine.math

import kotlin.math.floor
import kotlin.math.max

/**
 * Pixel padding maths for the Expand tool, mirroring
 * `web/src/engine/gl/Pipeline.ts` case `expand`:
 * each side grows by `round(dim * pct / 100)` where `dim` is the input width
 * for left/right and the input height for top/bottom.
 *
 * The resulting padded frame is `(w + left + right) x (h + top + bottom)`, and
 * the source sits at `(left, top)` inside it.
 */
data class ExpandPads(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    fun outputWidth(inputWidth: Int): Int = max(1, inputWidth + left + right)
    fun outputHeight(inputHeight: Int): Int = max(1, inputHeight + top + bottom)
    val isEmpty: Boolean get() = left == 0 && top == 0 && right == 0 && bottom == 0
}

object ExpandMath {
    fun computePads(
        inputWidth: Int,
        inputHeight: Int,
        topPct: Double,
        rightPct: Double,
        bottomPct: Double,
        leftPct: Double,
    ): ExpandPads {
        val w = max(1, inputWidth)
        val h = max(1, inputHeight)
        return ExpandPads(
            left = max(0, jsRound(w * leftPct / 100.0)),
            top = max(0, jsRound(h * topPct / 100.0)),
            right = max(0, jsRound(w * rightPct / 100.0)),
            bottom = max(0, jsRound(h * bottomPct / 100.0)),
        )
    }

    private fun jsRound(value: Double): Int = floor(value + 0.5).toInt()
}
