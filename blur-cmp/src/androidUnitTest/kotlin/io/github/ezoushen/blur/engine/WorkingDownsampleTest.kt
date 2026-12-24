package io.github.ezoushen.blur.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class WorkingDownsampleTest {
    @Test
    fun reachesTheConfiguredFactorAtFullRadius() {
        assertEquals(4f, workingDownsample(radius = 16f, factor = 4f))
        assertEquals(4f, workingDownsample(radius = 20f, factor = 4f))
    }

    @Test
    fun growsWithTheRadius() {
        assertEquals(2.5f, workingDownsample(radius = 8f, factor = 4f))
    }

    @Test
    fun neverExceedsTheCapturedResolution() {
        assertEquals(CAPTURE_DOWNSCALE.toFloat(), workingDownsample(radius = 0f, factor = 4f))
        assertEquals(CAPTURE_DOWNSCALE.toFloat(), workingDownsample(radius = 20f, factor = 1f))
    }
}
