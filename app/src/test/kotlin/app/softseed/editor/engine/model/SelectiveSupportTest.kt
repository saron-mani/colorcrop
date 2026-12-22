package app.softseed.editor.engine.model

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Selective point conversion + JSON support (Fix 2): typed [SelectivePoint]
 * lists must survive normalization, stack serialization and the shader-binder
 * map view without dropping fields.
 */
class SelectiveSupportTest {

  private val point = SelectivePoint(
    id = "p1",
    x = 0.25,
    y = 0.6,
    radius = 0.42,
    brightness = 15.0,
    contrast = -20.0,
    saturation = 35.0,
    structure = -5.0,
    sampleR = 0.1,
    sampleG = 0.2,
    sampleB = 0.3,
  )

  @Test
  fun toJsonMap_roundTripsEveryField() {
    val map = point.toJsonMap()
    assertEquals("p1", map["id"])
    assertEquals(point, selectivePointFromAny(map))
    assertEquals(point, selectivePointFromAny(point))
  }

  @Test
  fun selectivePointFromAny_defaultsMissingFields() {
    val parsed = selectivePointFromAny(mapOf("x" to 0.4, "y" to 0.7))
    assertNotNull(parsed)
    assertEquals(0.4, parsed!!.x, 0.0)
    assertEquals(0.7, parsed.y, 0.0)
    assertEquals(0.28, parsed.radius, 0.0)
    assertEquals(0.5, parsed.sampleR, 0.0)
    assertEquals(0.5, parsed.sampleG, 0.0)
    assertEquals(0.5, parsed.sampleB, 0.0)
    assertNull(selectivePointFromAny("not a point"))
  }

  @Test
  fun selectivePoints_readsTypedAndMapLists() {
    val typed: JsonMap = mapOf("points" to listOf(point))
    assertEquals(listOf(point), typed.selectivePoints())

    val mapForm: JsonMap = mapOf("points" to listOf(point.toJsonMap()))
    assertEquals(listOf(point), mapForm.selectivePoints())

    val empty: JsonMap = mapOf("points" to listOf("junk", 42))
    assertTrue(empty.selectivePoints().isEmpty())
    assertTrue(emptyMap<String, Any?>().selectivePoints().isEmpty())
  }

  @Test
  fun withSelectivePoints_replacesListWithoutMutatingSource() {
    val source: JsonMap = mapOf("showMask" to true, "points" to emptyList<SelectivePoint>())
    val updated = source.withSelectivePoints(listOf(point))
    assertEquals(true, updated["showMask"])
    assertEquals(listOf(point), updated.selectivePoints())
    assertTrue(source.selectivePoints().isEmpty())
  }

  @Test
  fun normalize_expandsTypedPointsIntoJsonMaps() {
    val normalized = JsonSupport.normalizeMap(
      mapOf(
        "points" to listOf(point),
        "activePoint" to 0,
        "showMask" to true,
      ),
    )
    val points = (normalized["points"] as? List<*>) ?: error("missing points")
    val first = points.single() as? Map<*, *> ?: error("point not normalized to map")
    assertEquals("p1", first["id"])
    assertEquals(0.25, (first["x"] as Number).toDouble(), 0.0)
    assertEquals(0.42, (first["radius"] as Number).toDouble(), 0.0)
    assertEquals(0.1, (first["sampleR"] as Number).toDouble(), 0.0)
    assertEquals(0.3, (first["sampleB"] as Number).toDouble(), 0.0)
    assertEquals(0.0, (normalized["activePoint"] as Number).toDouble(), 0.0)
    // Normalized list still parses back into the same typed point.
    assertEquals(point, normalized.selectivePoints().single())
  }

  @Test
  fun toOrgJson_serializesTypedPointsAsJsonObjects() {
    val json = JsonSupport.toOrgJson(
      mapOf(
        "points" to listOf(point),
        "showMask" to true,
        "activePoint" to 0,
      ),
    ) as JSONObject
    val points = json.getJSONArray("points") as JSONArray
    assertEquals(1, points.length())
    val p = points.getJSONObject(0)
    assertEquals("p1", p.getString("id"))
    assertEquals(0.25, p.getDouble("x"), 0.0)
    assertEquals(0.6, p.getDouble("y"), 0.0)
    assertEquals(0.42, p.getDouble("radius"), 0.0)
    assertEquals(15.0, p.getDouble("brightness"), 0.0)
    assertEquals(-20.0, p.getDouble("contrast"), 0.0)
    assertEquals(0.1, p.getDouble("sampleR"), 0.0)
    assertTrue(json.getBoolean("showMask"))
  }

  @Test
  fun mapList_acceptsTypedSelectivePointItems() {
    val map: JsonMap = mapOf("points" to listOf(point))
    val listed = map.mapList("points")
    assertEquals(1, listed.size)
    assertEquals("p1", listed[0]["id"])
    assertEquals(0.25, (listed[0]["x"] as Number).toDouble(), 0.0)
    assertEquals(0.42, (listed[0]["radius"] as Number).toDouble(), 0.0)
  }
}
