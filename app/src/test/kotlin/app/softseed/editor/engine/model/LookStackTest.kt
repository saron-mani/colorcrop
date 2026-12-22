package app.softseed.editor.engine.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fix 1: Look cards stack atomically — selecting a different Look replaces the
 * prior Look's layers, re-tapping the active Look toggles it off, and cloned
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
      targetLookId = LookStack.quickLookId("Pop"),
      templateLayers = template,
    )
    assertEquals("quick:Pop", result.activeLookId)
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
      targetLookId = LookStack.quickLookId("Pop"),
      templateLayers = listOf(layer("t1"), layer("t2", "details")),
    )
    val manual = layer("manual", "crop")
    val withManual = first.layers + manual
    val second = LookStack.select(
      currentLayers = withManual,
      activeLookId = first.activeLookId,
      activeLookLayerIds = first.activeLookLayerIds,
      targetLookId = LookStack.quickLookId("Drama"),
      templateLayers = listOf(layer("d1", "contrast"), layer("d2", "saturation"), layer("d3", "curves")),
    )
    assertEquals("quick:Drama", second.activeLookId)
    assertEquals(4, second.layers.size) // manual + 3 new Drama layers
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
  fun lookIdsAreNamespacedByKind() {
    assertEquals("quick:Pop", LookStack.quickLookId("Pop"))
    assertEquals("saved:Pop", LookStack.savedLookId("Pop"))
    assertNotEquals(LookStack.quickLookId("Pop"), LookStack.savedLookId("Pop"))
  }

  @Test
  fun emptyTemplate_clearsActiveLookWithoutAddingLayers() {
    val result = LookStack.select(
      currentLayers = listOf(layer("a")),
      activeLookId = LookStack.quickLookId("Empty"),
      activeLookLayerIds = setOf("missing"),
      targetLookId = LookStack.quickLookId("Other"),
      templateLayers = emptyList(),
    )
    assertEquals(1, result.layers.size)
    assertNull(result.activeLookId)
    assertTrue(result.activeLookLayerIds.isEmpty())
  }
}
