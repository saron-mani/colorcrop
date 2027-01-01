package app.colorcrop.editor.ui.theme

import app.colorcrop.editor.engine.model.TestFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test

class ToolIconsTest {
  @Test
  fun mapsEveryCatalogToolToAnIcon() {
    val catalog = TestFixtures.catalog()
    assertEquals(34, catalog.tools.size)
    assertEquals(catalog.ids.toSet(), ToolIcons.mappedToolIds)
    catalog.tools.forEach { spec ->
      assertNotNull("missing icon for ${spec.id}", ToolIcons.forTool(spec.id))
    }
  }

  @Test
  fun unknownToolFallsBackToDefaultIcon() {
    assertSame(ToolIcons.fallback, ToolIcons.forTool("notATool"))
  }

  @Test
  fun dialValueUsesTabularNumerals() {
    assertEquals("tnum", SsType.DialValue.fontFeatureSettings)
  }
}
