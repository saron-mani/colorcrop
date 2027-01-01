package app.colorcrop.editor.engine.gpu

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import app.colorcrop.editor.engine.export.GpuStageRenderer
import app.colorcrop.editor.engine.model.EditLayer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One preview render request: the enabled-stack input plus the interactive
 * resolution flags. Deliberately free of Android types so the ViewModel can
 * queue/compare requests on any thread and tests can build them on the JVM.
 */
data class PreviewRequest(
    /** Stable source identity (`ImageSource.toString()`); part of the prefix key. */
    val sourceKey: String,
    val sourceWidth: Int,
    val sourceHeight: Int,
    /** Effective stack (draft layer included, compare-original already applied). */
    val layers: List<EditLayer>,
    /** True while a dial/divider gesture runs: render the 384 px proxy. */
    val scrubbing: Boolean = false,
    /** Split-compare divider in output UV (0..1), or null when split is off. */
    val splitCompareX: Double? = null,
    /** Layer id forced to evaluate its mask even when empty (active Layer Mask editor). */
    val forceMaskLayerId: String? = null,
)

/** One rendered preview frame. The bitmap is owned by the caller. */
data class PreviewFrame(
    val bitmap: Bitmap?,
    val width: Int,
    val height: Int,
    val scrubbing: Boolean = false,
)

/**
 * Preview rendering boundary. The production implementation runs the real AGSL
 * stack on the GPU ([HardwarePreviewEngine]); tests inject a recording fake.
 * Implementations must be called from one thread at a time.
 */
interface PreviewEngine {
    fun render(request: PreviewRequest, source: Bitmap?): PreviewFrame

    /** Releases cached programs/bitmaps. Safe to call more than once. */
    fun close() {}
}

/**
 * Live GPU preview renderer.
 *
 * Mirrors the reference renderer behaviour (`MIGRATION_SPEC.md` §11):
 * - one fitted frame per request, `PreviewResolution` caps the long edge at
 *   384 px while scrubbing and at 1920 px when idle (never upscaling);
 * - the source bitmap is scaled once per (source, size) pair and cached;
 * - when a stack has ≥2 enabled layers, all but the last enabled layer are
 *   rendered once into a cached prefix bitmap keyed by [PrefixKeys] and only
 *   the last layer re-renders per request ([LayerSplit]); this is what keeps
 *   slider scrubbing cheap and also reuses the prefix while dragging the split
 *   divider at full quality;
 * - the final pass is the shared `outputDither` compositor, which also draws
 *   the original left of the split-compare divider on the GPU.
 *
 * Stages are executed by [StackRenderer] + [GpuStageRenderer] exactly like the
 * full-resolution export path, so preview and export share shader maths.
 * Must run on a background thread (HardwareRenderer requirement).
 */
