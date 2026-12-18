package app.softseed.editor.engine.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickLooksTest {
    @Test
    fun eightQuickLooksInSpecOrder() {
        assertEquals(
            listOf("Portrait", "Smooth", "Pop", "Accentuate", "Faded Glow", "Morning", "Fine Art", "Silhouette"),
            QuickLooks.names,
        )
        assertEquals(8, QuickLooks.all().size)
        assertEquals(QuickLooks.names, QuickLooks.all().map { it.name })
        for (look in QuickLooks.all()) {
            assertTrue("${look.name} has layers", look.layers.isNotEmpty())
            for (layer in look.layers) {
                assertTrue("${look.name} layer has id", layer.id.isNotEmpty())
                assertTrue("${look.name} layer enabled", layer.enabled)
                assertTrue("${look.name} layer has params", layer.params.isNotEmpty())
            }
            assertNotNull(QuickLooks.byName(look.name))
        }
        assertNull(QuickLooks.byName("No Such Look"))
    }

    @Test
    fun quickLookParametersMatchMigrationSpec() {
        fun only(name: String): EditLayer = QuickLooks.byName(name)!!.layers.single()

        val portrait = only("Portrait")
        assertEquals("tuneImage", portrait.tool)
        assertEquals(8.0, portrait.params.num("brightness"), 0.0)
        assertEquals(6.0, portrait.params.num("contrast"), 0.0)
        assertEquals(5.0, portrait.params.num("saturation"), 0.0)
        assertEquals(18.0, portrait.params.num("ambiance"), 0.0)
        assertEquals(-12.0, portrait.params.num("highlights"), 0.0)
        assertEquals(14.0, portrait.params.num("shadows"), 0.0)
        assertEquals(8.0, portrait.params.num("warmth"), 0.0)

        val smooth = only("Smooth")
        assertEquals("glamourGlow", smooth.tool)
        assertEquals(28.0, smooth.params.num("glow"), 0.0)
        assertEquals(8.0, smooth.params.num("saturation"), 0.0)
        assertEquals(10.0, smooth.params.num("warmth"), 0.0)

        val pop = QuickLooks.byName("Pop")!!.layers
        assertEquals(2, pop.size)
        assertEquals("tuneImage", pop[0].tool)
        assertEquals(4.0, pop[0].params.num("brightness"), 0.0)
        assertEquals(18.0, pop[0].params.num("contrast"), 0.0)
        assertEquals(22.0, pop[0].params.num("saturation"), 0.0)
        assertEquals(28.0, pop[0].params.num("ambiance"), 0.0)
        assertEquals(-10.0, pop[0].params.num("highlights"), 0.0)
        assertEquals(10.0, pop[0].params.num("shadows"), 0.0)
        assertEquals(4.0, pop[0].params.num("warmth"), 0.0)
        assertEquals("details", pop[1].tool)
        assertEquals(24.0, pop[1].params.num("structure"), 0.0)
        assertEquals(18.0, pop[1].params.num("sharpening"), 0.0)

        val accentuate = only("Accentuate")
        assertEquals("hdrScape", accentuate.tool)
        assertEquals(0.0, accentuate.params.num("style"), 0.0)
        assertEquals(32.0, accentuate.params.num("strength"), 0.0)
        assertEquals(0.0, accentuate.params.num("brightness"), 0.0)
        assertEquals(18.0, accentuate.params.num("saturation"), 0.0)

        val faded = QuickLooks.byName("Faded Glow")!!.layers
        assertEquals(2, faded.size)
        assertEquals("vintage", faded[0].tool)
        assertEquals(2.0, faded[0].params.num("style"), 0.0)
        assertEquals(55.0, faded[0].params.num("strength"), 0.0)
        assertEquals(4.0, faded[0].params.num("brightness"), 0.0)
        assertEquals(-12.0, faded[0].params.num("saturation"), 0.0)
        assertEquals(20.0, faded[0].params.num("vignette"), 0.0)
        assertEquals(0.0, faded[0].params.num("blur"), 0.0)
        assertEquals("bloom", faded[1].tool)
        assertEquals(68.0, faded[1].params.num("threshold"), 0.0)
        assertEquals(35.0, faded[1].params.num("intensity"), 0.0)
        assertEquals(55.0, faded[1].params.num("radius"), 0.0)
        assertEquals(35.0, faded[1].params.num("warmth"), 0.0)

        val morning = QuickLooks.byName("Morning")!!.layers
        assertEquals(2, morning.size)
        assertEquals("whiteBalance", morning[0].tool)
        assertEquals(16.0, morning[0].params.num("temperature"), 0.0)
        assertEquals(4.0, morning[0].params.num("tint"), 0.0)
        assertEquals("glamourGlow", morning[1].tool)
        assertEquals(30.0, morning[1].params.num("glow"), 0.0)
        assertEquals(10.0, morning[1].params.num("saturation"), 0.0)
        assertEquals(20.0, morning[1].params.num("warmth"), 0.0)

        val fineArt = only("Fine Art")
        assertEquals("blackAndWhite", fineArt.tool)
        assertEquals("orange", fineArt.params.str("filter"))
        assertEquals(28.0, fineArt.params.num("contrast"), 0.0)
        assertEquals(4.0, fineArt.params.num("brightness"), 0.0)
        assertEquals(14.0, fineArt.params.num("grain"), 0.0)

        val silhouette = only("Silhouette")
        assertEquals("drama", silhouette.tool)
        assertEquals(2.0, silhouette.params.num("style"), 0.0)
        assertEquals(70.0, silhouette.params.num("strength"), 0.0)
        assertEquals(-15.0, silhouette.params.num("saturation"), 0.0)
    }

    @Test
    fun autoWandHonoursOnlySupportedTools() {
        assertEquals(
            mapOf(
                "brightness" to 6.0, "contrast" to 12.0, "ambiance" to 18.0,
                "shadows" to 14.0, "highlights" to -10.0,
            ),
            QuickLooks.autoWandParams("tuneImage"),
        )
        assertEquals(
            mapOf("temperature" to 4.0, "tint" to -2.0),
            QuickLooks.autoWandParams("whiteBalance"),
        )
        assertNull(QuickLooks.autoWandParams("details"))
        assertNull(QuickLooks.autoWandParams("curves"))
    }

    @Test
    fun everyQuickLookLayerUsesADeclaredToolAndParamValuesInRange() {
        val catalog = TestFixtures.catalog()
        for (look in QuickLooks.all()) {
            for (layer in look.layers) {
                val spec = catalog.requireTool(layer.tool) // throws if unknown
                val defaults = spec.createDefaultParams()
                for ((key, value) in layer.params) {
                    val n = value as? Number
                    if (n != null) {
                        val p = spec.param(key)
                        if (p != null) {
                            assertTrue(
                                "${look.name}/${layer.tool}.$key=${n.toDouble()} out of [${p.min},${p.max}]",
                                n.toDouble() in p.min..p.max,
                            )
                        }
                    }
                }
                // Every quick-look param should be part of the tool's default params
                for (key in layer.params.keys) {
                    assertTrue("${layer.tool} declares hidden param $key", defaults.containsKey(key))
                }
            }
        }
    }

    @Test
    fun cloneWithFreshIdsRebuildsIdentities() {
        val layers = QuickLooks.byName("Pop")!!.layers
        val cloned = QuickLooks.cloneWithFreshIds(layers)
        assertEquals(layers.size, cloned.size)
        assertEquals(layers.map { it.tool }, cloned.map { it.tool })
        for (i in layers.indices) {
            assertTrue(cloned[i].id.isNotEmpty())
            assertTrue(layers.none { it.id == cloned[i].id })
            assertEquals(layers[i].params, cloned[i].params)
        }
    }
}
