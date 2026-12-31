package app.colorcrop.editor.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Editor type scale — exact values from `MIGRATION_SPEC.md` §3.
 *
 * The editor draws its own labels with these styles instead of Material text
 * styles; [Typography] below only feeds Material components (dialogs, text
 * fields) so they inherit the same scale.
 */
object SsType {
  // Top bar
  /** `OPEN` label: 13 sp / 700, letter-spacing 0.8. */
  val TopBarOpen = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.W700, letterSpacing = 0.8.sp)

  /** Active tool title: 15 sp / 600. */
  val ToolTitle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.W600)

  /** Section heading: 16 sp / 700. */
  val SectionHeading = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.W700)

  // Body
  val Body = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.W400)
  val BodyStrong = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.W600)

  // Grids and strips
  /** Tool grid cell label: 11 sp, lineHeight 14. */
  val CellLabel = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.W400, lineHeight = 14.sp)

  /** Quick-tool strip label: 10 sp. */
  val QuickLabel = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.W400)

  /** Micro text: 9 sp / 800 (badge count). */
  val Badge = TextStyle(fontSize = 9.sp, fontWeight = FontWeight.W800)

  /** Micro label: 10 sp / 700 (selective point numbers). */
  val MicroLabel = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.W700)

  // Bottom tabs
  val TabLabel = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.W700, letterSpacing = 0.4.sp)
  val ToolsTrigger = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.W700)

  // Dial
  /** Dial label pill: 13 sp / 600. */
  val DialLabelPill = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.W600)

  /** Dial value: 14 sp / 700, tabular numerals so digits do not jitter while scrubbing. */
  val DialValue = TextStyle(
    fontSize = 14.sp,
    fontWeight = FontWeight.W700,
    fontFeatureSettings = "tnum",
  )

  // HUD
  val HudLabel = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.W600)
  val HudValue = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.W800)

  // Empty state and styles strip
  /** Empty-state hero label: 15 sp / 700. */
  val HeroLabel = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.W700)
  val SampleHeading = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.W400)
  val SampleLabel = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.W600)
  val LookName = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.W600)

  // Parameter menu
  val ParamMenuLabel = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.W600)
  val ParamMenuValue = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.W700)

  // Save-look dialog
  val DialogTitle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.W700)
  val DialogInput = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.W400)
  val DialogAction = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.W600)
  val DialogActionStrong = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.W700)
}

/** Material typography mapping; the editor itself uses [SsType]. */
val Typography = Typography(
  titleMedium = SsType.SectionHeading,
  bodyLarge = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = FontWeight.Normal,
    fontSize = 16.sp,
    lineHeight = 24.sp,
  ),
  bodyMedium = SsType.DialogInput,
  labelLarge = SsType.ToolsTrigger,
  labelMedium = SsType.TabLabel,
  labelSmall = SsType.CellLabel,
)