class HardwarePreviewEngine(
    private val renderer: StackRenderer = StackRenderer(),
    private val idleLongEdge: Int = PreviewResolution.IDLE_LONG_EDGE,
    private val provider: StackRenderer.AuxProvider = StackRenderer.DefaultAuxProvider(),
) : PreviewEngine {

    private val paint: Paint by lazy { Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG) }

    private var scaledSource: Bitmap? = null
    /** True only when [scaledSource] was allocated by this engine (never the caller's source). */
    private var scaledOwned: Boolean = false
    private var scaledShader: BitmapShader? = null
    private var scaledKey: String? = null

    private var prefixBitmap: Bitmap? = null
    private var prefixKey: String? = null

    override fun render(request: PreviewRequest, source: Bitmap?): PreviewFrame {
        val sourceW = max(1, source?.width ?: request.sourceWidth)
        val sourceH = max(1, source?.height ?: request.sourceHeight)
        val enabled = request.layers.filter { it.enabled }

        // Final output size after crop/expand, capped by the interaction policy.
        val output = StackGeometry.computeOutputDimensions(sourceW, sourceH, enabled)
        val cap = if (request.scrubbing) PreviewResolution.PROXY_LONG_EDGE else idleLongEdge
        val target = PreviewResolution.fitLongEdge(output.width, output.height, cap)

        // Scale the source by the same factor the output was capped by, so the
        // stage chain lands on the target dimensions.
        val scaleX = target.width.toDouble() / output.width
        val scaleY = target.height.toDouble() / output.height
        val baseW = max(1, (sourceW * scaleX).roundToInt())
        val baseH = max(1, (sourceH * scaleY).roundToInt())

        val base = source?.let { scaleSource(it, baseW, baseH, request.sourceKey) }
        if (base == null || enabled.isEmpty()) {
            return originalFrame(base, baseW, baseH, request.scrubbing)
        }

        val splitX = request.splitCompareX
        val split = LayerSplit.forScrubbing(enabled)

        val final: Bitmap = if (split.usePrefixCache && split.last != null) {
            val cachedPrefix = prefixFor(split.prefix, base, request.sourceKey)
            val lastStages = StackPlan.planStages(
                layers = listOf(split.last),
                startWidth = cachedPrefix.width,
                startHeight = cachedPrefix.height,
            )
            renderStages(
                stages = lastStages,
                initial = cachedPrefix,
                ownsInitial = false,
                dither = ditherFor(lastStages, splitX, base),
                forceMaskLayerId = request.forceMaskLayerId,
            )
        } else {
            val stages = StackPlan.planStages(enabled, base.width, base.height)
            renderStages(
                stages = stages,
                initial = base,
                ownsInitial = false,
                dither = ditherFor(stages, splitX, base),
                forceMaskLayerId = request.forceMaskLayerId,
            )
        }

        val software = toSoftware(final)
        return PreviewFrame(
            bitmap = software,
            width = software.width,
            height = software.height,
            scrubbing = request.scrubbing,
        )
    }

    override fun close() {
        renderer.close()
        provider.close()
        scaledShader = null
        // Only recycle the scaled bitmap when this engine allocated it; when
        // the source already matched the target size, scaledSource is the
        // caller's bitmap and must be left untouched.
        if (scaledOwned) {
            scaledSource?.let { if (!it.isRecycled) it.recycle() }
        }
        scaledSource = null
        scaledOwned = false
        scaledKey = null
        prefixBitmap?.let { if (!it.isRecycled) it.recycle() }
        prefixBitmap = null
        prefixKey = null
    }

    // ------------------------------------------------------------------
    // Source scaling + prefix cache
    // ------------------------------------------------------------------

    /**
     * Returns the source scaled to [width]×[height]. The result is cached (and
     * may be the source bitmap itself when the dimensions already match), so it
     * is never handed to the caller as a frame.
     */
    private fun scaleSource(source: Bitmap, width: Int, height: Int, sourceKey: String): Bitmap {
        val key = "$sourceKey:${source.width}x${source.height}:${width}x$height"
        val cached = scaledSource
        if (key == scaledKey && cached != null && !cached.isRecycled) return cached
        val reusedSource = source.width == width && source.height == height
        val scaled = if (reusedSource) {
            source
        } else {
            Bitmap.createScaledBitmap(source, width, height, true)
        }
        if (scaledOwned && cached != null && cached !== source && !cached.isRecycled) cached.recycle()
        scaledSource = scaled
        scaledOwned = !reusedSource
        scaledShader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        scaledKey = key
        return scaled
    }

    /** Renders the cached prefix (all but the last enabled layer) at base size. */
    private fun prefixFor(prefix: List<EditLayer>, base: Bitmap, sourceKey: String): Bitmap {
        val key = PrefixKeys.key(sourceKey, base.width, base.height, prefix)
        val cached = prefixBitmap
        if (key == prefixKey && cached != null && !cached.isRecycled) return cached
        val stages = StackPlan.planStages(prefix, base.width, base.height)
        val rendered = renderStages(stages, base, ownsInitial = false, dither = null)
        if (cached != null && cached !== base && !cached.isRecycled) cached.recycle()
        prefixBitmap = rendered
        prefixKey = key
        return rendered
    }

    // ------------------------------------------------------------------
    // Stage execution
    // ------------------------------------------------------------------

    private fun ditherFor(stages: List<StagePlan>, splitX: Double?, base: Bitmap): StackRenderer.DitherContext? {
        val last = stages.lastOrNull() ?: return null
        val shader = if (splitX != null) scaledShader else null
        return StackRenderer.DitherContext(
            outputWidth = last.outputWidth,
            outputHeight = last.outputHeight,
            splitX = splitX?.toFloat() ?: -1f,
            origShader = shader,
            origWidth = base.width,
            origHeight = base.height,
        )
    }

    /**
     * Runs [stages] over [initial] and returns the last stage output. The
     * returned bitmap is a hardware bitmap owned by the caller. [initial] is
     * only recycled when [ownsInitial] is true.
     */
    private fun renderStages(
        stages: List<StagePlan>,
        initial: Bitmap,
        ownsInitial: Boolean,
        dither: StackRenderer.DitherContext?,
        forceMaskLayerId: String? = null,
    ): Bitmap {
        if (stages.isEmpty()) return copyOf(initial)
        var current = initial
        var owned = ownsInitial
        try {
            stages.forEachIndexed { index, stage ->
                val isLast = index == stages.lastIndex
                var softwareInput: Bitmap? = null
                var recycleSoftwareInput = false
                if (stage.requiresSoftwareInput) {
                    if (current.config == Bitmap.Config.HARDWARE) {
                        softwareInput = current.copy(Bitmap.Config.ARGB_8888, false)
                        recycleSoftwareInput = true
                    } else {
                        softwareInput = current
                    }
                }
                val built = try {
                    renderer.buildStage(
                        stage = stage,
                        auxFrame = AuxFrame.identity(stage.outputWidth, stage.outputHeight),
                        softwareInput = softwareInput,
                        provider = provider,
                        dither = if (isLast) dither else null,
                        stageInput = if (stage.requiresStageInput) current else null,
                        forceMaskLayerId = forceMaskLayerId,
                    )
                } catch (t: Throwable) {
                    if (recycleSoftwareInput) softwareInput?.let { if (!it.isRecycled) it.recycle() }
                    throw t
                }
                val output = try {
                    GpuStageRenderer.render(
                        input = current,
                        srcRect = null,
                        width = stage.outputWidth,
                        height = stage.outputHeight,
                        effect = built.effect,
                        paint = paint,
                    )
                } finally {
                    built.releaseAux()
                    if (recycleSoftwareInput) softwareInput?.let { if (!it.isRecycled) it.recycle() }
                }
                if (owned && !current.isRecycled) current.recycle()
                current = output
                owned = true
            }
            owned = false
            return current
        } finally {
            if (owned && !current.isRecycled) current.recycle()
        }
    }

    /** A frame for an empty stack / no source: the (scaled) original itself. */
    private fun originalFrame(base: Bitmap?, width: Int, height: Int, scrubbing: Boolean): PreviewFrame {
        val out = Bitmap.createBitmap(max(1, width), max(1, height), Bitmap.Config.ARGB_8888)
        if (base != null) Canvas(out).drawBitmap(base, 0f, 0f, paint)
        return PreviewFrame(out, out.width, out.height, scrubbing)
    }

    private fun copyOf(bitmap: Bitmap): Bitmap =
        bitmap.copy(Bitmap.Config.ARGB_8888, false)
            ?: throw IllegalStateException("Unable to copy preview bitmap")

    /** Copies a hardware stage result to software memory and recycles the GPU copy. */
    private fun toSoftware(bitmap: Bitmap): Bitmap {
        if (bitmap.config != Bitmap.Config.HARDWARE) return bitmap
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            ?: throw IllegalStateException("Unable to copy preview stage to software memory")
        if (!bitmap.isRecycled) bitmap.recycle()
        return copy
    }
}
