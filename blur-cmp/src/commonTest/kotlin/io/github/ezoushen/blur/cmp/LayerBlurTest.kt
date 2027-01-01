package io.github.ezoushen.blur.cmp

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun anExactAreaIsHalvedAsOftenAsItFitsThePicture() {
        fun check(area: IntSize, picture: Rect, start: IntOffset, size: IntSize, halvings: Int) {
            val exact = ExactArea.of(area, picture)
            assertEquals(Triple(start, size, halvings), Triple(exact.start, exact.size, exact.halvings), "$area in $picture")
        }
        val screen = Rect(-100f, -100f, 980f, 2240f)
        check(IntSize(827, 385), screen, IntOffset.Zero, IntSize(832, 400), halvings = 4)
        // At the end of the picture it begins earlier instead.
        check(IntSize(827, 385), Rect(-253f, -1955f, 827f, 385f), IntOffset(-5, -15), IntSize(832, 400), halvings = 4)
        check(IntSize(1080, 385), Rect(0f, 0f, 1080f, 2340f), IntOffset.Zero, IntSize(1080, 392), halvings = 3)
        check(IntSize(1080, 2340), Rect(0f, 0f, 1080f, 2340f), IntOffset.Zero, IntSize(1080, 2340), halvings = 2)
        // There is no more picture on either side.
        check(IntSize(827, 1103), Rect(0f, 0f, 827f, 1103f), IntOffset.Zero, IntSize(824, 1100), halvings = 2)
        check(IntSize(827, 385), Rect(0f, -2000f, 827f, 385f), IntOffset(0, -3), IntSize(824, 388), halvings = 2)
        check(IntSize(3, 385), Rect(0f, 0f, 3f, 2000f), IntOffset.Zero, IntSize(4, 388), halvings = 2)
    }

    /** Drawn smaller and stretched again, a picture is in exactly the same place only if the one undoes the other exactly. */
    @Test
    fun levelsHalvedForAnExactAreaUndoItExactly() {
        for (halvings in 2..4) for (strongest in listOf(2f, 12f, 69f, 300f)) {
            val levels = blurLevels(strongest, progressive = true, reduce = true)
            for ((level, usual) in levels.map { it.halvedAtMost(halvings) }.zip(levels)) {
                assertEquals(usual.sigma, level.sigma)
                assertTrue(level.scale >= usual.scale && level.fadedAt >= usual.fadedAt, "$level is no smaller than $usual")
                val area = IntSize(135 shl halvings, 69 shl halvings)
                for (scale in listOf(level.scale, level.fadedAt)) {
                    val copy = area.scaledBy(scale)
                    assertEquals(scale, copy.width / area.width.toFloat())
                    assertEquals(1f / scale, area.height / copy.height.toFloat())
                }
            }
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

    @Test
    fun aBlurRunsAlongItsGradientFirst() {
        val bar = IntSize(1000, 100)
        assertTrue(BlurGradientType.verticalTopToBottom().blursDownFirst(bar))
        assertTrue(BlurGradientType.Linear(startX = 0f, startY = 1f, endX = 0f, endY = 0f).blursDownFirst(bar))
        assertFalse(BlurGradientType.Linear(startX = 0f, startY = 0.5f, endX = 1f, endY = 0.5f).blursDownFirst(bar))
        assertFalse(BlurGradientType.Linear(startX = 1f, startY = 0.5f, endX = 0f, endY = 0.5f).blursDownFirst(bar))
        // From corner to corner of a wide bar, the strength changes mostly across in pixels.
        assertFalse(BlurGradientType.Linear(startX = 0f, startY = 0f, endX = 1f, endY = 1f).blursDownFirst(bar))
    }
}
