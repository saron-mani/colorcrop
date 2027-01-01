package app.colorcrop.editor.ui

import app.colorcrop.editor.engine.model.EditLayer

/**
 * Eligibility for the zero-copy live RenderEffect path (Step 2 of the
 * scrub optimization).
 *
 * A live path is active only when all of the following hold:
 * - the editor is not in compare-original / split-compare mode;
 * - an active tool draft exists;
 * - the draft's tool is a single-stage, dimension-preserving shader tool
 *   (the [LIVE_TOOLS] set: everything except `crop`, `expand`, `healing`,
 *   `text`, `perspective` and the multi-stage tools);
 * - the draft is the last layer (a new draft is appended as last; a
 *   reopened draft must replace the last layer).
 *
 * Tools that need auxiliary bitmaps (brush / portrait / curves /
 * doubleExposure) or that change dimensions are excluded; they keep the
 * cached-prefix + last-layer re-render path.
 */
object LiveToolSupport {

    /** Single-stage, dimension-preserving tool ids eligible for the live path. */
    val LIVE_TOOLS: Set<String> = setOf(
        "tuneImage", "details", "whiteBalance", "color", "colorGrade", "curves",
        "vignette", "chromaticAberration", "blackAndWhite", "grainyFilm", "frames",
        "retrolux", "drama", "noir", "grunge", "dehaze", "tonalContrast", "hdrScape",
        "bloom", "halation", "glamourGlow", "vintage", "lensBlur", "selective",
        "doubleExposure", "brush", "portrait", "headPose", "lut", "overlay",
    )

    fun isLiveTool(toolId: String): Boolean = toolId in LIVE_TOOLS

    /**
     * Whether [state] describes an active draft that qualifies for the
     * live zero-copy path.
     */
    fun isLiveActive(state: EditorUiState): Boolean {
        if (state.edit.compareOriginal) return false
        if (state.splitCompareEnabled) return false
        val maskEditor = state.maskEditor
        if (maskEditor != null) {
            return isLiveTool(maskEditor.toolId)
        }
        val draft = state.edit.activeTool ?: return false
        if (!isLiveTool(draft.tool)) return false
        val committed = state.edit.layers
        val idx = draft.editingIndex
        return idx == null || idx == committed.lastIndex
    }

    /**
     * The committed layers that form the live base (output of all layers
     * before the active draft or masked layer), enabled only.
     */
    fun prefixLayers(state: EditorUiState): List<EditLayer> {
        val maskEditor = state.maskEditor
        if (maskEditor != null) {
            return state.edit.layers.take(maskEditor.layerIndex).filter { it.enabled }
        }
        val draft = state.edit.activeTool ?: return state.edit.layers.filter { it.enabled }
        val idx = draft.editingIndex
        val base = if (idx != null) state.edit.layers.take(idx) else state.edit.layers
        return base.filter { it.enabled }
    }
}
