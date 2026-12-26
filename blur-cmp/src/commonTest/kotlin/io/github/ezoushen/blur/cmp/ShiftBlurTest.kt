package io.github.ezoushen.blur.cmp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Follows one line of pixels through a [ShiftBlur]. Its passes treat both directions alike and apart from each other. */
class ShiftBlurTest {
    @Test
    fun aHeavierBlurRunsOnASmallerCopy() {
        assertEquals(0, ShiftSteps(0.5f).halvings)
        assertEquals(0, ShiftSteps(1.9f).halvings)
        assertEquals(2, ShiftSteps(MIN_BLUR_SIGMA).halvings)
        assertEquals(6, ShiftSteps(69f).halvings)
    }

    @Test
    fun aBlurTakesAFewShiftsHoweverHeavyItIs() {
        for (sigma in SIGMAS) {
            val steps = ShiftSteps(sigma)
            assertTrue(steps.shifts in 2..16 && steps.shifts % 2 == 0, "sigma $sigma: ${steps.shifts} shifts")
            assertTrue(steps.distance in 0f..0.5f, "sigma $sigma: by ${steps.distance}")
        }
    }

    @Test
    fun aPointSpreadsAsFarAsAskedAndStaysInPlace() {
        for (sigma in SIGMAS) for (at in 0 until 64 step 5) {
            val line = FloatArray(LENGTH).also { it[LENGTH / 2 + at] = 1f }.blurred(sigma)
            val center = line.indices.sumOf { it.toDouble() * line[it] }
            val spread = sqrt(line.indices.sumOf { (it - center).pow(2) * line[it] })
            assertTrue(abs(spread / sigma - 1) < 0.07, "sigma $sigma: $spread")
            assertTrue(abs(center - LENGTH / 2 - at) < 0.33 * sigma, "sigma $sigma: ${LENGTH / 2 + at} moved to $center")
        }
    }

    @Test
    fun linesTooFineForTheBlurDisappear() {
        for (sigma in SIGMAS) {
            // Twice as wide as a pixel of the smallest copy is, or a little more.
            for (width in listOf(2f, 2.5f, 3f, 3.5f, 4f, 5f, 6f, 7f)) {
                val wave = 2 * PI / (width * (1 shl ShiftSteps(sigma).halvings))
                if (exp(-(wave * sigma).pow(2) / 2) > 0.02) continue
                val line = FloatArray(LENGTH) { cos(wave * it).toFloat() }.blurred(sigma)
                val middle = LENGTH / 4 until LENGTH * 3 / 4
                val left = sqrt(2 * middle.sumOf { (line[it] * line[it]).toDouble() } / middle.count())
                assertTrue(left < 0.08, "sigma $sigma: $left of lines ${2 * PI / wave} pixels apart are left")
            }
        }
    }

    private fun FloatArray.blurred(sigma: Float): FloatArray {
        val steps = ShiftSteps(sigma)
        var line = this
        for (i in 0 until steps.halvings) {
            if (i >= steps.copied) line = line.shifted(0.5f).shifted(-0.5f)
            line = line.stretched(line.size / 2)
        }
        repeat(steps.shifts) { line = line.shifted(if (it % 2 == 0) steps.distance else -steps.distance) }
        if (steps.halvings > 0) line = line.stretched(line.size * 2)
        return line.stretched(size)
    }

    private fun FloatArray.shifted(by: Float) = FloatArray(size) { at(it + 0.5f - by) }

    private fun FloatArray.stretched(to: Int) = if (to == size) this else FloatArray(to) { at((it + 0.5f) * size / to) }

    /** What is drawn at [position]: a mix of the two pixels whose middles are next to it. */
    private fun FloatArray.at(position: Float): Float {
        val left = floor(position - 0.5f).toInt()
        val part = position - 0.5f - left
        return getOrElse(left) { 0f } * (1 - part) + getOrElse(left + 1) { 0f } * part
    }

    private companion object {
        const val LENGTH = 2048
        val SIGMAS = listOf(1f, 1.5f, 2f, 2.5f, 3f, 3.9f, 4.25f, 6f, 7.9f, 8.1f, 12f, 15.9f, 16.1f, 27f, 33f, 48f, 63.9f, 64.1f, 69f, 90f)
    }
}
