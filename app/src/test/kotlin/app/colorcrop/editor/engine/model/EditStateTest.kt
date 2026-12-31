package app.colorcrop.editor.engine.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditStateTest {
    private fun layer(tool: String, params: JsonMap = emptyMap(), id: String = createLayerId()) =
        EditLayer(id = id, tool = tool, params = params)

    @Test
    fun historyCapMatchesWebLimit50() {
        var history = HistoryState()
        val layers = List(60) { i -> listOf(layer("tuneImage", mapOf("brightness" to i.toDouble()))) }
        for (next in layers) history = history.push(next)
        assertEquals(CanonicalSpecs.HISTORY_LIMIT, history.past.size)
        assertEquals(59.0, history.present[0].params.num("brightness"), 0.0)

        // Undo as many times as possible: 50 past states, last one brightness=9
        var undone = 0
        var current = history
        while (current.canUndo) {
            current = current.undo()
            undone++
        }
        assertEquals(50, undone)
        assertEquals(9.0, current.present[0].params.num("brightness"), 0.0)

        // Redo returns to newest state and cannot go beyond
        var redone = 0
        while (current.canRedo) {
            current = current.redo()
            redone++
        }
        assertEquals(50, redone)
        assertEquals(59.0, current.present[0].params.num("brightness"), 0.0)
    }

    @Test
    fun undoRedoRestoresSnapshotsNotAliases() {
        val h0 = HistoryState(present = listOf(layer("tuneImage", mapOf("brightness" to 0.0))))
        val h1 = h0.push(listOf(layer("tuneImage", mapOf("brightness" to 10.0))))
        val h2 = h1.push(listOf(layer("tuneImage", mapOf("brightness" to 20.0))))
        val back1 = h2.undo()
        assertEquals(10.0, back1.present[0].params.num("brightness"), 0.0)
        assertTrue(back1.canRedo)
        val back0 = back1.undo()
        assertEquals(0.0, back0.present[0].params.num("brightness"), 0.0)
        assertFalse(back0.canUndo)
        assertEquals(back0, back0.undo())

        val again1 = back0.redo()
        assertEquals(10.0, again1.present[0].params.num("brightness"), 0.0)
        val again2 = again1.redo()
        assertEquals(20.0, again2.present[0].params.num("brightness"), 0.0)
        assertEquals(again2, again2.redo())

        // A new push clears the redo stack
        val branched = back0.push(listOf(layer("details", mapOf("sharpening" to 5.0))))
        assertFalse(branched.canRedo)
        assertTrue(branched.canUndo)
    }

    @Test
    fun addOrUpdateReplacesInPlaceOrAppends() {
        val a = layer("tuneImage", mapOf("brightness" to 1.0), id = "a")
        val b = layer("details", mapOf("structure" to 2.0), id = "b")
        val c = layer("vignette", mapOf("outerBrightness" to -20.0), id = "c")

        val appended = addOrUpdateLayer(listOf(a, b), c, replaceIndex = null)
        assertEquals(listOf("a", "b", "c"), appended.map { it.id })

        val replaced = addOrUpdateLayer(listOf(a, b), c, replaceIndex = 0)
        assertEquals(listOf("c", "b"), replaced.map { it.id })
        assertEquals(listOf("a", "b"), listOf(a, b).map { it.id })

        // Out-of-bounds replacement appends, matching web
        val oob = addOrUpdateLayer(listOf(a, b), c, replaceIndex = 5)
        assertEquals(listOf("a", "b", "c"), oob.map { it.id })

        val removed = removeLayerAt(listOf(a, b, c), 1)
        assertEquals(listOf("a", "c"), removed.map { it.id })
        assertTrue(removed.none { it === b } && removed.none { it === a })

        val toggled = toggleLayerAt(listOf(a, b), 1)
        assertTrue(toggled[0].enabled)
        assertFalse(toggled[1].enabled)
        assertTrue(b.enabled)
    }

    @Test
    fun draftLayerRendersWithoutCommittingUntilApply() {
        val state = EditState().openTool("tuneImage", mapOf("brightness" to 0.0, "contrast" to 0.0))
        assertTrue(state.layers.isEmpty())
        assertEquals(1, state.effectiveLayers.size)
        assertEquals(EditState.DRAFT_LAYER_ID, state.effectiveLayers[0].id)
        assertFalse(state.canUndo)

        val adjusted = state.updateDraftParam("brightness", 42.0)
        assertEquals(42.0, adjusted.effectiveLayers[0].params.num("brightness"), 0.0)
        assertEquals(0.0, state.effectiveLayers[0].params.num("brightness"), 0.0)

        val applied = adjusted.applyActiveTool()
        assertNull(applied.activeTool)
        assertEquals(1, applied.layers.size)
        assertEquals("tuneImage", applied.layers[0].tool)
        assertEquals(42.0, applied.layers[0].params.num("brightness"), 0.0)
        assertTrue(applied.canUndo)

        val undone = applied.undo()
        assertTrue(undone.layers.isEmpty())
        assertTrue(undone.canRedo)

        val cancelled = applied.copy().openTool("details", emptyMap()).updateDraftParam("sharpening", 9.0).cancelActiveTool()
        assertEquals(applied.layers, cancelled.layers)
    }

    @Test
    fun editingExistingLayerReplacesInPlaceAndResetsDefaults() {
        val first = EditState()
            .openTool("tuneImage", mapOf("brightness" to 0.0, "contrast" to 0.0))
            .updateDraftParam("brightness", 20.0)
            .applyActiveTool()
        val second = first
            .openTool("details", mapOf("structure" to 0.0, "sharpening" to 0.0))
            .updateDraftParam("structure", 30.0)
            .applyActiveTool()
        val originalId = second.layers[0].id

        val reopened = second.reopenLayer(0)
        assertNotNull(reopened.activeTool)
        assertEquals(20.0, reopened.effectiveLayers[0].params.num("brightness"), 0.0)
        val reset = reopened.resetActiveTool(mapOf("brightness" to 0.0, "contrast" to 0.0))
        assertEquals(0.0, reset.effectiveLayers[0].params.num("brightness"), 0.0)
        val upped = reset.updateDraftParam("brightness", 77.0).applyActiveTool()
        assertEquals(2, upped.layers.size)
        assertEquals(originalId, upped.layers[0].id)
        assertEquals(77.0, upped.layers[0].params.num("brightness"), 0.0)
        // Exactly one undo step for the edit (in-place replace)
        assertEquals(3, upped.history.past.size)
        val previous = upped.undo()
        assertEquals(20.0, previous.layers[0].params.num("brightness"), 0.0)
        assertEquals(2, previous.layers.size)
    }

    @Test
    fun toggleAndDeleteWorkThroughHistory() {
        val base = EditState().withPhotoLayers(
            listOf(
                layer("tuneImage", mapOf("brightness" to 1.0), id = "1"),
                layer("details", mapOf("structure" to 2.0), id = "2"),
                layer("vignette", mapOf("outerBrightness" to -20.0), id = "3"),
            ),
        )
        val toggled = base.toggleLayer(1)
        assertFalse(toggled.layers[1].enabled)
        assertTrue(toggled.layers[0].enabled && toggled.layers[2].enabled)
        assertEquals(1, toggled.history.past.size)

        val untoggled = toggled.toggleLayer(1)
        assertTrue(untoggled.layers[1].enabled)

        val deleted = base.deleteLayer(0)
        assertEquals(listOf("2", "3"), deleted.layers.map { it.id })
        assertEquals(1, deleted.history.past.size)

        val restored = deleted.undo()
        assertEquals(listOf("1", "2", "3"), restored.layers.map { it.id })

        // Out-of-range indices are no-ops
        assertEquals(base, base.deleteLayer(9))
        assertEquals(base, base.toggleLayer(-1))
    }

    @Test
    fun compareOriginalHidesPreviewLayersButKeepsStack() {
        val state = EditState()
            .openTool("tuneImage", mapOf("brightness" to 15.0))
            .applyActiveTool()
            .setCompareOriginal(true)
        assertTrue(state.previewLayers.isEmpty())
        assertEquals(1, state.effectiveLayers.size)
        assertEquals(1, state.layers.size)
        val shownAgain = state.setCompareOriginal(false).setSplitCompare(0.4)
        assertEquals(1, shownAgain.previewLayers.size)
        assertEquals(0.4, shownAgain.splitCompareX!!, 0.0)
        assertEquals(1.0, (shownAgain.setSplitCompare(4.0)).splitCompareX!!, 0.0)
    }

    @Test
    fun customLooksSaveCloneAndApplyAppendsWithFreshIds() {
        var state = EditState()
            .openTool("tuneImage", mapOf("brightness" to 12.0))
            .applyActiveTool()
            .openTool("details", mapOf("sharpening" to 8.0))
            .applyActiveTool()

        val saved = state.saveCustomLook("  Punchy  ")
        assertEquals(1, saved.customLooks.size)
        assertEquals("Punchy", saved.customLooks[0].name)
        assertNull(state.customLooks.firstOrNull())

        // Saving same name replaces
        val resaved = saved.saveCustomLook("Punchy")
        assertEquals(1, resaved.customLooks.size)

        val blank = resaved.saveCustomLook("   ")
        assertEquals(1, blank.customLooks.size)

        val applied = resaved.applySavedLook(resaved.customLooks[0])
        assertEquals(4, applied.layers.size)
        assertEquals(resaved.layers.map { it.id }, applied.layers.take(2).map { it.id })
        assertEquals(resaved.layers.map { it.tool }, applied.layers.take(2).map { it.tool })
        assertNotEquals(resaved.layers[0].id, applied.layers[2].id)
        assertEquals(12.0, applied.layers[2].params.num("brightness"), 0.0)
        assertEquals(resaved.history.past.size + 1, applied.history.past.size)
        val undone = applied.undo()
        assertEquals(2, undone.layers.size)
        assertEquals(4, undone.redo().layers.size)
    }
}
