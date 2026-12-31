package app.colorcrop.editor.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Semantic colour tokens. The dark palette follows MIGRATION_SPEC.md §3; the
 * light palette matches the reference app's light chrome (warm off-white
 * #F3F3ED background, dark icons/text, same amber accent #FCBD00 filled pills).
 */
data class SsPalette(
  val accent: Color,
  val accentSoft: Color,
  val accentDim: Color,
  val accentContent: Color,
  val bg: Color,
  val bgCanvas: Color,
  val bgBottom: Color,
  val surface: Color,
  val surfaceIcon: Color,
  val surfacePrompt: Color,
  val surfaceCard: Color,
  val surfaceInput: Color,
  val surfaceChip: Color,
  val surfaceRaised: Color,
  val surfaceClose: Color,
  val surfacePromptInput: Color,
  val panel: Color,
  val panelRaised: Color,
  val rowSelected: Color,
  val divider: Color,
  val borderFaint: Color,
  val border: Color,
  val borderSoft: Color,
  val borderPill: Color,
  val borderStrong: Color,
  val borderChip: Color,
  val borderClose: Color,
  val borderActive: Color,
  val borderHud: Color,
  val textPrimary: Color,
  val textLabel: Color,
  val textTabAlt: Color,
  val textQuick: Color,
  val textTab: Color,
  val textMuted: Color,
  val textSub: Color,
  val textHint: Color,
  val textDisabledSoft: Color,
  val textDisabled: Color,
  val text: Color,
  val textSecondary: Color,
  val inactiveTab: Color,
  val iconInactive: Color,
  val success: Color,
  val successBg: Color,
  val info: Color,
  val selectPoint: Color,
  val danger: Color,
  val loupeCross: Color,
  val loupeBorder: Color,
  val tintTickMinor: Color,
  val tintTickMajor: Color,
  val hudBg: Color,
  val menuBg: Color,
  val hintBg: Color,
  val loupeBg: Color,
  val pointBg: Color,
  val dialBg: Color,
  val scrimTools: Color,
  val scrimExport: Color,
  val scrimDialog: Color,
)

val DarkSsPalette = SsPalette(
  accent = Color(0xFFF5B800),
  accentSoft = Color(0xD9F5B800),
  accentDim = Color(0xFF252113),
  accentContent = Color(0xFF000000),
  bg = Color(0xFF131313),
  bgCanvas = Color(0xFF0A0A0A),
  bgBottom = Color(0xFF131313),
  surface = Color(0xFF121212),
  surfaceIcon = Color(0xFF161616),
  surfacePrompt = Color(0xFF181818),
  surfaceCard = Color(0xFF1B1B1B),
  surfaceInput = Color(0xFF1C1C1C),
  surfaceChip = Color(0xFF1D1D1D),
  surfaceRaised = Color(0xFF1E1E1E),
  surfaceClose = Color(0xFF241414),
  surfacePromptInput = Color(0xFF101010),
  panel = Color(0xFF1A1A1A),
  panelRaised = Color(0xFF222222),
  rowSelected = Color(0xFF2A2A2A),
  divider = Color(0xFF333333),
  borderFaint = Color(0xFF191919),
  border = Color(0xFF262626),
  borderSoft = Color(0xFF2B2B2B),
  borderPill = Color(0xFF2C2C2C),
  borderStrong = Color(0xFF303030),
  borderChip = Color(0xFF333333),
  borderClose = Color(0xFF484848),
  borderActive = Color(0xFF1C1C1C),
  borderHud = Color(0xFF2E2E2E),
  textPrimary = Color(0xFFFFFFFF),
  textLabel = Color(0xFFE5E5E5),
  textTabAlt = Color(0xFFC4C4C4),
  textQuick = Color(0xFFC8C8C8),
  textTab = Color(0xFFBDBDBD),
  textMuted = Color(0xFF9E9E9E),
  textSub = Color(0xFF8F8F8F),
  textHint = Color(0xFF7A7A7A),
  textDisabledSoft = Color(0xFF666666),
  textDisabled = Color(0xFF4A4A4A),
  text = Color(0xFFE0E0E0),
  textSecondary = Color(0xFF9E9E9E),
  inactiveTab = Color(0x999E9E9E),
  iconInactive = Color(0xDEFFFFFF),
  success = Color(0xFF22C55E),
  successBg = Color(0xFF17261C),
  info = Color(0xFF38BDF8),
  selectPoint = Color(0xFF2563EB),
  danger = Color(0xFFF87171),
  loupeCross = Color(0xFFEF4444),
  loupeBorder = Color(0xFFF5B800),
  tintTickMinor = Color(0xFF3F3F3F),
  tintTickMajor = Color(0xFF6D6D6D),
  hudBg = Color(0xDB0F0F0F),
  menuBg = Color(0xF00E0E0E),
  hintBg = Color(0xD9121212),
  loupeBg = Color(0xDB141414),
  pointBg = Color(0xB8000000),
  dialBg = Color(0xEB000000),
  scrimTools = Color(0x8C000000),
  scrimExport = Color(0xAD000000),
  scrimDialog = Color(0xB8000000),
)

