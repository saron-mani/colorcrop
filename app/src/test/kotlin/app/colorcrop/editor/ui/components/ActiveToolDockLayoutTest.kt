package app.colorcrop.editor.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guard for the bottom dock layout jump during horizontal scrubbing:
 * the transient HUD pill used to be inserted/removed inside the dock's Column,
 * changing the dock height mid-gesture. The dock must never consume HUD state
 * in its layout flow.
 */
class ActiveToolDockLayoutTest {

  private fun dockSource(): String {
    val candidates = listOf(
      File("src/main/kotlin/app/colorcrop/editor/ui/components/ActiveToolDock.kt"),
      File("app/src/main/kotlin/app/colorcrop/editor/ui/components/ActiveToolDock.kt"),
    )
    val file = candidates.firstOrNull { it.exists() }
      ?: error("ActiveToolDock.kt not found from ${File(".").absolutePath}")
    return file.readText()
  }

  @Test
  fun dock_doesNotRenderTransientHudPillInLayoutFlow() {
    val source = dockSource()
    assertTrue(source.contains("fun ActiveToolDock("))
    assertTrue(source.contains("fun DialSlider("))
    // No HUD consumer anywhere in the dock, so scrubbing updates to
    // state.hudMessage can never insert/remove a view inside its Column.
    assertFalse("dock must not read state.hudMessage", source.contains("hudMessage"))
    assertFalse("dock must not read hudToken", source.contains("hudToken"))
    assertFalse("dock must not call showHud", source.contains("showHud"))
    assertFalse("old in-flow HUD pill row must stay removed", source.contains("state.hudMessage?.let"))
  }

  @Test
  fun dialSlider_hasNoConditionalTransientPill() {
    val source = dockSource()
    val start = source.indexOf("private fun DialSlider(")
    assertTrue("DialSlider not found", start >= 0)
    val end = source.indexOf("// Option strips", start)
    assertTrue("DialSlider end marker not found", end > start)
    val body = source.substring(start, end)
    // DialSlider owns a fixed-height Canvas + status text; it must not contain
    // a transient badge Row tied to HUD state.
    assertFalse(body.contains("hudMessage"))
    assertFalse(body.contains("hudToken"))
    assertFalse(body.contains("showHud"))
    assertFalse(body.contains("UiRefColors.PanelRaised"))
  }
}
