package app.colorcrop.editor.engine.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import app.colorcrop.editor.engine.gpu.PreviewResolution
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Pure-Kotlin quantized LRU cache for scrubbed video frames. Generic over [V]
 * so JVM tests can verify eviction order, promotion-on-read, bucket rounding,
 * and clearing without Android bitmap instances.
 */
class FrameLruCache<V : Any>(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries >= 1) { "maxEntries must be >= 1, got $maxEntries" }
    }

    private val map = object : LinkedHashMap<Long, V>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, V>): Boolean {
            val shouldEvict = size > maxEntries
            if (shouldEvict) onEvict?.invoke(eldest.key, eldest.value)
            return shouldEvict
        }
    }

    /** Optional hook invoked when an entry is evicted or cleared. */
    var onEvict: ((key: Long, value: V) -> Unit)? = null

    @Synchronized
    fun get(bucketKey: Long): V? = map[bucketKey]

    @Synchronized
    fun put(bucketKey: Long, value: V) {
        map[bucketKey] = value
    }

    @Synchronized
    fun contains(bucketKey: Long): Boolean = map.containsKey(bucketKey)

    @Synchronized
    fun size(): Int = map.size

    @Synchronized
    fun keys(): List<Long> = map.keys.toList()

    @Synchronized
    fun clear() {
        val entries = map.entries.toList()
        map.clear()
        for ((k, v) in entries) onEvict?.invoke(k, v)
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 8
        const val DEFAULT_BUCKET_MS = 100L

        /** Quantizes [timeMs] into a deterministic bucket key (default 100 ms buckets). */
        fun bucketKey(timeMs: Long, bucketMs: Long = DEFAULT_BUCKET_MS): Long {
            val safeMs = timeMs.coerceAtLeast(0L)
            val safeBucket = bucketMs.coerceAtLeast(1L)
            return (safeMs / safeBucket) * safeBucket
        }
    }
}

/**
 * Background frame scrubber for contextual keyframing inside Selective and
 * Vignette. Production code uses [AndroidVideoFrameScrubber]; JVM tests can
 * supply a fake implementation.
 */
interface VideoFrameScrubber {
    /**
     * Fetches (from cache or decoder) an upright `ARGB_8888` frame near [timeMs].
     * When [exact] is false, `OPTION_CLOSEST_SYNC` may be used for responsive dragging.
     * When [exact] is true, an exact `OPTION_CLOSEST` frame is returned.
     */
    suspend fun getFrame(timeMs: Long, exact: Boolean): Bitmap?

    /** Drops cached frames without tearing down the session (safe mid-frame). */
    fun evictAll() {}

    /** Releases cached frames and underlying decoder resources. Safe to call repeatedly. */
    fun close() {}
}

/**
 * Single-threaded [MediaMetadataRetriever] scrubber with an 8-frame quantized
 * LRU cache. Reuses [setVideoDataSource] and [normalizeVideoFrame], never
 * recycles cached bitmaps synchronously (so Compose / `HardwarePreviewEngine`
 * can never draw a recycled bitmap), and serializes `release()` behind any
 * in-flight decode.
 */
class AndroidVideoFrameScrubber(
    context: Context,
    private val video: VideoMediaInfo,
    private val maxLongEdge: Int = PreviewResolution.IDLE_LONG_EDGE,
    private val bucketMs: Long = FrameLruCache.DEFAULT_BUCKET_MS,
    maxCacheFrames: Int = FrameLruCache.DEFAULT_MAX_ENTRIES,
) : VideoFrameScrubber {

    private data class CachedFrame(val bitmap: Bitmap, val exact: Boolean)

    private val appContext = context.applicationContext
    private val cache = FrameLruCache<CachedFrame>(maxEntries = maxCacheFrames)
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "colorcrop-video-scrubber").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private var retriever: MediaMetadataRetriever? = null
    @Volatile
    private var closed = false

    private fun ensureRetriever(): MediaMetadataRetriever? {
        if (closed) return null
        retriever?.let { return it }
        val created = MediaMetadataRetriever()
        return try {
            created.setVideoDataSource(appContext, Uri.parse(video.uri))
            retriever = created
            created
        } catch (t: Throwable) {
            runCatching { created.release() }
            Log.e(TAG, "Frame scrubber failed to bind data source for ${video.uri}", t)
            throw t
        }
    }

    override suspend fun getFrame(timeMs: Long, exact: Boolean): Bitmap? {
        if (closed) return null
        val clampedMs = timeMs.coerceIn(0L, video.durationMs.coerceAtLeast(0L))
        val key = FrameLruCache.bucketKey(clampedMs, bucketMs)
        cache.get(key)?.let { cached ->
            if (!cached.bitmap.isRecycled && (!exact || cached.exact)) {
                return cached.bitmap
            }
        }
        val option = if (exact) {
            MediaMetadataRetriever.OPTION_CLOSEST
        } else {
            MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        }
        val timeUs = clampedMs * 1000L
        return try {
            withContext(dispatcher) {
                if (closed) return@withContext null
                // Re-check inside the serialized worker in case the preceding
                // request already populated this bucket.
                cache.get(key)?.let { cached ->
                    if (!cached.bitmap.isRecycled && (!exact || cached.exact)) {
                        return@withContext cached.bitmap
                    }
                }
                val r = ensureRetriever() ?: return@withContext null
                val raw = decodeScaledVideoFrame(
                    retriever = r,
                    timeUs = timeUs,
                    option = option,
                    maxLongEdge = maxLongEdge,
                ) ?: return@withContext null
                val normalized = normalizeVideoFrame(
                    raw = raw,
                    displayWidth = video.displayWidth,
                    displayHeight = video.displayHeight,
                    rotationDegrees = video.rotationDegrees,
                    maxLongEdge = maxLongEdge,
                )
                if (!closed) {
                    // Evicted bitmaps are intentionally dropped without calling
                    // recycle() so Compose / HardwarePreviewEngine cannot hit a
                    // recycled-bitmap crash while rendering an overlapping frame.
                    cache.put(key, CachedFrame(normalized, exact))
                }
                normalized
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: RejectedExecutionException) {
            null
        } catch (t: Throwable) {
            Log.e(TAG, "Scrub frame decode failed at ${clampedMs}ms (exact=$exact)", t)
            null
        }
    }

    override fun evictAll() {
        cache.clear()
    }

    override fun close() {
        if (closed) return
        closed = true
        cache.clear()
        runCatching {
            executor.execute {
                runCatching { retriever?.release() }
                retriever = null
            }
        }
        executor.shutdown()
    }

    private companion object {
        const val TAG = "ColorCropVideo"
    }
}
