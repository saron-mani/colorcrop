package app.colorcrop.editor.ui.theme

import app.colorcrop.editor.ui.theme.SsTheme

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Adjust
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Camera
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.FilterNone
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.Landscape
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material.icons.outlined.Waves
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp

/**
 * Tool → icon mapping for all 33 tools (`MIGRATION_SPEC.md` §4 icon map).
 *
 * The reference app uses Lucide outline glyphs at 1.75 px stroke; the Compose
 * equivalent is the Material *outlined* family, which is pre-drawn and has no
 * adjustable stroke width. Where Lucide has no Material twin the closest
 * Material glyph is used (documented per line).
 */
object ToolIcons {
  private val byTool: Map<String, ImageVector> = mapOf(
    // REFINE
    "tuneImage" to Icons.Outlined.Tune,
    "details" to Icons.Outlined.CenterFocusStrong,
    "dehaze" to Icons.Outlined.Waves,
    "tonalContrast" to Icons.Outlined.Contrast,
    "curves" to Icons.Outlined.Speed, // Lucide Gauge
    "whiteBalance" to Icons.Outlined.Thermostat,
    "color" to Icons.Outlined.Palette,
    "colorGrade" to Icons.Outlined.Colorize, // Lucide Pipette
    // FIX
    "lensBlur" to Icons.Outlined.Camera, // Lucide Aperture
    "vignette" to Icons.Outlined.Adjust, // Lucide CircleDot
    "selective" to Icons.Outlined.AutoFixHigh, // Lucide Wand2
    "brush" to Icons.Outlined.Brush,
    "healing" to Icons.Outlined.Healing, // Lucide Eraser
    "portrait" to Icons.Outlined.Face, // Lucide ScanFace
    "crop" to Icons.Outlined.Crop,
    "perspective" to Icons.Outlined.ViewInAr, // Lucide Move3d / ThreeDRotation
    "expand" to Icons.Outlined.OpenInFull,
    "headPose" to Icons.Outlined.Face, // Lucide ScanFace (shared with Portrait)
    // STYLE
    "grainyFilm" to Icons.Outlined.Movie, // Lucide Film
    "bloom" to Icons.Outlined.WbSunny, // Lucide Sun
    "halation" to Icons.Outlined.WbSunny, // Lucide SunMedium
    "chromaticAberration" to Icons.Outlined.Bolt, // Lucide Zap
    "glamourGlow" to Icons.Outlined.AutoAwesome, // Lucide Sparkles
    "vintage" to Icons.Outlined.WaterDrop, // Lucide Droplets
    "blackAndWhite" to Icons.Outlined.Contrast,
    "hdrScape" to Icons.Outlined.Landscape,
    "doubleExposure" to Icons.Outlined.FilterNone, // Lucide Blend (two overlapping frames)
    "frames" to Icons.Outlined.CropFree, // Lucide Frame
    "text" to Icons.Outlined.TextFields, // Lucide Type
    "retrolux" to Icons.Outlined.Movie, // Lucide Film
    "drama" to Icons.Outlined.Bolt, // Lucide Zap
    "noir" to Icons.Outlined.Contrast, // Lucide MoonStar
    "grunge" to Icons.Outlined.AutoAwesome, // Lucide Hammer
    "lut" to Icons.Outlined.GridView,
    "overlay" to Icons.Outlined.AddPhotoAlternate,
  )

  /** Fallback keeps unknown/new tool ids renderable instead of crashing. */
  val fallback: ImageVector = Icons.Outlined.Tune

  fun forTool(toolId: String): ImageVector = byTool[toolId] ?: fallback

  /** All 33 mapped ids (test surface). */
  val mappedToolIds: Set<String> get() = byTool.keys
}

/** Renders the mapped tool icon at the editor's default tool size. */
@Composable
fun ToolIcon(
  toolId: String,
  modifier: Modifier = Modifier,
  size: Dp = SsDimens.ToolIconSize,
  tint: Color = SsTheme.textPrimary,
  contentDescription: String? = null,
) {
  Icon(
    imageVector = ToolIcons.forTool(toolId),
    contentDescription = contentDescription,
    modifier = modifier.size(size),
    tint = tint,
  )
}
