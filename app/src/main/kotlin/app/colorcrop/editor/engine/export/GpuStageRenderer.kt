package app.colorcrop.editor.engine.export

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
import java.util.concurrent.ConcurrentHashMap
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
 * Threading: must be called from a background thread; the `ImageReader`,
 * `HardwareRenderer` and `RenderNode` are pooled per thread and reused
 * across calls (instead of being recreated per frame). A pool is created for
 * the first requested size and reused while the size is unchanged; a size
 * change disposes the old pool and creates a new one.
 */
object GpuStageRenderer {

    private const val MAX_DRAW_ATTEMPTS = 4

    private val READER_USAGE: Long =
        HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT

    /** One pooled reader + renderer + render node for a fixed output size. */
    private class StagePool(
        val width: Int,
        val height: Int,
        val reader: ImageReader,
        val renderer: HardwareRenderer,
        val node: RenderNode,
    ) {
        @Volatile
        var disposed: Boolean = false
            private set

        fun dispose() {
            if (disposed) return
            disposed = true
            try {
                renderer.setSurface(null)
            } catch (_: Throwable) {
                // Renderer may already be stopped.
            }
            try {
                renderer.clearContent()
            } catch (_: Throwable) {
                // Best-effort cleanup.
            }
            try {
                renderer.destroy()
            } catch (_: Throwable) {
                // Best-effort cleanup.
            }
            try {
                reader.close()
            } catch (_: Throwable) {
                // Best-effort cleanup.
            }
        }
    }

    private val poolThreadLocal = ThreadLocal<StagePool>()
    private val poolRegistry = ConcurrentHashMap<Thread, StagePool>()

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

        val pool = poolFor(outW, outH)
        // (Re)bind the node to the requested output bounds; the pooled node
        // is reused across calls.
        pool.node.setPosition(0, 0, outW, outH)
        pool.node.setClipToBounds(true)
        val canvas = pool.node.beginRecording()
        try {
            canvas.drawBitmap(
                input,
                srcRect,
                RectF(0f, 0f, outW.toFloat(), outH.toFloat()),
                paint,
            )
        } finally {
            pool.node.endRecording()
        }
        pool.node.setRenderEffect(effect)

        val status = drawUntilOk(pool.renderer)
        if (status != HardwareRenderer.SYNC_OK) {
            throw IOException("GPU export draw failed with status $status")
        }

        val image = pool.reader.acquireNextImage()
            ?: throw IOException("GPU export produced no image")
        // Always close the Image (and its hardware buffer) even when wrapping fails
        // or throws, otherwise the reader runs out of pending images and stalls.
        val wrapped: Bitmap = try {
            val buffer = image.hardwareBuffer
                ?: throw IOException("GPU export image has no hardware buffer")
            try {
                Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))
                    ?: throw IOException("Unable to wrap GPU export buffer as a bitmap")
            } finally {
                buffer.close()
            }
        } finally {
            image.close()
        }
        return wrapped
    }

    /**
     * Returns the thread's stage pool for the given output size, creating (or
     * replacing) it as needed.
     */
    private fun poolFor(width: Int, height: Int): StagePool {
        val current = poolThreadLocal.get()
        if (current != null && !current.disposed && current.width == width && current.height == height) {
            return current
        }
        current?.dispose()
        val reader = try {
            ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2, READER_USAGE)
        } catch (e: Throwable) {
            throw IOException("Unable to allocate GPU export surface ${width}x$height", e)
        }
        val node = RenderNode("colorcrop-stage")
        node.setClipToBounds(true)
        val renderer = HardwareRenderer()
        renderer.setName("colorcrop-export")
        renderer.setContentRoot(node)
        renderer.setSurface(reader.surface)
        val pool = StagePool(width, height, reader, renderer, node)
        poolThreadLocal.set(pool)
        poolRegistry[Thread.currentThread()] = pool
        return pool
    }

    /**
     * Disposes the calling thread's pooled reader/renderer/node and removes it
     * from the registry. Call at the end of a short-lived job (export) so worker
     * threads do not keep GPU surfaces alive after they finish.
     */
    fun closeCurrentThread() {
        val thread = Thread.currentThread()
        val pool = poolThreadLocal.get() ?: poolRegistry.remove(thread)
        poolThreadLocal.remove()
        poolRegistry.remove(thread)
        pool?.dispose()
    }

    /** Releases every pooled reader/renderer/node. Safe to call more than once. */
    fun close() {
        val iterator = poolRegistry.values.iterator()
        while (iterator.hasNext()) {
            iterator.next().dispose()
        }
        poolRegistry.clear()
        poolThreadLocal.remove()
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
