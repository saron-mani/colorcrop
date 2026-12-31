package app.colorcrop.editor.engine.gpu

import app.colorcrop.editor.engine.model.CompactFixtures.layer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefixCacheTest {
    @Test
    fun prefixKeyIsStableForEqualLayersAndSensitiveToChanges() {
        val prefix = listOf(
            layer("tuneImage", mapOf("brightness" to 10.0), id = "a"),
            layer("vignette", mapOf("outerBrightness" to -35.0), id = "b"),
        )
        val base = PrefixKeys.key("content://photo/1", 1920, 1080, prefix)
        val same = PrefixKeys.key("content://photo/1", 1920, 1080, prefix.map { it.deepCopy() })
        assertEquals(base, same)

        assertNotEquals(base, PrefixKeys.key("content://photo/2", 1920, 1080, prefix))
        assertNotEquals(base, PrefixKeys.key("content://photo/1", 1920, 1079, prefix))
        assertNotEquals(
            base,
            PrefixKeys.key(
                "content://photo/1", 1920, 1080,
                listOf(layer("tuneImage", mapOf("brightness" to 10.5), id = "a"), prefix[1]),
            ),
        )
        assertNotEquals(base, PrefixKeys.key("content://photo/1", 1920, 1080, prefix.take(1)))
        assertNotEquals(base, PrefixKeys.key("content://photo/1", 1920, 1080, emptyList()))

        // Mask change invalidates the prefix key
        val withMask = prefix.mapIndexed { i, l ->
            if (i == 0) l.copy(mask = app.colorcrop.editor.engine.model.LayerMask(inverted = true)) else l
        }
        assertNotEquals(base, PrefixKeys.key("content://photo/1", 1920, 1080, withMask))

        // Enabled flag change invalidates the prefix key
        val disabled = listOf(prefix[0].copy(enabled = false), prefix[1])
        assertNotEquals(base, PrefixKeys.key("content://photo/1", 1920, 1080, disabled))
    }

    @Test
    fun prefixSplitSingleLayerDisablesPrefixCache() {
        val only = layer("tuneImage", id = "only")
        val split = LayerSplit.forScrubbing(listOf(only))
        assertTrue(split.prefix.isEmpty())
        assertEquals("only", split.last?.id)
        assertFalse(split.usePrefixCache)

        val none = LayerSplit.forScrubbing(emptyList())
        assertTrue(none.prefix.isEmpty())
        assertEquals(null, none.last)
        assertFalse(none.usePrefixCache)
    }

    @Test
    fun prefixSplitMultipleLayersCachesAllButLastEnabled() {
        val layers = listOf(
            layer("tuneImage", id = "a"),
            layer("vignette", id = "b", enabled = false),
            layer("details", id = "c"),
            layer("curves", id = "d"),
        )
        val split = LayerSplit.forScrubbing(layers)
        assertTrue(split.usePrefixCache)
        assertEquals(listOf("a", "c"), split.prefix.map { it.id })
        assertEquals("d", split.last?.id)
    }

    @Test
    fun prefixSplitAllDisabledHasNoLastLayer() {
        val layers = listOf(
            layer("tuneImage", id = "a", enabled = false),
            layer("details", id = "b", enabled = false),
        )
        val split = LayerSplit.forScrubbing(layers)
        assertTrue(split.prefix.isEmpty())
        assertEquals(null, split.last)
        assertFalse(split.usePrefixCache)
    }

    @Test
    fun prefixSplitTwoLayersUsesPrefixCache() {
        val layers = listOf(layer("a", id = "1"), layer("b", id = "2"))
        val split = LayerSplit.forScrubbing(layers)
        assertTrue(split.usePrefixCache)
        assertEquals(listOf("1"), split.prefix.map { it.id })
        assertEquals("2", split.last?.id)
    }
}
