package io.github.ezoushen.blur.cmp

/**
 * How [backdropBlur] draws a blur whose strength varies along a [BlurGradientType].
 *
 * Has no effect when `gradient` is null, or on Android 10 to 12 where gradients always use [Layered].
 */
enum class GradientBlurMode {
    /**
     * Two one-axis variable-width blur passes (the default on iOS and Android 13+). Draws the source once and takes
     * roughly half the GPU time of [Layered]. Under a strong [BlurGradientType.Radial] gradient, bright colours near
     * the sharp region can leave mild axis-aligned streaks.
     */
    TwoPass,

    /**
     * Blurs several fixed levels independently and mixes them along the gradient. Avoids axis-aligned streaking on
     * strong [BlurGradientType.Radial] gradients, at the cost of extra blur passes (and on iOS, drawing the source
     * once per level). [PrewarmBlurOverlay] prewarms the default [TwoPass] path, not [Layered] on iOS or Android 13+.
     */
    Layered,
}
