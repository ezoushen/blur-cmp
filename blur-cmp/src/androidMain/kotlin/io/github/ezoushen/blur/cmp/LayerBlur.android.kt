package io.github.ezoushen.blur.cmp

import android.os.Build
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.unit.IntSize

internal actual val hasBlurEffect: Boolean get() = usesBlurEffect

/** Tests turn this off to blur as Android 10 and 11 do. */
internal var usesBlurEffect: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

internal actual val blursWithoutEffect: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

internal actual val blursReducedCopies: Boolean = true

internal actual val blursGradientInOneEffect: Boolean = false

internal actual fun gradientBlurEffect(strongest: Float, fade: BlurGradientType, size: IntSize): RenderEffect =
    error("Android blurs each level in a layer of its own")
