package app.colorcrop.editor.engine.gpu

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Shader
import app.colorcrop.editor.engine.export.GpuStageRenderer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Hardware-accelerated two-level Gaussian blur pyramid (`uBlurNear`, `uBlurFar`)
 * matching the canonical 3-pass `lensBlur.frag.glsl` pipeline.
 *
 * Uses Android 13 `RenderEffect.createBlurEffect` on downsampled 1/2-res and
 * 1/4-res buffers with bilinear `BitmapShader` filtering so high blur strengths
 * render smoothly with zero sparse-tap ghosting or ringing.
 *
 * Must be called from a background thread (delegates to [GpuStageRenderer]).
 */
object BlurPyramid {

    /** Equivalent full-res Gaussian sigmas as a fraction of `min(width, height)`. */
    const val NEAR_SIGMA_FRAC = 0.011f
    const val FAR_SIGMA_FRAC = 0.036f

    /** Two owned blurred bitmaps wrapped with linear-filtered [AuxTexture]s. */
    class Result(
        val nearBitmap: Bitmap,
        val farBitmap: Bitmap,
        val near: AuxTexture,
        val far: AuxTexture,
    ) {
        fun recycleBitmaps() {
            if (!nearBitmap.isRecycled) nearBitmap.recycle()
            if (!farBitmap.isRecycled) farBitmap.recycle()
        }
    }

    /**
     * Builds the 1/2-res near and 1/4-res far Gaussian blur textures from [input].
     * When [srcRect] is non-null (tiled export), the source region is expanded by
     * ~3× the far sigma so tile borders stay seamless.
     */
    fun build(
        input: Bitmap,
        srcRect: Rect? = null,
        width: Int = input.width,
        height: Int = input.height,
    ): Result {
        val outW = max(1, width)
        val outH = max(1, height)
        val minDim = min(outW, outH).toFloat()

        val nearW = max(1, (outW + 1) / 2)
        val nearH = max(1, (outH + 1) / 2)
        val farW = max(1, (outW + 3) / 4)
        val farH = max(1, (outH + 3) / 4)

        val nearSigmaFull = max(2f, minDim * NEAR_SIGMA_FRAC)
        val farSigmaFull = max(4f, minDim * FAR_SIGMA_FRAC)

        val nearSigma = max(1f, nearSigmaFull * (nearW.toFloat() / outW.toFloat()))
        val farSigma = max(1f, farSigmaFull * (farW.toFloat() / outW.toFloat()))

        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

        val nearBitmap = if (srcRect == null) {
            renderBlur(input, null, nearW, nearH, nearSigma, paint)
        } else {
            renderPaddedBlur(input, srcRect, outW, outH, nearW, nearH, nearSigmaFull, nearSigma, paint)
        }
        val farBitmap = try {
            if (srcRect == null) {
                renderBlur(nearBitmap, null, farW, farH, farSigma, paint)
            } else {
                renderPaddedBlur(input, srcRect, outW, outH, farW, farH, farSigmaFull, farSigma, paint)
            }
        } catch (t: Throwable) {
            if (!nearBitmap.isRecycled) nearBitmap.recycle()
            throw t
        }

        return try {
            val nearShader = linearShader(nearBitmap)
            val farShader = linearShader(farBitmap)
            Result(
                nearBitmap = nearBitmap,
                farBitmap = farBitmap,
                near = AuxTexture(nearShader, nearW, nearH),
                far = AuxTexture(farShader, farW, farH),
            )
        } catch (t: Throwable) {
            if (!nearBitmap.isRecycled) nearBitmap.recycle()
            if (!farBitmap.isRecycled) farBitmap.recycle()
            throw t
        }
    }

    private fun renderBlur(
        input: Bitmap,
        srcRect: Rect?,
        width: Int,
        height: Int,
        sigma: Float,
        paint: Paint,
    ): Bitmap {
        val effect = RenderEffect.createBlurEffect(sigma, sigma, Shader.TileMode.CLAMP)
        return GpuStageRenderer.render(
            input = input,
            srcRect = srcRect,
            width = width,
            height = height,
            effect = effect,
            paint = paint,
        )
    }

    /**
     * For tiled export: blurs a padded window around [srcRect] and crops back to
     * the exact unpadded tile region so seams cannot form at tile boundaries.
     */
    private fun renderPaddedBlur(
        input: Bitmap,
        srcRect: Rect,
        tileW: Int,
        tileH: Int,
        targetW: Int,
        targetH: Int,
        sigmaFull: Float,
        sigmaTarget: Float,
        paint: Paint,
    ): Bitmap {
        val scaleX = srcRect.width().toFloat() / max(1, tileW).toFloat()
        val scaleY = srcRect.height().toFloat() / max(1, tileH).toFloat()
        val padSrcX = ceil(sigmaFull * 2.5f * scaleX).toInt()
        val padSrcY = ceil(sigmaFull * 2.5f * scaleY).toInt()

        val pLeft = (srcRect.left - padSrcX).coerceAtLeast(0)
        val pTop = (srcRect.top - padSrcY).coerceAtLeast(0)
        val pRight = (srcRect.right + padSrcX).coerceAtMost(input.width)
        val pBottom = (srcRect.bottom + padSrcY).coerceAtMost(input.height)
        val paddedSrc = Rect(pLeft, pTop, pRight, pBottom)

        val ratioX = targetW.toFloat() / max(1, srcRect.width()).toFloat()
        val ratioY = targetH.toFloat() / max(1, srcRect.height()).toFloat()
        val padW = max(targetW, ceil(paddedSrc.width() * ratioX).toInt())
        val padH = max(targetH, ceil(paddedSrc.height() * ratioY).toInt())

        val blurred = renderBlur(input, paddedSrc, padW, padH, sigmaTarget, paint)
        return try {
            val cropLeft = ((srcRect.left - pLeft) * (padW.toFloat() / max(1, paddedSrc.width()))).toInt()
            val cropTop = ((srcRect.top - pTop) * (padH.toFloat() / max(1, paddedSrc.height()))).toInt()
            val cropRect = Rect(
                cropLeft.coerceIn(0, max(0, padW - 1)),
                cropTop.coerceIn(0, max(0, padH - 1)),
                (cropLeft + targetW).coerceIn(1, padW),
                (cropTop + targetH).coerceIn(1, padH),
            )
            GpuStageRenderer.render(
                input = blurred,
                srcRect = cropRect,
                width = targetW,
                height = targetH,
                effect = null,
                paint = paint,
            )
        } finally {
            if (!blurred.isRecycled) blurred.recycle()
        }
    }

    private fun linearShader(bitmap: Bitmap): BitmapShader =
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        }
}
