package app.colorcrop.editor.engine.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParamSnapTest {
    @Test
    fun interiorDefaultCreatesMagneticDetent() {
        // -100..100 step 1 default 0: magnetHalf = max(1.2, 200 * 0.035) = 7
        val inside = snapWithMagnet(6.9, -100.0, 100.0, 1.0, 0.0)
        assertEquals(0.0, inside.value, 0.0)
        assertTrue(inside.snappedToDefault)

        val edge = snapWithMagnet(7.0, -100.0, 100.0, 1.0, 0.0)
        assertEquals(0.0, edge.value, 0.0)
        assertTrue(edge.snappedToDefault)

        val outside = snapWithMagnet(8.4, -100.0, 100.0, 1.0, 0.0)
        assertEquals(8.0, outside.value, 0.0)
        assertFalse(outside.snappedToDefault)

        val negative = snapWithMagnet(-12.6, -100.0, 100.0, 1.0, 0.0)
        assertEquals(-13.0, negative.value, 0.0)
        assertFalse(negative.snappedToDefault)
    }

    @Test
    fun fractionalStepSnapsAndRoundsToThreeDecimals() {
        // straighten: -45..45 step 0.5 default 0; magnetHalf = max(0.6, 90 * 0.035) = 3.15
        val detent = snapWithMagnet(3.1, -45.0, 45.0, 0.5, 0.0)
        assertEquals(0.0, detent.value, 0.0)
        assertTrue(detent.snappedToDefault)

        val snapped = snapWithMagnet(3.4, -45.0, 45.0, 0.5, 0.0)
        assertEquals(3.5, snapped.value, 0.0)

        // odd fraction, ensure clamping and 3-decimal rounding
        val third = snapWithMagnet(1.14, 0.0, 2.0, 1.0 / 3.0, 0.0)
        assertEquals(1.0, third.value, 0.0)

        val micro = snapWithMagnet(0.12349, 0.0, 1.0, 0.0005, 0.0)
        assertEquals(0.124, micro.value, 0.0)
    }

    @Test
    fun boundaryDefaultNeverMagnets() {
        // 0..100 step 1 default 0 => not interior
        val low = snapWithMagnet(0.6, 0.0, 100.0, 1.0, 0.0)
        assertEquals(1.0, low.value, 0.0)
        assertFalse(low.snappedToDefault)

        val lowRoundDown = snapWithMagnet(0.4, 0.0, 100.0, 1.0, 0.0)
        assertEquals(0.0, lowRoundDown.value, 0.0)
        assertTrue(lowRoundDown.snappedToDefault)

        // 10..100 step 1 default 100 => not interior
        val high = snapWithMagnet(99.0, 10.0, 100.0, 1.0, 100.0)
        assertEquals(99.0, high.value, 0.0)
        assertFalse(high.snappedToDefault)
    }

    @Test
    fun clampsRawOutOfRange() {
        val over = snapWithMagnet(250.0, -100.0, 100.0, 1.0, 0.0)
        assertEquals(100.0, over.value, 0.0)
        assertFalse(over.snappedToDefault)

        val under = snapWithMagnet(-250.0, -100.0, 100.0, 1.0, 0.0)
        assertEquals(-100.0, under.value, 0.0)
        assertFalse(under.snappedToDefault)
    }

    @Test
    fun nonPositiveStepFallsBackToClamp() {
        val result = snapWithMagnet(42.5, 0.0, 100.0, 0.0, 50.0)
        assertEquals(42.5, result.value, 0.0)
        assertFalse(result.snappedToDefault)
    }

    @Test
    fun paramSpecSnapUsesOwnRangeDefault() {
        // interior default => magnetic detent within max(1.2, 100 * 0.035) = 3.5
        val opacity = ParamSpec("opacity", "Opacity", 0.0, 100.0, 1.0, 95.0)
        assertEquals(95.0, opacity.snap(92.0).value, 0.0)
        assertEquals(90.0, opacity.snap(90.0).value, 0.0)
        val fade = ParamSpec("feather", "Feather", 0.0, 100.0, 1.0, 60.0)
        assertEquals(60.0, fade.snap(58.0).value, 0.0)
        assertEquals(4.0, fade.snap(4.0).value, 0.0)
        assertEquals(100.0, fade.clamp(500.0), 0.0)
        assertEquals(0.0, fade.clamp(-20.0), 0.0)
    }
}
