package io.github.ezoushen.blur.cmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LayerBlurTest {
    @Test
    fun contentStaysUntouchedWithoutProgress() {
        assertNull(contentBlurStep(progress = 0f, radiusPx = 60f, reduce = true))
    }

    @Test
    fun heavyContentBlurRunsOnAQuarterSizeCopy() {
        assertEquals(0.25f, contentBlurStep(progress = 1f, radiusPx = 60f, reduce = true)!!.scale)
        assertEquals(1f, contentBlurStep(progress = 1f, radiusPx = 8f, reduce = true)!!.scale)
    }

    @Test
    fun contentBlurKeepsItsScaleWhileItGrows() {
        val scales = (1..10).map { contentBlurStep(progress = it / 10f, radiusPx = 60f, reduce = true)!!.scale }
        assertEquals(1, scales.distinct().size)
    }

    @Test
    fun aLightBlurIsTheLightestSharedOneMixedIn() {
        val step = contentBlurStep(progress = 0.1f, radiusPx = 60f, reduce = true)!!
        assertEquals(MIN_BLUR_SIGMA, step.sigma * step.scale)
        assertTrue(step.weight in 0.1f..0.5f, "weight ${step.weight}")
    }

    @Test
    fun withoutAReducedCopyTheBlurSimplyGrows() {
        val steps = listOf(0.1f, 0.5f, 1f).map { contentBlurStep(progress = it, radiusPx = 60f, reduce = false)!! }
        assertEquals(steps.map { it.sigma }.sorted(), steps.map { it.sigma })
        steps.forEach { assertEquals(1f to 1f, it.scale to it.weight) }
    }

    @Test
    fun aProgressiveBlurEndsSharpAndRunsEveryLevelAtTheSameSigma() {
        val levels = blurLevels(strongest = 69f, progressive = true, reduce = false)
        assertEquals(BlurLevel(0f, 1f), levels.last())
        levels.dropLast(1).forEach { assertEquals(MIN_BLUR_SIGMA, it.sigma * it.scale, absoluteTolerance = 0.01f) }
        assertEquals(69f, levels.first().sigma, absoluteTolerance = 0.01f)
    }

    /** At full size it alone would take as much GPU time as all the rest of the gradient. */
    @Test
    fun onReducedCopiesNoLevelOfAProgressiveBlurRunsAtFullSize() {
        for (strongest in listOf(MIN_BLUR_SIGMA, 5f, 12f, 69f)) {
            val full = blurLevels(strongest, progressive = true, reduce = false)
            val reduced = blurLevels(strongest, progressive = true, reduce = true)

            assertEquals(full.map { it.sigma }, reduced.map { it.sigma }, "strengths up to $strongest")
            assertEquals(full[full.lastIndex - 1].copy(scale = 0.5f), reduced[reduced.lastIndex - 1], "the lightest blur up to $strongest")
            assertEquals(full.dropLast(2), reduced.dropLast(2), "stronger levels up to $strongest")
        }
    }

    @Test
    fun aBlurTooLightForAReducedCopyKeepsItsSize() {
        assertEquals(listOf(BlurLevel(2f, 1f), BlurLevel(0f, 1f)), blurLevels(strongest = 2f, progressive = true, reduce = true))
    }

    @Test
    fun aLevelIsDrawnFromTheSmallestCopyThatIsLargeEnough() {
        for (level in blurLevels(strongest = 69f, progressive = true)) {
            val copy = 1f / (1 shl halvings(level.scale))
            assertTrue(copy >= level.scale && copy < 2 * level.scale, "copy at $copy for a level at ${level.scale}")
        }
    }

    @Test
    fun theSharesOfAllLevelsAddUpToOne() {
        val levels = blurLevels(strongest = 69f, progressive = true)
        for (sigma in listOf(0f, 1f, 4f, 10f, 25f, 40f, 69f)) {
            val sum = levels.indices.sumOf { levels.shareOf(it, sigma).toDouble() }
            assertEquals(1.0, sum, absoluteTolerance = 0.0001, message = "at sigma $sigma")
        }
    }

    @Test
    fun aValueIsMadeAgainOnlyFromSomethingElse() {
        val last = LastValue<String>()
        var made = 0
        val results = listOf("a", "a", "b", "a").map { from -> last.get(from) { "$from${made++}" } }
        assertEquals(listOf("a0", "a0", "b1", "a2"), results)
    }

    @Test
    fun gradientStopsAreInterpolated() {
        val gradient = BlurGradientType.Linear(
            stops = listOf(BlurGradientType.Stop(0.5f, 0.8f), BlurGradientType.Stop(1f, 0f)),
        )
        assertEquals(0.8f, gradient.intensityAt(0f))
        assertEquals(0.4f, gradient.intensityAt(0.75f), absoluteTolerance = 0.0001f)
        assertEquals(0f, gradient.intensityAt(1f))
    }
}
