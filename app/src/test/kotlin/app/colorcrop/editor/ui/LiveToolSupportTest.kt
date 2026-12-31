package app.colorcrop.editor.ui

import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.EditState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the live zero-copy path eligibility rules.
 */
class LiveToolSupportTest {

    private fun layer(tool: String, id: String): EditLayer = EditLayer(id = id, tool = tool)

    @Test
    fun liveToolIds_excludeDimensionChangingAndAuxTools() {
        // crop / expand / healing / text / perspective are not live-eligible.
        val excluded = listOf("crop", "expand", "healing", "text", "perspective")
        for (tool in excluded) {
            assertFalse("$tool must not be live-eligible", LiveToolSupport.isLiveTool(tool))
        }
        // Every dimension-preserving single-stage tool is.
        val included = listOf(
            "tuneImage", "details", "whiteBalance", "color", "colorGrade", "curves",
            "vignette", "chromaticAberration", "blackAndWhite", "grainyFilm", "frames",
            "retrolux", "drama", "noir", "grunge", "dehaze", "tonalContrast", "hdrScape",
            "bloom", "halation", "glamourGlow", "vintage", "lensBlur", "selective",
            "doubleExposure", "brush", "portrait", "headPose",
        )
        for (tool in included) {
            assertTrue("$tool must be live-eligible", LiveToolSupport.isLiveTool(tool))
        }
    }

    @Test
    fun isLiveActive_newDraftOnLastLayer_isLive() {
        val edit = EditState().openTool("tuneImage", emptyMap())
        val state = EditorUiState(edit = edit)
        assertTrue(LiveToolSupport.isLiveActive(state))
        // A new draft has no committed prefix (its layer is not committed).
        assertEquals(emptyList<EditLayer>(), LiveToolSupport.prefixLayers(state))
    }

    @Test
    fun isLiveActive_reopenedLastLayer_isLive() {
        val edit = EditState().withPhotoLayers(listOf(layer("details", "a"))).reopenLayer(0)
        val state = EditorUiState(edit = edit)
        assertTrue(LiveToolSupport.isLiveActive(state))
        // Reopened draft replaces layer 0 (the only layer), so prefix is empty.
        assertEquals(emptyList<EditLayer>(), LiveToolSupport.prefixLayers(state))
    }

    @Test
    fun isLiveActive_reopenedNonLastLayer_isNotLive() {
        val edit = EditState()
            .withPhotoLayers(listOf(layer("tuneImage", "a"), layer("details", "b")))
            .reopenLayer(0)
        val state = EditorUiState(edit = edit)
        assertFalse(LiveToolSupport.isLiveActive(state))
    }

    @Test
    fun isLiveActive_dimensionChangingTool_isNotLive() {
        val edit = EditState().openTool("crop", emptyMap())
        val state = EditorUiState(edit = edit)
        assertFalse(LiveToolSupport.isLiveActive(state))
    }

    @Test
    fun isLiveActive_compareOriginal_isNotLive() {
        val edit = EditState().setCompareOriginal(true)
        val state = EditorUiState(edit = edit)
        assertFalse(LiveToolSupport.isLiveActive(state))
    }

    @Test
    fun isLiveActive_splitCompare_isNotLive() {
        val edit = EditState()
        val state = EditorUiState(edit = edit, splitCompareEnabled = true)
        assertFalse(LiveToolSupport.isLiveActive(state))
    }

    @Test
    fun isLiveActive_idle_isNotLive() {
        val state = EditorUiState()
        assertFalse(LiveToolSupport.isLiveActive(state))
    }

    @Test
    fun prefixLayers_forDraftAfterLayers_returnsOnlyCommittedEnabledLayers() {
        val edit = EditState()
            .withPhotoLayers(
                listOf(
                    layer("tuneImage", "a"),
                    layer("details", "b").copy(enabled = false),
                ),
            )
            .openTool("whiteBalance", emptyMap())
        val state = EditorUiState(edit = edit)
        val prefix = LiveToolSupport.prefixLayers(state)
        assertEquals(listOf(layer("tuneImage", "a")), prefix)
    }
}
