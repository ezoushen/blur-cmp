package io.github.ezoushen.blur.cmp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TapBlurTest {
    @Test
    fun aBlurRunsOnTheSmallestCopyThatLeavesItSmooth() {
        assertEquals(0, tapHalvings(0.5f))
        assertEquals(0, tapHalvings(2.9f))
        assertEquals(1, tapHalvings(MIN_BLUR_SIGMA))
        assertEquals(5, tapHalvings(69f))
        for (sigma in 3..200) {
            val own = sigma / (1 shl tapHalvings(sigma.toFloat())).toFloat()
            assertTrue(own in 1.5f..3f, "sigma $sigma: $own")
        }
    }

    @Test
    fun allPassesTogetherSpreadAPointAsFarAsAsked() {
        for (passes in listOf(THREE_PASSES, FOUR_PASSES)) for (sigma in listOf(1.5f, 2f, 2.5f, 3f)) {
            var line = FloatArray(121).also { it[60] = 1f }
            for (distance in tapDistances(sigma, passes)) line = line.averagedAt(distance)
            // Halving the picture and stretching the result over the screen spreads it by the rest.
            val spread = sqrt(line.indices.sumOf { (it - 60.0) * (it - 60.0) * line[it] } + 0.25).toFloat()
            assertTrue(abs(spread - sigma) < 0.1f, "${passes.size} passes, sigma $sigma: $spread")
        }
    }

    @Test
    fun linesTooFineForTheBlurDisappear() {
        // Relative to the smallest copy a blur runs on, whichever that is.
        for (passes in listOf(THREE_PASSES, FOUR_PASSES)) for (sigma in 1..200) {
            val own = sigma / (1 shl tapHalvings(sigma.toFloat())).toFloat()
            if (tapHalvings(sigma.toFloat()) == 0) continue
            for (period in listOf(2f, 2.5f, 3f, 3.5f, 4f, 5f, 6f, 7f)) {
                val wave = 2 * PI / period
                if (exp(-(wave * own).pow(2) / 2) > 0.02) continue
                // Every pixel of the copy is the average of two that were half as large.
                var line = FloatArray(400) { ((cos(wave * (it - 0.25)) + cos(wave * (it + 0.25))) / 2).toFloat() }
                for (distance in tapDistances(own, passes)) line = line.averagedAt(distance)
                val left = sqrt(2 * (100 until 300).sumOf { (line[it] * line[it]).toDouble() } / 200)
                assertTrue(left < 0.13, "${passes.size} passes, sigma $sigma: $left of lines $period pixels apart are left")
            }
        }
    }

    @Test
    fun aColourStaysWhatItIsThroughAllPasses() {
        assertEquals(255, TAP_SHARES.sum())
        for (color in 0..255) {
            var value = color
            // Every tap is added to a pixel of eight bits.
            repeat(FOUR_PASSES.size) { value = TAP_SHARES.sumOf { (value * it / 255f).roundToInt() } }
            assertTrue(abs(value - color) <= 1, "$color became $value")
        }
    }

    /** The average of the line moved by [distance] to one side and to the other, as a layer is drawn between pixels. */
    private fun FloatArray.averagedAt(distance: Float) = FloatArray(size) { (at(it - distance) + at(it + distance)) / 2 }

    private fun FloatArray.at(position: Float): Float {
        val left = floor(position).toInt()
        val part = position - left
        return (getOrElse(left) { 0f }) * (1 - part) + (getOrElse(left + 1) { 0f }) * part
    }
}
