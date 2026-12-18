package app.softseed.editor.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val SoftseedColors = darkColorScheme(
  primary = SsAccent,
  onPrimary = SsBg,
  secondary = SsInfo,
  background = SsBg,
  onBackground = SsTextPrimary,
  surface = SsSurface,
  onSurface = SsTextPrimary,
  surfaceVariant = SsSurfaceRaised,
  onSurfaceVariant = SsTextTab,
  outline = SsBorder,
  error = SsDanger,
)

/** Dark-only theme: the app is a black studio canvas regardless of system setting. */
@Composable
fun SoftseedTheme(content: @Composable () -> Unit) {
  @Suppress("UNUSED_VARIABLE")
  val ignoredSystemSetting = isSystemInDarkTheme()
  MaterialTheme(colorScheme = SoftseedColors, typography = Typography, content = content)
}
