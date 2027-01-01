package app.colorcrop.editor.engine.video

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import app.colorcrop.editor.engine.export.ExportAuxProvider
import app.colorcrop.editor.engine.export.GpuStageRenderer
import app.colorcrop.editor.engine.gpu.AuxFrame
import app.colorcrop.editor.engine.gpu.StackPlan
import app.colorcrop.editor.engine.gpu.StackRenderer
import app.colorcrop.editor.engine.gpu.StagePlan
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.TextRangeSupport
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Hardware-accelerated Android 13+ video exporter that runs every enabled
 * photo-editor layer (all 33 AGSL tools + keyframed Selective/Vignette) on
 * every decoded frame through the exact [StackRenderer] + [GpuStageRenderer]
 * pipeline used by the editor.
 *
 * Pipeline:
 * 1. `MediaExtractor` detects video/audio tracks, rotation, duration, and FPS.
 * 2. Hardware `MediaCodec` decodes into `SurfaceTexture` (`GL_TEXTURE_EXTERNAL_OES`).
 * 3. OES shader bakes rotation + top-down Bitmap orientation into a reused FBO ->
 *    reused `ByteBuffer` -> reused `ARGB_8888` input `Bitmap`.
 * 4. Per frame, `KeyframeEvaluator` evaluates tracks at `presentationTimeUs`,
 *    and reused `StackRenderer` + `GpuStageRenderer` render to exact even `(outW, outH)`.
 * 5. `GLUtils.texSubImage2D` uploads onto one pre-allocated GL 2D texture,
 *    draws right-side-up to the H.264 `MediaCodec` encoder's EGL input surface,
 *    stamps exact source PTS via `EGLExt.eglPresentationTimeANDROID`, and muxes
 *    to MP4 with lossless direct audio copy into `Movies/colorCrop` (`IS_PENDING` 1→0).
 */
/** Progress snapshot reported during video export. */
data class VideoExportProgress(
    val fraction: Float,
    val frameIndex: Long,
    val estimatedTotalFrames: Long,
    val softwareEncode: Boolean = false,
)

class AgslVideoExporter(private val context: Context) {

    @Volatile
    private var cancelled = false

    /** Signals cooperative cancellation; safe to call from any thread. */
    fun cancel() {
        cancelled = true
    }

