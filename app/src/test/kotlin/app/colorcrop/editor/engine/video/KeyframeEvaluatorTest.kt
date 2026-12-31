package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.model.str
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyframeEvaluatorTest {

    private fun assertClose(expected: Double, actual: Double, eps: Double = 1e-6) {
        assertEquals(expected, actual, eps)
    }

    @Test
    fun linearInterpolation_andBoundaryClamping() {
        val track = KeyframeTrack(
            "layer-1",
            "brightness",
            listOf(
                Keyframe(0, 0.0, EasingType.LINEAR),
                Keyframe(1000, 100.0, EasingType.LINEAR),
            ),
        )
        assertClose(0.0, KeyframeEvaluator.evaluate(track, -500)!!)
        assertClose(0.0, KeyframeEvaluator.evaluate(track, 0)!!)
        assertClose(25.0, KeyframeEvaluator.evaluate(track, 250)!!)
        assertClose(50.0, KeyframeEvaluator.evaluate(track, 500)!!)
        assertClose(100.0, KeyframeEvaluator.evaluate(track, 1000)!!)
        assertClose(100.0, KeyframeEvaluator.evaluate(track, 5000)!!)
    }

    @Test
    fun singleKeyframeAndEmptyTrack() {
        val single = KeyframeTrack("L", "temperature", listOf(Keyframe(500, 42.0)))
        assertClose(42.0, KeyframeEvaluator.evaluate(single, 0)!!)
        assertClose(42.0, KeyframeEvaluator.evaluate(single, 9999)!!)

        val empty = KeyframeTrack("L", "temperature", emptyList())
        assertNull(KeyframeEvaluator.evaluate(empty, 100))
        assertClose(7.0, KeyframeEvaluator.evaluate(empty, 100, 7.0))
        assertClose(
            9.0,
            KeyframeEvaluator.evaluateTracks(listOf(empty), "L", "temperature", 100, 9.0),
        )
    }

    @Test
    fun easingCurves_areExactCubic() {
        assertClose(0.5, KeyframeEvaluator.ease(0.5, EasingType.LINEAR))
        assertClose(0.125, KeyframeEvaluator.ease(0.5, EasingType.EASE_IN))
        assertClose(0.875, KeyframeEvaluator.ease(0.5, EasingType.EASE_OUT))
        assertClose(0.5, KeyframeEvaluator.ease(0.5, EasingType.EASE_IN_OUT))
        assertClose(4.0 * 0.25 * 0.25 * 0.25, KeyframeEvaluator.ease(0.25, EasingType.EASE_IN_OUT))
        assertClose(
            1.0 - Math.pow(0.5, 3.0) / 2.0,
            KeyframeEvaluator.ease(0.75, EasingType.EASE_IN_OUT),
        )
        // Clamped outside unit range.
        assertClose(0.0, KeyframeEvaluator.ease(-1.0, EasingType.EASE_OUT))
        assertClose(1.0, KeyframeEvaluator.ease(2.0, EasingType.EASE_IN))
    }

    @Test
    fun easedSegment_usesOutgoingKeyframeEasing() {
        val track = KeyframeTrack(
            "L",
            "contrast",
            listOf(
                Keyframe(0, 0.0, EasingType.EASE_IN),
                Keyframe(1000, 100.0, EasingType.LINEAR),
                Keyframe(2000, 0.0, EasingType.LINEAR),
            ),
        )
        // Ease-in cubic on the first segment: 0.5^3 = 0.125.
        assertClose(12.5, KeyframeEvaluator.evaluate(track, 500)!!)
        // Second segment uses the middle keyframe's linear easing.
        assertClose(50.0, KeyframeEvaluator.evaluate(track, 1500)!!)
        // Clamps at the end.
        assertClose(0.0, KeyframeEvaluator.evaluate(track, 3000)!!)
    }

    @Test
    fun easeOutAndEaseInOutSegments() {
        val outTrack = KeyframeTrack(
            "L",
            "v",
            listOf(Keyframe(0, 0.0, EasingType.EASE_OUT), Keyframe(1000, 80.0)),
        )
        assertClose(80.0 * 0.875, KeyframeEvaluator.evaluate(outTrack, 500)!!)

        val inOut = KeyframeTrack(
            "L",
            "v",
            listOf(Keyframe(0, -100.0, EasingType.EASE_IN_OUT), Keyframe(1000, 100.0)),
        )
        assertClose(-100.0 + 200.0 * 0.5, KeyframeEvaluator.evaluate(inOut, 500)!!)
        assertClose(-100.0 + 200.0 * 0.0625, KeyframeEvaluator.evaluate(inOut, 250)!!)
        assertClose(-100.0 + 200.0 * 0.9375, KeyframeEvaluator.evaluate(inOut, 750)!!)
    }

    @Test
    fun trackNormalization_sortsAndDeduplicatesLastWins() {
        val track = KeyframeTrack(
            "L",
            "x",
            listOf(
                Keyframe(200, 2.0),
                Keyframe(100, 1.0),
                Keyframe(200, 9.0),
            ),
        )
        val norm = track.normalized()
        assertEquals(listOf(100L, 200L), norm.keyframes.map { it.timeMs })
        assertClose(1.0, norm.keyframes[0].value)
        assertClose(9.0, norm.keyframes[1].value)
        // Evaluation stays safe even for an unnormalized track.
        assertClose(5.0, KeyframeEvaluator.evaluate(track, 150)!!)
    }

    @Test
    fun selective_multiPointPositionAndParamsAnimate() {
        val points: List<JsonMap> = listOf(
            linkedMapOf(
                "id" to "p0", "x" to 0.2, "y" to 0.3, "radius" to 0.28,
                "brightness" to 0.0, "contrast" to 0.0, "structure" to 0.0, "saturation" to 0.0,
                "temperature" to 0.0, "tint" to 0.0,
                "sampleR" to 0.8, "sampleG" to 0.3, "sampleB" to 0.2,
            ),
            linkedMapOf(
                "id" to "p1", "x" to 0.7, "y" to 0.7, "radius" to 0.28,
                "brightness" to 0.0, "contrast" to 0.0, "structure" to 0.0, "saturation" to 0.0,
                "temperature" to 0.0, "tint" to 0.0,
                "sampleR" to 0.2, "sampleG" to 0.4, "sampleB" to 0.9,
            ),
        )
        val layer = EditLayer(
            id = "sel",
            tool = "selective",
            params = linkedMapOf(
                "brightness" to 0.0,
                "contrast" to 0.0,
                "saturation" to 0.0,
                "structure" to 0.0,
                "temperature" to 0.0,
                "tint" to 0.0,
                "radius" to 28.0,
                "activePoint" to 0.0,
                "addMode" to false,
                "showMask" to false,
                "points" to points,
            ),
        )
        val tracks = listOf(
            // Point 0 moves across the subject while its radius and all six
            // adjustments change over time.
            KeyframeTrack(
                "sel",
                KeyframeEvaluator.selectivePointKey(0, "x"),
                listOf(Keyframe(0, 0.2, EasingType.LINEAR), Keyframe(1000, 0.6, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "sel",
                KeyframeEvaluator.selectivePointKey(0, "y"),
                listOf(Keyframe(0, 0.3, EasingType.LINEAR), Keyframe(1000, 0.7, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "sel",
                KeyframeEvaluator.selectivePointKey(0, "radius"),
                listOf(Keyframe(0, 0.2, EasingType.LINEAR), Keyframe(1000, 0.4, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "sel",
                KeyframeEvaluator.selectivePointKey(0, "brightness"),
                listOf(Keyframe(0, 0.0, EasingType.LINEAR), Keyframe(1000, 80.0, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "sel",
                KeyframeEvaluator.selectivePointKey(0, "contrast"),
                listOf(Keyframe(0, 0.0, EasingType.LINEAR), Keyframe(1000, 40.0, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "sel",
                KeyframeEvaluator.selectivePointKey(0, "structure"),
                listOf(Keyframe(0, 0.0, EasingType.LINEAR), Keyframe(1000, 20.0, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "sel",
                KeyframeEvaluator.selectivePointKey(0, "saturation"),
                listOf(Keyframe(0, 0.0, EasingType.LINEAR), Keyframe(1000, -60.0, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "sel",
                KeyframeEvaluator.selectivePointKey(0, "temperature"),
                listOf(Keyframe(0, 0.0, EasingType.LINEAR), Keyframe(1000, 30.0, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "sel",
                KeyframeEvaluator.selectivePointKey(0, "tint"),
                listOf(Keyframe(0, 0.0, EasingType.LINEAR), Keyframe(1000, -10.0, EasingType.LINEAR)),
            ),
            // Point 1 stays constant on x but brightens independently.
            KeyframeTrack(
                "sel",
                KeyframeEvaluator.selectivePointKey(1, "brightness"),
                listOf(Keyframe(0, 10.0, EasingType.LINEAR), Keyframe(1000, 50.0, EasingType.LINEAR)),
            ),
        )
        val mid = KeyframeEvaluator.evaluateLayer(layer, tracks, 500)
        val pts = (mid.params["points"] as List<*>).map { it as Map<*, *> }
        assertEquals(2, pts.size)
        assertClose(0.4, (pts[0]["x"] as Number).toDouble())
        assertClose(0.5, (pts[0]["y"] as Number).toDouble())
        assertClose(0.3, (pts[0]["radius"] as Number).toDouble())
        assertClose(40.0, (pts[0]["brightness"] as Number).toDouble())
        assertClose(20.0, (pts[0]["contrast"] as Number).toDouble())
        assertClose(10.0, (pts[0]["structure"] as Number).toDouble())
        assertClose(-30.0, (pts[0]["saturation"] as Number).toDouble())
        assertClose(15.0, (pts[0]["temperature"] as Number).toDouble())
        assertClose(-5.0, (pts[0]["tint"] as Number).toDouble())
        // Sample colour/id preserved.
        assertEquals("p0", pts[0]["id"])
        assertClose(0.8, (pts[0]["sampleR"] as Number).toDouble())
        // Point 1 independent.
        assertClose(0.7, (pts[1]["x"] as Number).toDouble())
        assertClose(30.0, (pts[1]["brightness"] as Number).toDouble())
        // Base layer untouched (immutable evaluation).
        assertClose(0.2, ((layer.params["points"] as List<*>)[0] as Map<*, *>)["x"] as Double)
    }

    @Test
    fun selective_applyOnlyToExistingPoints() {
        val layer = EditLayer(
            id = "sel",
            tool = "selective",
            params = linkedMapOf(
                "points" to listOf(linkedMapOf("x" to 0.5, "y" to 0.5, "radius" to 0.28)),
            ),
        )
        val tracks = listOf(
            KeyframeTrack(
                "sel",
                KeyframeEvaluator.selectivePointKey(3, "x"),
                listOf(Keyframe(0, 0.9)),
            ),
        )
        val evaluated = KeyframeEvaluator.evaluateLayer(layer, tracks, 0)
        val pts = evaluated.params["points"] as List<*>
        assertEquals(1, pts.size)
        assertClose(0.5, ((pts[0] as Map<*, *>)["x"] as Number).toDouble())
    }

    @Test
    fun vignette_centerAndBrightnessAnimate() {
        val layer = EditLayer(
            id = "vig",
            tool = "vignette",
            params = linkedMapOf(
                "outerBrightness" to -35.0,
                "innerBrightness" to 0.0,
                "roundness" to 50.0,
                "feather" to 60.0,
                "centerX" to 0.5,
                "centerY" to 0.5,
            ),
        )
        val tracks = listOf(
            KeyframeTrack(
                "vig",
                "centerX",
                listOf(Keyframe(0, 0.3, EasingType.LINEAR), Keyframe(2000, 0.7, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "vig",
                "centerY",
                listOf(Keyframe(0, 0.4, EasingType.LINEAR), Keyframe(2000, 0.8, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "vig",
                "outerBrightness",
                listOf(Keyframe(0, -60.0, EasingType.LINEAR), Keyframe(2000, -10.0, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "vig",
                "innerBrightness",
                listOf(Keyframe(0, -20.0, EasingType.LINEAR), Keyframe(2000, 20.0, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "vig",
                "roundness",
                listOf(Keyframe(0, 0.0, EasingType.LINEAR), Keyframe(2000, 100.0, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "vig",
                "feather",
                listOf(Keyframe(0, 20.0, EasingType.LINEAR), Keyframe(2000, 80.0, EasingType.LINEAR)),
            ),
        )
        val at500 = KeyframeEvaluator.evaluateLayer(layer, tracks, 500)
        assertClose(0.4, at500.params.num("centerX"), 1e-9)
        assertClose(0.5, at500.params.num("centerY"), 1e-9)
        assertClose(-47.5, at500.params.num("outerBrightness"), 1e-9)
        assertClose(-10.0, at500.params.num("innerBrightness"), 1e-9)
        assertClose(25.0, at500.params.num("roundness"), 1e-9)
        assertClose(35.0, at500.params.num("feather"), 1e-9)
        // Clamping after the last keyframe.
        val at9999 = KeyframeEvaluator.evaluateLayer(layer, tracks, 9999)
        assertClose(0.7, at9999.params.num("centerX"), 1e-9)
        assertClose(0.8, at9999.params.num("centerY"), 1e-9)
        assertClose(-10.0, at9999.params.num("outerBrightness"), 1e-9)
    }

    @Test
    fun genericToolSliderAnimates_andNonTargetLayersUntouched() {
        val tune = EditLayer(
            id = "tune",
            tool = "tuneImage",
            params = linkedMapOf("brightness" to 0.0, "contrast" to 0.0, "saturation" to 0.0),
        )
        val wb = EditLayer(
            id = "wb",
            tool = "whiteBalance",
            params = linkedMapOf("temperature" to 0.0, "tint" to 0.0),
        )
        val tracks = listOf(
            KeyframeTrack(
                "tune",
                "brightness",
                listOf(Keyframe(0, -20.0, EasingType.LINEAR), Keyframe(1000, 20.0, EasingType.LINEAR)),
            ),
            KeyframeTrack(
                "wb",
                "temperature",
                listOf(Keyframe(0, 10.0, EasingType.LINEAR), Keyframe(1000, 30.0, EasingType.LINEAR)),
            ),
        )
        val evaluated = KeyframeEvaluator.evaluateLayers(listOf(tune, wb), tracks, 250)
        assertClose(-10.0, evaluated[0].params.num("brightness"), 1e-9)
        assertClose(0.0, evaluated[0].params.num("contrast"), 1e-9)
        assertClose(15.0, evaluated[1].params.num("temperature"), 1e-9)
        assertClose(0.0, evaluated[1].params.num("tint"), 1e-9)
        assertEquals("tuneImage", evaluated[0].tool)
        assertEquals("whiteBalance", evaluated[1].tool)
        // No tracks for a layer returns the identical instance.
        assertTrue(KeyframeEvaluator.evaluateLayer(tune, emptyList(), 0) === tune)
    }

    @Test
    fun upsertRemoveAndNavigationOperations() {
        var tracks: List<KeyframeTrack> = emptyList()
        tracks = KeyframeEvaluator.upsertKeyframe(tracks, "L", "brightness", Keyframe(1000, 50.0))
        tracks = KeyframeEvaluator.upsertKeyframe(tracks, "L", "brightness", Keyframe(0, 0.0))
        tracks = KeyframeEvaluator.upsertKeyframe(tracks, "L", "brightness", Keyframe(2000, 100.0))
        tracks = KeyframeEvaluator.upsertKeyframe(tracks, "L", "brightness", Keyframe(500, 25.0))
        assertEquals(1, tracks.size)
        assertEquals(listOf(0L, 500L, 1000L, 2000L), tracks[0].keyframes.map { it.timeMs })

        // Same timestamp replaces, does not duplicate.
        tracks = KeyframeEvaluator.upsertKeyframe(tracks, "L", "brightness", Keyframe(1000, 60.0))
        assertEquals(4, tracks[0].keyframes.size)
        assertClose(60.0, tracks[0].keyframes.first { it.timeMs == 1000L }.value)

        // Second param on same layer + second layer.
        tracks = KeyframeEvaluator.upsertKeyframe(tracks, "L", "contrast", Keyframe(500, 10.0))
        tracks = KeyframeEvaluator.upsertKeyframe(tracks, "OTHER", "brightness", Keyframe(300, 5.0))
        assertEquals(3, tracks.size)
        assertEquals(listOf(0L, 500L, 1000L, 2000L), KeyframeEvaluator.allKeyframeTimestampsForLayer(tracks, "L"))
        assertEquals(listOf(500L), KeyframeEvaluator.keyframeTimestamps(tracks, "L", "contrast"))

        // Navigation is strict before/after.
        assertEquals(500L, KeyframeEvaluator.prevKeyframeMs(tracks, 1000, "L"))
        assertEquals(0L, KeyframeEvaluator.prevKeyframeMs(tracks, 500, "L"))
        assertNull(KeyframeEvaluator.prevKeyframeMs(tracks, 0, "L"))
        assertEquals(1000L, KeyframeEvaluator.nextKeyframeMs(tracks, 500, "L"))
        assertEquals(2000L, KeyframeEvaluator.nextKeyframeMs(tracks, 1000, "L"))
        assertNull(KeyframeEvaluator.nextKeyframeMs(tracks, 2000, "L"))
        // Param-filtered navigation.
        assertNull(KeyframeEvaluator.prevKeyframeMs(tracks, 500, "L", "contrast"))
        assertNull(KeyframeEvaluator.nextKeyframeMs(tracks, 500, "L", "contrast"))
        assertEquals(500L, KeyframeEvaluator.prevKeyframeMs(tracks, 900, "L", "contrast"))

        assertTrue(KeyframeEvaluator.hasKeyframeAt(tracks, "L", 1000))
        assertFalse(KeyframeEvaluator.hasKeyframeAt(tracks, "L", 1234))
        assertTrue(KeyframeEvaluator.hasKeyframeTrack(tracks, "L", "brightness"))

        // Remove one keyframe; remaining stay sorted and the track survives.
        tracks = KeyframeEvaluator.removeKeyframeAt(tracks, "L", "brightness", 1000)
        assertEquals(listOf(0L, 500L, 2000L), KeyframeEvaluator.keyframeTimestamps(tracks, "L", "brightness"))
        // Removing the only keyframe of a track drops the track.
        tracks = KeyframeEvaluator.removeKeyframeAt(tracks, "L", "contrast", 500)
        assertEquals(listOf(0L, 500L, 2000L), KeyframeEvaluator.allKeyframeTimestampsForLayer(tracks, "L"))
        assertFalse(KeyframeEvaluator.hasKeyframeTrack(tracks, "L", "contrast"))
        // Removing all keyframes at a timestamp for a layer.
        tracks = KeyframeEvaluator.removeLayerKeyframesAt(tracks, "L", 500)
        assertEquals(listOf(0L, 2000L), KeyframeEvaluator.allKeyframeTimestampsForLayer(tracks, "L"))
        assertEquals(listOf(300L), KeyframeEvaluator.allKeyframeTimestampsForLayer(tracks, "OTHER"))
    }

    @Test
    fun selectivePointKeyParsing() {
        assertEquals("point.2.temperature", KeyframeEvaluator.selectivePointKey(2, "temperature"))
        assertEquals(2 to "temperature", KeyframeEvaluator.parseSelectivePointKey("point.2.temperature"))
        assertEquals(0 to "x", KeyframeEvaluator.parseSelectivePointKey("point.0.x"))
        assertNull(KeyframeEvaluator.parseSelectivePointKey("brightness"))
        assertNull(KeyframeEvaluator.parseSelectivePointKey("point.x"))
        assertNull(KeyframeEvaluator.parseSelectivePointKey("point.-1.x"))
    }

    @Test
    fun jsonRoundTrip_stateAndTracks() {
        val layers = listOf(
            EditLayer(
                id = "sel",
                tool = "selective",
                params = linkedMapOf(
                    "points" to listOf(
                        linkedMapOf("id" to "p0", "x" to 0.4, "y" to 0.5, "radius" to 0.3, "brightness" to 12.0),
                        linkedMapOf("id" to "p1", "x" to 0.7, "y" to 0.2, "radius" to 0.2, "brightness" to -5.0),
                    ),
                    "showMask" to false,
                    "activePoint" to 0.0,
                ),
            ),
            EditLayer(
                id = "vig",
                tool = "vignette",
                params = linkedMapOf(
                    "centerX" to 0.45,
                    "centerY" to 0.55,
                    "outerBrightness" to -35.0,
                    "feather" to 60.0,
                ),
                enabled = true,
            ),
        )
        val tracks = listOf(
            KeyframeTrack(
                "sel",
                "point.0.x",
                listOf(
                    Keyframe(0, 0.2, EasingType.EASE_IN),
                    Keyframe(1500, 0.8, EasingType.EASE_IN_OUT),
                ),
            ),
            KeyframeTrack(
                "vig",
                "centerX",
                listOf(
                    Keyframe(0, 0.5, EasingType.EASE_OUT),
                    Keyframe(3000, 0.3, EasingType.LINEAR),
                ),
            ),
        )
        val state = VideoEditState(
            layers = layers,
            keyframeTracks = tracks,
            playheadMs = 1234,
            trimStartMs = 200,
            trimEndMs = 4800,
            isPlaying = true,
            autoKeyframeEnabled = true,
            video = VideoMediaInfo(
                uri = "content://media/external/video/media/42",
                displayName = "clip.mp4",
                durationMs = 5000,
                width = 1920,
                height = 1080,
                frameRate = 29.97f,
                rotationDegrees = 90,
            ),
        )
        val encoded = KeyframeEvaluator.serializeTracks(tracks)
        assertEquals(tracks, KeyframeEvaluator.deserializeTracks(encoded))

        val stateJson = state.toJson()
        val decoded = videoEditStateFromJson(stateJson)
        assertNotNull(decoded)
        decoded!!
        assertEquals(2, decoded.layers.size)
        assertEquals("sel", decoded.layers[0].id)
        assertEquals("selective", decoded.layers[0].tool)
        assertEquals("vignette", decoded.layers[1].tool)
        assertClose(0.45, decoded.layers[1].params.num("centerX"))
        assertClose(-35.0, decoded.layers[1].params.num("outerBrightness"))
        assertEquals(2, (decoded.layers[0].params["points"] as List<*>).size)
        assertEquals("p1", ((decoded.layers[0].params["points"] as List<*>)[1] as Map<*, *>)["id"])
        assertEquals(tracks, decoded.keyframeTracks)
        assertEquals(1234L, decoded.playheadMs)
        assertEquals(200L, decoded.trimStartMs)
        assertEquals(4800L, decoded.trimEndMs)
        assertTrue(decoded.isPlaying)
        assertTrue(decoded.autoKeyframeEnabled)
        assertEquals(state.video, decoded.video)
        assertEquals("content://media/external/video/media/42", decoded.video?.uri)
        assertEquals(29.97f, decoded.video?.frameRate)

        // Malformed JSON fails gracefully.
        assertNull(videoEditStateFromJson("{not-json"))
        assertTrue(KeyframeEvaluator.deserializeTracks("garbage").isEmpty())
    }

    @Test
    fun jsonSerialization_escapesStringsAndKeepsBooleans() {
        val layer = EditLayer(
            id = "text-layer",
            tool = "text",
            params = linkedMapOf(
                "text" to "Quote \"hello\"\nline2",
                "x" to 0.5,
                "opacity" to 95.0,
            ),
        )
        val state = VideoEditState(layers = listOf(layer))
        val decoded = VideoEditJson.decodeState(VideoEditJson.encodeState(state))!!
        assertEquals("Quote \"hello\"\nline2", decoded.layers[0].params.str("text"))
        assertClose(0.5, decoded.layers[0].params.num("x"))
        assertNull(decoded.video)
        assertFalse(decoded.isPlaying)
        assertFalse(decoded.autoKeyframeEnabled)
    }
}
