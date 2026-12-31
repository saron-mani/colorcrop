package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPipelineTest {

    // ------------------------------------------------------------------
    // VideoExportConfig
    // ------------------------------------------------------------------

    @Test
    fun resolutionPresets_labelsAndLookup() {
        assertEquals(listOf("Original", "1080p", "720p"), VideoResolutionPreset.labels)
        assertEquals(VideoResolutionPreset.ORIGINAL, VideoResolutionPreset.fromLabel("Original"))
        assertEquals(VideoResolutionPreset.P1080, VideoResolutionPreset.fromLabel("1080p"))
        assertEquals(VideoResolutionPreset.P720, VideoResolutionPreset.fromLabel("720p"))
        assertEquals(VideoResolutionPreset.ORIGINAL, VideoResolutionPreset.fromLabel("4k"))
    }

    @Test
    fun effectiveOutputHeight_neverUpscales() {
        val original = VideoExportConfig("content://v/1", sourceHeight = 2160)
        assertNull(original.effectiveOutputHeight)

        val hd = original.copy(resolution = VideoResolutionPreset.P1080)
        assertEquals(1080, hd.effectiveOutputHeight)

        val small = original.copy(resolution = VideoResolutionPreset.P1080, sourceHeight = 720)
        assertNull(small.effectiveOutputHeight)

        val sd = original.copy(resolution = VideoResolutionPreset.P720, sourceHeight = 1080)
        assertEquals(720, sd.effectiveOutputHeight)

        val unknownSource = original.copy(resolution = VideoResolutionPreset.P1080, sourceHeight = 0)
        assertEquals(1080, unknownSource.effectiveOutputHeight)
    }

    @Test
    fun trimRange_clampsAndDetectsRealTrim() {
        val full = VideoExportConfig("content://v/1", durationMs = 5000)
        assertEquals(0L, full.effectiveTrimStartMs)
        assertEquals(5000L, full.effectiveTrimEndMs)
        assertFalse(full.hasTrim)

        val trimmed = full.copy(trimStartMs = 1000, trimEndMs = 4000)
        assertEquals(1000L, trimmed.effectiveTrimStartMs)
        assertEquals(4000L, trimmed.effectiveTrimEndMs)
        assertTrue(trimmed.hasTrim)

        val openEnd = full.copy(trimStartMs = 1200)
        assertEquals(5000L, openEnd.effectiveTrimEndMs)
        assertTrue(openEnd.hasTrim)

        val clampedEnd = full.copy(trimStartMs = 500, trimEndMs = 9000)
        assertEquals(5000L, clampedEnd.effectiveTrimEndMs)
        assertTrue(clampedEnd.hasTrim)

        val pastEnd = full.copy(trimStartMs = 9000, trimEndMs = 12000)
        assertEquals(5000L, pastEnd.effectiveTrimStartMs)
        assertEquals(5000L, pastEnd.effectiveTrimEndMs)
        assertFalse(pastEnd.hasTrim)

        val negativeStart = full.copy(trimStartMs = -250, trimEndMs = 3000)
        assertEquals(0L, negativeStart.effectiveTrimStartMs)
        assertEquals(3000L, negativeStart.effectiveTrimEndMs)
        assertTrue(negativeStart.hasTrim)
    }

    @Test
    fun namingAndShareCaption_areDeterministic() {
        val config = VideoExportConfig("content://v/1", displayName = "My Trip (1).mov")
        assertEquals("My Trip _1", config.baseName)
        assertEquals("My Trip _1_colorCrop.mp4", config.outputFileName)
        assertEquals(
            "Edited with colorCrop (My Trip _1_colorCrop.mp4)",
            config.shareCaption(),
        )
        assertEquals("Edited with colorCrop (clip.mp4)", config.shareCaption("clip.mp4"))

        val fallback = config.copy(displayName = "....mp4")
        assertEquals("video", fallback.baseName)
        assertEquals("video_colorCrop.mp4", fallback.outputFileName)

        assertEquals("Movies/colorCrop", VideoExportConfig.RELATIVE_PATH)
        assertEquals("video/mp4", VideoExportConfig.MIME_TYPE)
        assertEquals("video/mp4", VideoExportConfig.SHARE_INTENT_TYPE)
    }

    // ------------------------------------------------------------------
    // VideoShaderSource contracts
    // ------------------------------------------------------------------

    @Test
    fun shaderSource_supportsRequiredTools() {
        val required = setOf(
            "selective", "vignette", "tuneImage", "whiteBalance", "details",
            "blackAndWhite", "grainyFilm", "drama", "noir", "vintage", "curves",
        )
        assertEquals(required, VideoShaderSource.SUPPORTED_TOOLS)
        for (tool in required) {
            assertTrue("supported: $tool", VideoShaderSource.isSupported(tool))
            val frag = VideoShaderSource.fragmentShader(tool)
            assertNotNull("fragment shader for $tool", frag)
            frag!!
            assertTrue("version header for $tool", frag.startsWith("#version 300 es"))
            assertTrue("input sampler for $tool", frag.contains("uniform sampler2D uTex;"))
            assertTrue("size uniform for $tool", frag.contains("uniform vec2 uSize;"))
            // Every declared tool uniform must be expected by the binder contract.
            for (name in VideoShaderSource.toolUniformNames(tool)) {
                assertTrue(
                    "declaration of $name in $tool",
                    frag.contains(name),
                )
            }
            // Balanced block braces catch truncated shader assembly.
            val opens = frag.count { it == '{' }
            val closes = frag.count { it == '}' }
            assertEquals("balanced braces in $tool", opens, closes)
        }
        assertNull(VideoShaderSource.fragmentShader("lensBlur"))
        assertEquals(emptyList<String>(), VideoShaderSource.toolUniformNames("lensBlur"))
        assertFalse(VideoShaderSource.isSupported("unknown"))
    }

    @Test
    fun shaderSource_uniformContracts() {
        assertEquals(listOf("uTex", "uSize"), VideoShaderSource.COMMON_UNIFORM_NAMES)
        assertTrue(VideoShaderSource.VERTEX_SHADER.contains("gl_VertexID"))
        assertTrue(VideoShaderSource.VERTEX_SHADER.contains("out vec2 vUv"))
        assertTrue(VideoShaderSource.BLIT_FRAGMENT_SHADER.contains("uniform sampler2D uTex"))
        assertTrue(VideoShaderSource.BLIT_FRAGMENT_SHADER.contains("texture(uTex, vUv)"))

        assertEquals(
            listOf("uBrightness", "uContrast", "uSaturation", "uAmbiance", "uHighlights", "uShadows", "uWarmth"),
            VideoShaderSource.toolUniformNames("tuneImage"),
        )
        assertEquals(listOf("uStructure", "uSharpening"), VideoShaderSource.toolUniformNames("details"))
        assertEquals(listOf("uTemperature", "uTint"), VideoShaderSource.toolUniformNames("whiteBalance"))
        assertEquals(listOf("uLutTex", "uHasLut"), VideoShaderSource.toolUniformNames("curves"))
        assertEquals(
            listOf(
                "uCenter", "uAspect", "uOuterBrightness", "uInnerBrightness", "uRoundness", "uFeather",
            ),
            VideoShaderSource.toolUniformNames("vignette"),
        )
        assertEquals(
            listOf("uWeights", "uContrast", "uBrightness", "uGrain", "uFrameSeed"),
            VideoShaderSource.toolUniformNames("blackAndWhite"),
        )
        assertEquals(
            listOf("uStyle", "uGrain", "uGrainSize", "uStyleStrength", "uFrameSeed"),
            VideoShaderSource.toolUniformNames("grainyFilm"),
        )
        assertEquals(
            listOf("uStyle", "uStrength", "uSaturation"),
            VideoShaderSource.toolUniformNames("drama"),
        )
        assertEquals(
            listOf("uStyle", "uBrightness", "uWash", "uGrain", "uStrength", "uFrameSeed"),
            VideoShaderSource.toolUniformNames("noir"),
        )
        assertEquals(
            listOf("uStyle", "uStrength", "uBrightness", "uSaturation", "uVignette", "uBlur"),
            VideoShaderSource.toolUniformNames("vintage"),
        )
        assertEquals(
            listOf("uCount", "uShowMaskIndex", "uPointPosRad", "uPointAdj", "uPointColor"),
            VideoShaderSource.toolUniformNames("selective"),
        )

        // Selective arrays must keep their fixed sizes in GLSL ES 3.00.
        val selective = VideoShaderSource.fragmentShader("selective")!!
        assertTrue(selective.contains("uniform float uPointPosRad[32];"))
        assertTrue(selective.contains("uniform float uPointAdj[48];"))
        assertTrue(selective.contains("uniform float uPointColor[24];"))
        assertTrue(selective.contains("0.95, 0.18, 0.22"))

        // Curves samples the LUT at texel centres in normalized UV space.
        val curves = VideoShaderSource.fragmentShader("curves")!!
        assertTrue(curves.contains("uLutTex"))
        assertTrue(curves.contains("/ 256.0"))
    }

    // ------------------------------------------------------------------
    // Snapshot planning + keyframe evaluation on the GL fast path
    // ------------------------------------------------------------------

    @Test
    fun framePlanner_filtersDisabledUnsupportedAndBypass() {
        val layers = listOf(
            EditLayer("a", "tuneImage", mapOf("brightness" to 10.0)),
            EditLayer("b", "vignette", mapOf("outerBrightness" to -20.0), enabled = false),
            EditLayer("c", "lensBlur", mapOf("blurStrength" to 30.0)),
            EditLayer("d", "selective", mapOf("points" to emptyList<Any>())),
        )
        val active = VideoFrameSnapshot(layers = layers)
        assertEquals(listOf("a", "d"), VideoFramePlanner.activeLayers(active).map { it.id })

        val bypassed = VideoFrameSnapshot(layers = layers, bypassOriginal = true)
        assertTrue(VideoFramePlanner.activeLayers(bypassed).isEmpty())
        assertTrue(VideoFramePlanner.passes(bypassed, 500).isEmpty())

        assertEquals(
            setOf("selective", "vignette", "tuneImage", "whiteBalance", "details", "curves"),
            VideoFramePlanner.supportedTools.intersect(
                setOf("selective", "vignette", "tuneImage", "whiteBalance", "details", "curves", "lensBlur"),
            ),
        )
    }

    @Test
    fun framePlanner_appliesKeyframesAtTimestamp() {
        val layer = EditLayer(
            "v1",
            "vignette",
            mapOf("outerBrightness" to -35.0, "feather" to 60.0),
        )
        val tracks = listOf(
            KeyframeTrack(
                "v1",
                "outerBrightness",
                listOf(
                    Keyframe(0, -35.0, EasingType.LINEAR),
                    Keyframe(1000, 0.0, EasingType.LINEAR),
                ),
            ),
            KeyframeTrack(
                "v1",
                "feather",
                listOf(
                    Keyframe(0, 20.0, EasingType.LINEAR),
                    Keyframe(1000, 60.0, EasingType.LINEAR),
                ),
            ),
        )
        val snapshot = VideoFrameSnapshot(layers = listOf(layer), keyframeTracks = tracks)

        val start = VideoFramePlanner.passes(snapshot, 0).single()
        assertEquals(-35.0, (start.params["outerBrightness"] as Number).toDouble(), 1e-6)
        assertEquals(20.0, (start.params["feather"] as Number).toDouble(), 1e-6)

        val mid = VideoFramePlanner.passes(snapshot, 500).single()
        assertEquals("v1", mid.layerId)
        assertEquals("vignette", mid.tool)
        assertEquals(500L, mid.timeMs)
        assertEquals(-17.5, (mid.params["outerBrightness"] as Number).toDouble(), 1e-6)
        assertEquals(40.0, (mid.params["feather"] as Number).toDouble(), 1e-6)

        // Clamped past the final keyframe.
        val end = VideoFramePlanner.passes(snapshot, 5000).single()
        assertEquals(0.0, (end.params["outerBrightness"] as Number).toDouble(), 1e-6)
        assertEquals(60.0, (end.params["feather"] as Number).toDouble(), 1e-6)
    }

    @Test
    fun evaluateValue_shortCircuitsMissingTrackAndPointKeys() {
        val tracks = listOf(
            KeyframeTrack(
                "L",
                "brightness",
                listOf(Keyframe(0, 0.0), Keyframe(1000, 100.0)),
            ),
            KeyframeTrack(
                "L",
                KeyframeEvaluator.selectivePointKey(0, "brightness"),
                listOf(Keyframe(0, -20.0), Keyframe(1000, 80.0)),
            ),
        )
        assertEquals(5.0, KeyframeEvaluator.evaluateValue(tracks, "L", "missing", 500, 5.0), 1e-6)
        assertEquals(5.0, KeyframeEvaluator.evaluateValue(tracks, "other", "brightness", 500, 5.0), 1e-6)
        assertEquals(50.0, KeyframeEvaluator.evaluateValue(tracks, "L", "brightness", 500, 0.0), 1e-6)
        assertEquals(
            30.0,
            KeyframeEvaluator.evaluateValue(tracks, "L", "point.0.brightness", 500, 0.0),
            1e-6,
        )
    }

    @Test
    fun snapshotHolder_latestSnapshotWins() {
        val holder = VideoSnapshotHolder()
        assertTrue(holder.get().layers.isEmpty())

        val layer = EditLayer("a", "tuneImage", mapOf("contrast" to 20.0))
        val published = holder.publish(
            layers = listOf(layer),
            keyframeTracks = listOf(KeyframeTrack("a", "contrast", listOf(Keyframe(0, 20.0)))),
            bypassOriginal = false,
        )
        assertEquals(published, holder.get())
        assertEquals(1, holder.get().layers.size)
        assertFalse(holder.get().bypassOriginal)

        holder.set(published.copy(bypassOriginal = true))
        assertTrue(holder.get().bypassOriginal)
    }
}
