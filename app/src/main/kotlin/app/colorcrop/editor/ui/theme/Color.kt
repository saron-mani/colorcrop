package app.colorcrop.editor.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Semantic colour tokens. Matte darkroom dark palette (#0C0D0F canvas,
 * #15171A elevated panels, #1F2227 cards/chips, #F5B800 amber-gold accent);
 * matched light palette (#F4F4F0 background, #FFFFFF panels, dark ink,
 * #FCBD00 accent pills).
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
  accentDim = Color(0xFF282210),
  accentContent = Color(0xFF0C0D0F),
  bg = Color(0xFF0C0D0F),
  bgCanvas = Color(0xFF0C0D0F),
  bgBottom = Color(0xFF15171A),
  surface = Color(0xFF15171A),
  surfaceIcon = Color(0xFF1F2227),
  surfacePrompt = Color(0xFF15171A),
  surfaceCard = Color(0xFF1F2227),
  surfaceInput = Color(0xFF1F2227),
  surfaceChip = Color(0xFF1F2227),
  surfaceRaised = Color(0xFF262A31),
  surfaceClose = Color(0xFF2A181A),
  surfacePromptInput = Color(0xFF101216),
  panel = Color(0xFF15171A),
  panelRaised = Color(0xFF1F2227),
  rowSelected = Color(0xFF262A31),
  divider = Color(0xFF2A2E35),
  borderFaint = Color(0xFF1D2026),
  border = Color(0xFF2A2E35),
  borderSoft = Color(0xFF2A2E35),
  borderPill = Color(0xFF2A2E35),
  borderStrong = Color(0xFF343942),
  borderChip = Color(0xFF2A2E35),
  borderClose = Color(0xFF4B3538),
  borderActive = Color(0xFFF5B800),
  borderHud = Color(0xFF2A2E35),
  textPrimary = Color(0xFFF5F6F8),
  textLabel = Color(0xFFE6E8EC),
  textTabAlt = Color(0xFFC6CAD2),
  textQuick = Color(0xFFC8CCD4),
  textTab = Color(0xFFB6BBC4),
  textMuted = Color(0xFF98A0AB),
  textSub = Color(0xFF88909C),
  textHint = Color(0xFF727A86),
  textDisabledSoft = Color(0xFF5D6470),
  textDisabled = Color(0xFF434852),
  text = Color(0xFFE2E5EA),
  textSecondary = Color(0xFF98A0AB),
  inactiveTab = Color(0x9998A0AB),
  iconInactive = Color(0xDEE6E8EC),
  success = Color(0xFF22C55E),
  successBg = Color(0xFF14271D),
  info = Color(0xFF38BDF8),
  selectPoint = Color(0xFF3B82F6),
  danger = Color(0xFFF87171),
  loupeCross = Color(0xFFEF4444),
  loupeBorder = Color(0xFFF5B800),
  tintTickMinor = Color(0xFF383D47),
  tintTickMajor = Color(0xFF6E7682),
  hudBg = Color(0xE615171A),
  menuBg = Color(0xF515171A),
  hintBg = Color(0xE615171A),
  loupeBg = Color(0xE615171A),
  pointBg = Color(0xB80C0D0F),
  dialBg = Color(0xEB0C0D0F),
  scrimTools = Color(0x99000000),
  scrimExport = Color(0xB3000000),
  scrimDialog = Color(0xBF000000),
)

val LightSsPalette = SsPalette(
  accent = Color(0xFFFCBD00),
  accentSoft = Color(0xD9FCBD00),
  accentDim = Color(0xFFFCEFC2),
  accentContent = Color(0xFF15171A),
  bg = Color(0xFFF4F4F0),
  bgCanvas = Color(0xFFECECE6),
  bgBottom = Color(0xFFFFFFFF),
  surface = Color(0xFFFFFFFF),
  surfaceIcon = Color(0xFFECECE6),
  surfacePrompt = Color(0xFFFFFFFF),
  surfaceCard = Color(0xFFECECE6),
  surfaceInput = Color(0xFFECECE6),
  surfaceChip = Color(0xFFECECE6),
  surfaceRaised = Color(0xFFE3E4DE),
  surfaceClose = Color(0xFFFCE8E8),
  surfacePromptInput = Color(0xFFF4F4F0),
  panel = Color(0xFFFFFFFF),
  panelRaised = Color(0xFFECECE6),
  rowSelected = Color(0xFFE3E4DE),
  divider = Color(0xFFD5D7DC),
  borderFaint = Color(0xFFE5E6EA),
  border = Color(0xFFD5D7DC),
  borderSoft = Color(0xFFD5D7DC),
  borderPill = Color(0xFFD5D7DC),
  borderStrong = Color(0xFFC5C8CF),
  borderChip = Color(0xFFD5D7DC),
  borderClose = Color(0xFFE3B5B5),
  borderActive = Color(0xFFD19A00),
  borderHud = Color(0xFFD5D7DC),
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
