package io.github.ezoushen.blur.cmp

import androidx.compose.ui.graphics.BlendMode

internal fun BlurBlendMode.toComposeBlendMode(): BlendMode = when (this) {
    BlurBlendMode.Normal -> BlendMode.SrcOver
    BlurBlendMode.ColorDodge -> BlendMode.ColorDodge
    BlurBlendMode.ColorBurn -> BlendMode.ColorBurn
    BlurBlendMode.Multiply -> BlendMode.Multiply
    BlurBlendMode.Screen -> BlendMode.Screen
    BlurBlendMode.Overlay -> BlendMode.Overlay
    BlurBlendMode.SoftLight -> BlendMode.Softlight
    BlurBlendMode.HardLight -> BlendMode.Hardlight
    BlurBlendMode.Darken -> BlendMode.Darken
    BlurBlendMode.Lighten -> BlendMode.Lighten
    BlurBlendMode.Difference -> BlendMode.Difference
    BlurBlendMode.Exclusion -> BlendMode.Exclusion
}
