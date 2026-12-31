package app.colorcrop.editor.engine.export

import app.colorcrop.editor.engine.export.ExportFormat.Format
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Export filename generation (pure Kotlin, JVM-testable, thread-safe).
 *
 * Format: `<base>_edited_<yyyyMMdd_HHmmss>.<ext>` with `_1`, `_2`, ... appended
 * for collisions inside the same second.
 */
object ExportNaming {

    private const val EDITED_SUFFIX = "_edited"
    private val TIMESTAMP_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

    /** Formats the timestamp portion for [nowMillis] in [zone]. */
    fun timestamp(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        TIMESTAMP_FORMAT.format(Instant.ofEpochMilli(nowMillis).atZone(zone))

    /**
     * Generates a unique export filename.
     *
     * @param displayName Original file name (e.g. "photo.jpg" or "IMG_1234").
     * @param format Target export format.
     * @param existing Set of filenames already used in this session (for collision avoidance).
     * @param nowMillis Injectable clock for deterministic tests.
     * @param zone Time zone for the timestamp.
     */
    fun generate(
        displayName: String,
        format: Format,
        existing: Set<String> = emptySet(),
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val base = stripExtension(displayName).ifBlank { "photo" }
        val timestamp = timestamp(nowMillis, zone)
        var candidate = "${base}${EDITED_SUFFIX}_${timestamp}.${format.extension}"
        var counter = 1
        while (candidate in existing) {
            candidate = "${base}${EDITED_SUFFIX}_${timestamp}_${counter}.${format.extension}"
            counter++
        }
        return candidate
    }

    private fun stripExtension(name: String): String {
        val trimmed = name.trim()
        val dot = trimmed.lastIndexOf('.')
        return when {
            dot > 0 -> trimmed.substring(0, dot)
            // An extension-only name like ".jpg" has no usable base.
            dot == 0 -> ""
            else -> trimmed
        }
    }
}
