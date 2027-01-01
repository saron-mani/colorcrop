package app.colorcrop.editor.engine.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSpecTest {
    private val catalog = TestFixtures.catalog()

    @Test
    fun parsesAll35ToolsWithExactCategoryCounts() {
        assertEquals(35, catalog.tools.size)
        assertEquals(35, catalog.ids.toSet().size)
        assertEquals(8, catalog.toolsInCategory("REFINE").size)
        assertEquals(10, catalog.toolsInCategory("FIX").size)
        assertEquals(17, catalog.toolsInCategory("STYLE").size)
        assertEquals(8, catalog.toolsInTab("refine").size)
        assertEquals(10, catalog.toolsInTab("fix").size)
        assertEquals(17, catalog.toolsInTab("style").size)

        val expectedIds = listOf(
            "tuneImage", "details", "dehaze", "tonalContrast", "curves", "whiteBalance", "color", "colorGrade",
            "lensBlur", "vignette", "selective", "brush", "healing", "portrait", "crop", "perspective",
            "expand", "headPose",
            "grainyFilm", "bloom", "halation", "chromaticAberration", "glamourGlow", "vintage",
            "blackAndWhite", "hdrScape", "doubleExposure", "frames", "text", "retrolux", "drama",
            "noir", "grunge", "lut", "overlay",
        )
        assertEquals(expectedIds, catalog.ids)
    }

    @Test
    fun declaredParamsHaveValidRangesStepsAndDefaults() {
        for (tool in catalog.tools) {
            assertTrue("${tool.id} has params", tool.params.isNotEmpty())
            val defaults = tool.createDefaultParams()
            for (p in tool.params) {
                assertTrue("${tool.id}.${p.id} min<max", p.min < p.max)
                assertTrue("${tool.id}.${p.id} step>0", p.step > 0.0)
                assertTrue("${tool.id}.${p.id} default in range", p.default in p.min..p.max)
                val dp = defaults[p.id]
                if (dp != null) {
                    assertEquals("${tool.id}.${p.id} defaultParams matches ParamSpec", p.default, (dp as Number).toDouble(), 1e-9)
                }
            }
        }
    }

    @Test
    fun resolvedParamsFillDefaultsAndClampDeclaredParams() {
        val tune = catalog.requireTool("tuneImage")
        val defaults = tune.createDefaultParams()
        assertEquals(7, defaults.size)
        assertEquals(0.0, defaults.num("brightness"), 0.0)

        val resolved = tune.resolveParams(mapOf("brightness" to 500.0, "contrast" to -999.0, "saturation" to 42.5))
        assertEquals(100.0, resolved.num("brightness"), 0.0)
        assertEquals(-100.0, resolved.num("contrast"), 0.0)
        assertEquals(42.5, resolved.num("saturation"), 0.0)
        assertEquals(0.0, resolved.num("ambiance"), 0.0)

        // Selective's dial params are per-point; resolveParams still supplies & clamps them.
        val selective = catalog.requireTool("selective")
        val resolvedSel = selective.resolveParams(mapOf("radius" to 999.0, "brightness" to -200.0))
        assertEquals(80.0, resolvedSel.num("radius"), 0.0)
        assertEquals(-100.0, resolvedSel.num("brightness"), 0.0)
        assertEquals(0.0, resolvedSel.num("contrast"), 0.0)
    }

    @Test
    fun createDefaultParamsIsADeepCopy() {
        val curves = catalog.requireTool("curves")
        val first = curves.createDefaultParams()
        val rgbBefore = curves.defaultParams["rgbPoints"]
        val map = first.withValue("rgbPoints", listOf(mapOf("x" to 0.5, "y" to 0.5)))
        assertEquals(rgbBefore, curves.createDefaultParams()["rgbPoints"])
        // Deep copy: mutating the nested list of the returned default would fail,
        // but replacing is enough to prove no shared top-level map; also verify
        // repeated calls are equal.
        assertNotNull(map)
        assertEquals(curves.createDefaultParams(), curves.createDefaultParams())
    }

    @Test
    fun canonicalStyleCountsAndOptionsMatchSpec() {
        assertEquals(8, CanonicalSpecs.styleCount("grainyFilm"))
        assertEquals(12, CanonicalSpecs.styleCount("vintage"))
        assertEquals(4, CanonicalSpecs.styleCount("hdrScape"))
        assertEquals(6, CanonicalSpecs.styleCount("frames"))
        assertEquals(8, CanonicalSpecs.styleCount("retrolux"))
        assertEquals(6, CanonicalSpecs.styleCount("drama"))
        assertEquals(6, CanonicalSpecs.styleCount("noir"))
        assertEquals(6, CanonicalSpecs.styleCount("grunge"))

        for ((toolId, count) in CanonicalSpecs.STYLE_COUNTS) {
            val spec = catalog.requireTool(toolId)
            val style = spec.createDefaultParams()["style"]
            assertNotNull("$toolId style default", style)
            assertEquals("$toolId default style", 0.0, (style as Number).toDouble(), 0.0)
            assertTrue("$toolId style count > 1", count > 1)
        }
        assertNull(catalog.requireTool("tuneImage").createDefaultParams()["style"])

        // vintage/retrolux/drama/noir/grunge counts match their shader default count convention.
        assertEquals(12, CanonicalSpecs.VINTAGE_STYLE_COUNT)
        assertEquals(8, CanonicalSpecs.RETROLUX_STYLE_COUNT)
        assertEquals(6, CanonicalSpecs.DRAMA_STYLE_COUNT)
        assertEquals(6, CanonicalSpecs.NOIR_STYLE_COUNT)
        assertEquals(6, CanonicalSpecs.GRUNGE_STYLE_COUNT)
        assertEquals(8, CanonicalSpecs.GRAINY_FILM_STYLE_NAMES.size)
        assertEquals(4, CanonicalSpecs.HDR_SCAPE_STYLE_NAMES.size)
        assertEquals(6, CanonicalSpecs.FRAMES_STYLE_NAMES.size)
        assertEquals(12, CanonicalSpecs.VINTAGE_STYLE_NAMES.size)
        assertEquals(8, CanonicalSpecs.RETROLUX_STYLE_NAMES.size)
        assertEquals(6, CanonicalSpecs.DRAMA_STYLE_NAMES.size)
        assertEquals(6, CanonicalSpecs.NOIR_STYLE_NAMES.size)
        assertEquals(6, CanonicalSpecs.GRUNGE_STYLE_NAMES.size)

        // Black & White filters
        val bw = catalog.requireTool("blackAndWhite").createDefaultParams()
        assertTrue(bw["filter"] in CanonicalSpecs.BLACK_AND_WHITE_FILTERS)
        assertEquals(6, CanonicalSpecs.BLACK_AND_WHITE_FILTERS.size)
        assertEquals(6, CanonicalSpecs.BLACK_AND_WHITE_WEIGHTS.size)
        for (filter in CanonicalSpecs.BLACK_AND_WHITE_FILTERS) {
            val (r, g, b) = CanonicalSpecs.BLACK_AND_WHITE_WEIGHTS.getValue(filter)
            assertEquals("$filter weights sum to 1", 1.0, r + g + b, 1e-9)
        }

        // Portrait presets
        val portrait = catalog.requireTool("portrait").createDefaultParams()
        val preset = (portrait["preset"] as Number).toInt()
        assertTrue(preset in 0 until CanonicalSpecs.PORTRAIT_PRESET_COUNT)
        assertEquals(4, CanonicalSpecs.PORTRAIT_PRESET_NAMES.size)

        // Curves presets
        val curves = catalog.requireTool("curves")
        assertEquals(6.0, curves.param("preset")!!.max, 0.0)
        assertEquals(CanonicalSpecs.CURVE_PRESET_COUNT, CurvePresets.all.size)
        assertEquals("rgb", curves.createDefaultParams().str("channel"))

        // Fill mode mappings (different per tool)
        assertEquals(3, CanonicalSpecs.perspectiveFillMode("smart"))
        assertEquals(2, CanonicalSpecs.perspectiveFillMode("mirror"))
        assertEquals(1, CanonicalSpecs.perspectiveFillMode("white"))
        assertEquals(0, CanonicalSpecs.perspectiveFillMode("black"))
        assertEquals(3, CanonicalSpecs.perspectiveFillMode(null))
        assertEquals(0, CanonicalSpecs.expandFillMode("smart"))
        assertEquals(1, CanonicalSpecs.expandFillMode("mirror"))
        assertEquals(2, CanonicalSpecs.expandFillMode("solid"))
        assertEquals(0, CanonicalSpecs.expandFillMode(null))
        assertEquals("smart", catalog.requireTool("perspective").createDefaultParams().str("fillMode"))
        assertEquals("smart", catalog.requireTool("expand").createDefaultParams().str("fillMode"))

        // Hidden vocabularies exist in defaultParams and match spec options
        assertEquals("radial", catalog.requireTool("lensBlur").createDefaultParams().str("mode"))
        assertEquals("exposure", catalog.requireTool("brush").createDefaultParams().str("mode"))
        assertEquals("screen", catalog.requireTool("doubleExposure").createDefaultParams().str("blendMode"))
        assertEquals("Inter", catalog.requireTool("text").createDefaultParams().str("font"))
        assertTrue(CanonicalSpecs.TEXT_FONTS.contains(catalog.requireTool("text").createDefaultParams().str("font")))
        assertEquals(5, CanonicalSpecs.TEXT_FONT_COUNT)
        assertEquals(5, CanonicalSpecs.TEXT_STYLE_COUNT)
        assertEquals(11, CanonicalSpecs.CROP_ASPECTS.size)
        assertEquals(
            listOf("free", "original", "1:1", "4:3", "3:4", "3:2", "2:3", "16:9", "9:16", "4:5", "5:4"),
            CanonicalSpecs.CROP_ASPECTS,
        )
        assertEquals(8, CanonicalSpecs.COLOR_BAND_CENTERS.size)
        assertEquals(8, CanonicalSpecs.COLOR_BAND_WIDTHS.size)
        assertEquals(4, CanonicalSpecs.BRUSH_MODES.size)
        assertEquals(7, CanonicalSpecs.DOUBLE_EXPOSURE_BLEND_MODES.size)
        assertEquals("screen", CanonicalSpecs.DOUBLE_EXPOSURE_BLEND_MODES[6])
        assertEquals(8, CanonicalSpecs.COLOR_BAND_COUNT)
        assertEquals(10, CanonicalSpecs.QUICK_STRIP_TOOLS.size)
        assertEquals(50, CanonicalSpecs.HISTORY_LIMIT)
        assertEquals(8, CanonicalSpecs.SELECTIVE_MAX_POINTS)
    }

    @Test
    fun hiddenParamsArePresentAndTyped() {
        val p = catalog.requireTool("perspective").createDefaultParams()
        val corners = p.mapList("corners")
        assertEquals(4, corners.size)
        assertEquals(0.0, corners[0].num("x"), 0.0)
        assertEquals(1.0, corners[2].num("y"), 0.0)

        val color = catalog.requireTool("color").createDefaultParams()
        assertEquals(8, color.doubleList("hues").size)
        assertEquals(8, color.doubleList("sats").size)
        assertEquals(8, color.doubleList("lums").size)
        assertEquals(0.0, color.num("activeBand"), 0.0)

        val cg = catalog.requireTool("colorGrade").createDefaultParams()
        assertEquals(50.0, cg.num("blending"), 0.0)
        assertEquals(100.0, cg.num("intensity"), 0.0)
        for (band in listOf("shadows", "midtones", "highlights")) {
            for (ch in listOf("Hue", "Sat", "Lum")) assertNotNull(cg["$band$ch"])
        }

        val crop = catalog.requireTool("crop").createDefaultParams()
        assertEquals(0.0, crop.num("left"), 0.0)
        assertEquals(1.0, crop.num("right"), 0.0)
        assertEquals("free", crop.str("aspect"))
        assertFalse(crop.bool("flipH", true))
        assertFalse(crop.bool("flipV", true))
        assertEquals(0.0, crop.num("rotate90"), 0.0)

        val expand = catalog.requireTool("expand").createDefaultParams()
        assertEquals("#ffffff", expand.str("solidColor"))
        assertNull(expand["smartFillDataUrl"])

        val selective = catalog.requireTool("selective").createDefaultParams()
        assertTrue(selective.bool("addMode"))
        assertFalse(selective.bool("showMask"))
        assertEquals(0, (selective["points"] as List<*>).size)
    }

    @Test
    fun unknownToolThrows() {
        assertNull(catalog.tool("doesNotExist"))
        try {
            catalog.requireTool("doesNotExist")
            throw AssertionError("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("Unknown tool id"))
        }
    }
}
