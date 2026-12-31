package app.colorcrop.editor.engine.gpu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlurChainPlanTest {
    @Test
    fun smallRadiusDoesNotDownsample() {
        val plan = BlurChain.plan(1000, 800, 3.5f)
        assertTrue(plan.downSteps.isEmpty())
        assertEquals(1000, plan.width)
        assertEquals(800, plan.height)
        assertEquals(3.5f, plan.effectiveRadius, 0f)
    }

    @Test
    fun radiusBelowHalfClampsToHalfPixel() {
        val plan = BlurChain.plan(500, 500, 0.1f)
        assertEquals(0.5f, plan.effectiveRadius, 0f)
    }

    @Test
    fun wideRadiusHalvesDimensionsAndRadius() {
        val plan = BlurChain.plan(1000, 800, 10f)
        assertEquals(listOf(BlurDownsample(500, 400)), plan.downSteps)
        assertEquals(500, plan.width)
        assertEquals(400, plan.height)
        assertEquals(5f, plan.effectiveRadius, 0f)
    }

    @Test
    fun threeStepsForMediumWideRadius() {
        val plan = BlurChain.plan(1000, 800, 48f)
        assertEquals(
            listOf(BlurDownsample(500, 400), BlurDownsample(250, 200), BlurDownsample(125, 100)),
            plan.downSteps,
        )
        assertEquals(125, plan.width)
        assertEquals(100, plan.height)
        assertEquals(6f, plan.effectiveRadius, 0f)
        assertTrue(plan.effectiveRadius <= BlurChain.MAX_SINGLE_PASS_RADIUS)
    }

    @Test
    fun stopsWhenMinDimensionTooSmall() {
        val plan = BlurChain.plan(100, 40, 60f)
        // 40 > 32 -> one step to 50x20; next min 20 <= 32
        assertEquals(listOf(BlurDownsample(50, 20)), plan.downSteps)
        assertEquals(50, plan.width)
        assertEquals(20, plan.height)
        assertEquals(30f, plan.effectiveRadius, 0f)

        val alreadySmall = BlurChain.plan(20, 20, 60f)
        assertTrue(alreadySmall.downSteps.isEmpty())
        assertEquals(60f, alreadySmall.effectiveRadius, 0f)
    }

    @Test
    fun capsAtFourSteps() {
        val plan = BlurChain.plan(8192, 8192, 1000f)
        assertEquals(BlurChain.MAX_STEPS, plan.downSteps.size)
        assertEquals(512, plan.width)
        assertEquals(512, plan.height)
        // 1000 / 2^4 = 62.5 still above single-pass radius, but step cap stops
        assertEquals(62.5f, plan.effectiveRadius, 0f)
        assertEquals(512, plan.downSteps.last().width)
    }

    @Test
    fun neverProducesDimensionBelowSixteen() {
        for (w in listOf(33, 34, 65, 100, 1920)) {
            for (r in listOf(7f, 20f, 100f, 4000f)) {
                val plan = BlurChain.plan(w, w, r)
                assertTrue(plan.width >= BlurChain.MIN_TARGET_DIM)
                assertTrue(plan.height >= BlurChain.MIN_TARGET_DIM)
                assertEquals(plan.downSteps.size, minOf(BlurChain.MAX_STEPS, plan.downSteps.size))
            }
        }
    }

    @Test
    fun stepsAreMonotonicAndRadiusHalvesEachStep() {
        val plan = BlurChain.plan(3000, 2000, 200f)
        assertTrue(plan.downSteps.isNotEmpty())
        var prevW = 3000
        var prevH = 2000
        for (step in plan.downSteps) {
            assertTrue(step.width < prevW || step.width == BlurChain.MIN_TARGET_DIM)
            assertTrue(step.height < prevH || step.height == BlurChain.MIN_TARGET_DIM)
            prevW = step.width
            prevH = step.height
        }
        val expectedRadius = 200f / (1 shl plan.downSteps.size)
        assertEquals(expectedRadius, plan.effectiveRadius, 1e-3f)
    }
}
