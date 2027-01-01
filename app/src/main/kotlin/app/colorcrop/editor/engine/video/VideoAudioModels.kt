package app.colorcrop.editor.engine.video

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Attached music/audio track for a video grading session, trimmed to fit within
 * the video's duration and mixed or losslessly copied during MP4 export.
 */
data class VideoAudioTrack(
    val cachedFilePath: String,
    val displayName: String,
    val sourceDurationMs: Long,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = sourceDurationMs,
    val musicVolume: Float = 1f,
    val originalVideoVolume: Float = 0f,
    val fadeOutMs: Int = 0,
    val mimeType: String = "",
) {
    /** Effective trimmed duration in milliseconds (never negative). */
    val trimmedDurationMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(0L)
}

/**
 * Pure-Kotlin audio trim clamping, timestamp rebasing, fast-path eligibility,
 * resampling, gain mixing, and fade-out helpers (JVM-testable).
 */
object VideoAudioMath {
    val FADE_OPTIONS_MS: List<Int> = listOf(0, 1000, 2000)
    const val DEFAULT_SAMPLE_RATE = 44_100
    const val AAC_MIME = "audio/mp4a-latm"
    const val MAX_AUDIO_SOURCE_BYTES = 64L * 1024L * 1024L

    /**
     * Clamps [track]'s trim range so `0 <= trimStartMs <= trimEndMs <= sourceDurationMs`
     * AND `trimEndMs - trimStartMs <= videoDurationMs` (when [videoDurationMs] > 0).
     */
    fun clampToVideoDuration(track: VideoAudioTrack, videoDurationMs: Long): VideoAudioTrack {
        val srcDur = track.sourceDurationMs.coerceAtLeast(0L)
        val start = track.trimStartMs.coerceIn(0L, srcDur)
        val maxSpanEnd = if (videoDurationMs > 0L) {
            min(srcDur, start + videoDurationMs)
        } else {
            srcDur
        }
        val rawEnd = if (track.trimEndMs > 0L) track.trimEndMs else srcDur
        val end = rawEnd.coerceIn(start, maxSpanEnd)
        val clampedFade = if (track.fadeOutMs in FADE_OPTIONS_MS) track.fadeOutMs else 0
        return track.copy(
            sourceDurationMs = srcDur,
            trimStartMs = start,
            trimEndMs = end,
            musicVolume = track.musicVolume.coerceIn(0f, 1f),
            originalVideoVolume = track.originalVideoVolume.coerceIn(0f, 1f),
            fadeOutMs = clampedFade,
        )
    }

    /** Effective exported audio length capped to both trimmed music and video duration. */
    fun effectiveDurationMs(track: VideoAudioTrack, videoDurationMs: Long): Long {
        val clamped = clampToVideoDuration(track, videoDurationMs)
        return if (videoDurationMs > 0L) {
            min(clamped.trimmedDurationMs, videoDurationMs)
        } else {
            clamped.trimmedDurationMs
        }
    }

    /** Rebases a raw packet timestamp (us) relative to [trimStartUs], never negative. */
    fun rebasePtsUs(rawPtsUs: Long, trimStartUs: Long): Long =
        (rawPtsUs - trimStartUs).coerceAtLeast(0L)

    /**
     * True when the attached audio can be directly packet-copied into the output
     * MP4 without decoding/mixing/re-encoding.
     */
    fun canUseFastLosslessCopy(track: VideoAudioTrack, audioMime: String?): Boolean {
        val mime = (audioMime ?: track.mimeType).trim()
        return track.originalVideoVolume <= 0.001f &&
            track.fadeOutMs == 0 &&
            abs(track.musicVolume - 1f) <= 0.001f &&
            mime.equals(AAC_MIME, ignoreCase = true)
    }

