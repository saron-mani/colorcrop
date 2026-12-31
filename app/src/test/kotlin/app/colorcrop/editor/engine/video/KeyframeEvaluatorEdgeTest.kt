package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyframeEvaluatorEdgeTest {

    private fun track(vararg frames: Keyframe) =
        KeyframeTrack("L", "brightness", frames.toList())

    @Test
    fun emptyTrack_returnsNullAndFallback() {
        val empty = KeyframeTrack("L", "brightness", emptyList())
        assertNull(KeyframeEvaluator.evaluate(empty, 1234L))
        assertEquals(42.0, KeyframeEvaluator.evaluate(empty, 1234L, 42.0), 0.0)
        assertEquals(42.0, KeyframeEvaluator.evaluateValue(listOf(empty), "L", "brightness", 1234L, 42.0), 0.0)
    }

    @Test
    fun singleKeyframe_clampsEverywhere() {
        val one = track(Keyframe(500L, 7.5))
        assertEquals(7.5, KeyframeEvaluator.evaluate(one, 0L)!!, 0.0)
        assertEquals(7.5, KeyframeEvaluator.evaluate(one, 500L)!!, 0.0)
        assertEquals(7.5, KeyframeEvaluator.evaluate(one, 99_999L)!!, 0.0)
        assertEquals(1, one.normalized().keyframes.size)
    }

    @Test
    fun duplicateTimestamps_lastWinsAfterNormalize() {
        val dup = track(
            Keyframe(1000L, 10.0, EasingType.LINEAR),
            Keyframe(0L, 3.0, EasingType.LINEAR),
            Keyframe(1000L, 20.0, EasingType.LINEAR),
        )
        val normalized = dup.normalized()
        assertEquals(listOf(0L, 1000L), normalized.keyframes.map { it.timeMs })
        assertEquals(20.0, normalized.keyframes[1].value, 0.0)
        // Evaluate on the non-normalized track still yields the same result.
        assertEquals(20.0, KeyframeEvaluator.evaluate(dup, 1000L)!!, 0.0)
        assertEquals(11.5, KeyframeEvaluator.evaluate(dup, 500L)!!, 1e-9)
    }

    @Test
    fun unsortedKeyframes_evaluateInTimeOrder() {
        val unsorted = track(
            Keyframe(2000L, 100.0, EasingType.LINEAR),
            Keyframe(0L, 0.0, EasingType.LINEAR),
            Keyframe(1000L, 50.0, EasingType.LINEAR),
        )
        assertEquals(0.0, KeyframeEvaluator.evaluate(unsorted, 0L)!!, 0.0)
        assertEquals(25.0, KeyframeEvaluator.evaluate(unsorted, 500L)!!, 1e-9)
        assertEquals(50.0, KeyframeEvaluator.evaluate(unsorted, 1000L)!!, 1e-9)
        assertEquals(75.0, KeyframeEvaluator.evaluate(unsorted, 1500L)!!, 1e-9)
        assertEquals(100.0, KeyframeEvaluator.evaluate(unsorted, 5000L)!!, 0.0)
        assertEquals(listOf(0L, 1000L, 2000L), KeyframeEvaluator.keyframeTimestamps(listOf(unsorted), "L"))
    }

    @Test
    fun easing_usesOutgoingKeyframeAndClampsUnitInterval() {
        val eased = track(
            Keyframe(0L, 0.0, EasingType.EASE_IN),
            Keyframe(1000L, 100.0, EasingType.LINEAR),
        )
        // EASE_IN at u=0.5 is 0.125.
        assertEquals(12.5, KeyframeEvaluator.evaluate(eased, 500L)!!, 1e-9)
        assertEquals(0.0, KeyframeEvaluator.ease(-5.0, EasingType.EASE_IN_OUT), 0.0)
        assertEquals(1.0, KeyframeEvaluator.ease(5.0, EasingType.EASE_IN_OUT), 0.0)
        assertEquals(0.5, KeyframeEvaluator.ease(0.5, EasingType.LINEAR), 0.0)
        assertEquals(0.5, KeyframeEvaluator.ease(0.5, EasingType.EASE_IN_OUT), 1e-9)
    }

    @Test
    fun frameTimeMs_convertsMicrosecondsAndAppliesTrimOffset() {
        assertEquals(1000L, KeyframeEvaluator.frameTimeMs(1_000_000L))
        assertEquals(0L, KeyframeEvaluator.frameTimeMs(0L))
        assertEquals(999L, KeyframeEvaluator.frameTimeMs(999_999L))
        assertEquals(33L, KeyframeEvaluator.frameTimeMs(33_333L))
        assertEquals(0L, KeyframeEvaluator.frameTimeMs(-500L))
        assertEquals(2533L, KeyframeEvaluator.frameTimeMs(33_333L, trimOffsetMs = 2500L))
        assertEquals(2500L, KeyframeEvaluator.frameTimeMs(0L, trimOffsetMs = 2500L))
        // A 100x mismatch would be caught here: 1 second must map to 1000 ms.
        assertEquals(1500L, KeyframeEvaluator.frameTimeMs(1_500_000L))
    }

    @Test
    fun upsertRemoveAndLookupOperations() {
        var tracks = KeyframeEvaluator.upsertKeyframe(
            emptyList(),
            "L",
            "brightness",
            Keyframe(1000L, 20.0),
        )
        tracks = KeyframeEvaluator.upsertKeyframe(tracks, "L", "brightness", Keyframe(0L, 0.0))
        tracks = KeyframeEvaluator.upsertKeyframe(tracks, "L", "brightness", Keyframe(500L, 5.0))
        assertEquals(listOf(0L, 500L, 1000L), tracks.single().keyframes.map { it.timeMs })

        // Replacing the same timestamp keeps a single keyframe.
        tracks = KeyframeEvaluator.upsertKeyframe(tracks, "L", "brightness", Keyframe(500L, 15.0))
        assertEquals(3, tracks.single().keyframes.size)
        assertEquals(15.0, tracks.single().keyframes[1].value, 0.0)

        assertEquals(0L, KeyframeEvaluator.prevKeyframeMs(tracks, 500L, "L"))
        assertNull(KeyframeEvaluator.prevKeyframeMs(tracks, 0L, "L"))
        assertEquals(1000L, KeyframeEvaluator.nextKeyframeMs(tracks, 500L, "L"))
        assertNull(KeyframeEvaluator.nextKeyframeMs(tracks, 1000L, "L"))
        assertTrue(KeyframeEvaluator.hasKeyframeAt(tracks, "L", 500L))
        assertFalse(KeyframeEvaluator.hasKeyframeAt(tracks, "other", 500L))
        assertTrue(KeyframeEvaluator.hasKeyframeTrack(tracks, "L", "brightness"))

        tracks = KeyframeEvaluator.removeKeyframeAt(tracks, "L", "brightness", 500L)
        assertEquals(listOf(0L, 1000L), tracks.single().keyframes.map { it.timeMs })
        tracks = KeyframeEvaluator.removeKeyframeAt(tracks, "L", "brightness", 0L)
        tracks = KeyframeEvaluator.removeKeyframeAt(tracks, "L", "brightness", 1000L)
        assertTrue("empty tracks must be dropped", tracks.isEmpty())
    }

    @Test
    fun removeLayerKeyframesAt_keepsOtherTracksAndLayers() {
        val tracks = listOf(
            KeyframeTrack("A", "brightness", listOf(Keyframe(100L, 1.0), Keyframe(200L, 2.0))),
            KeyframeTrack("A", "contrast", listOf(Keyframe(100L, 3.0))),
            KeyframeTrack("B", "brightness", listOf(Keyframe(100L, 4.0))),
        )
        val next = KeyframeEvaluator.removeLayerKeyframesAt(tracks, "A", 100L)
        assertEquals(2, next.size)
        assertEquals(listOf(200L), next.first { it.layerId == "A" }.keyframes.map { it.timeMs })
        assertEquals(listOf(100L), next.first { it.layerId == "B" }.keyframes.map { it.timeMs })
    }

    @Test
    fun evaluateParams_appliesPlainAndSelectivePointKeysWithoutMutatingInput() {
        val baseParams: Map<String, Any?> = linkedMapOf(
            "outerBrightness" to -35.0,
            "points" to listOf(
                linkedMapOf("x" to 0.2, "y" to 0.3, "brightness" to 0.0),
            ),
        )
        val layer = EditLayer("L", "vignette", baseParams)
        val tracks = listOf(
            KeyframeTrack("L", "outerBrightness", listOf(Keyframe(0L, -35.0), Keyframe(1000L, 0.0))),
            KeyframeTrack(
                "L",
                "point.0.brightness",
                listOf(Keyframe(0L, 0.0), Keyframe(1000L, 50.0)),
            ),
            KeyframeTrack(
                "L",
                "point.4.brightness",
                listOf(Keyframe(0L, 0.0), Keyframe(1000L, 90.0)),
            ),
        )
        val evaluated = KeyframeEvaluator.evaluateLayer(layer, tracks, 500L)
        assertEquals(-17.5, (evaluated.params["outerBrightness"] as Number).toDouble(), 1e-9)
        @Suppress("UNCHECKED_CAST")
        val points = evaluated.params["points"] as List<Map<String, Any?>>
        assertEquals(25.0, (points[0]["brightness"] as Number).toDouble(), 1e-9)
        assertEquals(0.2, (points[0]["x"] as Number).toDouble(), 0.0)
        // Out-of-range point indices are ignored, never crash.
        assertNotNull(evaluated.params)
        // Original params map must be untouched.
        assertEquals(-35.0, (baseParams["outerBrightness"] as Number).toDouble(), 0.0)
    }

    @Test
    fun evaluateLayers_returnsSameInstancesWhenNoTracksMatch() {
        val layers = listOf(
            EditLayer("A", "tuneImage", mapOf("brightness" to 10.0)),
            EditLayer("B", "vignette", mapOf("outerBrightness" to -20.0)),
        )
        assertSame(layers, KeyframeEvaluator.evaluateLayers(layers, emptyList(), 500L))
        val tracks = listOf(
            KeyframeTrack("B", "outerBrightness", listOf(Keyframe(0L, -20.0), Keyframe(1000L, 0.0))),
        )
        val evaluated = KeyframeEvaluator.evaluateLayers(layers, tracks, 500L)
        assertSame(layers[0], evaluated[0])
        assertEquals(-10.0, (evaluated[1].params["outerBrightness"] as Number).toDouble(), 1e-9)
        // EASE_IN_OUT at u=0.6 is 0.744: -20 + 20 * 0.744 = -5.12.
        assertEquals(
            -5.12,
            KeyframeEvaluator.evaluateTracks(tracks, "B", "outerBrightness", 600L, -999.0),
            1e-9,
        )
    }
}
