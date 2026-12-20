package app.softseed.editor.engine.export

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import java.io.IOException
import kotlin.math.max

/**
 * Offscreen GPU stage renderer: `HardwareRenderer` + `RenderNode` + `ImageReader`.
 *
 * One call draws [input] (optionally cropped by [srcRect]) stretched to the
 * stage output bounds, applies the optional [effect] chain, renders into an
 * `RGBA_8888` GPU-sampled/GPU-color-output `ImageReader` buffer and wraps the
 * result as a hardware [Bitmap] via `Bitmap.wrapHardwareBuffer`. No software
 * pixel copy happens here; intermediate stage outputs stay in hardware memory
 * and are drawn straight into the next stage's `RenderNode`.
 *
 * Threading: must be called from a background thread; each call creates and
 * destroys its own `HardwareRenderer` so all framework calls are thread-confined
 * and GPU resources are released deterministically.
 */
object GpuStageRenderer {

    private const val MAX_DRAW_ATTEMPTS = 4

    private val READER_USAGE: Long =
        HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT

    /**
     * Renders one stage into a newly allocated hardware bitmap of
     * [width]×[height] (readable as a GPU texture and drawable into
     * `RenderNode`/`Canvas`; caller must recycle it).
     *
     * @param input source bitmap (hardware or software); [srcRect] selects the
     *   source region, null uses the whole bitmap.
     * @param srcRect optional source pixel rectangle.
     * @param width output buffer width (>= 1).
     * @param height output buffer height (>= 1).
     * @param effect optional `RenderEffect` chain applied to the node content.
     * @param paint bitmap draw paint (filtering/dither).
     */
    fun render(
        input: Bitmap,
        srcRect: Rect?,
        width: Int,
        height: Int,
        effect: RenderEffect?,
        paint: Paint,
    ): Bitmap {
        val outW = max(1, width)
        val outH = max(1, height)
        if (input.isRecycled) throw IOException("Stage input bitmap has been recycled")

        val reader = try {
            ImageReader.newInstance(outW, outH, PixelFormat.RGBA_8888, 2, READER_USAGE)
        } catch (e: Throwable) {
            throw IOException("Unable to allocate GPU export surface ${outW}x$outH", e)
        }
        var renderer: HardwareRenderer? = null
        var image: Image? = null
        try {
            val node = RenderNode("softseed-stage")
            node.setPosition(0, 0, outW, outH)
            node.setClipToBounds(true)
            val canvas = node.beginRecording()
            try {
                canvas.drawBitmap(
                    input,
                    srcRect,
                    RectF(0f, 0f, outW.toFloat(), outH.toFloat()),
                    paint,
                )
            } finally {
                node.endRecording()
            }
            if (effect != null) node.setRenderEffect(effect)

            val hr = HardwareRenderer()
            renderer = hr
            hr.setName("softseed-export")
            hr.setContentRoot(node)
            hr.setSurface(reader.surface)

            val status = drawUntilOk(hr)
            if (status != HardwareRenderer.SYNC_OK) {
                throw IOException("GPU export draw failed with status $status")
            }

            image = reader.acquireNextImage()
                ?: throw IOException("GPU export produced no image")
            val buffer = image.hardwareBuffer
                ?: throw IOException("GPU export image has no hardware buffer")
            val wrapped: Bitmap? = try {
                Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))
            } finally {
                buffer.close()
            }
            image.close()
            image = null
            if (wrapped == null) throw IOException("Unable to wrap GPU export buffer as a bitmap")
            return wrapped
        } finally {
            try {
                image?.close()
            } catch (_: Throwable) {
                // Already closed / invalid image; nothing else to release.
            }
            renderer?.let { hr ->
                try {
                    hr.setSurface(null)
                } catch (_: Throwable) {
                    // Renderer may already be stopped on failure.
                }
                try {
                    hr.clearContent()
                } catch (_: Throwable) {
                    // Best-effort cleanup.
                }
                try {
                    hr.destroy()
                } catch (_: Throwable) {
                    // Best-effort cleanup.
                }
            }
            try {
                reader.close()
            } catch (_: Throwable) {
                // Best-effort cleanup.
            }
        }
    }

    private fun drawUntilOk(renderer: HardwareRenderer): Int {
        var status = HardwareRenderer.SYNC_FRAME_DROPPED
        var attempt = 0
        while (attempt < MAX_DRAW_ATTEMPTS) {
            status = renderer.createRenderRequest()
                .setWaitForPresent(true)
                .syncAndDraw()
            if (status == HardwareRenderer.SYNC_OK) return status
            if (status != HardwareRenderer.SYNC_FRAME_DROPPED &&
                status != HardwareRenderer.SYNC_REDRAW_REQUESTED
            ) {
                return status
            }
            attempt++
        }
        return status
    }
}
