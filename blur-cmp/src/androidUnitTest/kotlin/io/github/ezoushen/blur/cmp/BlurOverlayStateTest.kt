package io.github.ezoushen.blur.cmp

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BlurOverlayStateTest {
    @Test
    fun enablingDropsTheReadinessOfTheHiddenOverlay() {
        val state = BlurOverlayState(BlurOverlayConfig.Default)
        state.isEnabled = false
        state.isReady = true

        state.isEnabled = true

        assertFalse(state.isReady)
    }

    @Test
    fun enablingAnEnabledOverlayKeepsItsReadiness() {
        val state = BlurOverlayState(BlurOverlayConfig.Default)
        state.isReady = true

        state.isEnabled = true

        assertTrue(state.isReady)
    }
}
