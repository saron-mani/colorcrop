package app.colorcrop.editor.engine.video

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlin.math.min

/**
 * Prepares trimmed/mixed audio for [AgslVideoExporter] before the export
 * `MediaMuxer` starts:
 *
 * - **Fast lossless path:** When `originalVideoVolume == 0`, `fadeOutMs == 0`,
 *   `musicVolume == 1`, and input is already AAC (`audio/mp4a-latm`), returns
 *   the cached file directly so packets copy without re-encoding.
 * - **Full PCM mix/transcode path:** Decodes trimmed music (and original video
 *   audio when `originalVideoVolume > 0`) to bounded disk-backed stereo 44.1 kHz
 *   PCM16 scratch files, mixes frame-by-frame with gains + smooth end fade-out,
 *   encodes to 192 kbps AAC (`audio/mp4a-latm`), and returns a temp `.m4a` with
 *   valid CSD (`csd-0`) ready to mux cleanly into MP4.
 */
object VideoAudioMixer {
    private const val TAG = "ColorCropVideo"
    private const val TARGET_RATE = VideoAudioMath.DEFAULT_SAMPLE_RATE
    private const val TARGET_CHANNELS = 2
    private const val AAC_BITRATE = 192_000
    private const val CHUNK_FRAMES = 2048
    private const val TIMEOUT_US = 10_000L

    data class PreparedAudio(
        val file: File,
        val ownsTempFile: Boolean,
        val trackIndex: Int,
        val format: MediaFormat,
        val startOffsetUs: Long,
        val maxDurationUs: Long,
        val maxInputSize: Int,
    )

    fun prepareAudioForExport(
        context: Context,
        videoUri: Uri,
        videoDurationUs: Long,
        track: VideoAudioTrack,
        isAlive: () -> Boolean,
    ): PreparedAudio {
        val videoDurationMs = (videoDurationUs / 1000L).coerceAtLeast(0L)
        val clamped = VideoAudioMath.clampToVideoDuration(track, videoDurationMs)
        val musicFile = File(clamped.cachedFilePath)
        if (!musicFile.isFile) {
            throw IOException("Selected audio file is no longer available")
        }
        val effectiveMs = VideoAudioMath.effectiveDurationMs(clamped, videoDurationMs)
        if (effectiveMs <= 0L) {
            throw IOException("Trimmed audio duration is empty")
        }
        val effectiveUs = effectiveMs * 1000L

        val probed = probeAudioTrack(musicFile)
            ?: throw IOException("Selected audio file has no playable audio track")

        if (VideoAudioMath.canUseFastLosslessCopy(clamped, probed.mime)) {
            return PreparedAudio(
                file = musicFile,
                ownsTempFile = false,
                trackIndex = probed.trackIndex,
                format = probed.format,
                startOffsetUs = clamped.trimStartMs * 1000L,
                maxDurationUs = effectiveUs,
                maxInputSize = probed.maxInputSize,
            )
        }

        val scratchDir = File(context.applicationContext.cacheDir, VideoAudioImporter.AUDIO_CACHE_DIR).apply {
            if (!exists()) mkdirs()
        }
        val token = UUID.randomUUID().toString()
        val musicPcm = File(scratchDir, "mix_m_$token.pcm")
        val origPcm = File(scratchDir, "mix_o_$token.pcm")
        val mixedM4a = File(scratchDir, "mix_out_$token.m4a")
        try {
            val musicFrames = decodeToStereoPcm16File(
                sourcePath = musicFile.absolutePath,
                sourceUri = null,
                context = context,
                trimStartUs = clamped.trimStartMs * 1000L,
                maxDurationUs = effectiveUs,
                outFile = musicPcm,
                isAlive = isAlive,
            )
            val origFrames = if (clamped.originalVideoVolume > 0.001f) {
                runCatching {
                    decodeToStereoPcm16File(
                        sourcePath = null,
                        sourceUri = videoUri,
                        context = context,
                        trimStartUs = 0L,
                        maxDurationUs = videoDurationUs.coerceAtLeast(effectiveUs),
                        outFile = origPcm,
                        isAlive = isAlive,
                    )
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    Log.w(TAG, "Original video audio decode skipped during mix", err)
                }.getOrDefault(0L)
            } else {
                0L
            }

            val totalFrames = maxOf(musicFrames, origFrames)
            if (totalFrames <= 0L) {
                throw IOException("No audio samples decoded for mix")
            }
            val totalMixDurationMs = ((totalFrames.toDouble() * 1000.0) / TARGET_RATE.toDouble()).toLong()
                .coerceAtLeast(effectiveMs)

            encodeMixedPcmToAac(
                musicPcmFile = musicPcm,
                origPcmFile = if (origFrames > 0L) origPcm else null,
                totalFrames = totalFrames,
                musicVolume = clamped.musicVolume,
                originalVolume = clamped.originalVideoVolume,
                totalDurationMs = totalMixDurationMs,
                fadeOutMs = clamped.fadeOutMs,
                outM4a = mixedM4a,
                isAlive = isAlive,
            )

            val encodedProbe = probeAudioTrack(mixedM4a)
                ?: throw IOException("Mixed AAC file contained no audio track")
            return PreparedAudio(
                file = mixedM4a,
                ownsTempFile = true,
                trackIndex = encodedProbe.trackIndex,
                format = encodedProbe.format,
                startOffsetUs = 0L,
                maxDurationUs = videoDurationUs.coerceAtLeast(effectiveUs),
                maxInputSize = encodedProbe.maxInputSize,
            )
        } catch (t: Throwable) {
            runCatching { mixedM4a.delete() }
            throw t
        } finally {
            runCatching { musicPcm.delete() }
            runCatching { origPcm.delete() }
        }
    }

