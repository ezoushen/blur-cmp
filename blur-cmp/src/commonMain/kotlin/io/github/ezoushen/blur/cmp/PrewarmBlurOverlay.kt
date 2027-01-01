package io.github.ezoushen.blur.cmp

import androidx.compose.runtime.Composable

/**
 * Prepares the first [BlurOverlay], [contentBlur] and [backdropBlur] while the app is idle, so that they show as
 * smoothly as the ones after them.
 *
 * For [backdropBlur] with a gradient, this covers the default [GradientBlurMode.TwoPass] path (and the layered path
 * on Android 10 to 12), not opt-in [GradientBlurMode.Layered] on iOS or Android 13+.
 *
 * Call it once from the app's root composable. The work is done a single time per process, in pieces and between
 * frames or on a background thread.
 */
@Composable
expect fun PrewarmBlurOverlay()
