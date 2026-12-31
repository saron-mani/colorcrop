package app.colorcrop.editor.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeModeTest {

  @Test
  fun fromKey_parsesKnownKeys_andFallsBackToSystem() {
    assertEquals(ThemeMode.SYSTEM, ThemeMode.fromKey("system"))
    assertEquals(ThemeMode.LIGHT, ThemeMode.fromKey("light"))
    assertEquals(ThemeMode.DARK, ThemeMode.fromKey("dark"))
    assertEquals(ThemeMode.SYSTEM, ThemeMode.fromKey(null))
    assertEquals(ThemeMode.SYSTEM, ThemeMode.fromKey("bogus"))
  }

  @Test
  fun isDark_followsSystemForSystemMode_andForcesForExplicitModes() {
    assertTrue(ThemeMode.SYSTEM.isDark(true))
    assertFalse(ThemeMode.SYSTEM.isDark(false))
    assertFalse(ThemeMode.LIGHT.isDark(true))
    assertFalse(ThemeMode.LIGHT.isDark(false))
    assertTrue(ThemeMode.DARK.isDark(true))
    assertTrue(ThemeMode.DARK.isDark(false))
  }

  @Test
  fun paletteFor_switchesChromeBetweenDarkAndLight() {
    assertEquals(DarkSsPalette, ssPaletteFor(true))
    assertEquals(LightSsPalette, ssPaletteFor(false))
    // Light chrome is the measured warm off-white; dark chrome is near-black.
    assertEquals(Color(0xFFF3F3ED), LightSsPalette.bg)
    assertEquals(Color(0xFF131313), DarkSsPalette.bg)
    // Text must flip to stay readable on each background.
    assertTrue(LightSsPalette.textPrimary.luminance() < 0.2f)
    assertTrue(DarkSsPalette.textPrimary.luminance() > 0.8f)
  }
}
