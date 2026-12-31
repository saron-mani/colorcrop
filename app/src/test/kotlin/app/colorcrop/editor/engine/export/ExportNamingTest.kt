package app.colorcrop.editor.engine.export

import app.colorcrop.editor.engine.export.ExportFormat.Format
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ExportNamingTest {

    private val zone = ZoneId.of("UTC")
    private val fixedMillis = ZonedDateTime.of(2026, 3, 7, 9, 5, 4, 0, zone)
        .toInstant().toEpochMilli()

    @Test
    fun timestampUsesZoneAndPattern() {
        assertEquals("20260307_090504", ExportNaming.timestamp(fixedMillis, zone))
        val plusTwo = ZoneId.of("Europe/Berlin")
        // 09:05 UTC is 10:05 CET on 7 March.
        assertEquals("20260307_100504", ExportNaming.timestamp(fixedMillis, plusTwo))
    }

    @Test
    fun generateStripsExtensionAndAppendsTimestamp() {
        assertEquals(
            "IMG_1234_edited_20260307_090504.jpg",
            ExportNaming.generate("IMG_1234.jpg", Format.JPEG, nowMillis = fixedMillis, zone = zone),
        )
        assertEquals(
            "holiday.2026_edited_20260307_090504.png",
            ExportNaming.generate("holiday.2026.png", Format.PNG, nowMillis = fixedMillis, zone = zone),
        )
        assertEquals(
            "clip_edited_20260307_090504.webp",
            ExportNaming.generate("clip", Format.WEBP, nowMillis = fixedMillis, zone = zone),
        )
        assertEquals(
            "photo_edited_20260307_090504.jpg",
            ExportNaming.generate("   ", Format.JPEG, nowMillis = fixedMillis, zone = zone),
        )
    }

    @Test
    fun generateAvoidsCollisions() {
        val existing = mutableSetOf<String>()
        val names = (0..3).map {
            val name = ExportNaming.generate(
                displayName = "beach.jpeg",
                format = Format.JPEG,
                existing = existing,
                nowMillis = fixedMillis,
                zone = zone,
            )
            existing.add(name)
            name
        }
        assertEquals(
            listOf(
                "beach_edited_20260307_090504.jpg",
                "beach_edited_20260307_090504_1.jpg",
                "beach_edited_20260307_090504_2.jpg",
                "beach_edited_20260307_090504_3.jpg",
            ),
            names,
        )
    }

    @Test
    fun extensionlessDotNameUsesFallbackBase() {
        // A leading dot is treated as blank base, not as an extension separator.
        assertEquals(
            "photo_edited_20260307_090504.webp",
            ExportNaming.generate(".jpg", Format.WEBP, nowMillis = fixedMillis, zone = zone),
        )
        assertEquals(
            "photo_edited_20260307_090504.jpg",
            ExportNaming.generate("", Format.JPEG, nowMillis = fixedMillis, zone = zone),
        )
    }
}
