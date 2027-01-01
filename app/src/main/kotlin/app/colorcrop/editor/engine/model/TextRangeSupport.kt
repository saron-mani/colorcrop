package app.colorcrop.editor.engine.model

import java.util.Locale
import kotlin.math.roundToLong

/**
 * Pure-Kotlin typography display labels and optional video Visible Range
 * gating for the upgraded Text tool.
 */
object TextRangeSupport {
    /** Display names for the 5 canonical font IDs stored in `params["font"]`. */
    val FONT_LABELS: Map<String, String> = linkedMapOf(
        "Inter" to "Sans",
        "Playfair Display" to "Serif",
        "Bebas Neue" to "Bold Condensed",
        "Space Mono" to "Mono",
        "Caveat" to "Script",
    )

    /** Display names for `params["style"]` (0..4). */
    val STYLE_LABELS: List<String> = listOf("Clean", "Shadow", "Pill", "Outline", "Card")

    /** Returns the friendly label for a canonical font id. */
    fun fontLabel(fontId: String): String = FONT_LABELS[fontId] ?: fontId

    /** Returns the friendly label for a style index (0..4). */
    fun styleLabel(style: Int): String = STYLE_LABELS.getOrElse(style.coerceIn(0, STYLE_LABELS.lastIndex)) { "Clean" }

    /**
     * Whether a text layer should be rendered at [timeMs] for a video of length
     * [durationMs]. Missing or negative `startMs`/`endMs` default to full clip.
     */
    fun isVisibleAt(params: JsonMap, timeMs: Long, durationMs: Long): Boolean {
        val rawStart = params.num("startMs", -1.0).roundToLong()
        val rawEnd = params.num("endMs", -1.0).roundToLong()
        if (rawStart < 0L && rawEnd < 0L) return true
        val maxMs = durationMs.coerceAtLeast(0L)
        val start = if (rawStart >= 0L) rawStart.coerceIn(0L, maxMs) else 0L
        val end = if (rawEnd >= 0L) rawEnd.coerceIn(start, maxMs) else maxMs
        return timeMs in start..end
    }

    /** True when the text layer has a custom sub-clip In/Out range configured. */
    fun hasCustomRange(params: JsonMap, durationMs: Long): Boolean {
        val rawStart = params.num("startMs", -1.0).roundToLong()
        val rawEnd = params.num("endMs", -1.0).roundToLong()
        if (rawStart < 0L && rawEnd < 0L) return false
        val maxMs = durationMs.coerceAtLeast(0L)
        val start = if (rawStart >= 0L) rawStart.coerceIn(0L, maxMs) else 0L
        val end = if (rawEnd >= 0L) rawEnd.coerceIn(start, maxMs) else maxMs
        return start > 0L || end < maxMs
    }

    /** Normalizes `[startMs, endMs]` against [durationMs], returning `(-1, -1)` for full clip. */
    fun normalizeRange(startMs: Long, endMs: Long, durationMs: Long): Pair<Long, Long> {
        val maxMs = durationMs.coerceAtLeast(0L)
        val s = startMs.coerceIn(0L, maxMs)
        val e = endMs.coerceIn(s, maxMs)
        return if (s <= 0L && e >= maxMs) -1L to -1L else s to e
    }

    /** Formats `[startMs, endMs]` or `"Full clip"` for the Text dock. */
    fun formatRangeLabel(params: JsonMap, durationMs: Long): String {
        if (!hasCustomRange(params, durationMs)) return "Full clip"
        val maxMs = durationMs.coerceAtLeast(0L)
        val rawStart = params.num("startMs", -1.0).roundToLong()
        val rawEnd = params.num("endMs", -1.0).roundToLong()
        val start = if (rawStart >= 0L) rawStart.coerceIn(0L, maxMs) else 0L
        val end = if (rawEnd >= 0L) rawEnd.coerceIn(start, maxMs) else maxMs
        return "${formatTime(start)} – ${formatTime(end)}"
    }

    private fun formatTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val totalSec = safe / 1000L
        val minutes = totalSec / 60L
        val seconds = totalSec % 60L
        val tenths = (safe % 1000L) / 100L
        return "%02d:%02d.%d".format(Locale.US, minutes, seconds, tenths)
    }
}