val LightSsPalette = SsPalette(
  accent = Color(0xFFFCBD00),
  accentSoft = Color(0xD9FCBD00),
  accentDim = Color(0xFFFCEFC2),
  accentContent = Color(0xFF131313),
  bg = Color(0xFFF3F3ED),
  bgCanvas = Color(0xFFEAEAE4),
  bgBottom = Color(0xFFF3F3ED),
  surface = Color(0xFFFFFFFF),
  surfaceIcon = Color(0xFFE9E9E3),
  surfacePrompt = Color(0xFFFFFFFF),
  surfaceCard = Color(0xFFFFFFFF),
  surfaceInput = Color(0xFFE9E9E3),
  surfaceChip = Color(0xFFE6E6DF),
  surfaceRaised = Color(0xFFE9E9E3),
  surfaceClose = Color(0xFFFCE8E8),
  surfacePromptInput = Color(0xFFF3F3ED),
  panel = Color(0xFFFFFFFF),
  panelRaised = Color(0xFFE6E6DF),
  rowSelected = Color(0xFFE3E3DC),
  divider = Color(0xFFD6D6CF),
  borderFaint = Color(0xFFE4E4DE),
  border = Color(0xFFD8D8D1),
  borderSoft = Color(0xFFD2D2CB),
  borderPill = Color(0xFFCFCFC8),
  borderStrong = Color(0xFFC6C6BE),
  borderChip = Color(0xFFC6C6BE),
  borderClose = Color(0xFFE3B5B5),
  borderActive = Color(0xFFD2D2CB),
  borderHud = Color(0xFFC6C6BE),
  textPrimary = Color(0xFF1A1A1A),
  textLabel = Color(0xFF252525),
  textTabAlt = Color(0xFF333333),
  textQuick = Color(0xFF333333),
  textTab = Color(0xFF444444),
  textMuted = Color(0xFF5F5F5F),
  textSub = Color(0xFF6B6B6B),
  textHint = Color(0xFF777777),
  textDisabledSoft = Color(0xFF8F8F8F),
  textDisabled = Color(0xFFAAA9A3),
  text = Color(0xFF262626),
  textSecondary = Color(0xFF5F5F5F),
  inactiveTab = Color(0x995F5F5F),
  iconInactive = Color(0xDE1A1A1A),
  success = Color(0xFF15803D),
  successBg = Color(0xFFDCFCE7),
  info = Color(0xFF0369A1),
  selectPoint = Color(0xFF2563EB),
  danger = Color(0xFFDC2626),
  loupeCross = Color(0xFFDC2626),
  loupeBorder = Color(0xFFFCBD00),
  tintTickMinor = Color(0xFFC6C6BE),
  tintTickMajor = Color(0xFF8F8F8F),
  hudBg = Color(0xEBFFFFFF),
  menuBg = Color(0xF5FFFFFF),
  hintBg = Color(0xE6FFFFFF),
  loupeBg = Color(0xDB141414),
  pointBg = Color(0xB8000000),
  dialBg = Color(0xEBE9E9E3),
  scrimTools = Color(0x8C000000),
  scrimExport = Color(0xAD000000),
  scrimDialog = Color(0xB8000000),
)

/** Picks the palette for a resolved dark/light mode. Pure, unit-tested. */
fun ssPaletteFor(dark: Boolean): SsPalette = if (dark) DarkSsPalette else LightSsPalette

val LocalSsPalette = staticCompositionLocalOf { DarkSsPalette }

/** Composable read access to the active semantic tokens. */
object SsTheme {
  val current: SsPalette
    @Composable @ReadOnlyComposable get() = LocalSsPalette.current

  val accent: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.accent
  val accentSoft: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.accentSoft
  val accentDim: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.accentDim
  val accentContent: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.accentContent
  val bg: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.bg
  val bgCanvas: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.bgCanvas
  val bgBottom: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.bgBottom
  val surface: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.surface
  val surfaceIcon: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.surfaceIcon
  val surfacePrompt: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.surfacePrompt
  val surfaceCard: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.surfaceCard
  val surfaceInput: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.surfaceInput
  val surfaceChip: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.surfaceChip
  val surfaceRaised: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.surfaceRaised
  val surfaceClose: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.surfaceClose
  val surfacePromptInput: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.surfacePromptInput
  val panel: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.panel
  val panelRaised: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.panelRaised
  val rowSelected: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.rowSelected
  val divider: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.divider
  val borderFaint: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.borderFaint
  val border: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.border
  val borderSoft: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.borderSoft
  val borderPill: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.borderPill
  val borderStrong: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.borderStrong
  val borderChip: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.borderChip
  val borderClose: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.borderClose
  val borderActive: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.borderActive
  val borderHud: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.borderHud
  val textPrimary: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.textPrimary
  val textLabel: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.textLabel
  val textTabAlt: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.textTabAlt
  val textQuick: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.textQuick
  val textTab: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.textTab
  val textMuted: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.textMuted
  val textSub: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.textSub
  val textHint: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.textHint
  val textDisabledSoft: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.textDisabledSoft
  val textDisabled: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.textDisabled
  val text: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.text
  val textSecondary: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.textSecondary
  val inactiveTab: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.inactiveTab
  val iconInactive: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.iconInactive
  val success: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.success
  val successBg: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.successBg
  val info: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.info
  val selectPoint: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.selectPoint
  val danger: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.danger
  val loupeCross: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.loupeCross
  val loupeBorder: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.loupeBorder
  val tintTickMinor: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.tintTickMinor
  val tintTickMajor: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.tintTickMajor
  val hudBg: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.hudBg
  val menuBg: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.menuBg
  val hintBg: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.hintBg
  val loupeBg: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.loupeBg
  val pointBg: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.pointBg
  val dialBg: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.dialBg
  val scrimTools: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.scrimTools
  val scrimExport: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.scrimExport
  val scrimDialog: Color @Composable @ReadOnlyComposable get() = LocalSsPalette.current.scrimDialog
}
