package app.colorcrop.editor.ui.theme

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

/** User-selectable appearance mode (persisted in SharedPreferences). */
enum class ThemeMode(val key: String, val label: String) {
  SYSTEM("system", "System"),
  LIGHT("light", "Light"),
  DARK("dark", "Dark");

  /** Resolves this mode against the current system dark setting. */
  fun isDark(systemDark: Boolean): Boolean = when (this) {
    SYSTEM -> systemDark
    LIGHT -> false
    DARK -> true
  }

  companion object {
    fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
  }
}

/** SharedPreferences persistence for [ThemeMode]. */
object ThemePreferences {
  const val PREFS_NAME = "colorcrop_prefs"
  const val KEY_THEME_MODE = "theme_mode"

  fun load(context: Context): ThemeMode =
    ThemeMode.fromKey(
      context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_THEME_MODE, null),
    )

  fun save(context: Context, mode: ThemeMode) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putString(KEY_THEME_MODE, mode.key)
      .apply()
  }
}

private val DarkScheme = darkColorScheme(
  primary = DarkSsPalette.accent,
  onPrimary = DarkSsPalette.accentContent,
  secondary = DarkSsPalette.info,
  background = DarkSsPalette.bg,
  onBackground = DarkSsPalette.textPrimary,
  surface = DarkSsPalette.surface,
  onSurface = DarkSsPalette.textPrimary,
  surfaceVariant = DarkSsPalette.surfaceRaised,
  onSurfaceVariant = DarkSsPalette.textTab,
  outline = DarkSsPalette.border,
  error = DarkSsPalette.danger,
)

private val LightScheme = lightColorScheme(
  primary = LightSsPalette.accent,
  onPrimary = LightSsPalette.accentContent,
  secondary = LightSsPalette.info,
  background = LightSsPalette.bg,
  onBackground = LightSsPalette.textPrimary,
  surface = LightSsPalette.surface,
  onSurface = LightSsPalette.textPrimary,
  surfaceVariant = LightSsPalette.surfaceRaised,
  onSurfaceVariant = LightSsPalette.textTab,
  outline = LightSsPalette.border,
  error = LightSsPalette.danger,
)

/** Provides the semantic token palette and Material scheme for [dark] or light. */
@Composable
fun ColorCropTheme(dark: Boolean, content: @Composable () -> Unit) {
  CompositionLocalProvider(LocalSsPalette provides ssPaletteFor(dark)) {
    MaterialTheme(
      colorScheme = if (dark) DarkScheme else LightScheme,
      typography = Typography,
      content = content,
    )
  }
}