    /** Linear end fade-out multiplier (`1f` before fade zone, ramping smoothly to `0f`). */
    fun gainForFadeOut(positionMs: Long, totalDurationMs: Long, fadeOutMs: Int): Float {
        if (fadeOutMs <= 0 || totalDurationMs <= 0L) return 1f
        val fadeStart = (totalDurationMs - fadeOutMs).coerceAtLeast(0L)
        if (positionMs <= fadeStart) return 1f
        if (positionMs >= totalDurationMs) return 0f
        val span = (totalDurationMs - fadeStart).coerceAtLeast(1L).toFloat()
        return ((totalDurationMs - positionMs).toFloat() / span).coerceIn(0f, 1f)
    }

    /**
     * Converts interleaved PCM16 samples with [srcChannels] at [srcRate] into
     * interleaved stereo PCM16 at [dstRate] using linear interpolation.
     */
    fun resampleToStereo(
        samples: ShortArray,
        srcChannels: Int,
        srcRate: Int,
        dstRate: Int,
    ): ShortArray {
        val ch = max(1, srcChannels)
        val inFrames = samples.size / ch
        if (inFrames <= 0) return ShortArray(0)
        val safeSrcRate = max(1, srcRate)
        val safeDstRate = max(1, dstRate)
        val outFrames = if (safeSrcRate == safeDstRate) {
            inFrames
        } else {
            max(1, ((inFrames.toLong() * safeDstRate) / safeSrcRate).toInt())
        }
        val out = ShortArray(outFrames * 2)
        if (safeSrcRate == safeDstRate && ch == 2) {
            System.arraycopy(samples, 0, out, 0, outFrames * 2)
            return out
        }
        val ratio = safeSrcRate.toDouble() / safeDstRate.toDouble()
        for (i in 0 until outFrames) {
            val srcPos = if (safeSrcRate == safeDstRate) i.toDouble() else i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, inFrames - 1)
            val idx1 = min(idx0 + 1, inFrames - 1)
            val frac = (srcPos - idx0).toFloat()
            val l0 = samples[idx0 * ch].toFloat()
            val r0 = if (ch >= 2) samples[idx0 * ch + 1].toFloat() else l0
            val l1 = samples[idx1 * ch].toFloat()
            val r1 = if (ch >= 2) samples[idx1 * ch + 1].toFloat() else l1
            val l = (l0 + (l1 - l0) * frac).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            val r = (r0 + (r1 - r0) * frac).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = l.toShort()
            out[i * 2 + 1] = r.toShort()
        }
        return out
    }

    /**
     * Mixes [frameCount] interleaved stereo PCM16 frames from [music] (plus
     * optional [original] video audio), applying per-source gains and an end
     * fade-out relative to [startFrameIndex] in the exported clip.
     */
    fun mixPcm16Stereo(
        music: ShortArray,
        original: ShortArray?,
        frameCount: Int,
        musicVol: Float,
        origVol: Float,
        sampleRate: Int,
        startFrameIndex: Long,
        totalDurationMs: Long,
        fadeOutMs: Int,
    ): ShortArray {
        val safeFrames = max(0, frameCount)
        val out = ShortArray(safeFrames * 2)
        val mGain = musicVol.coerceIn(0f, 1f)
        val oGain = origVol.coerceIn(0f, 1f)
        val safeRate = max(1, sampleRate).toDouble()
        for (f in 0 until safeFrames) {
            val posMs = (((startFrameIndex + f).toDouble() * 1000.0) / safeRate).toLong()
            val fade = gainForFadeOut(posMs, totalDurationMs, fadeOutMs)
            val lIdx = f * 2
            val rIdx = lIdx + 1
            val mL = if (lIdx < music.size) music[lIdx].toFloat() * mGain * fade else 0f
            val mR = if (rIdx < music.size) music[rIdx].toFloat() * mGain * fade else 0f
            val oL = if (original != null && lIdx < original.size) original[lIdx].toFloat() * oGain else 0f
            val oR = if (original != null && rIdx < original.size) original[rIdx].toFloat() * oGain else 0f
            out[lIdx] = (mL + oL).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            out[rIdx] = (mR + oR).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }
}
