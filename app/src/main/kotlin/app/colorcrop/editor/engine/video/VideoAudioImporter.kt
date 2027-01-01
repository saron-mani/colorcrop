package app.colorcrop.editor.engine.video

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID

/**
 * Imports audio files or extracts the audio track from a chosen
 * video clip into app-private `cacheDir/audio/` with zero storage permissions.
 */
open class VideoAudioImporter(private val context: Context?) {
    private val appContext: Context? get() = context?.applicationContext
    private val audioDir: File? get() = appContext?.let { File(it.cacheDir, AUDIO_CACHE_DIR) }

    open fun importAudioFile(uri: Uri, videoDurationMs: Long): VideoAudioTrack {
        val ctx = appContext ?: throw IOException("Audio import unavailable")
        val dir = ensureDir()
        val rawName = displayName(ctx, uri, "audio")
        val ext = guessAudioExtension(ctx, uri, rawName)
        val outFile = File(dir, "aud_${UUID.randomUUID()}.$ext")
        try {
            val input = ctx.contentResolver.openInputStream(uri)
                ?: throw IOException("Could not open selected audio file")
            var totalBytes = 0L
            input.use { src ->
                FileOutputStream(outFile).use { dst ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = src.read(buf)
                        if (read < 0) break
                        totalBytes += read
                        if (totalBytes > VideoAudioMath.MAX_AUDIO_SOURCE_BYTES) {
                            throw IOException("Audio file is too large (max 64 MB)")
                        }
                        dst.write(buf, 0, read)
                    }
                }
            }
            if (totalBytes <= 0L) throw IOException("Selected audio file is empty")
            val (durationMs, mime) = probeAudioFile(outFile)
            if (durationMs <= 0L) throw IOException("Unsupported or unreadable audio file")
            val base = VideoAudioTrack(
                cachedFilePath = outFile.absolutePath,
                displayName = rawName,
                sourceDurationMs = durationMs,
                trimStartMs = 0L,
                trimEndMs = durationMs,
                musicVolume = 1f,
                originalVideoVolume = 0f,
                fadeOutMs = 0,
                mimeType = mime,
            )
            return VideoAudioMath.clampToVideoDuration(base, videoDurationMs)
        } catch (t: Throwable) {
            runCatching { outFile.delete() }
            if (t is IOException) throw t
            throw IOException(t.message ?: "Could not import audio file", t)
        }
    }

    open fun extractAudioFromVideo(uri: Uri, videoDurationMs: Long): VideoAudioTrack {
        val ctx = appContext ?: throw IOException("Audio extraction unavailable")
        val dir = ensureDir()
        val rawName = displayName(ctx, uri, "extracted_audio")
        val label = "${rawName.substringBeforeLast('.', rawName)}.m4a"
        val outFile = File(dir, "ext_${UUID.randomUUID()}.m4a")
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            bindExtractorSource(ctx, extractor, uri)
            var audioIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioIndex = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioIndex < 0 || audioFormat == null) {
                throw IOException("Selected video has no audio track")
            }
            extractor.selectTrack(audioIndex)
            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val dstTrack = try {
                muxer.addTrack(audioFormat)
            } catch (t: Throwable) {
                throw IOException("Audio format in this video cannot be extracted directly", t)
            }
            muxer.start()
            muxerStarted = true
            val maxSize = if (audioFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(64 * 1024)
            } else {
                256 * 1024
            }
            val buffer = ByteBuffer.allocateDirect(maxSize)
            val info = android.media.MediaCodec.BufferInfo()
            var lastPtsUs = Long.MIN_VALUE
            var sampleCount = 0L
            while (true) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val rawPts = extractor.sampleTime.coerceAtLeast(0L)
                val monoPts = if (lastPtsUs == Long.MIN_VALUE || rawPts > lastPtsUs) rawPts else lastPtsUs + 1L
                lastPtsUs = monoPts
                info.offset = 0
                info.size = size
                info.presentationTimeUs = monoPts
                info.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                muxer.writeSampleData(dstTrack, buffer, info)
                sampleCount++
                extractor.advance()
            }
            if (sampleCount <= 0L) {
                throw IOException("Selected video contains an empty audio track")
            }
            runCatching { muxer.stop() }
            muxerStarted = false
            val (durationMs, mime) = probeAudioFile(outFile)
            if (durationMs <= 0L) throw IOException("Could not read extracted audio duration")
            val base = VideoAudioTrack(
                cachedFilePath = outFile.absolutePath,
                displayName = label,
                sourceDurationMs = durationMs,
                trimStartMs = 0L,
                trimEndMs = durationMs,
                musicVolume = 1f,
                originalVideoVolume = 0f,
                fadeOutMs = 0,
                mimeType = mime,
            )
            return VideoAudioMath.clampToVideoDuration(base, videoDurationMs)
        } catch (t: Throwable) {
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { outFile.delete() }
            if (t is IOException) throw t
            throw IOException(t.message ?: "Could not extract audio from video", t)
        } finally {
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    open fun deleteFileSafely(path: String?) {
        if (path.isNullOrBlank()) return
        val dir = audioDir ?: return
        val target = File(path)
        runCatching {
            if (target.isFile && target.canonicalPath.startsWith(dir.canonicalPath)) {
                target.delete()
            }
        }
    }

    private fun ensureDir(): File {
        val dir = audioDir ?: throw IOException("Audio cache directory unavailable")
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Could not create audio cache directory")
        }
        return dir
    }

    private fun probeAudioFile(file: File): Pair<Long, String> {
        var durationMs = 0L
        var mime = ""
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val m = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("audio/")) {
                    mime = m
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationMs = (fmt.getLong(MediaFormat.KEY_DURATION) / 1000L).coerceAtLeast(0L)
                    }
                    break
                }
            }
        } catch (_: Throwable) {
            // Fall through to retriever.
        } finally {
            runCatching { extractor.release() }
        }
        if (durationMs <= 0L) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            } catch (_: Throwable) {
                durationMs = 0L
            } finally {
                runCatching { retriever.release() }
            }
        }
        return durationMs to mime
    }

    private fun guessAudioExtension(ctx: Context, uri: Uri, displayName: String): String {
        val fromName = displayName.substringAfterLast('.', "").lowercase()
        if (fromName in setOf("mp3", "m4a", "aac", "wav", "ogg", "flac", "opus")) return fromName
        return when (ctx.contentResolver.getType(uri)?.lowercase()) {
            "audio/mpeg" -> "mp3"
            "audio/mp4", "audio/x-m4a" -> "m4a"
            "audio/aac" -> "aac"
            "audio/wav", "audio/x-wav" -> "wav"
            "audio/ogg" -> "ogg"
            "audio/flac" -> "flac"
            else -> "m4a"
        }
    }

    private fun displayName(ctx: Context, uri: Uri, fallback: String): String {
        val queried = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: fallback
    }

    companion object {
        const val AUDIO_CACHE_DIR = "audio"

        internal fun bindExtractorSource(ctx: Context, extractor: MediaExtractor, uri: Uri) {
            try {
                extractor.setDataSource(ctx, uri, null)
            } catch (_: Throwable) {
                val pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IOException("Could not open media URI")
                pfd.use { fd ->
                    extractor.setDataSource(fd.fileDescriptor)
                }
            }
        }
    }
}
