package app.colorcrop.editor.engine.model

import java.util.UUID

/** A point on a Curves spline, normalized to [0, 1]. */
data class CurvePoint(val x: Double, val y: Double)

/** A normalized 2D point ([0, 1] space unless noted otherwise). */
data class Point2D(val x: Double, val y: Double)

/**
 * Estimated face box in normalized top-left coordinates, used by the Portrait
 * mask generator and the Head Pose warp. Produced on-device from the YCbCr skin
 * gate (no ML model) or supplied by a user-drawn selection.
 */
data class FacePose(
    val cx: Double = 0.5,
    val cy: Double = 0.5,
    val rx: Double = 0.25,
    val ry: Double = 0.3,
) {
    fun toJson(): JsonMap = linkedMapOf(
        "cx" to cx,
        "cy" to cy,
        "rx" to rx,
        "ry" to ry,
    )

    companion object {
        fun fromJson(value: Any?): FacePose? {
            val map = value as? Map<*, *> ?: return null
            val cx = (map["cx"] as? Number)?.toDouble() ?: return null
            val cy = (map["cy"] as? Number)?.toDouble() ?: return null
            val rx = (map["rx"] as? Number)?.toDouble() ?: return null
            val ry = (map["ry"] as? Number)?.toDouble() ?: return null
            return FacePose(cx, cy, rx, ry)
        }
    }
}

/** A Selective tool control point (mirrors the web/Expo stack schema). */
data class SelectivePoint(
    val id: String = newEntityId(),
    val x: Double = 0.5,
    val y: Double = 0.5,
    val radius: Double = 0.28,
    val brightness: Double = 0.0,
    val contrast: Double = 0.0,
    val saturation: Double = 0.0,
    val structure: Double = 0.0,
    val temperature: Double = 0.0,
    val tint: Double = 0.0,
    val sampleR: Double = 0.5,
    val sampleG: Double = 0.5,
    val sampleB: Double = 0.5,
)

/** A normalized brush stroke; `size` is a fraction of min(w, h). */
data class BrushStroke(
    val points: List<Point2D>,
    val size: Double,
    val flow: Double,
    val hardness: Double,
    val eraser: Boolean,
) {
    companion object {
        fun fromJson(map: Map<*, *>): BrushStroke = BrushStroke(
            points = (map["points"] as? List<*>)?.map { it as Map<*, *> }
                ?.map { Point2D((it["x"] as? Number)?.toDouble() ?: 0.0, (it["y"] as? Number)?.toDouble() ?: 0.0) }
                ?: emptyList(),
            size = (map["size"] as? Number)?.toDouble() ?: 0.0,
            flow = (map["flow"] as? Number)?.toDouble() ?: 0.0,
            hardness = (map["hardness"] as? Number)?.toDouble() ?: 0.0,
            eraser = (map["eraser"] as? Boolean) ?: false,
        )
    }
}

/** Optional per-layer painted mask (web-compatible schema). */
data class LayerMask(
    val type: String = "brush",
    val strokes: List<BrushStroke> = emptyList(),
    val inverted: Boolean = false,
    val showOverlay: Boolean = false,
    /** Normalized frame offset applied to [strokes] (used for video mask tracking). */
    val offsetX: Double = 0.0,
    val offsetY: Double = 0.0,
    /** Secondary keyframe mask cross-blended with primary during video playback/export. */
    val secondaryStrokes: List<BrushStroke>? = null,
    val secondaryOffsetX: Double = 0.0,
    val secondaryOffsetY: Double = 0.0,
    val secondaryInverted: Boolean = false,
    val blendT: Float = 0f,
) {
    /** True when blending between two adjacent stroke keyframes. */
    val hasSecondaryBlend: Boolean
        get() = secondaryStrokes != null && blendT > 0.001f

    /** True when the mask changes rendered pixels (strokes present, inverted, or blended). */
    val isActive: Boolean
        get() = type == "brush" && (
            strokes.isNotEmpty() || inverted ||
                (hasSecondaryBlend && (secondaryStrokes!!.isNotEmpty() || secondaryInverted))
            )

    val hasContent: Boolean
        get() = type == "brush" && (isActive || showOverlay)
}

/** Pure helpers for Layer Mask tool gating, stroke conversion, and offsets. */
object LayerMaskSupport {
    /** Pure geometry/warp tools that cannot take a per-layer brush mask. */
    val NON_MASKABLE_TOOLS: Set<String> = setOf("crop", "perspective", "expand", "rotate", "headPose")

    fun isMaskableTool(tool: String): Boolean = tool !in NON_MASKABLE_TOOLS

    fun hasActiveMask(mask: LayerMask?): Boolean = mask != null && mask.isActive

    /** Translates every stroke point by normalized ([offsetX], [offsetY]). */
    fun offsetStrokes(
        strokes: List<BrushStroke>,
        offsetX: Double,
        offsetY: Double,
    ): List<BrushStroke> {
        if (offsetX == 0.0 && offsetY == 0.0) return strokes
        return strokes.map { stroke ->
            stroke.copy(
                points = stroke.points.map { p -> Point2D(p.x + offsetX, p.y + offsetY) },
            )
        }
    }