    private data class TrackProbe(
        val trackIndex: Int,
        val mime: String,
        val format: MediaFormat,
        val maxInputSize: Int,
    )

    private fun probeAudioTrack(file: File): TrackProbe? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    val maxSize = if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(64 * 1024)
                    } else {
                        256 * 1024
                    }
                    return TrackProbe(i, mime, fmt, maxSize)
                }
            }
            null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun decodeToStereoPcm16File(
        sourcePath: String?,
        sourceUri: Uri?,
        context: Context,
        trimStartUs: Long,
        maxDurationUs: Long,
        outFile: File,
        isAlive: () -> Boolean,
    ): Long {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var writtenFrames = 0L
        val maxOutFrames = ((maxDurationUs.toDouble() / 1_000_000.0) * TARGET_RATE.toDouble()).toLong().coerceAtLeast(1L)
        try {
            if (sourcePath != null) {
                extractor.setDataSource(sourcePath)
            } else if (sourceUri != null) {
                VideoAudioImporter.bindExtractorSource(context.applicationContext, extractor, sourceUri)
            } else {
                return 0L
            }
            var audioIdx = -1
            var fmt: MediaFormat? = null
            var mime = ""
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("audio/")) {
                    audioIdx = i
                    fmt = f
                    mime = m
                    break
                }
            }
            if (audioIdx < 0 || fmt == null) return 0L
            extractor.selectTrack(audioIdx)
            if (trimStartUs > 0L) {
                extractor.seekTo(trimStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            var srcRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else TARGET_RATE
            var srcCh = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else TARGET_CHANNELS
            decoder = MediaCodec.createDecoderByType(mime).apply {
                configure(fmt, null, null, 0)
                start()
            }
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            val trimEndUs = trimStartUs + maxDurationUs
            DataOutputStream(BufferedOutputStream(FileOutputStream(outFile), 32 * 1024)).use { out ->
                while (!outDone && writtenFrames < maxOutFrames) {
                    if (!isAlive()) throw CancellationException("Export cancelled")
                    if (!inDone) {
                        val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = decoder.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                if (pts > trimEndUs + 250_000L) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inDone = true
                                } else {
                                    val flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                                    } else {
                                        0
                                    }
                                    decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, flags)
                                    extractor.advance()
                                }
                            }
                        }
                    }
                    val outIdx = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = decoder.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                srcRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                srcCh = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        outIdx >= 0 -> {
                            val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            if (info.size > 0 && info.presentationTimeUs >= trimStartUs - 50_000L) {
                                val outBuf = decoder.getOutputBuffer(outIdx)!!
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                val shortBuf = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                val rawSamples = ShortArray(shortBuf.remaining())
                                shortBuf.get(rawSamples)
                                val stereo = VideoAudioMath.resampleToStereo(rawSamples, srcCh, srcRate, TARGET_RATE)
                                val availFrames = (stereo.size / 2).toLong()
                                val toWriteFrames = min(availFrames, maxOutFrames - writtenFrames).toInt()
                                if (toWriteFrames > 0) {
                                    val bytes = ByteBuffer.allocate(toWriteFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
                                    bytes.asShortBuffer().put(stereo, 0, toWriteFrames * 2)
                                    out.write(bytes.array())
                                    writtenFrames += toWriteFrames
                                }
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if (eos) outDone = true
                        }
                    }
                }
            }
            return writtenFrames
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun encodeMixedPcmToAac(
        musicPcmFile: File,
        origPcmFile: File?,
        totalFrames: Long,
        musicVolume: Float,
        originalVolume: Float,
        totalDurationMs: Long,
        fadeOutMs: Int,
        outM4a: File,
        isAlive: () -> Boolean,
    ) {
        val encFormat = MediaFormat.createAudioFormat(VideoAudioMath.AAC_MIME, TARGET_RATE, TARGET_CHANNELS).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, AAC_BITRATE)
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK_FRAMES * 4 * 2)
        }
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIdx = -1
        val info = MediaCodec.BufferInfo()
        val musicChunk = ShortArray(CHUNK_FRAMES * 2)
        val origChunk = if (origPcmFile != null) ShortArray(CHUNK_FRAMES * 2) else null
        val byteBuf = ByteBuffer.allocate(CHUNK_FRAMES * 4).order(ByteOrder.LITTLE_ENDIAN)

        fun drain(endOfStream: Boolean) {
            val enc = encoder ?: return
            val mx = muxer ?: return
            var emptyPolls = 0
            while (true) {
                val outIdx = enc.dequeueOutputBuffer(info, if (endOfStream) TIMEOUT_US else 0L)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) return
                        if (++emptyPolls > 400) return
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIdx = mx.addTrack(enc.outputFormat)
                            mx.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        emptyPolls = 0
                        val outBuf = enc.getOutputBuffer(outIdx)
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (!isConfig && info.size > 0 && muxerStarted && outBuf != null && trackIdx >= 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            mx.writeSampleData(trackIdx, outBuf, info)
                        }
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        enc.releaseOutputBuffer(outIdx, false)
                        if (eos) return
                    }
                }
            }
        }

        try {
            encoder = MediaCodec.createEncoderByType(VideoAudioMath.AAC_MIME).apply {
                configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            muxer = MediaMuxer(outM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            DataInputStream(BufferedInputStream(FileInputStream(musicPcmFile), 32 * 1024)).use { mIn ->
                val oIn = origPcmFile?.let { DataInputStream(BufferedInputStream(FileInputStream(it), 32 * 1024)) }
                try {
                    var cursorFrame = 0L
                    while (cursorFrame < totalFrames) {
                        if (!isAlive()) throw CancellationException("Export cancelled")
                        val batchFrames = min(CHUNK_FRAMES.toLong(), totalFrames - cursorFrame).toInt()
                        val mRead = readShorts(mIn, musicChunk, batchFrames * 2)
                        val oRead = if (oIn != null && origChunk != null) readShorts(oIn, origChunk, batchFrames * 2) else 0
                        if (mRead <= 0 && oRead <= 0) break
                        val mixed = VideoAudioMath.mixPcm16Stereo(
                            music = musicChunk,
                            original = origChunk,
                            frameCount = batchFrames,
                            musicVol = musicVolume,
                            origVol = originalVolume,
                            sampleRate = TARGET_RATE,
                            startFrameIndex = cursorFrame,
                            totalDurationMs = totalDurationMs,
                            fadeOutMs = fadeOutMs,
                        )
                        val inIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = encoder.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            byteBuf.clear()
                            byteBuf.asShortBuffer().put(mixed, 0, batchFrames * 2)
                            byteBuf.limit(batchFrames * 4)
                            inBuf.put(byteBuf)
                            val ptsUs = (cursorFrame * 1_000_000L) / TARGET_RATE.toLong()
                            encoder.queueInputBuffer(inIdx, 0, batchFrames * 4, ptsUs, 0)
                            cursorFrame += batchFrames
                        }
                        drain(endOfStream = false)
                    }
                    val eosIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (eosIdx >= 0) {
                        val eosPts = (cursorFrame * 1_000_000L) / TARGET_RATE.toLong()
                        encoder.queueInputBuffer(eosIdx, 0, 0, eosPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    }
                    drain(endOfStream = true)
                } finally {
                    runCatching { oIn?.close() }
                }
            }
            if (!muxerStarted) {
                throw IOException("AAC encoder produced no output format")
            }
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    private fun readShorts(input: DataInputStream, dst: ShortArray, count: Int): Int {
        val raw = ByteArray(count * 2)
        var filled = 0
        while (filled < raw.size) {
            val n = try {
                input.read(raw, filled, raw.size - filled)
            } catch (_: EOFException) {
                -1
            }
            if (n < 0) break
            filled += n
        }
        val shortsRead = filled / 2
        val sb = ByteBuffer.wrap(raw, 0, shortsRead * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        sb.get(dst, 0, shortsRead)
        for (i in shortsRead until count) dst[i] = 0
        return shortsRead
    }
}
