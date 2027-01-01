package app.colorcrop.editor.engine.raster

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.model.str
import kotlin.math.max
import kotlin.math.min

/** Normalized Text tool params (mirrors `web/src/engine/textRenderer.ts`). */
data class TextParams(
    val text: String = "colorCrop",
    val font: String = "Inter",
    /** 0=Clean, 1=DropShadow, 2=SolidBadge, 3=Outline, 4=SubtleCard. */
    val style: Int = 0,
    val colorHex: String = "#ffffff",
    val x: Double = 0.5,
    val y: Double = 0.5,
    val scale: Double = 100.0,
    val rotationDeg: Double = 0.0,
) {
    companion object {
        fun fromJson(params: JsonMap): TextParams = TextParams(
            text = params.str("text", "colorCrop"),
            font = params.str("font", "Inter"),
            style = params.num("style", 0.0).toInt(),
            colorHex = params.str("color", "#ffffff"),
            x = params.num("x", 0.5),
            y = params.num("y", 0.5),
            scale = params.num("scale", 100.0),
            rotationDeg = params.num("rotation", 0.0),
        )
    }
}

/**
 * Renders the Text tool overlay into an offscreen ARGB bitmap of the exact
 * pass dimensions, using Android `Canvas` and the bundled/system typefaces.
 *
 * Matches `web/src/engine/textRenderer.ts`:
 * `baseSize = max(16, min(w,h) * 0.095 * scale/100)`, centred multiline text
 * with `lineHeight = baseSize * 1.18`, badge/card rounded rects for styles
 * 2 and 4, drop shadow for style 1, and stroke-only text for style 3.
 *
 * Android does not ship the web webfonts (Inter, Playfair Display, Space
 * Mono, Caveat, Bebas Neue), so the renderer maps each family to its closest
 * platform family: sans-serif, serif, monospace, cursive and
 * sans-serif-condensed. The overlay bitmap is uploaded through `tool:text`
 * (overlayAlpha maths), so platform font metrics may differ by a few pixels
 * from the web render; documented limitation.
 */
object TextOverlayRaster {
    private const val FONT_INTER = "Inter"
    private const val FONT_PLAYFAIR = "Playfair Display"
    private const val FONT_MONO = "Space Mono"
    private const val FONT_CAVEAT = "Caveat"
    private const val FONT_BEBAS = "Bebas Neue"

    fun render(
        width: Int,
        height: Int,
        params: TextParams,
        layoutWidth: Int = width,
        layoutHeight: Int = height,
        originX: Int = 0,
        originY: Int = 0,
    ): Bitmap {
        val w = max(1, width)
        val h = max(1, height)
        val layoutW = max(1, layoutWidth)
        val layoutH = max(1, layoutHeight)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val content = params.text.trim()
        if (content.isEmpty()) return bitmap

        val canvas = Canvas(bitmap)
        // Text pixels use the 1:1 pixel scale of the layout frame; on a tile
        // crop the bitmap is only translated by -origin so the text keeps its
        // full-frame position and size across tiles.
        val baseSize = max(16f, min(layoutW, layoutH) * 0.095f * (params.scale.toFloat() / 100f))
        val face = typefaceFor(params.font)
        val textColor = parseColor(params.colorHex, Color.WHITE)

        val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            this.typeface = face
            textSize = baseSize
            textAlign = Paint.Align.CENTER
            color = textColor
        }
        val lines = content.split('\n')
        val lineHeight = baseSize * 1.18f
        val totalH = lines.size * lineHeight
        val maxW = lines.maxOf { fill.measureText(it) }

        canvas.save()
        canvas.translate((params.x * layoutW - originX).toFloat(), (params.y * layoutH - originY).toFloat())
        canvas.rotate(params.rotationDeg.toFloat())

        if (params.style == 2 || params.style == 4) {
            val padX = baseSize * (if (params.style == 2) 0.52f else 0.45f)
            val padY = baseSize * 0.28f
            val radius = baseSize * (if (params.style == 2) 0.28f else 0.22f)
            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (params.style == 2) {
                    Color.argb(210, 12, 13, 15) // matte dark pill rgba(12,13,15,0.82)
                } else {
                    Color.argb(46, 255, 255, 255) // frosted subtle card rgba(255,255,255,0.18)
                }
            }
            val left = -maxW / 2f - padX
            val top = -totalH / 2f - padY
            val right = left + maxW + padX * 2f
            val bottom = top + totalH + padY * 2f
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, badgePaint)
            if (params.style == 4) {
                val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = max(1f, baseSize * 0.03f)
                    color = Color.argb(82, 255, 255, 255)
                }
                canvas.drawRoundRect(left, top, right, bottom, radius, radius, borderPaint)
            }
        }

        if (params.style == 1) {
            fill.setShadowLayer(baseSize * 0.20f, 0f, baseSize * 0.07f, Color.argb(200, 0, 0, 0))
        }

        val fm = fill.fontMetrics
        val baselineOffset = -(fm.ascent + fm.descent) / 2f
        val strokePaint = if (params.style == 3) {
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                this.typeface = face
                textSize = baseSize
                textAlign = Paint.Align.CENTER
                color = textColor
                this.style = Paint.Style.STROKE
                strokeWidth = max(2f, baseSize * 0.06f)
            }
        } else {
            null
        }

        lines.forEachIndexed { idx, line ->
            val ly = (idx - (lines.size - 1) / 2f) * lineHeight
            val drawPaint = strokePaint ?: fill
            canvas.drawText(line, 0f, ly + baselineOffset, drawPaint)
        }
        canvas.restore()
        return bitmap
    }

    fun renderJson(
        width: Int,
        height: Int,
        params: JsonMap,
        layoutWidth: Int = width,
        layoutHeight: Int = height,
        originX: Int = 0,
        originY: Int = 0,
    ): Bitmap = render(
        width,
        height,
        TextParams.fromJson(params),
        layoutWidth = layoutWidth,
        layoutHeight = layoutHeight,
        originX = originX,
        originY = originY,
    )

    /** Maps the five canonical web fonts to the closest Android family. */
    fun typefaceFor(font: String): Typeface {
        val family = when (font) {
            FONT_PLAYFAIR -> "serif"
            FONT_MONO -> "monospace"
            FONT_CAVEAT -> "cursive"
            FONT_BEBAS -> "sans-serif-condensed"
            FONT_INTER -> "sans-serif"
            else -> "sans-serif"
        }
        val weight = if (font == FONT_PLAYFAIR || font == FONT_CAVEAT) Typeface.NORMAL else Typeface.BOLD
        return Typeface.create(family, weight)
    }

    private fun parseColor(hex: String, fallback: Int): Int = try {
        Color.parseColor(if (hex.startsWith("#")) hex else "#$hex")
    } catch (_: IllegalArgumentException) {
        fallback
    }
}
