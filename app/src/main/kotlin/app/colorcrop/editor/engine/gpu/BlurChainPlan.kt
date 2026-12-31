package app.colorcrop.editor.engine.gpu

import kotlin.math.floor
import kotlin.math.max

/** One downsample target in the blur pyramid. */
data class BlurDownsample(val width: Int, val height: Int)

/**
 * Plan for the reusable wide-radius blur chain: when the target radius exceeds
 * a crisp single-pass tap radius (6.5 px), the image is halved (down to 16 px
 * minimum) and the radius is halved along with it, up to [BlurChain.MAX_STEPS]
 * steps. After the downsamples the plan ends with a horizontal and a vertical
 * 9-tap Gaussian at [width]×[height] with [effectiveRadius].
 */
data class BlurChainPlan(
    val downSteps: List<BlurDownsample>,
    val width: Int,
    val height: Int,
    val effectiveRadius: Float,
)

object BlurChain {
    const val MAX_STEPS = 4
    const val MAX_SINGLE_PASS_RADIUS = 6.5f
    const val MIN_TARGET_DIM = 16

    /** Mirrors `BlurChain.ts` / shared blur chain decision logic. */
    fun plan(width: Int, height: Int, radiusPx: Float): BlurChainPlan {
        var curW = max(1, width)
        var curH = max(1, height)
        var eff = max(0.5f, radiusPx)
        val downs = ArrayList<BlurDownsample>(MAX_STEPS)

        var steps = 0
        while (
            eff > MAX_SINGLE_PASS_RADIUS &&
            minOf(curW, curH) > 32 &&
            steps < MAX_STEPS
        ) {
            curW = max(MIN_TARGET_DIM, jsRound(curW * 0.5f))
            curH = max(MIN_TARGET_DIM, jsRound(curH * 0.5f))
            eff *= 0.5f
            steps += 1
            downs.add(BlurDownsample(curW, curH))
        }
        return BlurChainPlan(
            downSteps = downs,
            width = curW,
            height = curH,
            effectiveRadius = eff,
        )
    }

    /** JavaScript `Math.round` semantics (half up) used by the web blur chain. */
    private fun jsRound(value: Float): Int = floor(value + 0.5f).toInt()
}
