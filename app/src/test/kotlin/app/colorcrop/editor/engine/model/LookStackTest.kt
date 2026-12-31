package app.colorcrop.editor.engine.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Saved-look stacking rules: selecting a different saved look replaces the
 * prior look's layers, re-tapping the active look toggles it off, and cloned
 * layers always get fresh ids.
 */
class LookStackTest {

  private fun layer(id: String, tool: String = "tuneImage", brightness: Double = 0.0) =
    EditLayer(id = id, tool = tool, params = mapOf("brightness" to brightness))

  @Test
  fun selectingFirstLook_appendsClonesWithFreshIds() {
    val template = listOf(layer("t1", brightness = 10.0), layer("t2", "details"))
    val result = LookStack.select(
      currentLayers = emptyList(),
      activeLookId = null,
      activeLookLayerIds = emptySet(),
      targetLookId = LookStack.savedLookId("Pop"),
      templateLayers = template,
    )
    assertEquals("saved:Pop", result.activeLookId)
    assertEquals(2, result.layers.size)
    assertEquals(result.layers.map { it.id }.toSet(), result.activeLookLayerIds)
    assertTrue(result.layers.none { it.id in setOf("t1", "t2") })
    // Template layers must not be mutated and params are cloned.
    assertEquals(listOf("t1", "t2"), template.map { it.id })
    assertEquals(10.0, result.layers[0].params.num("brightness"), 0.0)
  }

  @Test
  fun selectingDifferentLook_replacesPriorLookAndKeepsManualLayers() {
    val first = LookStack.select(
      currentLayers = emptyList(),
      activeLookId = null,
      activeLookLayerIds = emptySet(),
      targetLookId = LookStack.savedLookId("First"),
      templateLayers = listOf(layer("t1"), layer("t2", "details")),
    )
    val manual = layer("manual", "crop")
    val withManual = first.layers + manual
    val second = LookStack.select(
      currentLayers = withManual,
      activeLookId = first.activeLookId,
      activeLookLayerIds = first.activeLookLayerIds,
      targetLookId = LookStack.savedLookId("Second"),
      templateLayers = listOf(layer("d1", "contrast"), layer("d2", "saturation"), layer("d3", "curves")),
    )
    assertEquals("saved:Second", second.activeLookId)
    assertEquals(4, second.layers.size) // manual + 3 new layers
    assertTrue(second.layers.any { it.id == "manual" })
    assertTrue(second.layers.none { it.id in first.activeLookLayerIds })
    assertTrue(second.activeLookLayerIds.all { it in second.layers.map { layer -> layer.id } })
    assertEquals(3, second.activeLookLayerIds.size)
    assertNotEquals(second.activeLookLayerIds, first.activeLookLayerIds)
  }

  @Test
  fun reTappingActiveLook_togglesOffOnlyItsOwnLayers() {
    val applied = LookStack.select(
      currentLayers = listOf(layer("manual")),
      activeLookId = null,
      activeLookLayerIds = emptySet(),
      targetLookId = LookStack.savedLookId("My Look"),
      templateLayers = listOf(layer("s1"), layer("s2", "details")),
    )
    assertEquals(3, applied.layers.size)
    val toggled = LookStack.select(
      currentLayers = applied.layers,
      activeLookId = applied.activeLookId,
      activeLookLayerIds = applied.activeLookLayerIds,
      targetLookId = LookStack.savedLookId("My Look"),
      templateLayers = listOf(layer("s1"), layer("s2", "details")),
    )
    assertEquals(1, toggled.layers.size)
    assertEquals("manual", toggled.layers.single().id)
    assertNull(toggled.activeLookId)
    assertTrue(toggled.activeLookLayerIds.isEmpty())
  }

  @Test
  fun savedLookIdsAreNamespaced() {
    assertEquals("saved:My Look", LookStack.savedLookId("My Look"))
    assertNotEquals(LookStack.savedLookId("A"), LookStack.savedLookId("B"))
  }

  @Test
  fun emptyTemplate_clearsActiveLookWithoutAddingLayers() {
    val result = LookStack.select(
      currentLayers = listOf(layer("a")),
      activeLookId = LookStack.savedLookId("Empty"),
      activeLookLayerIds = setOf("missing"),
      targetLookId = LookStack.savedLookId("Other"),
      templateLayers = emptyList(),
    )
    assertEquals(1, result.layers.size)
    assertNull(result.activeLookId)
    assertTrue(result.activeLookLayerIds.isEmpty())
  }
}
