package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One source clip of a multi-clip video project. A single-video session maps
 * to a one-item list with the same full trim range, so every single-video
 * flow keeps its existing behavior.
 */
data class VideoClip(
    val clipId: String,
    val uri: String,
    val displayName: String = "video.mp4",
    val sourceDurationMs: Long = 0L,
    val trimStartMs: Long = 0L,
    /** Trim end in source milliseconds; `0` means "to the end of the clip". */
    val trimEndMs: Long = 0L,
    val fps: Float = 30f,
    val width: Int = 0,
    val height: Int = 0,
    val rotation: Int = 0,
    val selectedFrameMs: Long = 0L,
    val layers: List<EditLayer> = emptyList(),
    val keyframes: List<KeyframeTrack> = emptyList(),
    /** Per-layer animated mask snapshots keyed by layer id, in clip-local time. */
    val maskKeyframes: Map<String, List<MaskStrokeKeyframe>> = emptyMap(),
    /** Optional saved thumbnail file (relative to the project folder). */
    val thumbPath: String? = null,
) {
    val displayWidth: Int
        get() = VideoExportMath.displayWidth(width, height, rotation)

    val displayHeight: Int
        get() = VideoExportMath.displayHeight(width, height, rotation)

    /** Clamped trim start in source milliseconds. */
    val effectiveTrimStartMs: Long
        get() {
            val src = sourceDurationMs.coerceAtLeast(0L)
            if (src <= MIN_CLIP_DURATION_MS) return 0L
            return trimStartMs.coerceIn(0L, src - MIN_CLIP_DURATION_MS)
        }

    /** Clamped trim end in source milliseconds (always at least 100 ms long). */
    val effectiveTrimEndMs: Long
        get() {
            val src = sourceDurationMs.coerceAtLeast(0L)
            val start = effectiveTrimStartMs
            val raw = when {
                trimEndMs > 0L -> trimEndMs
                src > 0L -> src
                else -> start + MIN_CLIP_DURATION_MS
            }
            val bounded = if (src > 0L) raw.coerceAtMost(src) else raw
            return bounded.coerceAtLeast(start + MIN_CLIP_DURATION_MS)
        }

    /** Trimmed duration on the multi-clip timeline (never below 100 ms). */
    val effectiveDurationMs: Long
        get() = (effectiveTrimEndMs - effectiveTrimStartMs).coerceAtLeast(MIN_CLIP_DURATION_MS)

    /** True when this clip already carries grading layers. */
    val hasEdits: Boolean
        get() = layers.isNotEmpty()

    /** Selected reference frame clamped inside the source clip. */
    val clampedFrameMs: Long
        get() = selectedFrameMs.coerceIn(0L, sourceDurationMs.coerceAtLeast(0L))

    fun withTrim(startMs: Long, endMs: Long): VideoClip = MultiClipMath.clampTrim(this, startMs, endMs)

    companion object {
        const val MIN_CLIP_DURATION_MS = 100L
    }
}

/** Pure multi-clip list operations: trim clamping, reorder, delete, promotion. */
object MultiClipMath {
    /** Clamps [startMs]..[endMs] inside the source clip, keeping at least 100 ms. */
    fun clampTrim(clip: VideoClip, startMs: Long, endMs: Long): VideoClip {
        val src = clip.sourceDurationMs.coerceAtLeast(0L)
        if (src <= VideoClip.MIN_CLIP_DURATION_MS) {
            return clip.copy(trimStartMs = 0L, trimEndMs = src)
        }
        var start = startMs.coerceIn(0L, src - VideoClip.MIN_CLIP_DURATION_MS)
        var end = if (endMs > 0L) endMs.coerceAtMost(src) else src
        if (end < start + VideoClip.MIN_CLIP_DURATION_MS) {
            // Keep the dragged edge and move the other edge so the clip stays valid.
            val startMoved = startMs != clip.effectiveTrimStartMs
            val endMoved = endMs != 0L && endMs != clip.effectiveTrimEndMs
            if (startMoved && !endMoved) {
                start = (end - VideoClip.MIN_CLIP_DURATION_MS).coerceAtLeast(0L)
            } else {
                end = (start + VideoClip.MIN_CLIP_DURATION_MS).coerceAtMost(src)
            }
        }
        return clip.copy(trimStartMs = start, trimEndMs = end)
    }

    /** Total concatenated timeline duration of [clips] in milliseconds. */
    fun totalTimelineDurationMs(clips: List<VideoClip>): Long =
        clips.sumOf { it.effectiveDurationMs }