    /**
     * Converts UI brush/eraser mode to raw mask-alpha eraser flag so painting
     * with Brush always reveals the layer effect even when `inverted == true`.
     */
    fun effectiveEraser(eraserMode: Boolean, inverted: Boolean): Boolean =
        eraserMode xor inverted

    /** Maps UI Brush Strength (0..100) to normalized stroke flow (0.0..1.0). */
    fun strengthToFlow(strength: Int): Double = strength.coerceIn(0, 100) / 100.0

    /** Maps UI Brush Size (5..100) to normalized stroke size (fraction of min dim). */
    fun sizeToNormalized(size: Int): Double = size.coerceIn(5, 100) / 200.0
}

/**
 * One non-destructive edit layer. Params stay untyped JSON so new params
 * round-trip between web and Android without schema churn.
 */
data class EditLayer(
    val id: String,
    val tool: String,
    val params: JsonMap = emptyMap(),
    val mask: LayerMask? = null,
    val enabled: Boolean = true,
) {
    fun deepCopy(): EditLayer = copy(params = JsonSupport.deepCopyMap(params))
}

/** A saved custom look (cloned layers with fresh ids on apply). */
data class SavedLook(
    val name: String,
    val layers: List<EditLayer>,
)

/** In-progress tool session; never written to history until Apply. */
data class ActiveToolDraft(
    val tool: String,
    val params: JsonMap,
    val editingIndex: Int? = null,
) {
    fun withParam(key: String, value: Any?): ActiveToolDraft =
        copy(params = params.withValue(key, value))

    fun withParams(patch: JsonMap): ActiveToolDraft =
        copy(params = params.patch(JsonSupport.deepCopyMap(patch)))
}

fun createLayerId(): String = UUID.randomUUID().toString()

fun newEntityId(): String = UUID.randomUUID().toString()

fun cloneLayers(layers: List<EditLayer>): List<EditLayer> = layers.map { it.deepCopy() }

/** Deep-copies a layer list and attaches one layer (or replaces at [replaceIndex]). */
fun addOrUpdateLayer(
    layers: List<EditLayer>,
    layer: EditLayer,
    replaceIndex: Int? = null,
): List<EditLayer> {
    val next = cloneLayers(layers).toMutableList()
    val copy = layer.deepCopy()
    if (replaceIndex != null && replaceIndex in next.indices) {
        next[replaceIndex] = copy
    } else {
        next.add(copy)
    }
    return next
}

fun toggleLayerAt(layers: List<EditLayer>, index: Int): List<EditLayer> =
    layers.mapIndexed { i, layer ->
        if (i == index) layer.deepCopy().copy(enabled = !layer.enabled) else layer.deepCopy()
    }

fun removeLayerAt(layers: List<EditLayer>, index: Int): List<EditLayer> =
    cloneLayers(layers.filterIndexed { i, _ -> i != index })

/**
 * Undo/redo snapshots (layer-level). History keeps at most
 * [CanonicalSpecs.HISTORY_LIMIT] past entries, matching `past.slice(-49) + current`.
 */
data class HistoryState(
    val past: List<List<EditLayer>> = emptyList(),
    val present: List<EditLayer> = emptyList(),
    val future: List<List<EditLayer>> = emptyList(),
) {
    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()

    fun push(next: List<EditLayer>): HistoryState {
        val nextPast = past.takeLast(CanonicalSpecs.HISTORY_LIMIT - 1) + listOf(cloneLayers(present))
        return HistoryState(
            past = nextPast,
            present = cloneLayers(next),
            future = emptyList(),
        )
    }

    fun undo(): HistoryState {
        if (past.isEmpty()) return this
        val previous = past.last()
        return HistoryState(
            past = past.dropLast(1),
            present = cloneLayers(previous),
            future = listOf(cloneLayers(present)) + future,
        )
    }

    fun redo(): HistoryState {
        if (future.isEmpty()) return this
        val next = future.first()
        return HistoryState(
            past = past + listOf(cloneLayers(present)),
            present = cloneLayers(next),
            future = future.drop(1),
        )
    }

    fun withLayer(layer: EditLayer, replaceIndex: Int? = null): HistoryState =
        push(addOrUpdateLayer(present, layer, replaceIndex))

    fun toggleLayer(index: Int): HistoryState = push(toggleLayerAt(present, index))

    fun removeLayer(index: Int): HistoryState = push(removeLayerAt(present, index))
}

/**
 * Immutable editor snapshot. Phase 4 wraps this in the ViewModel; Phase 3 uses
 * [effectiveLayers] / [previewLayers] to decide what the GPU renders.
 */
