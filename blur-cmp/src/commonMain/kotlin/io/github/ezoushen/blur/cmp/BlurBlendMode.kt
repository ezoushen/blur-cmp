package io.github.ezoushen.blur.cmp

/**
 * Blend modes for tint color compositing over the blurred content.
 *
 * All 12 modes are supported on Android 10+ and iOS:
 * - Android API 29+: full native support via android.graphics.BlendMode
 * - Android API 24-28: every mode is drawn as Normal
 * - iOS 15+: full native support via CALayer compositingFilter
 */
enum class BlurBlendMode {
    Normal,
    ColorDodge,
    ColorBurn,
    Multiply,
    Screen,
    Overlay,
    SoftLight,
    HardLight,
    Darken,
    Lighten,
    Difference,
    Exclusion,
}
