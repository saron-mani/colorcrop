package app.colorcrop.editor.engine.video

import android.content.Context
import android.opengl.GLES30
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import app.colorcrop.editor.engine.model.CurvePresets
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.JsonMap
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Media3 [GlEffect] that renders the colorCrop video layer stack with GLSL ES
 * 3.00 fragment shaders on Media3's own EGL context. The exact same effect
 * instance is attached to `ExoPlayer.setVideoEffects` for live preview and to
 * `Transformer` for hardware MP4 export, so preview and export are WYSIWYG.
 *
 * A [snapshotProvider] is read on the Media3 GL thread once per frame; the UI
 * publishes immutable [VideoFrameSnapshot]s through [VideoSnapshotHolder]
 * without blocking on GL.
 */
@UnstableApi
class ColorCropVideoGlEffect(
    private val snapshotProvider: () -> VideoFrameSnapshot,
    /** Source-timeline offset added to presentation time (trim start, ms). */
    private val timeOffsetMs: Long = 0L,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        ColorCropVideoProgram(snapshotProvider, useHdr, timeOffsetMs)
}

@UnstableApi
private class ColorCropVideoProgram(
    private val snapshotProvider: () -> VideoFrameSnapshot,
    useHdr: Boolean,
    private val timeOffsetMs: Long,
) : BaseGlShaderProgram(useHdr, 2) {

    private data class GlProgram(
        val id: Int,
        val locations: Map<String, Int>,
    )

    private class Fbo(val framebuffer: Int, val texture: Int, val width: Int, val height: Int)

    private var width = 0
    private var height = 0
    private var vao = 0
    private var progA: Fbo? = null
    private var progB: Fbo? = null

    private val programs = HashMap<String, GlProgram>()
    private var blitProgram: GlProgram? = null

    // Curves LUT cache (re-uploaded only when the curve spline params change).
    private var lutTexture = 0
    private var lutParams: JsonMap? = null
    private val lutBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(256 * 4).order(ByteOrder.nativeOrder())

    // Reusable scratch uniform arrays (no per-frame allocation).
    private val selPosRad = FloatArray(VideoShaderSource.SELECTIVE_POS_RAD_COUNT)
    private val selAdj = FloatArray(VideoShaderSource.SELECTIVE_ADJ_COUNT)
    private val selColor = FloatArray(VideoShaderSource.SELECTIVE_COLOR_COUNT)
    private val intScratch = IntArray(1)
    private val viewportScratch = IntArray(4)

    private var released = false

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        width = inputWidth.coerceAtLeast(2)
        height = inputHeight.coerceAtLeast(2)
        return Size(width, height)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        if (released) return
        val w = width.coerceAtLeast(2)
        val h = height.coerceAtLeast(2)
        ensureGlObjects(w, h)

        val snapshot = snapshotProvider()
        // Media3 timestamps are microseconds; keyframes are milliseconds on the
        // source timeline. Trimmed exports start at 0, so shift by timeOffsetMs.
        val timeMs = KeyframeEvaluator.frameTimeMs(presentationTimeUs, timeOffsetMs)
        // Deterministic per-frame grain seed: preview and export render the
        // same texture noise for the same source timestamp, with no mutable counter.
        val sourceTimeUs = timeMs * KeyframeEvaluator.US_PER_MS
        val seed = (Math.floorMod(sourceTimeUs / 33_333L, 100_000L)).toFloat()

        // Capture Media3's bound framebuffer + viewport so intermediate passes
        // can use our own FBOs and the final blit lands in Media3's target.
        GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, intScratch, 0)
        val boundFbo = intScratch[0]
        GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, viewportScratch, 0)
        val prevVpX = viewportScratch[0]
        val prevVpY = viewportScratch[1]
        val prevVpW = viewportScratch[2]
        val prevVpH = viewportScratch[3]

        GLES30.glGetIntegerv(GLES30.GL_VERTEX_ARRAY_BINDING, intScratch, 0)
        val prevVao = intScratch[0]
        val blendWasEnabled = GLES30.glIsEnabled(GLES30.GL_BLEND)
        val depthWasEnabled = GLES30.glIsEnabled(GLES30.GL_DEPTH_TEST)
        val scissorWasEnabled = GLES30.glIsEnabled(GLES30.GL_SCISSOR_TEST)

        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindVertexArray(vao)

        var curTex = inputTexId
        var dstIsA = true
        val tracks = snapshot.keyframeTracks

        if (!snapshot.bypassOriginal && snapshot.layers.isNotEmpty()) {
            for (layer in snapshot.layers) {
                if (!layer.enabled) continue
                if (!VideoShaderSource.isSupported(layer.tool)) continue
                val target = if (dstIsA) progA!! else progB!!
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebuffer)
                GLES30.glViewport(0, 0, w, h)

                val prog = obtainProgram(layer.tool)
                GLES30.glUseProgram(prog.id)
                bindCommon(prog, curTex, w, h)
                bindTool(prog, layer, tracks, timeMs, seed, w, h)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

                curTex = target.texture
                dstIsA = !dstIsA
            }
        }

        // Final blit into Media3's output framebuffer.
        val blit = obtainBlitProgram()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, boundFbo)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(blit.id)
        bindCommon(blit, curTex, w, h)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, boundFbo)
        GLES30.glViewport(prevVpX, prevVpY, prevVpW, prevVpH)
        GLES30.glBindVertexArray(prevVao)
        GLES30.glUseProgram(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        if (blendWasEnabled) GLES30.glEnable(GLES30.GL_BLEND)
        if (depthWasEnabled) GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        if (scissorWasEnabled) GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
    }

    // ------------------------------------------------------------------
    // GL object lifecycle
    // ------------------------------------------------------------------

    private fun ensureGlObjects(w: Int, h: Int) {
        if (vao == 0) {
            val arr = IntArray(1)
            GLES30.glGenVertexArrays(1, arr, 0)
            vao = arr[0]
        }
        if (progA == null || progA!!.width != w || progA!!.height != h) {
            destroyFbo(progA)
            destroyFbo(progB)
            progA = createFbo(w, h)
            progB = createFbo(w, h)
        }
    }

    private fun createFbo(w: Int, h: Int): Fbo {
        val texArr = IntArray(1)
        GLES30.glGenTextures(1, texArr, 0)
        val tex = texArr[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        val fboArr = IntArray(1)
        GLES30.glGenFramebuffers(1, fboArr, 0)
        val fbo = fboArr[0]
        val prev = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, prev, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, tex, 0,
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, prev[0])
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GLES30.glDeleteFramebuffers(1, fboArr, 0)
            GLES30.glDeleteTextures(1, texArr, 0)
            throw VideoFrameProcessingException("Video FBO incomplete: 0x${status.toString(16)}")
        }
        return Fbo(fbo, tex, w, h)
    }

    private fun destroyFbo(fbo: Fbo?) {
        if (fbo == null) return
        GLES30.glDeleteFramebuffers(1, intArrayOf(fbo.framebuffer), 0)
        GLES30.glDeleteTextures(1, intArrayOf(fbo.texture), 0)
    }

    private fun obtainProgram(tool: String): GlProgram {
        programs[tool]?.let { return it }
        val frag = VideoShaderSource.fragmentShader(tool)
            ?: throw VideoFrameProcessingException("Unsupported video tool: $tool")
        val names = buildList {
            addAll(VideoShaderSource.COMMON_UNIFORM_NAMES)
            addAll(VideoShaderSource.toolUniformNames(tool))
        }
        val prog = compileProgram(VideoShaderSource.VERTEX_SHADER, frag, names, tool)
        programs[tool] = prog
        return prog
    }

    private fun obtainBlitProgram(): GlProgram {
        blitProgram?.let { return it }
        val prog = compileProgram(
            VideoShaderSource.VERTEX_SHADER,
            VideoShaderSource.BLIT_FRAGMENT_SHADER,
            listOf("uTex"),
            "blit",
        )
        blitProgram = prog
        return prog
    }

    private fun compileProgram(
        vertexSource: String,
        fragmentSource: String,
        uniformNames: List<String>,
        label: String,
    ): GlProgram {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource, label)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource, label)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw VideoFrameProcessingException("Program link failed ($label): $log")
        }
        val locations = HashMap<String, Int>(uniformNames.size * 2)
        for (name in uniformNames) {
            var location = GLES30.glGetUniformLocation(program, name)
            if (location < 0) {
                // Array uniforms may only resolve through their "[0]" element.
                location = GLES30.glGetUniformLocation(program, "$name[0]")
            }
            locations[name] = location
        }
        return GlProgram(program, locations)
    }

    private fun compileShader(type: Int, source: String, label: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw VideoFrameProcessingException("Shader compile failed ($label): $log")
        }
        return shader
    }

    // ------------------------------------------------------------------
    // Uniform binding
    // ------------------------------------------------------------------

    private fun bindCommon(prog: GlProgram, texId: Int, w: Int, h: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        uniform1i(prog, "uTex", 0)
        uniform2f(prog, "uSize", w.toFloat(), h.toFloat())
    }

    private fun loc(prog: GlProgram, name: String): Int = prog.locations[name] ?: -1

    private fun uniform1i(prog: GlProgram, name: String, v: Int) {
        val l = loc(prog, name)
        if (l >= 0) GLES30.glUniform1i(l, v)
    }

    private fun uniform1f(prog: GlProgram, name: String, v: Float) {
        val l = loc(prog, name)
        if (l >= 0) GLES30.glUniform1f(l, v)
    }

    private fun uniform2f(prog: GlProgram, name: String, x: Float, y: Float) {
        val l = loc(prog, name)
        if (l >= 0) GLES30.glUniform2f(l, x, y)
    }

    private fun uniform3f(prog: GlProgram, name: String, x: Float, y: Float, z: Float) {
        val l = loc(prog, name)
        if (l >= 0) GLES30.glUniform3f(l, x, y, z)
    }

    /**
     * Allocation-free param lookup: base value from [params] (or [default])
     * overridden by the animated keyframe value when a track exists.
     */
    private fun param(
        params: JsonMap,
        tracks: List<KeyframeTrack>,
        layerId: String,
        key: String,
        default: Double,
        timeMs: Long,
    ): Double {
        val base = (params[key] as? Number)?.toDouble() ?: default
        if (tracks.isEmpty()) return base
        return KeyframeEvaluator.evaluateValue(tracks, layerId, key, timeMs, base)
    }

    private fun norm(
        params: JsonMap,
        tracks: List<KeyframeTrack>,
        layerId: String,
        key: String,
        default: Double,
        timeMs: Long,
    ): Float = (param(params, tracks, layerId, key, default, timeMs) / 100.0).toFloat()

    private fun mapNum(map: Map<*, *>, key: String, default: Double): Double =
        (map[key] as? Number)?.toDouble() ?: default

    private fun pointNumber(
        point: Map<*, *>,
        tracks: List<KeyframeTrack>,
        layerId: String,
        index: Int,
        field: String,
        default: Double,
        timeMs: Long,
    ): Double {
        val base = mapNum(point, field, default)
        if (tracks.isEmpty()) return base
        val fieldIdx = pointFieldIndex(field)
        if (fieldIdx < 0) return base
        return KeyframeEvaluator.evaluateValue(
            tracks, layerId, POINT_KEYS[index][fieldIdx], timeMs, base,
        )
    }

    private fun bindTool(
        prog: GlProgram,
        layer: EditLayer,
        tracks: List<KeyframeTrack>,
        timeMs: Long,
        seed: Float,
        w: Int,
        h: Int,
    ) {
        val params = layer.params
        val id = layer.id
        when (layer.tool) {
            "tuneImage" -> {
                uniform1f(prog, "uBrightness", norm(params, tracks, id, "brightness", 0.0, timeMs))
                uniform1f(prog, "uContrast", norm(params, tracks, id, "contrast", 0.0, timeMs))
                uniform1f(prog, "uSaturation", norm(params, tracks, id, "saturation", 0.0, timeMs))
                uniform1f(prog, "uAmbiance", norm(params, tracks, id, "ambiance", 0.0, timeMs))
                uniform1f(prog, "uHighlights", norm(params, tracks, id, "highlights", 0.0, timeMs))
                uniform1f(prog, "uShadows", norm(params, tracks, id, "shadows", 0.0, timeMs))
                uniform1f(prog, "uWarmth", norm(params, tracks, id, "warmth", 0.0, timeMs))
            }
            "whiteBalance" -> {
                uniform1f(prog, "uTemperature", norm(params, tracks, id, "temperature", 0.0, timeMs))
                uniform1f(prog, "uTint", norm(params, tracks, id, "tint", 0.0, timeMs))
            }
            "details" -> {
                uniform1f(prog, "uStructure", norm(params, tracks, id, "structure", 0.0, timeMs))
                uniform1f(prog, "uSharpening", norm(params, tracks, id, "sharpening", 0.0, timeMs))
            }
            "curves" -> bindCurves(prog, params)
            "vignette" -> {
                val cx = param(params, tracks, id, "centerX", 0.5, timeMs).toFloat()
                val cy = param(params, tracks, id, "centerY", 0.5, timeMs).toFloat()
                uniform2f(prog, "uCenter", cx, cy)
                uniform1f(prog, "uAspect", w.toFloat() / h.coerceAtLeast(1).toFloat())
                uniform1f(prog, "uOuterBrightness", norm(params, tracks, id, "outerBrightness", -35.0, timeMs))
                uniform1f(prog, "uInnerBrightness", norm(params, tracks, id, "innerBrightness", 0.0, timeMs))
                uniform1f(
                    prog, "uRoundness",
                    (param(params, tracks, id, "roundness", 50.0, timeMs) / 100.0).toFloat(),
                )
                uniform1f(
                    prog, "uFeather",
                    (param(params, tracks, id, "feather", 60.0, timeMs) / 100.0).toFloat(),
                )
            }
            "blackAndWhite" -> {
                val filter = params["filter"] as? String ?: "neutral"
                val weights = B_AND_W_WEIGHTS[filter] ?: B_AND_W_WEIGHTS["neutral"]!!
                uniform3f(prog, "uWeights", weights[0], weights[1], weights[2])
                uniform1f(prog, "uContrast", norm(params, tracks, id, "contrast", 15.0, timeMs))
                uniform1f(prog, "uBrightness", norm(params, tracks, id, "brightness", 0.0, timeMs))
                uniform1f(
                    prog, "uGrain",
                    (param(params, tracks, id, "grain", 15.0, timeMs) / 100.0).toFloat(),
                )
                uniform1f(prog, "uFrameSeed", seed)
            }
            "grainyFilm" -> {
                uniform1i(prog, "uStyle", param(params, tracks, id, "style", 0.0, timeMs).toInt())
                uniform1f(
                    prog, "uGrain",
                    (param(params, tracks, id, "grain", 30.0, timeMs) / 100.0).toFloat(),
                )
                uniform1f(
                    prog, "uGrainSize",
                    (param(params, tracks, id, "size", 35.0, timeMs) / 100.0).toFloat(),
                )
                uniform1f(
                    prog, "uStyleStrength",
                    (param(params, tracks, id, "styleStrength", 65.0, timeMs) / 100.0).toFloat(),
                )
                uniform1f(prog, "uFrameSeed", seed)
            }
            "drama" -> {
                uniform1i(prog, "uStyle", param(params, tracks, id, "style", 0.0, timeMs).toInt())
                uniform1f(prog, "uStrength", norm(params, tracks, id, "strength", 60.0, timeMs))
                uniform1f(prog, "uSaturation", norm(params, tracks, id, "saturation", -20.0, timeMs))
            }
            "noir" -> {
                uniform1i(prog, "uStyle", param(params, tracks, id, "style", 0.0, timeMs).toInt())
                uniform1f(prog, "uBrightness", norm(params, tracks, id, "brightness", 0.0, timeMs))
                uniform1f(prog, "uWash", norm(params, tracks, id, "wash", 25.0, timeMs))
                uniform1f(prog, "uGrain", norm(params, tracks, id, "grain", 30.0, timeMs))
                uniform1f(prog, "uStrength", norm(params, tracks, id, "strength", 75.0, timeMs))
                uniform1f(prog, "uFrameSeed", seed)
            }
            "vintage" -> {
                uniform1i(prog, "uStyle", param(params, tracks, id, "style", 0.0, timeMs).toInt())
                uniform1f(prog, "uStrength", norm(params, tracks, id, "strength", 70.0, timeMs))
                uniform1f(prog, "uBrightness", norm(params, tracks, id, "brightness", 0.0, timeMs))
                uniform1f(prog, "uSaturation", norm(params, tracks, id, "saturation", -10.0, timeMs))
                uniform1f(prog, "uVignette", norm(params, tracks, id, "vignette", 35.0, timeMs))
                uniform1f(prog, "uBlur", norm(params, tracks, id, "blur", 15.0, timeMs))
            }
            "selective" -> bindSelective(prog, layer, tracks, timeMs)
        }
    }

    private fun bindSelective(
        prog: GlProgram,
        layer: EditLayer,
        tracks: List<KeyframeTrack>,
        timeMs: Long,
    ) {
        val params = layer.params
        val id = layer.id
        selPosRad.fill(0f)
        selAdj.fill(0f)
        selColor.fill(0.5f)
        val rawPoints = params["points"] as? List<*>
        var count = 0
        if (rawPoints != null) {
            val max = minOf(rawPoints.size, VideoShaderSource.SELECTIVE_MAX_POINTS)
            for (i in 0 until max) {
                val point: Map<*, *> = rawPoints[i] as? Map<*, *> ?: continue
                val slot = count
                val posBase = slot * VideoShaderSource.SELECTIVE_POS_RAD_STRIDE
                val adjBase = slot * VideoShaderSource.SELECTIVE_ADJ_STRIDE
                val colorBase = slot * VideoShaderSource.SELECTIVE_COLOR_STRIDE
                val pointIdx = i
                selPosRad[posBase + 0] = pointNumber(point, tracks, id, pointIdx, "x", 0.5, timeMs).toFloat()
                selPosRad[posBase + 1] = pointNumber(point, tracks, id, pointIdx, "y", 0.5, timeMs).toFloat()
                val rawRadius = pointNumber(point, tracks, id, pointIdx, "radius", 0.28, timeMs)
                selPosRad[posBase + 2] =
                    (if (rawRadius > 1.0) rawRadius / 100.0 else rawRadius).toFloat()
                selAdj[adjBase + 0] = (pointNumber(point, tracks, id, pointIdx, "brightness", 0.0, timeMs) / 100.0).toFloat()
                selAdj[adjBase + 1] = (pointNumber(point, tracks, id, pointIdx, "contrast", 0.0, timeMs) / 100.0).toFloat()
                selAdj[adjBase + 2] = (pointNumber(point, tracks, id, pointIdx, "structure", 0.0, timeMs) / 100.0).toFloat()
                selAdj[adjBase + 3] = (pointNumber(point, tracks, id, pointIdx, "saturation", 0.0, timeMs) / 100.0).toFloat()
                selAdj[adjBase + 4] = (pointNumber(point, tracks, id, pointIdx, "temperature", 0.0, timeMs) / 100.0).toFloat()
                selAdj[adjBase + 5] = (pointNumber(point, tracks, id, pointIdx, "tint", 0.0, timeMs) / 100.0).toFloat()
                selColor[colorBase + 0] = mapNum(point, "sampleR", 0.5).toFloat()
                selColor[colorBase + 1] = mapNum(point, "sampleG", 0.5).toFloat()
                selColor[colorBase + 2] = mapNum(point, "sampleB", 0.5).toFloat()
                count++
            }
        }
        uniform1i(prog, "uCount", count)
        val showMask = (params["showMask"] as? Boolean) ?: false
        val activePoint = param(params, tracks, id, "activePoint", -1.0, timeMs).toInt()
        uniform1i(prog, "uShowMaskIndex", if (showMask) activePoint else -1)
        setFloatArray(prog, "uPointPosRad", selPosRad, VideoShaderSource.SELECTIVE_POS_RAD_COUNT)
        setFloatArray(prog, "uPointAdj", selAdj, VideoShaderSource.SELECTIVE_ADJ_COUNT)
        setFloatArray(prog, "uPointColor", selColor, VideoShaderSource.SELECTIVE_COLOR_COUNT)
    }

    private fun setFloatArray(prog: GlProgram, name: String, data: FloatArray, count: Int) {
        val l = loc(prog, name)
        if (l >= 0) GLES30.glUniform1fv(l, count, data, 0)
    }

    private fun bindCurves(prog: GlProgram, params: JsonMap) {
        if (lutTexture == 0) {
            val arr = IntArray(1)
            GLES30.glGenTextures(1, arr, 0)
            lutTexture = arr[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lutTexture)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            lutParams = null
        }
        if (params != lutParams) {
            val bytes = CurvePresets.buildLutRgba8(params)
            lutBuffer.clear()
            lutBuffer.put(bytes)
            lutBuffer.rewind()
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lutTexture)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, 256, 1, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, lutBuffer,
            )
            lutParams = params
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lutTexture)
        val l = loc(prog, "uLutTex")
        if (l >= 0) GLES30.glUniform1i(l, 1)
        uniform1f(prog, "uHasLut", 1f)
    }

    override fun release() {
        released = true
        try {
            super.release()
        } catch (_: VideoFrameProcessingException) {
            // Best-effort cleanup below still runs.
        } catch (_: RuntimeException) {
            // GL context may already be gone during teardown.
        }
        for (p in programs.values) GLES30.glDeleteProgram(p.id)
        programs.clear()
        blitProgram?.let { GLES30.glDeleteProgram(it.id) }
        blitProgram = null
        destroyFbo(progA)
        destroyFbo(progB)
        progA = null
        progB = null
        if (lutTexture != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(lutTexture), 0)
            lutTexture = 0
        }
        if (vao != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
            vao = 0
        }
        lutParams = null
    }

    companion object {
        private val B_AND_W_WEIGHTS: Map<String, FloatArray> = mapOf(
            "neutral" to floatArrayOf(0.299f, 0.587f, 0.114f),
            "red" to floatArrayOf(0.68f, 0.26f, 0.06f),
            "orange" to floatArrayOf(0.54f, 0.40f, 0.06f),
            "yellow" to floatArrayOf(0.42f, 0.52f, 0.06f),
            "green" to floatArrayOf(0.16f, 0.72f, 0.12f),
            "blue" to floatArrayOf(0.12f, 0.28f, 0.60f),
        )

        private val POINT_FIELDS = listOf(
            "x", "y", "radius", "brightness", "contrast",
            "structure", "saturation", "temperature", "tint",
        )

        /** Precomputed `point.<i>.<field>` keys; avoids per-frame string allocation. */
        private val POINT_KEYS: Array<Array<String>> = Array(8) { i ->
            Array(POINT_FIELDS.size) { f -> "point.$i.${POINT_FIELDS[f]}" }
        }

        private fun pointFieldIndex(field: String): Int = POINT_FIELDS.indexOf(field)
    }
}