    /** Timeline start of the clip at [index] in milliseconds. */
    fun timelineOffsetMs(clips: List<VideoClip>, index: Int): Long {
        var offset = 0L
        for (i in 0 until index.coerceIn(0, clips.size)) offset += clips[i].effectiveDurationMs
        return offset
    }

    /** Timeline start of [clipId], or 0 when it is not in [clips]. */
    fun timelineOffsetMs(clips: List<VideoClip>, clipId: String): Long {
        val idx = clips.indexOfFirst { it.clipId == clipId }
        return if (idx < 0) 0L else timelineOffsetMs(clips, idx)
    }

    /** Replaces the clip with the same id, or appends it when missing. */
    fun upsertClip(clips: List<VideoClip>, clip: VideoClip): List<VideoClip> {
        val idx = clips.indexOfFirst { it.clipId == clip.clipId }
        if (idx < 0) return clips + clip
        return clips.toMutableList().also { it[idx] = clip }
    }

    /** Moves [clipId] by [offset] positions (negative = earlier). No-op at the edges. */
    fun moveClip(clips: List<VideoClip>, clipId: String, offset: Int): List<VideoClip> {
        val from = clips.indexOfFirst { it.clipId == clipId }
        if (from < 0) return clips
        val to = (from + offset).coerceIn(0, clips.lastIndex)
        if (to == from) return clips
        val out = clips.toMutableList()
        val item = out.removeAt(from)
        out.add(to, item)
        return out
    }

    /** Deletes [clipId] unless it is the last remaining clip. */
    fun deleteClip(clips: List<VideoClip>, clipId: String): List<VideoClip> {
        if (clips.size <= 1) return clips
        if (clips.none { it.clipId == clipId }) return clips
        return clips.filterNot { it.clipId == clipId }
    }

    /** Returns a fresh unique clip id for [clips]. */
    fun nextClipId(clips: List<VideoClip>): String {
        val used = clips.mapTo(HashSet()) { it.clipId }
        var n = clips.size + 1
        while (true) {
            val candidate = "clip_$n"
            if (candidate !in used) return candidate
            n++
        }
    }

    /** Builds a full-range clip from loaded video metadata. */
    fun clipFromMediaInfo(info: VideoMediaInfo, clipId: String): VideoClip = VideoClip(
        clipId = clipId,
        uri = info.uri,
        displayName = info.displayName,
        sourceDurationMs = info.durationMs,
        trimStartMs = 0L,
        trimEndMs = info.durationMs,
        fps = info.frameRate,
        width = info.width,
        height = info.height,
        rotation = info.rotationDegrees,
        selectedFrameMs = 0L,
    )

    /**
     * Promotes the active single-video session (its metadata, edit stack,
     * masks, keyframes and selected frame) into Clip 1.
     */
    fun promoteSessionToClip(
        session: VideoSessionMeta,
        layers: List<EditLayer>,
        maskKeyframes: Map<String, List<MaskStrokeKeyframe>>,
        clipId: String = "clip_1",
    ): VideoClip = VideoClip(
        clipId = clipId,
        uri = session.uri,
        displayName = session.displayName,
        sourceDurationMs = session.durationMs,
        trimStartMs = 0L,
        trimEndMs = session.durationMs,
        fps = session.fps,
        width = session.width,
        height = session.height,
        rotation = session.rotation,
        selectedFrameMs = session.selectedFrameMs.coerceIn(0L, session.durationMs.coerceAtLeast(0L)),
        layers = layers,
        keyframes = session.keyframes,
        maskKeyframes = maskKeyframes,
    )

    /** Returns the effective clip list; an empty list never represents a video session. */
    fun effectiveClips(session: VideoSessionMeta): List<VideoClip> {
        if (session.clips.isNotEmpty()) return session.clips
        return listOf(promoteSessionToClip(session, emptyList(), session.maskKeyframes))
    }

    /** Active clip of a multi-clip session (falls back to the first clip). */
    fun activeClip(session: VideoSessionMeta): VideoClip? {
        if (session.clips.isEmpty()) return null
        return session.clips.firstOrNull { it.clipId == session.activeClipId } ?: session.clips.first()
    }