data class EditState(
    val history: HistoryState = HistoryState(),
    val activeTool: ActiveToolDraft? = null,
    val compareOriginal: Boolean = false,
    val splitCompareX: Double? = null,
    val customLooks: List<SavedLook> = emptyList(),
) {
    val layers: List<EditLayer> get() = history.present
    val canUndo: Boolean get() = history.canUndo
    val canRedo: Boolean get() = history.canRedo

    /** Stack used for rendering, including the uncommitted draft layer. */
    val effectiveLayers: List<EditLayer>
        get() {
            val draft = activeTool ?: return layers
            val idx = draft.editingIndex
            val params = JsonSupport.deepCopyMap(draft.params)
            return if (idx != null && idx in layers.indices) {
                layers.mapIndexed { i, layer ->
                    if (i == idx) layer.copy(tool = draft.tool, params = params) else layer
                }
            } else {
                layers + EditLayer(id = DRAFT_LAYER_ID, tool = draft.tool, params = params, enabled = true)
            }
        }

    /** What the GPU viewport currently shows (hold-eye compare shows original). */
    val previewLayers: List<EditLayer>
        get() = if (compareOriginal) emptyList() else effectiveLayers

    fun withPhotoLayers(initial: List<EditLayer> = emptyList()): EditState = EditState(
        history = HistoryState(present = cloneLayers(initial)),
        customLooks = customLooks,
    )

    fun openTool(tool: String, defaultParams: JsonMap, editingIndex: Int? = null): EditState = copy(
        activeTool = ActiveToolDraft(tool, JsonSupport.deepCopyMap(defaultParams), editingIndex),
    )

    fun reopenLayer(index: Int): EditState {
        val layer = layers.getOrNull(index) ?: return this
        return copy(
            activeTool = ActiveToolDraft(
                tool = layer.tool,
                params = JsonSupport.deepCopyMap(layer.params),
                editingIndex = index,
            ),
        )
    }

    fun updateDraftParam(key: String, value: Any?): EditState =
        if (activeTool == null) this else copy(activeTool = activeTool.withParam(key, value))

    fun updateDraftParams(patch: JsonMap): EditState =
        if (activeTool == null) this else copy(activeTool = activeTool.withParams(patch))

    fun resetActiveTool(defaults: JsonMap): EditState {
        val draft = activeTool ?: return this
        return copy(activeTool = draft.copy(params = JsonSupport.deepCopyMap(defaults)))
    }

    fun cancelActiveTool(): EditState = if (activeTool == null) this else copy(activeTool = null)

    fun applyActiveTool(): EditState {
        val draft = activeTool ?: return this
        val idx = draft.editingIndex
        val existing = if (idx != null && idx in layers.indices) layers[idx] else null
        val layer = EditLayer(
            id = existing?.id ?: createLayerId(),
            tool = draft.tool,
            params = JsonSupport.deepCopyMap(draft.params),
            mask = existing?.mask,
            enabled = existing?.enabled ?: true,
        )
        val nextLayers = addOrUpdateLayer(layers, layer, idx)
        return copy(history = history.push(nextLayers), activeTool = null)
    }

    fun undo(): EditState {
        if (!history.canUndo) return this
        return copy(history = history.undo(), activeTool = null)
    }

    fun redo(): EditState {
        if (!history.canRedo) return this
        return copy(history = history.redo(), activeTool = null)
    }

    fun toggleLayer(index: Int): EditState {
        if (index !in layers.indices) return this
        return copy(history = history.toggleLayer(index))
    }

    fun deleteLayer(index: Int): EditState {
        if (index !in layers.indices) return this
        return copy(history = history.removeLayer(index), activeTool = null)
    }

    fun setCompareOriginal(on: Boolean): EditState = copy(compareOriginal = on)

    fun setSplitCompare(x: Double?): EditState =
        copy(splitCompareX = x?.coerceIn(0.0, 1.0))

    fun saveCustomLook(name: String): EditState {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || layers.isEmpty()) return this
        val look = SavedLook(trimmed, cloneLayers(layers))
        return copy(customLooks = customLooks.filterNot { it.name == trimmed } + look)
    }

    fun applySavedLook(look: SavedLook): EditState {
        val added = cloneLayers(look.layers).map { it.copy(id = createLayerId()) }
        return copy(history = history.push(layers + added), activeTool = null)
    }

    /**
     * Appends cloned look layers (built-in quick looks or a pasted stack) as one
     * undoable history entry. Ids are regenerated so applying the same look
     * twice never collides.
     */
    fun applyLookLayers(lookLayers: List<EditLayer>): EditState {
        if (lookLayers.isEmpty()) return this
        val added = cloneLayers(lookLayers).map { it.copy(id = createLayerId()) }
        return copy(history = history.push(layers + added), activeTool = null)
    }

    /** Replaces the committed stack with [next] as one undoable step. */
    fun replaceLayers(next: List<EditLayer>): EditState =
        copy(history = history.push(cloneLayers(next)), activeTool = null)

    companion object {
        const val DRAFT_LAYER_ID = "__draft__"
    }
}