    /** Exports [config] to `Movies/colorCrop` and returns the published MediaStore URI. */
    suspend fun export(
        config: VideoExportConfig,
        onProgress: (Float) -> Unit = {},
        onDetailedProgress: ((VideoExportProgress) -> Unit)? = null,
    ): Uri {
        cancelled = false
        val appContext = context.applicationContext
        val tempDir = File(appContext.cacheDir, "video_export")
        if (!tempDir.exists() && !tempDir.mkdirs()) {
            throw IOException("Could not create video export cache directory")
        }
        val tempFile = File(tempDir, "export_${System.nanoTime()}.mp4")
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "colorcrop-agsl-video-export").apply { isDaemon = true }
        }
        val exportDispatcher = executor.asCoroutineDispatcher()
        try {
            val activeCoroutine = coroutineContext
            withContext(exportDispatcher) {
                runExport(
                    appContext = appContext,
                    config = config,
                    tempFile = tempFile,
                    isAlive = { activeCoroutine.isActive && !cancelled },
                    onProgress = onProgress,
                    onDetailedProgress = onDetailedProgress,
                )
            }
            if (cancelled || !coroutineContext.isActive) {
                throw CancellationException("Export cancelled")
            }
            return withContext(Dispatchers.IO) {
                publishToMediaStore(appContext, tempFile, config)
            }
        } finally {
            executor.shutdown()
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
            }
        }
    }

    private fun runExport(
        appContext: Context,
        config: VideoExportConfig,
        tempFile: File,
        isAlive: () -> Boolean,
        onProgress: (Float) -> Unit,
        onDetailedProgress: ((VideoExportProgress) -> Unit)?,
    ) {
        val uri = Uri.parse(config.inputUri)
        val probe = probeSource(appContext, uri, config)
        val enabledLayers = config.layers.filter { it.enabled }
        val plan = VideoCodecCapabilities.planExport(
            srcDisplayWidth = probe.displayWidth,
            srcDisplayHeight = probe.displayHeight,
            layers = enabledLayers,
            preset = config.resolution,
            fps = probe.fps,
            mime = MediaFormat.MIMETYPE_VIDEO_AVC,
        )
        val outW = plan.width
        val outH = plan.height
        val (decodeW, decodeH) = VideoExportMath.decodeTargetSizeForOutput(
            srcDisplayWidth = probe.displayWidth,
            srcDisplayHeight = probe.displayHeight,
            layers = enabledLayers,
            outW = outW,
            outH = outH,
        )
        if (outW <= 0 || outH <= 0 || decodeW <= 0 || decodeH <= 0) {
            throw IOException("Invalid video export dimensions (${outW}x$outH)")
        }
        Log.i(
            TAG,
            "Export plan: ${plan.encodePath} ${plan.encoderMime} (${plan.encoderName ?: "default"}) " +
                "${probe.displayWidth}x${probe.displayHeight} -> ${outW}x$outH @ ${probe.fps} fps",
        )
        val videoMime = probe.videoFormat.getString(MediaFormat.KEY_MIME)
            ?: throw IOException("Video track missing MIME type")
        val decoderChoices = VideoCodecCapabilities.decoderCandidates(
            mime = videoMime,
            encodedWidth = probe.encodedWidth,
            encodedHeight = probe.encodedHeight,
            fps = probe.fps,
        ).ifEmpty { listOf(VideoCodecCapabilities.DecoderChoice(name = "", isSoftware = false)) }

        var lastError: Throwable? = null
        for ((attemptIdx, choice) in decoderChoices.withIndex()) {
            if (!isAlive()) throw CancellationException("Export cancelled")
            if (tempFile.exists()) runCatching { tempFile.delete() }
            try {
                runExportAttempt(
                    appContext = appContext,
                    uri = uri,
                    probe = probe,
                    videoMime = videoMime,
                    decoderName = choice.name.takeIf { it.isNotEmpty() },
                    plan = plan,
                    config = config,
                    enabledLayers = enabledLayers,
                    outW = outW,
                    outH = outH,
                    decodeW = decodeW,
                    decodeH = decodeH,
                    tempFile = tempFile,
                    isAlive = isAlive,
                    onProgress = onProgress,
                    onDetailedProgress = onDetailedProgress,
                )
                return
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                lastError = t
                val hasFallback = attemptIdx < decoderChoices.lastIndex
                if (hasFallback) {
                    Log.w(
                        TAG,
                        "Decoder '${choice.name.ifEmpty { "default" }}' failed for " +
                            "${probe.encodedWidth}x${probe.encodedHeight} $videoMime; " +
                            "retrying with '${decoderChoices[attemptIdx + 1].name}'",
                        t,
                    )
                }
            }
        }
        throw lastError ?: IOException("Video export failed")
    }

    private class ConfiguredEncoder(
        val codec: MediaCodec,
        val inputSurface: Surface?,
        val useByteBuffer: Boolean,
        val colorFormat: Int,
    )

    private fun createAndConfigureEncoder(
        plan: ExportResolutionPlan,
        outW: Int,
        outH: Int,
        fpsInt: Int,
        bitrate: Int,
    ): ConfiguredEncoder {
        fun buildFormat(colorFormat: Int): MediaFormat =
            MediaFormat.createVideoFormat(plan.encoderMime, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fpsInt)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

        fun openCodec(): MediaCodec =
            if (plan.encoderName != null) {
                MediaCodec.createByCodecName(plan.encoderName)
            } else {
                MediaCodec.createEncoderByType(plan.encoderMime)
            }

        // Try Surface input first (zero CPU YUV conversion).
        var surfaceCodec: MediaCodec? = null
        val surfaceErr = try {
            val codec = openCodec()
            surfaceCodec = codec
            codec.configure(
                buildFormat(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface),
                null,
                null,
                MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            val surface = codec.createInputSurface()
            codec.start()
            return ConfiguredEncoder(
                codec = codec,
                inputSurface = surface,
                useByteBuffer = false,
                colorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
            )
        } catch (t: Throwable) {
            runCatching { surfaceCodec?.release() }
            t
        }

        // Software encoders at 4K may reject Surface input; fall back to YUV420Flexible ByteBuffers.
        if (plan.encodePath != EncodePath.SOFTWARE) throw surfaceErr
        Log.w(
            TAG,
            "Surface input rejected by software encoder ${plan.encoderName ?: plan.encoderMime} at ${outW}x$outH; " +
                "falling back to COLOR_FormatYUV420Flexible",
            surfaceErr,
        )
        val yuvFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        val codec = openCodec()
        return try {
            codec.configure(buildFormat(yuvFormat), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val actualFmt = runCatching {
                codec.inputFormat.getInteger(MediaFormat.KEY_COLOR_FORMAT)
            }.getOrDefault(yuvFormat)
            ConfiguredEncoder(
                codec = codec,
                inputSurface = null,
                useByteBuffer = true,
                colorFormat = actualFmt,
            )
        } catch (t: Throwable) {
            runCatching { codec.release() }
            throw t
        }
    }

    private fun runExportAttempt(
        appContext: Context,
        uri: Uri,
        probe: SourceProbe,
        videoMime: String,
        decoderName: String?,
        plan: ExportResolutionPlan,
        config: VideoExportConfig,
        enabledLayers: List<EditLayer>,
        outW: Int,
        outH: Int,
        decodeW: Int,
        decodeH: Int,
        tempFile: File,
        isAlive: () -> Boolean,
        onProgress: (Float) -> Unit,
        onDetailedProgress: ((VideoExportProgress) -> Unit)?,
    ) {
        val rawBitrate = VideoExportMath.bitrateBps(outW, outH, probe.fps)
        val bitrate = if (plan.encoderMime == MediaFormat.MIMETYPE_VIDEO_HEVC) {
            (rawBitrate * 0.8f).roundToInt().coerceAtLeast(2_000_000)
        } else {
            rawBitrate
        }
        val fpsInt = probe.fps.roundToInt().coerceIn(15, 120)
        val estimatedTotalFrames = if (probe.durationUs > 0L) {
            max(1L, ((probe.durationUs.toDouble() / 1_000_000.0) * probe.fps).roundToInt().toLong())
        } else {
            0L
        }

        val videoExtractor = MediaExtractor()
        var audioExtractor: MediaExtractor? = null
        var preparedAudio: VideoAudioMixer.PreparedAudio? = null
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var encoderSurface: Surface? = null
        var decoderSurface: Surface? = null
        var surfaceTexture: SurfaceTexture? = null
        var stThread: HandlerThread? = null
        var egl: EglPipeline? = null
        var stackRenderer: StackRenderer? = null
        var auxProvider: ExportAuxProvider? = null
        var decodeBitmap: Bitmap? = null
        var muxerStarted = false
        var muxerVideoTrack = -1
        var muxerAudioTrack = -1
        var muxerVideoSamples = 0L
        var lastVideoPtsUs = Long.MIN_VALUE

        try {
            bindExtractor(appContext, videoExtractor, uri)
            videoExtractor.selectTrack(probe.videoTrackIndex)

            val configuredEnc = createAndConfigureEncoder(plan, outW, outH, fpsInt, bitrate)
            encoder = configuredEnc.codec
            encoderSurface = configuredEnc.inputSurface
            val useByteBuffer = configuredEnc.useByteBuffer
            val encColorFormat = configuredEnc.colorFormat

            // Pre-allocate reused YUV420 buffers ONLY for software ByteBuffer fallback (zero per-frame heap churn).
            val reusedArgb: IntArray? = if (useByteBuffer) IntArray(outW * outH) else null
            val reusedYuvBuf: ByteBuffer? = if (useByteBuffer) {
                ByteBuffer.allocateDirect(outW * outH + ((outW * outH) ushr 1))
            } else {
                null
            }

            egl = EglPipeline(
                encoderSurface = encoderSurface,
                decodeW = decodeW,
                decodeH = decodeH,
                outW = outW,
                outH = outH,
            )

            stThread = HandlerThread("colorcrop-video-st").apply { start() }
            val stHandler = Handler(stThread.looper)
            val frameLock = ReentrantLock()
            val frameCondition = frameLock.newCondition()
            var frameAvailable = false

            surfaceTexture = SurfaceTexture(egl.oesTexId).apply {
                setDefaultBufferSize(probe.encodedWidth.coerceAtLeast(1), probe.encodedHeight.coerceAtLeast(1))
                setOnFrameAvailableListener({
                    frameLock.withLock {
                        frameAvailable = true
                        frameCondition.signalAll()
                    }
                }, stHandler)
            }
            decoderSurface = Surface(surfaceTexture)

            // Ask decoder not to auto-rotate so our OES shader applies rotation deterministically.
            val decFormat = cloneVideoFormatForDecode(probe.videoFormat)
            decoder = (if (decoderName != null) {
                MediaCodec.createByCodecName(decoderName)
            } else {
                MediaCodec.createDecoderByType(videoMime)
            }).apply {
                configure(decFormat, decoderSurface, null, 0)
                start()
            }

            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(0)

            val desiredAudio = config.audioTrack
            if (desiredAudio != null) {
                preparedAudio = try {
                    VideoAudioMixer.prepareAudioForExport(
                        context = appContext,
                        videoUri = uri,
                        videoDurationUs = probe.durationUs,
                        track = desiredAudio,
                        isAlive = isAlive,
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    Log.w(TAG, "Custom audio preparation failed; falling back to source audio", t)
                    null
                }
            }

            stackRenderer = StackRenderer()
            auxProvider = ExportAuxProvider(appContext)
            val stagePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

            val readBuffer = ByteBuffer.allocateDirect(decodeW * decodeH * 4).order(ByteOrder.nativeOrder())
            decodeBitmap = Bitmap.createBitmap(decodeW, decodeH, Bitmap.Config.ARGB_8888)
            val stMatrix = FloatArray(16)
            var shaderRotation = probe.rotationDegrees

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var encoderSentEos = false
            var framesProcessed = 0L
            val estimatedDurationUs = probe.durationUs.coerceAtLeast(1L)

            fun checkAlive() {
                if (!isAlive()) throw CancellationException("Export cancelled")
            }

            fun drainEncoder(endOfStream: Boolean) {
                val enc = encoder
                val mx = muxer
                var emptyEosPolls = 0
                while (true) {
                    val outIdx = enc.dequeueOutputBuffer(encInfo, if (endOfStream) 10_000L else 0L)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) return
                            checkAlive()
                            emptyEosPolls++
                            if (emptyEosPolls >= MAX_EOS_EMPTY_POLLS) {
                                throw IOException("Timed out draining H.264 encoder EOS")
                            }
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (muxerStarted) {
                                throw IOException("Encoder output format changed twice")
                            }
                            muxerVideoTrack = mx.addTrack(enc.outputFormat)
                            val customAudio = preparedAudio
                            if (customAudio != null) {
                                muxerAudioTrack = runCatching { mx.addTrack(customAudio.format) }
                                    .onFailure { Log.w(TAG, "Skipping custom audio track during mux", it) }
                                    .getOrDefault(-1)
                            } else if (probe.audioFormat != null && probe.audioTrackIndex >= 0) {
                                muxerAudioTrack = runCatching { mx.addTrack(probe.audioFormat) }
                                    .onFailure { Log.w(TAG, "Skipping audio track during mux", it) }
                                    .getOrDefault(-1)
                            }
                            mx.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            emptyEosPolls = 0
                            val outBuf = enc.getOutputBuffer(outIdx)
                                ?: throw IOException("Encoder output buffer $outIdx was null")
                            val isCodecConfig = (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (!isCodecConfig && encInfo.size > 0 && muxerStarted) {
                                outBuf.position(encInfo.offset)
                                outBuf.limit(encInfo.offset + encInfo.size)
                                mx.writeSampleData(muxerVideoTrack, outBuf, encInfo)
                                muxerVideoSamples++
                            }
                            val eos = (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            enc.releaseOutputBuffer(outIdx, false)
                            if (eos) return
                        }
                    }
                }
            }

            while (!outputDone) {
                checkAlive()

                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                            ?: throw IOException("Decoder input buffer $inIdx was null")
                        val sampleSize = videoExtractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val ptsUs = videoExtractor.sampleTime.coerceAtLeast(0L)
                            val flags = videoExtractor.sampleFlags
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, flags)
                            videoExtractor.advance()
                        }
                    }
                }

                val outIdx = decoder.dequeueOutputBuffer(decInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = decoder.outputFormat
                        val fmtW = fmt.optInt(MediaFormat.KEY_WIDTH, probe.encodedWidth)
                        val fmtH = fmt.optInt(MediaFormat.KEY_HEIGHT, probe.encodedHeight)
                        val baked = VideoExportMath.decoderBakedRotation(
                            srcRotationDegrees = probe.rotationDegrees,
                            srcDisplayWidth = probe.displayWidth,
                            srcDisplayHeight = probe.displayHeight,
                            decoderOutWidth = fmtW,
                            decoderOutHeight = fmtH,
                        )
                        shaderRotation = if (baked) 0 else probe.rotationDegrees
                    }
                    outIdx >= 0 -> {
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val doRender = decInfo.size > 0 && !isEos
                        if (doRender) {
                            frameLock.withLock { frameAvailable = false }
                        }
                        val rawPtsUs = decInfo.presentationTimeUs.coerceAtLeast(0L)
                        decoder.releaseOutputBuffer(outIdx, doRender)

                        if (doRender) {
                            awaitFrameAvailable(frameLock, frameCondition, { frameAvailable }, isAlive)
                            egl.makeDecodeCurrent()
                            surfaceTexture.updateTexImage()
                            surfaceTexture.getTransformMatrix(stMatrix)
                            egl.drawOesToReadback(stMatrix, shaderRotation, readBuffer)
                            readBuffer.rewind()
                            decodeBitmap.copyPixelsFromBuffer(readBuffer)

                            checkAlive()
                            val timeMs = KeyframeEvaluator.frameTimeMs(rawPtsUs, 0L)
                            val paramLayers = if (config.keyframes.isEmpty()) {
                                enabledLayers
                            } else {
                                KeyframeEvaluator.evaluateLayers(enabledLayers, config.keyframes, timeMs)
                            }
                            val rawFrameLayers = if (config.maskKeyframes.isEmpty()) {
                                paramLayers
                            } else {
                                MaskKeyframeEvaluator.evaluateLayers(paramLayers, config.maskKeyframes, timeMs)
                            }
                            val clipDurationMs = (estimatedDurationUs / 1000L).coerceAtLeast(0L)
                            val frameLayers = if (rawFrameLayers.any { it.tool == "text" }) {
                                rawFrameLayers.filterNot {
                                    it.tool == "text" && !TextRangeSupport.isVisibleAt(it.params, timeMs, clipDurationMs)
                                }
                            } else {
                                rawFrameLayers
                            }
                            val monoPtsUs = if (lastVideoPtsUs == Long.MIN_VALUE || rawPtsUs > lastVideoPtsUs) {
                                rawPtsUs
                            } else {
                                lastVideoPtsUs + 1L
                            }
                            lastVideoPtsUs = monoPtsUs

                            if (useByteBuffer) {
                                renderAndQueueYuvFrame(
                                    encoder = encoder,
                                    input = decodeBitmap,
                                    frameLayers = frameLayers,
                                    outW = outW,
                                    outH = outH,
                                    ptsUs = monoPtsUs,
                                    colorFormat = encColorFormat,
                                    reusedArgb = reusedArgb!!,
                                    reusedYuvBuf = reusedYuvBuf!!,
                                    stackRenderer = stackRenderer,
                                    auxProvider = auxProvider,
                                    stagePaint = stagePaint,
                                    drain = { drainEncoder(endOfStream = false) },
                                    isAlive = isAlive,
                                )
                            } else {
                                renderAndUploadFrame(
                                    egl = egl,
                                    input = decodeBitmap,
                                    frameLayers = frameLayers,
                                    outW = outW,
                                    outH = outH,
                                    stackRenderer = stackRenderer,
                                    auxProvider = auxProvider,
                                    stagePaint = stagePaint,
                                )
                                egl.makeEncodeCurrent()
                                egl.drawTextureToEncoder(monoPtsUs * 1000L)
                            }
                            drainEncoder(endOfStream = false)

                            framesProcessed++
                            val frac = if (probe.durationUs > 0L) {
                                (rawPtsUs.toFloat() / estimatedDurationUs.toFloat()).coerceIn(0f, 0.94f)
                            } else {
                                ((framesProcessed.toFloat() / (framesProcessed + 10f)) * 0.94f)
                            }
                            onProgress(frac)
                            onDetailedProgress?.invoke(
                                VideoExportProgress(
                                    fraction = frac,
                                    frameIndex = framesProcessed,
                                    estimatedTotalFrames = estimatedTotalFrames,
                                    softwareEncode = plan.encodePath == EncodePath.SOFTWARE,
                                ),
                            )
                        }

                        if (isEos) {
                            outputDone = true
                            if (!encoderSentEos) {
                                if (useByteBuffer) {
                                    queueYuvEos(encoder, (lastVideoPtsUs + 1L).coerceAtLeast(0L), { drainEncoder(false) }, isAlive)
                                } else {
                                    encoder.signalEndOfInputStream()
                                }
                                encoderSentEos = true
                            }
                            drainEncoder(endOfStream = true)
                        }
                    }
                }
            }

            if (!muxerStarted || muxerVideoSamples <= 0L) {
                throw IOException("Export produced no video frames")
            }

            // Mux trimmed/mixed custom audio (or copy original audio directly when none attached).
            val customAudio = preparedAudio
            if (muxerAudioTrack >= 0 && customAudio != null) {
                checkAlive()
                audioExtractor = MediaExtractor().also { ax ->
                    ax.setDataSource(customAudio.file.absolutePath)
                    ax.selectTrack(customAudio.trackIndex)
                }
                copyAudioTrack(
                    extractor = audioExtractor,
                    muxer = muxer,
                    audioTrack = muxerAudioTrack,
                    maxSizeBytes = customAudio.maxInputSize,
                    isAlive = isAlive,
                    startOffsetUs = customAudio.startOffsetUs,
                    maxDurationUs = minOf(customAudio.maxDurationUs, estimatedDurationUs),
                )
            } else if (muxerAudioTrack >= 0 && probe.audioTrackIndex >= 0) {
                checkAlive()
                audioExtractor = MediaExtractor().also { ax ->
                    bindExtractor(appContext, ax, uri)
                    ax.selectTrack(probe.audioTrackIndex)
                }
                copyAudioTrack(
                    extractor = audioExtractor,
                    muxer = muxer,
                    audioTrack = muxerAudioTrack,
                    maxSizeBytes = probe.audioMaxInputSize,
                    isAlive = isAlive,
                )
            }
            onProgress(1f)
        } finally {
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor?.release() }
            preparedAudio?.let { pa ->
                if (pa.ownsTempFile) runCatching { pa.file.delete() }
            }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted && muxerVideoSamples > 0L) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
            runCatching { decoderSurface?.release() }
            runCatching { surfaceTexture?.release() }
            runCatching { stThread?.quitSafely() }
            runCatching { egl?.release() }
            runCatching { encoderSurface?.release() }
            runCatching { stackRenderer?.close() }
            runCatching { auxProvider?.close() }
            runCatching { GpuStageRenderer.closeCurrentThread() }
            decodeBitmap?.let { if (!it.isRecycled) runCatching { it.recycle() } }
        }
    }

    private fun renderAndQueueYuvFrame(
        encoder: MediaCodec,
        input: Bitmap,
        frameLayers: List<EditLayer>,
        outW: Int,
        outH: Int,
        ptsUs: Long,
        colorFormat: Int,
        reusedArgb: IntArray,
        reusedYuvBuf: ByteBuffer,
        stackRenderer: StackRenderer,
        auxProvider: ExportAuxProvider,
        stagePaint: Paint,
        drain: () -> Unit,
        isAlive: () -> Boolean,
    ) {
        var finalHw: Bitmap? = null
        var softwareOut: Bitmap? = null
        var fitted: Bitmap? = null
        try {
            val ready = if (frameLayers.isEmpty()) {
                finalHw = null
                if (input.width == outW && input.height == outH) {
                    input
                } else {
                    Bitmap.createScaledBitmap(input, outW, outH, true).also { fitted = it }
                }
            } else {
                val stages = StackPlan.planStages(frameLayers, input.width, input.height)
                val rendered = executeStages(stages, input, outW, outH, stackRenderer, auxProvider, stagePaint)
                finalHw = rendered
                val sw = if (rendered.config == Bitmap.Config.HARDWARE) {
                    rendered.copy(Bitmap.Config.ARGB_8888, false)
                        ?: throw IOException("Unable to read rendered video frame into ARGB_8888")
                } else {
                    rendered
                }
                softwareOut = sw
                if (sw.width == outW && sw.height == outH) sw
                else Bitmap.createScaledBitmap(sw, outW, outH, true).also { fitted = it }
            }
            ready.getPixels(reusedArgb, 0, outW, 0, 0, outW, outH)
        } finally {
            fitted?.let { if (it !== input && !it.isRecycled) it.recycle() }
            softwareOut?.let { if (it !== input && !it.isRecycled) it.recycle() }
            finalHw?.let { if (it !== softwareOut && it !== input && !it.isRecycled) it.recycle() }
        }
        val inIdx = dequeueEncoderInputWithDrain(encoder, drain, isAlive)
        val inputImage = runCatching { encoder.getInputImage(inIdx) }.getOrNull()
        if (inputImage != null) {
            try {
                val planes = inputImage.planes
                Yuv420Converter.argbToYuv420Planes(
                    argb = reusedArgb,
                    width = outW,
                    height = outH,
                    yBuf = planes[0].buffer,
                    yRowStride = planes[0].rowStride,
                    yPixelStride = planes[0].pixelStride,
                    uBuf = planes[1].buffer,
                    uRowStride = planes[1].rowStride,
                    uPixelStride = planes[1].pixelStride,
                    vBuf = planes[2].buffer,
                    vRowStride = planes[2].rowStride,
                    vPixelStride = planes[2].pixelStride,
                )
            } finally {
                runCatching { inputImage.close() }
            }
            val sizeBytes = outW * outH + ((outW * outH) ushr 1)
            encoder.queueInputBuffer(inIdx, 0, sizeBytes, ptsUs, 0)
        } else {
            val inBuf = encoder.getInputBuffer(inIdx)
                ?: throw IOException("Encoder input buffer $inIdx was null")
            if (colorFormat == COLOR_FORMAT_YUV420_PLANAR) {
                Yuv420Converter.argbToI420(reusedArgb, outW, outH, reusedYuvBuf)
            } else {
                Yuv420Converter.argbToNv12(reusedArgb, outW, outH, reusedYuvBuf)
            }
            inBuf.clear()
            inBuf.put(reusedYuvBuf)
            encoder.queueInputBuffer(inIdx, 0, reusedYuvBuf.limit(), ptsUs, 0)
        }
    }

    private fun dequeueEncoderInputWithDrain(
        encoder: MediaCodec,
        drain: () -> Unit,
        isAlive: () -> Boolean,
    ): Int {
        var polls = 0
        while (true) {
            if (!isAlive()) throw CancellationException("Export cancelled")
            val idx = encoder.dequeueInputBuffer(10_000L)
            if (idx >= 0) return idx
            drain()
            polls++
            if (polls >= MAX_EOS_EMPTY_POLLS) {
                throw IOException("Timed out waiting for software encoder input buffer")
            }
        }
    }

    private fun queueYuvEos(
        encoder: MediaCodec,
        ptsUs: Long,
        drain: () -> Unit,
        isAlive: () -> Boolean,
    ) {
        val inIdx = dequeueEncoderInputWithDrain(encoder, drain, isAlive)
        encoder.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
    }

    private fun renderAndUploadFrame(
        egl: EglPipeline,
        input: Bitmap,
        frameLayers: List<EditLayer>,
        outW: Int,
        outH: Int,
        stackRenderer: StackRenderer,
        auxProvider: ExportAuxProvider,
        stagePaint: Paint,
    ) {
        if (frameLayers.isEmpty()) {
            val scaled = if (input.width == outW && input.height == outH) {
                input
            } else {
                Bitmap.createScaledBitmap(input, outW, outH, true)
            }
            try {
                egl.uploadBitmap(scaled)
            } finally {
                if (scaled !== input && !scaled.isRecycled) scaled.recycle()
            }
            return
        }

        val stages = StackPlan.planStages(frameLayers, input.width, input.height)
        val finalHw = executeStages(
            stages = stages,
            initial = input,
            outW = outW,
            outH = outH,
            stackRenderer = stackRenderer,
            auxProvider = auxProvider,
            stagePaint = stagePaint,
        )
        var softwareOut: Bitmap? = null
        try {
            softwareOut = if (finalHw.config == Bitmap.Config.HARDWARE) {
                finalHw.copy(Bitmap.Config.ARGB_8888, false)
                    ?: throw IOException("Unable to read rendered video frame into ARGB_8888")
            } else {
                finalHw
            }
            if (softwareOut.width == outW && softwareOut.height == outH) {
                egl.uploadBitmap(softwareOut)
            } else {
                val fitted = Bitmap.createScaledBitmap(softwareOut, outW, outH, true)
                try {
                    egl.uploadBitmap(fitted)
                } finally {
                    if (fitted !== softwareOut && !fitted.isRecycled) fitted.recycle()
                }
            }
        } finally {
            if (softwareOut != null && softwareOut !== finalHw && softwareOut !== input && !softwareOut.isRecycled) {
                softwareOut.recycle()
            }
            if (finalHw !== input && !finalHw.isRecycled) {
                finalHw.recycle()
            }
        }
    }

    private fun executeStages(
        stages: List<StagePlan>,
        initial: Bitmap,
        outW: Int,
        outH: Int,
        stackRenderer: StackRenderer,
        auxProvider: ExportAuxProvider,
        stagePaint: Paint,
    ): Bitmap {
        if (stages.isEmpty()) {
            return initial.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IOException("Unable to copy video frame")
        }
        var current = initial
        var ownsCurrent = false
        try {
            stages.forEachIndexed { index, stage ->
                val isLast = index == stages.lastIndex
                val targetW = if (isLast) outW else stage.outputWidth
                val targetH = if (isLast) outH else stage.outputHeight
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
                val dither = if (isLast) {
                    StackRenderer.DitherContext(
                        outputWidth = targetW,
                        outputHeight = targetH,
                        splitX = -1f,
                        origShader = null,
                        origWidth = targetW,
                        origHeight = targetH,
                    )
                } else {
                    null
                }
                val built = try {
                    stackRenderer.buildStage(
                        stage = stage,
                        auxFrame = AuxFrame.identity(targetW, targetH),
                        softwareInput = softwareInput,
                        provider = auxProvider,
                        dither = dither,
                        stageInput = if (stage.requiresStageInput) current else null,
                    )
                } catch (t: Throwable) {
                    if (recycleSoftwareInput) softwareInput?.let { if (!it.isRecycled) it.recycle() }
                    throw t
                }
                val output = try {
                    GpuStageRenderer.render(
                        input = current,
                        srcRect = null,
                        width = targetW,
                        height = targetH,
                        effect = built.effect,
                        paint = stagePaint,
                    )
                } finally {
                    built.releaseAux()
                    if (recycleSoftwareInput) softwareInput?.let { if (!it.isRecycled) it.recycle() }
                }
                if (ownsCurrent && !current.isRecycled) current.recycle()
                current = output
                ownsCurrent = true
            }
            ownsCurrent = false
            return current
        } finally {
            if (ownsCurrent && !current.isRecycled) current.recycle()
        }
    }

    private fun awaitFrameAvailable(
        lock: ReentrantLock,
        condition: Condition,
        isReady: () -> Boolean,
        isAlive: () -> Boolean,
    ) {
        val deadlineNs = System.nanoTime() + FRAME_WAIT_TIMEOUT_NS
        lock.withLock {
            while (!isReady()) {
                if (!isAlive()) throw CancellationException("Export cancelled")
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) {
                    throw IOException("Timed out waiting for decoded video frame")
                }
                condition.await(minOf(remainingNs, 100_000_000L), TimeUnit.NANOSECONDS)
            }
        }
    }

    private fun copyAudioTrack(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        audioTrack: Int,
        maxSizeBytes: Int,
        isAlive: () -> Boolean,
        startOffsetUs: Long = 0L,
        maxDurationUs: Long = Long.MAX_VALUE,
    ) {
        if (startOffsetUs > 0L) {
            runCatching { extractor.seekTo(startOffsetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }
        }
        val buf = ByteBuffer.allocateDirect(max(256 * 1024, maxSizeBytes))
        val info = MediaCodec.BufferInfo()
        var lastPtsUs = Long.MIN_VALUE
        while (true) {
            if (!isAlive()) throw CancellationException("Export cancelled")
            buf.clear()
            val sampleSize = extractor.readSampleData(buf, 0)
            if (sampleSize < 0) break
            val rawPts = extractor.sampleTime
            if (rawPts >= 0L) {
                if (rawPts < startOffsetUs) {
                    extractor.advance()
                    continue
                }
                val rebasedPts = VideoAudioMath.rebasePtsUs(rawPts, startOffsetUs)
                if (maxDurationUs < Long.MAX_VALUE && rebasedPts > maxDurationUs) break
                val flags = extractor.sampleFlags
                val isConfig = (flags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0 && sampleSize == 0
                if (!isConfig) {
                    val monoPts = if (lastPtsUs == Long.MIN_VALUE || rebasedPts >= lastPtsUs) rebasedPts else lastPtsUs
                    lastPtsUs = monoPts
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = monoPts
                    info.flags = if ((flags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    runCatching { muxer.writeSampleData(audioTrack, buf, info) }
                        .onFailure {
                            Log.w(TAG, "Audio copy stopped cleanly after write error", it)
                            return
                        }
                }
            }
            extractor.advance()
        }
    }

    private data class SourceProbe(
        val videoTrackIndex: Int,
        val videoFormat: MediaFormat,
        val audioTrackIndex: Int,
        val audioFormat: MediaFormat?,
        val audioMaxInputSize: Int,
        val encodedWidth: Int,
        val encodedHeight: Int,
        val rotationDegrees: Int,
        val displayWidth: Int,
        val displayHeight: Int,
        val durationUs: Long,
        val fps: Float,
    )

    private fun probeSource(
        appContext: Context,
        uri: Uri,
        config: VideoExportConfig,
    ): SourceProbe {
        val extractor = MediaExtractor()
        try {
            bindExtractor(appContext, extractor, uri)
            var videoTrack = -1
            var videoFormat: MediaFormat? = null
            var audioTrack = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (videoTrack < 0 && mime.startsWith("video/")) {
                    videoTrack = i
                    videoFormat = fmt
                } else if (audioTrack < 0 && mime.startsWith("audio/")) {
                    audioTrack = i
                    audioFormat = fmt
                }
            }
            val vf = videoFormat ?: throw IOException("No video track found")
            val encW = vf.optInt(MediaFormat.KEY_WIDTH, config.sourceWidth)
            val encH = vf.optInt(MediaFormat.KEY_HEIGHT, config.sourceHeight)
            val rot = ((vf.optInt(MediaFormat.KEY_ROTATION, config.rotationDegrees) % 360) + 360) % 360
            val durationUs = vf.optLong(MediaFormat.KEY_DURATION, config.durationMs * 1000L).coerceAtLeast(0L)
            val formatFps = vf.optFloat(MediaFormat.KEY_FRAME_RATE)
            val sampleCount = if (formatFps == null && config.fps <= 0f && durationUs > 0L) {
                countSamples(extractor, videoTrack)
            } else {
                0L
            }
            val fps = VideoExportMath.detectFps(
                formatFps = formatFps,
                sampleCount = sampleCount,
                durationUs = durationUs,
                fallbackFps = if (config.fps > 0f) config.fps else 30f,
            )
            val displayW = VideoExportMath.displayWidth(encW, encH, rot)
            val displayH = VideoExportMath.displayHeight(encW, encH, rot)
            val audioMax = audioFormat?.optInt(MediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024) ?: 256 * 1024
            return SourceProbe(
                videoTrackIndex = videoTrack,
                videoFormat = vf,
                audioTrackIndex = audioTrack,
                audioFormat = audioFormat,
                audioMaxInputSize = audioMax,
                encodedWidth = encW,
                encodedHeight = encH,
                rotationDegrees = rot,
                displayWidth = displayW,
                displayHeight = displayH,
                durationUs = durationUs,
                fps = fps,
            )
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun countSamples(extractor: MediaExtractor, trackIndex: Int): Long {
        extractor.selectTrack(trackIndex)
        var count = 0L
        while (extractor.sampleTime >= 0L && count < 100_000L) {
            count++
            if (!extractor.advance()) break
        }
        extractor.unselectTrack(trackIndex)
        return count
    }

    private fun cloneVideoFormatForDecode(src: MediaFormat): MediaFormat {
        val mime = src.getString(MediaFormat.KEY_MIME) ?: throw IOException("Video MIME missing")
        val w = src.getInteger(MediaFormat.KEY_WIDTH)
        val h = src.getInteger(MediaFormat.KEY_HEIGHT)
        val out = MediaFormat.createVideoFormat(mime, w, h)
        out.setInteger(MediaFormat.KEY_ROTATION, 0)
        for (csd in listOf("csd-0", "csd-1", "csd-2")) {
            if (src.containsKey(csd)) {
                src.getByteBuffer(csd)?.let { buf ->
                    val dup = ByteBuffer.allocateDirect(buf.remaining())
                    dup.put(buf.duplicate())
                    dup.flip()
                    out.setByteBuffer(csd, dup)
                }
            }
        }
        if (src.containsKey(MediaFormat.KEY_DURATION)) {
            out.setLong(MediaFormat.KEY_DURATION, src.getLong(MediaFormat.KEY_DURATION))
        }
        if (src.containsKey(MediaFormat.KEY_FRAME_RATE)) {
            src.optFloat(MediaFormat.KEY_FRAME_RATE)?.let { out.setFloat(MediaFormat.KEY_FRAME_RATE, it) }
        }
        // Preserve HDR/10-bit color metadata so SurfaceTexture tone-maps accurately.
        for (colorKey in listOf(
            MediaFormat.KEY_COLOR_STANDARD,
            MediaFormat.KEY_COLOR_TRANSFER,
            MediaFormat.KEY_COLOR_RANGE,
        )) {
            if (src.containsKey(colorKey)) {
                runCatching { out.setInteger(colorKey, src.getInteger(colorKey)) }
            }
        }
        return out
    }

    private fun bindExtractor(context: Context, extractor: MediaExtractor, uri: Uri) {
        val err = runCatching {
            extractor.setDataSource(context, uri, null)
            return
        }.exceptionOrNull()
        if (err != null) {
            Log.w(TAG, "MediaExtractor.setDataSource(ctx, uri) failed for $uri; trying fd", err)
        }
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Cannot open video for export: $uri", err)
        pfd.use { extractor.setDataSource(it.fileDescriptor) }
    }

    private fun publishToMediaStore(
        appContext: Context,
        tempFile: File,
        config: VideoExportConfig,
    ): Uri {
        if (!tempFile.exists() || tempFile.length() <= 0L) {
            throw IOException("Export produced an empty file")
        }
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, config.outputFileName)
            put(MediaStore.Video.Media.MIME_TYPE, VideoExportConfig.MIME_TYPE)
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/colorCrop")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values)
            ?: throw IOException("Could not create MediaStore entry")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                tempFile.inputStream().use { input -> input.copyTo(out) }
            } ?: throw IOException("Could not open MediaStore output stream")
            val done = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    private fun MediaFormat.optInt(key: String, default: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(default) else default

    private fun MediaFormat.optLong(key: String, default: Long): Long =
        if (containsKey(key)) runCatching { getLong(key) }.getOrDefault(default) else default

    private fun MediaFormat.optFloat(key: String): Float? {
        if (!containsKey(key)) return null
        return runCatching { getFloat(key) }.getOrNull()
            ?: runCatching { getInteger(key).toFloat() }.getOrNull()
    }

    /**
     * Owns the single EGL14 context, offscreen OES decode FBO, pre-allocated
     * 2D upload texture, and MediaCodec encoder input `EGLSurface`.
     */
    private class EglPipeline(
        encoderSurface: Surface?,
        private val decodeW: Int,
        private val decodeH: Int,
        private val outW: Int,
        private val outH: Int,
    ) {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var decodeEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var encodeEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        var oesTexId: Int = 0
            private set
        private var readbackTexId: Int = 0
        private var readbackFboId: Int = 0
        private var uploadTexId: Int = 0

        private var oesProgram: Int = 0
        private var oesPosLoc: Int = -1
        private var oesUvLoc: Int = -1
        private var oesMatrixLoc: Int = -1
        private var oesRotationLoc: Int = -1
        private var oesSamplerLoc: Int = -1

        private var blitProgram: Int = 0
        private var blitPosLoc: Int = -1
        private var blitUvLoc: Int = -1
        private var blitSamplerLoc: Int = -1

        private val quadBuffer: FloatBuffer = ByteBuffer
            .allocateDirect(QUAD_VERTICES.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(QUAD_VERTICES)
                position(0)
            }

        init {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) throw IOException("EGL display unavailable")
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                throw IOException("EGL initialize failed")
            }
            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(display, attribList, 0, configs, 0, 1, numConfigs, 0) ||
                numConfigs[0] <= 0 || configs[0] == null
            ) {
                throw IOException("Unable to choose recordable EGL config")
            }
            val config = configs[0]!!
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (context == EGL14.EGL_NO_CONTEXT) throw IOException("EGL createContext failed")

            val pbufferAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            decodeEglSurface = EGL14.eglCreatePbufferSurface(display, config, pbufferAttribs, 0)
            if (decodeEglSurface == EGL14.EGL_NO_SURFACE) throw IOException("EGL pbuffer surface failed")

            if (encoderSurface != null) {
                val winAttribs = intArrayOf(EGL14.EGL_NONE)
                encodeEglSurface = EGL14.eglCreateWindowSurface(display, config, encoderSurface, winAttribs, 0)
                if (encodeEglSurface == EGL14.EGL_NO_SURFACE) throw IOException("EGL window surface failed")
            }

            makeDecodeCurrent()
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4)
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)

            val texCount = if (encoderSurface != null) 3 else 2
            val texIds = IntArray(texCount)
            GLES20.glGenTextures(texCount, texIds, 0)
            oesTexId = texIds[0]
            readbackTexId = texIds[1]
            uploadTexId = if (encoderSurface != null) texIds[2] else 0

            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, readbackTexId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, decodeW, decodeH, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
            )

            val fbos = IntArray(1)
            GLES20.glGenFramebuffers(1, fbos, 0)
            readbackFboId = fbos[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, readbackFboId)
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, readbackTexId, 0,
            )
            val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                throw IOException("Readback FBO incomplete: 0x${status.toString(16)}")
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

            // Pre-allocate the single reused upload texture sized exactly to (outW, outH) for Surface mode.
            if (encoderSurface != null) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, uploadTexId)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, outW, outH, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
                )
            }

            oesProgram = buildProgram(OES_VERTEX_SHADER, OES_FRAGMENT_SHADER)
            oesPosLoc = GLES20.glGetAttribLocation(oesProgram, "aPos")
            oesUvLoc = GLES20.glGetAttribLocation(oesProgram, "aUv")
            oesMatrixLoc = GLES20.glGetUniformLocation(oesProgram, "uTexMatrix")
            oesRotationLoc = GLES20.glGetUniformLocation(oesProgram, "uRotation")
            oesSamplerLoc = GLES20.glGetUniformLocation(oesProgram, "uOesTex")

            if (encoderSurface != null) {
                blitProgram = buildProgram(BLIT_VERTEX_SHADER, BLIT_FRAGMENT_SHADER)
                blitPosLoc = GLES20.glGetAttribLocation(blitProgram, "aPos")
                blitUvLoc = GLES20.glGetAttribLocation(blitProgram, "aUv")
                blitSamplerLoc = GLES20.glGetUniformLocation(blitProgram, "uTex")
            }
        }

        fun makeDecodeCurrent() {
            if (!EGL14.eglMakeCurrent(display, decodeEglSurface, decodeEglSurface, context)) {
                throw IOException("eglMakeCurrent(decode) failed: 0x${EGL14.eglGetError().toString(16)}")
            }
        }

        fun makeEncodeCurrent() {
            if (!EGL14.eglMakeCurrent(display, encodeEglSurface, encodeEglSurface, context)) {
                throw IOException("eglMakeCurrent(encode) failed: 0x${EGL14.eglGetError().toString(16)}")
            }
        }

        fun drawOesToReadback(stMatrix: FloatArray, rotationDegrees: Int, readBuffer: ByteBuffer) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, readbackFboId)
            GLES20.glViewport(0, 0, decodeW, decodeH)
            GLES20.glUseProgram(oesProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glUniform1i(oesSamplerLoc, 0)
            GLES20.glUniformMatrix4fv(oesMatrixLoc, 1, false, stMatrix, 0)
            GLES20.glUniform1i(oesRotationLoc, ((rotationDegrees % 360) + 360) % 360)

            bindQuad(oesPosLoc, oesUvLoc)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            readBuffer.clear()
            GLES20.glReadPixels(0, 0, decodeW, decodeH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, readBuffer)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        }

        fun uploadBitmap(bitmap: Bitmap) {
            makeDecodeCurrent()
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, uploadTexId)
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
            GLES20.glFlush()
        }

        fun drawTextureToEncoder(presentationTimeNs: Long) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, outW, outH)
            GLES20.glUseProgram(blitProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, uploadTexId)
            GLES20.glUniform1i(blitSamplerLoc, 0)

            bindQuad(blitPosLoc, blitUvLoc)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            EGLExt.eglPresentationTimeANDROID(display, encodeEglSurface, presentationTimeNs)
            if (!EGL14.eglSwapBuffers(display, encodeEglSurface)) {
                throw IOException("eglSwapBuffers failed: 0x${EGL14.eglGetError().toString(16)}")
            }
        }

        private fun bindQuad(posLoc: Int, uvLoc: Int) {
            quadBuffer.position(0)
            GLES20.glEnableVertexAttribArray(posLoc)
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
            quadBuffer.position(2)
            GLES20.glEnableVertexAttribArray(uvLoc)
            GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
        }

        private fun buildProgram(vertSrc: String, fragSrc: String): Int {
            val vert = compileShader(GLES20.GL_VERTEX_SHADER, vertSrc)
            val frag = compileShader(GLES20.GL_FRAGMENT_SHADER, fragSrc)
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vert)
            GLES20.glAttachShader(prog, frag)
            GLES20.glLinkProgram(prog)
            val linked = IntArray(1)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linked, 0)
            GLES20.glDeleteShader(vert)
            GLES20.glDeleteShader(frag)
            if (linked[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(prog)
                GLES20.glDeleteProgram(prog)
                throw IOException("GL program link failed: $log")
            }
            return prog
        }

        private fun compileShader(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            val compiled = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
            if (compiled[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IOException("GL shader compile failed: $log")
            }
            return shader
        }

        fun release() {
            if (display != EGL14.EGL_NO_DISPLAY) {
                runCatching {
                    makeDecodeCurrent()
                    if (oesProgram != 0) GLES20.glDeleteProgram(oesProgram)
                    if (blitProgram != 0) GLES20.glDeleteProgram(blitProgram)
                    if (readbackFboId != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(readbackFboId), 0)
                    val texs = intArrayOf(oesTexId, readbackTexId, uploadTexId).filter { it != 0 }.toIntArray()
                    if (texs.isNotEmpty()) GLES20.glDeleteTextures(texs.size, texs, 0)
                }
                runCatching {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                }
                if (decodeEglSurface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(display, decodeEglSurface) }
                if (encodeEglSurface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(display, encodeEglSurface) }
                if (context != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(display, context) }
                runCatching { EGL14.eglTerminate(display) }
            }
            display = EGL14.EGL_NO_DISPLAY
            context = EGL14.EGL_NO_CONTEXT
            decodeEglSurface = EGL14.EGL_NO_SURFACE
            encodeEglSurface = EGL14.EGL_NO_SURFACE
        }

        companion object {
            private const val EGL_RECORDABLE_ANDROID = 0x3142

            private val QUAD_VERTICES = floatArrayOf(
                -1f, -1f, 0f, 0f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 1f, 1f,
            )

            private const val OES_VERTEX_SHADER = """
                attribute vec2 aPos;
                attribute vec2 aUv;
                uniform mat4 uTexMatrix;
                uniform int uRotation;
                varying vec2 vUv;
                void main() {
                    gl_Position = vec4(aPos, 0.0, 1.0);
                    vec2 imgUv;
                    if (uRotation == 90) {
                        imgUv = vec2(aUv.y, 1.0 - aUv.x);
                    } else if (uRotation == 180) {
                        imgUv = vec2(1.0 - aUv.x, 1.0 - aUv.y);
                    } else if (uRotation == 270) {
                        imgUv = vec2(1.0 - aUv.y, aUv.x);
                    } else {
                        imgUv = aUv;
                    }
                    vec4 stCoord = vec4(imgUv.x, 1.0 - imgUv.y, 0.0, 1.0);
                    vUv = (uTexMatrix * stCoord).xy;
                }
            """

            private const val OES_FRAGMENT_SHADER = """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                uniform samplerExternalOES uOesTex;
                varying vec2 vUv;
                void main() {
                    gl_FragColor = texture2D(uOesTex, vUv);
                }
            """

            private const val BLIT_VERTEX_SHADER = """
                attribute vec2 aPos;
                attribute vec2 aUv;
                varying vec2 vUv;
                void main() {
                    gl_Position = vec4(aPos, 0.0, 1.0);
                    vUv = vec2(aUv.x, 1.0 - aUv.y);
                }
            """

            private const val BLIT_FRAGMENT_SHADER = """
                precision mediump float;
                uniform sampler2D uTex;
                varying vec2 vUv;
                void main() {
                    gl_FragColor = texture2D(uTex, vUv);
                }
            """
        }
    }

    private companion object {
        const val TAG = "ColorCropVideo"
        const val FRAME_WAIT_TIMEOUT_NS = 10_000_000_000L
        const val MAX_EOS_EMPTY_POLLS = 1_000
        const val COLOR_FORMAT_YUV420_PLANAR = 19
    }
}
