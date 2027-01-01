package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.SelectivePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoFrameScrubberTest {

    @Test
    fun bucketKey_quantizesTo100msAndClampsNegative() {
        assertEquals(0L, FrameLruCache.bucketKey(-250L))
        assertEquals(0L, FrameLruCache.bucketKey(0L))
        assertEquals(0L, FrameLruCache.bucketKey(99L))
        assertEquals(100L, FrameLruCache.bucketKey(100L))
        assertEquals(1200L, FrameLruCache.bucketKey(1299L))
        assertEquals(2000L, FrameLruCache.bucketKey(2049L, bucketMs = 500L))
        assertEquals(2049L, FrameLruCache.bucketKey(2049L, bucketMs = 0L))
    }

    @Test
    fun lruCache_evictsLeastRecentlyUsedAfter8Frames() {
        val evicted = mutableListOf<Long>()
        val cache = FrameLruCache<String>(maxEntries = 8).apply {
            onEvict = { key, _ -> evicted += key }
        }
        for (i in 0 until 8) {
            cache.put(i * 100L, "f$i")
        }
        assertEquals(8, cache.size())
        assertTrue(evicted.isEmpty())

        cache.put(800L, "f8")
        assertEquals(8, cache.size())
        assertEquals(listOf(0L), evicted)
        assertFalse(cache.contains(0L))
        assertTrue(cache.contains(800L))
    }

    @Test
    fun lruCache_getPromotesEntrySoOldestUnaccessedEvictsFirst() {
        val evicted = mutableListOf<Long>()
        val cache = FrameLruCache<String>(maxEntries = 8).apply {
            onEvict = { key, _ -> evicted += key }
        }
        for (i in 0 until 8) {
            cache.put(i * 100L, "f$i")
        }
        // Touch bucket 0 so bucket 100 becomes the least recently used entry.
        assertEquals("f0", cache.get(0L))
        cache.put(800L, "f8")
        assertEquals(listOf(100L), evicted)
        assertTrue(cache.contains(0L))
        assertFalse(cache.contains(100L))
        assertEquals("f8", cache.get(800L))
    }

    @Test
    fun lruCache_clearInvokesEvictForAllEntriesAndEmptiesCache() {
        val evicted = mutableListOf<Pair<Long, String>>()
        val cache = FrameLruCache<String>(maxEntries = 8).apply {
            onEvict = { key, value -> evicted += key to value }
        }
        cache.put(0L, "a")
        cache.put(100L, "b")
        cache.put(200L, "c")
        cache.clear()
        assertEquals(0, cache.size())
        assertNull(cache.get(0L))
        assertEquals(3, evicted.size)
        assertEquals(setOf(0L, 100L, 200L), evicted.map { it.first }.toSet())
    }

    @Test(expected = IllegalArgumentException::class)
    fun lruCache_rejectsNonPositiveCapacity() {
        FrameLruCache<String>(maxEntries = 0)
    }

    @Test
    fun keyframeTimelineTools_matchesSelectiveAndVignetteOnly() {
        assertEquals(setOf("selective", "vignette"), VideoModeSupport.KEYFRAME_TIMELINE_TOOLS)
        assertTrue(VideoModeSupport.isKeyframeTimelineTool("selective"))
        assertTrue(VideoModeSupport.isKeyframeTimelineTool("vignette"))
        assertFalse(VideoModeSupport.isKeyframeTimelineTool("tuneImage"))
        assertFalse(VideoModeSupport.isKeyframeTimelineTool("crop"))
        assertFalse(VideoModeSupport.isKeyframeTimelineTool("curves"))
        assertFalse(VideoModeSupport.isKeyframeTimelineTool("whiteBalance"))
        assertFalse(VideoModeSupport.isKeyframeTimelineTool(null))
    }

    @Test
    fun reindexSelectivePointTracks_remapsAndDropsDeletedPoint() {
        val p0 = SelectivePoint(id = "p0", x = 0.2, y = 0.2)
        val p1 = SelectivePoint(id = "p1", x = 0.8, y = 0.7)
        val tracks = listOf(
            KeyframeTrack("L1", "point.0.x", listOf(Keyframe(0L, 0.2))),
            KeyframeTrack("L1", "point.1.x", listOf(Keyframe(0L, 0.8), Keyframe(1000L, 0.5))),
            KeyframeTrack("L2", "point.0.x", listOf(Keyframe(0L, 0.4))),
        )
        val updated = VideoModeSupport.reindexSelectivePointTracks(
            tracks = tracks,
            layerId = "L1",
            oldPoints = listOf(p0, p1),
            newPoints = listOf(p1),
        )
        assertEquals(2, updated.size)
        assertTrue(updated.any { it.layerId == "L1" && it.paramKey == "point.0.x" && it.keyframes.first().value == 0.8 })
        assertTrue(updated.any { it.layerId == "L2" && it.paramKey == "point.0.x" && it.keyframes.first().value == 0.4 })
    }
}