    /** Mirrors [clip] into the session's single-clip fields (keeps clips + audio). */
    fun sessionMirroring(session: VideoSessionMeta, clip: VideoClip): VideoSessionMeta = session.copy(
        uri = clip.uri,
        displayName = clip.displayName,
        durationMs = clip.sourceDurationMs,
        fps = clip.fps,
        width = clip.width,
        height = clip.height,
        rotation = clip.rotation,
        selectedFrameMs = clip.clampedFrameMs,
        keyframes = clip.keyframes,
        maskKeyframes = clip.maskKeyframes,
        activeClipId = clip.clipId,
    )
}

/** One centered letterbox placement of a source frame inside the output canvas. */
data class LetterboxRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

/**
 * Pure multi-clip export math shared by the exporter and JVM tests:
 * continuous timeline offsets, clip-local time mapping, and mixed-aspect
 * fit/letterbox sizing on one master canvas.
 */
object MultiClipExportMath {
    const val AUDIO_SAMPLE_RATE = 44_100

    /**
     * Fits an upright source frame (`srcW x srcH`) into the master canvas
     * (`canvasW x canvasH`) preserving aspect ratio, centered and with even
     * rounded dimensions. Never stretches and never flips.
     */
    fun fitLetterbox(srcW: Int, srcH: Int, canvasW: Int, canvasH: Int): LetterboxRect {
        if (srcW <= 0 || srcH <= 0 || canvasW <= 0 || canvasH <= 0) {
            return LetterboxRect(0, 0, max(2, canvasW), max(2, canvasH))
        }
        val scale = min(canvasW.toDouble() / srcW.toDouble(), canvasH.toDouble() / srcH.toDouble())
        val fitW = VideoExportMath.toEvenDim((srcW * scale).roundToInt()).coerceAtMost(canvasW)
        val fitH = VideoExportMath.toEvenDim((srcH * scale).roundToInt()).coerceAtMost(canvasH)
        val left = ((canvasW - fitW) / 2).coerceAtLeast(0)
        val top = ((canvasH - fitH) / 2).coerceAtLeast(0)
        return LetterboxRect(left, top, fitW, fitH)
    }

    /** Continuous timeline offset (us) of the clip at [index] in [clips]. */
    fun timelineOffsetUs(clips: List<VideoClip>, index: Int): Long =
        MultiClipMath.timelineOffsetMs(clips, index) * 1000L

    /** Effective trimmed duration of [clip] in microseconds. */
    fun effectiveDurationUs(clip: VideoClip): Long = clip.effectiveDurationMs * 1000L

    /**
     * Output presentation timestamp for a decoded frame of a clip that starts
     * at [timelineOffsetUs]: continuous across clips and rebased to the clip's
     * trim start, never negative.
     */
    fun outputPtsUs(framePtsUs: Long, timelineOffsetUs: Long, trimStartUs: Long): Long =
        timelineOffsetUs + (framePtsUs - trimStartUs).coerceAtLeast(0L)

    /**
     * Clip-local time (ms) used to evaluate that clip's own keyframes, masks
     * and text range. Decoder timestamps of each source start at 0, so this is
     * the source time inside the clip.
     */
    fun clipLocalTimeMs(framePtsUs: Long): Long = KeyframeEvaluator.frameTimeMs(framePtsUs, 0L)

    /** Rounded total frame estimate used for progress reporting across clips. */
    fun estimatedFrameCount(clips: List<VideoClip>): Long {
        var total = 0L
        for (clip in clips) {
            val fps = if (clip.fps.isFinite() && clip.fps > 0f) clip.fps else 30f
            val frames = ((clip.effectiveDurationMs.toDouble() / 1000.0) * fps).roundToInt().toLong()
            total += max(1L, frames)
        }
        return max(1L, total)
    }

    /** PCM16 stereo frames required to fill [durationMs] at [sampleRate]. */
    fun pcmFramesForMs(durationMs: Long, sampleRate: Int = AUDIO_SAMPLE_RATE): Long {
        if (durationMs <= 0L) return 0L
        val rate = max(1, sampleRate)
        return ((durationMs.toDouble() * rate.toDouble()) / 1000.0).roundToInt().toLong()
    }

    /** Silence frames needed to pad [decodedFrames] up to [targetFrames]. */
    fun silencePaddingFrames(decodedFrames: Long, targetFrames: Long): Long =
        (targetFrames - decodedFrames).coerceAtLeast(0L)

    /** Total concatenated audio duration (ms) for all clips. */
    fun totalAudioDurationMs(clips: List<VideoClip>): Long =
        MultiClipMath.totalTimelineDurationMs(clips)
}

/** Fastest way to map clip index to a 1-based progress label. */
internal fun clipNumberLabel(index: Int, count: Int): String = "Clip ${index + 1}/$count"
