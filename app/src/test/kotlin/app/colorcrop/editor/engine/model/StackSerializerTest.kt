package app.colorcrop.editor.engine.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class StackSerializerTest {
    @Test
    fun roundTripKeepsToolsParamsMasksAndEnabledFlag() {
        val layers = listOf(
            EditLayer(
                id = "fixed-a",
                tool = "tuneImage",
                params = mapOf("brightness" to 12.0, "warmth" to -4.0),
                enabled = true,
            ),
            EditLayer(
                id = "fixed-b",
                tool = "healing",
                params = mapOf(
                    "size" to 22.0,
                    "strokes" to emptyList<Any>(),
                    "patchDataUrl" to "data:image/png;base64,AAAA",
                ),
                mask = LayerMask(
                    type = "brush",
                    strokes = listOf(
                        BrushStroke(
                            points = listOf(Point2D(0.1, 0.2), Point2D(0.3, 0.4)),
                            size = 0.1,
                            flow = 0.65,
                            hardness = 0.35,
                            eraser = false,
                        ),
                    ),
                    inverted = true,
                    showOverlay = true,
                ),
                enabled = false,
            ),
        )

        val json = StackSerializer.serialize(layers)
        val root = JSONObject(json)
        assertEquals("colorcrop", root.getString("app"))
        assertEquals(1, root.getInt("version"))
        assertEquals(2, root.getJSONArray("layers").length())

        val secondParams = root.getJSONArray("layers").getJSONObject(1).getJSONObject("params")
        assertFalse(secondParams.has("patchDataUrl"))
        assertEquals(22.0, secondParams.getDouble("size"), 0.0)

        val restored = StackSerializer.deserialize(json)
        assertNotNull(restored)
        assertEquals(2, restored!!.size)
        assertEquals("tuneImage", restored[0].tool)
        assertEquals(12.0, restored[0].params.num("brightness"), 0.0)
        assertEquals(-4.0, restored[0].params.num("warmth"), 0.0)
        assertTrue(restored[0].enabled)
        assertNull(restored[0].mask)

        assertEquals("healing", restored[1].tool)
        assertFalse(restored[1].enabled)
        assertNull(restored[1].params["patchDataUrl"])
        val mask = restored[1].mask
        assertNotNull(mask)
        assertEquals("brush", mask!!.type)
        assertTrue(mask.inverted)
        assertTrue(mask.showOverlay)
        assertEquals(1, mask.strokes.size)
        assertEquals(Point2D(0.1, 0.2), mask.strokes[0].points[0])
        assertEquals(Point2D(0.3, 0.4), mask.strokes[0].points[1])
        assertEquals(0.1, mask.strokes[0].size, 0.0)
        assertEquals(0.65, mask.strokes[0].flow, 0.0)
        assertEquals(0.35, mask.strokes[0].hardness, 0.0)
        assertFalse(mask.strokes[0].eraser)

        // Ids are regenerated on deserialize; originals are untouched
        assertNotEquals("fixed-a", restored[0].id)
        assertNotEquals("fixed-b", restored[1].id)
        assertEquals("fixed-a", layers[0].id)
        // Valid UUID-style ids
        UUID.fromString(restored[0].id)
        UUID.fromString(restored[1].id)
    }

    @Test
    fun serializeStripsAllFivePhotoSpecificFields() {
        val params = linkedMapOf<String, Any?>(
            "brightness" to 5.0,
            "secondImageDataUrl" to "data:second",
            "faceMaskDataUrl" to "data:face",
            "facePose" to mapOf("yaw" to 0.0),
            "patchDataUrl" to "data:patch",
            "smartFillDataUrl" to "data:fill",
        )
        val json = StackSerializer.serialize(
            listOf(EditLayer(id = "x", tool = "tuneImage", params = params, enabled = true)),
        )
        val serializedParams = JSONObject(json)
            .getJSONArray("layers").getJSONObject(0).getJSONObject("params")
        for (dropped in CanonicalSpecs.DROPPED_STACK_FIELDS) {
            assertFalse("serialized must drop $dropped", serializedParams.has(dropped))
        }
        assertEquals(5.0, serializedParams.getDouble("brightness"), 0.0)
        // Source layer params not mutated by serialization
        assertEquals("data:second", params["secondImageDataUrl"])
    }

    @Test
    fun deserializeDefaultsMissingEnabledToTrue() {
        val raw = """{"app":"colorcrop","version":1,"layers":[{"id":"z","tool":"details","params":{"structure":10}}]}"""
        val restored = StackSerializer.deserialize(raw)
        assertNotNull(restored)
        assertEquals(1, restored!!.size)
        assertTrue(restored[0].enabled)
        assertEquals(10.0, restored[0].params.num("structure"), 0.0)
        assertNull(restored[0].mask)

        val explicitDisabled = """{"app":"colorcrop","version":1,"layers":[{"tool":"details","params":{},"enabled":false}]}"""
        assertFalse(StackSerializer.deserialize(explicitDisabled)!![0].enabled)
    }

    @Test
    fun deserializeAcceptsLegacyAppIdAndReserializesAsColorCrop() {
        val legacy = """
            {"app":"${StackSerializer.LEGACY_APP}","version":1,"layers":[{"id":"old","tool":"details","params":{"structure":12},"enabled":true}]}
        """.trimIndent()
        val restored = StackSerializer.deserialize(legacy)
        assertNotNull(restored)
        assertEquals(1, restored!!.size)
        assertEquals("details", restored[0].tool)
        assertEquals(12.0, restored[0].params.num("structure"), 0.0)
        val reencoded = StackSerializer.serialize(restored)
        assertEquals(StackSerializer.APP, JSONObject(reencoded).getString("app"))
    }

    @Test
    fun deserializeRejectsInvalidPayloads() {
        assertNull(StackSerializer.deserialize("not json"))
        assertNull(StackSerializer.deserialize("[]"))
        assertNull(StackSerializer.deserialize("""{"app":"other","version":1,"layers":[]}"""))
        assertNull(StackSerializer.deserialize("""{"app":"colorcrop","version":2,"layers":[]}"""))
        assertNull(StackSerializer.deserialize("""{"app":"colorcrop","version":1}"""))
        assertNull(StackSerializer.deserialize("""{"app":"colorcrop","version":1,"layers":{}}"""))
        // Empty layers array is valid (an identity stack can be copied)
        assertEquals(emptyList<EditLayer>(), StackSerializer.deserialize("""{"app":"colorcrop","version":1,"layers":[]}"""))
    }

    @Test
    fun emptyStackRoundTrips() {
        val json = StackSerializer.serialize(emptyList())
        assertEquals("colorcrop", JSONObject(json).getString("app"))
        assertEquals(0, JSONObject(json).getJSONArray("layers").length())
        assertEquals(emptyList<EditLayer>(), StackSerializer.deserialize(json))
    }

    @Test
    fun serializedJsonUsesStableNumericFormatting() {
        val json = StackSerializer.serialize(
            listOf(
                EditLayer(
                    id = "num",
                    tool = "tuneImage",
                    params = linkedMapOf("brightness" to 12.0, "warmth" to -0.5, "count" to 3L),
                ),
            ),
        )
        // Whole doubles serialize as integers (matching JS JSON.stringify)
        assertTrue(json.contains("\"brightness\":12"))
        assertTrue(json.contains("\"warmth\":-0.5"))
        assertTrue(json.contains("\"count\":3"))
    }
}
