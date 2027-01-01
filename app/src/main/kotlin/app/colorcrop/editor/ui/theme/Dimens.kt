package app.colorcrop.editor.ui.theme

import androidx.compose.ui.unit.dp

/**
 * Geometry constants from `MIGRATION_SPEC.md` §3. Values are layout dp; text
 * sizes live in [SsType]. Keeping them here (instead of inline in composables)
 * makes the 1:1 parity with the reference layout auditable.
 */
object SsDimens {
  // Top bar
  val TopBarHeight = 56.dp
  val TopBarPadding = 14.dp
  val TopIconHit = 48.dp
  val TopIconSize = 19.dp
  val LayersWidth = 36.dp
  val LayersIconSize = 18.dp
  val BadgeSize = 15.dp
  val BadgeRadius = 8.dp
  val BadgeOffsetTop = 2.dp
  val BadgeOffsetRight = 1.dp
  val OpenIconSize = 17.dp
  val OpenPaddingH = 10.dp
  val OpenPaddingV = 6.dp
  val TopRightGap = 8.dp
  val TopBarGap = 6.dp

  // Radius scale
  val RadiusSmall = 6.dp
  val Radius8 = 8.dp
  val Radius10 = 10.dp
  val Radius12 = 12.dp
  val Radius14 = 16.dp
  val RadiusSheet = 24.dp
  val RadiusPill = 999.dp

  // Spacing scale
  val Space2 = 2.dp
  val Space4 = 4.dp
  val Space6 = 6.dp
  val Space8 = 8.dp
  val Space10 = 10.dp
  val Space12 = 12.dp
  val Space14 = 14.dp
  val Space16 = 16.dp
  val Space18 = 18.dp
  val Space20 = 20.dp
  val Space22 = 22.dp
  val Space24 = 24.dp

  // Stage
  val StageInset = 16.dp
  val StageMinDimension = 120.dp
  val SplitDividerWidth = 2.dp
  val SplitHandleSize = 34.dp
  val SplitHitWidth = 28.dp
  val SplitHandleIcon = 16.dp

  // Empty state
  val HeroPaddingH = 22.dp
  val HeroPaddingV = 12.dp
  val HeroIconSize = 28.dp
  val HeroGap = 8.dp
  val SampleCardWidth = 140.dp
  val SampleThumbHeight = 86.dp
  val SampleGridGap = 10.dp
  val SampleLabelPadding = 8.dp
  val SampleThumbLongEdge = 280

  // Idle bottom
  val BottomTabsHeight = 52.dp
  val StylesStripPaddingH = 12.dp
  val StylesStripPaddingTop = 10.dp
  val StylesStripPaddingBottom = 6.dp
  val StylesStripGap = 8.dp
  val LookCardMinWidth = 82.dp
  val LookCardPaddingH = 12.dp
  val LookCardPaddingV = 8.dp
  val LookCardGap = 4.dp
  val LookIconSize = 16.dp
  val QuickStripPaddingH = 10.dp
  val QuickStripPaddingV = 8.dp
  val QuickStripGap = 10.dp
  val QuickItemWidth = 64.dp
  val QuickIconCircle = 38.dp
  val QuickIconSize = 18.dp
  val QuickItemGap = 4.dp
  val ToolsTriggerPaddingH = 18.dp
  val ToolsTriggerPaddingV = 7.dp
  val ToolsTriggerGap = 5.dp
  val TabPaddingH = 16.dp
  val TabPaddingV = 8.dp
  val TabGap = 6.dp

  // Active tool
  val ActionBarHeight = 54.dp
  val ActionBarPadding = 16.dp
  val ActionCircle = 40.dp
  val ActionIconSize = 22.dp
  val CenterPill = 34.dp
  val CenterPillRadius = 17.dp
  val CenterPillIconSize = 15.dp
  val CenterActionsGap = 10.dp
  val BlueDot = 8.dp
  val ToolHeaderGap = 8.dp

  // Dial (P4.3)
  val DialPaddingH = 18.dp
  val DialPaddingV = 6.dp
  val DialHeaderGap = 8.dp
  val DialRulerHeight = 38.dp
  const val DialTickCount = 41
  const val DialTickMajorEvery = 5
  val DialTickWidth = 1.5.dp
  val DialTickMinorHeight = 8.dp
  val DialTickMajorHeight = 15.dp
  val DialThumbSize = 11.dp
  val DialThumbRing = 1.5.dp
  val DialActiveBarHeight = 3.dp
  val DialActiveBarTop = 17.dp
  val DialDefaultMarkerWidth = 8.dp
  val DialDefaultMarkerHeight = 5.dp
  val DialDefaultMarkerTop = 1.dp
  val DialLabelPaddingH = 10.dp
  val DialLabelPaddingV = 4.dp
  const val DialLabelMaxWidthFraction = 0.72f
  val DialLabelArrow = 13.dp
  val DialTrackMinWidth = 180.dp

  // Sheets (P4.5)
  const val SheetMaxHeightFraction = 0.78f
  val SheetPaddingTop = 12.dp
  val SheetPaddingBottom = 18.dp
  val SheetFilterPaddingH = 14.dp
  val SheetFilterPaddingBottom = 10.dp
  val ToolGridPaddingH = 10.dp
  val ToolGridPaddingBottom = 12.dp
  val ToolGridCellPaddingV = 10.dp
  val ToolGridCellPaddingH = 4.dp
  const val ToolGridColumns = 4
  val ToolIconCircle = 44.dp
  val ToolIconSize = 22.dp
  val ToolIconMarginBottom = 6.dp
  val ToolTabPillPaddingH = 14.dp
  val ToolTabPillPaddingV = 6.dp
  val ToolSearchSize = 34.dp
  val ToolSearchIcon = 18.dp
  val ExportIconCircle = 38.dp
  val SheetClosePaddingH = 28.dp
  val SheetClosePaddingV = 9.dp

  // HUD
  val HudTop = 16.dp
  val HudPaddingH = 16.dp
  val HudPaddingV = 7.dp
  val HudGap = 10.dp
  val HudProgressSize = 16.dp
  val HudProgressStroke = 2.dp

  // Icons
  /** Lucide outline stroke weight from the reference app (Material icons are pre-drawn). */
  const val IconStrokeWidth = 1.75f
}
