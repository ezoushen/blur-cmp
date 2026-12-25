package io.github.ezoushen.blur.cmp

import kotlin.test.Test
import kotlin.test.assertEquals

class PreferredSlotDownscaleTest {

    @Test
    fun heavyUniformBlurUsesFourXDownscale() {
        assertEquals(4, preferredSlotDownscale(width = 1080, height = 385, sigmaScreenPx = 32f, progressive = false))
        assertEquals(4, preferredSlotDownscale(width = 128, height = 128, sigmaScreenPx = 16f, progressive = false))
    }

    @Test
    fun lightUniformBlurStaysAtTwoXDownscale() {
        assertEquals(2, preferredSlotDownscale(width = 1080, height = 385, sigmaScreenPx = 8f, progressive = false))
        assertEquals(2, preferredSlotDownscale(width = 1080, height = 385, sigmaScreenPx = 15.9f, progressive = false))
    }

    @Test
    fun progressiveGradientBlurStaysAtTwoXForSharpEdge() {
        assertEquals(2, preferredSlotDownscale(width = 1080, height = 385, sigmaScreenPx = 69f, progressive = true))
    }

    @Test
    fun smallElementsUseFullOrHalfResolution() {
        assertEquals(1, preferredSlotDownscale(width = 48, height = 48, sigmaScreenPx = 32f, progressive = false))
        assertEquals(1, preferredSlotDownscale(width = 200, height = 40, sigmaScreenPx = 32f, progressive = false))
        assertEquals(2, preferredSlotDownscale(width = 100, height = 100, sigmaScreenPx = 32f, progressive = false))
    }
}
