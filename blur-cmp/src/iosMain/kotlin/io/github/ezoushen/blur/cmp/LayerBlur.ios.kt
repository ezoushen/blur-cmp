package io.github.ezoushen.blur.cmp

import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode

actual val isLayerBlurSupported: Boolean by lazy { BlurEffect(1f, 1f, TileMode.Clamp).isSupported() }

internal actual val usesNativeLayerBlur: Boolean = true

internal actual val blursReducedCopies: Boolean = false

internal actual fun createPlatformBackdropBlurSession(
    node: DrawModifierNode,
    consumer: CompositionLocalConsumerModifierNode,
    sourceProvider: () -> GraphicsLayer?,
): PlatformBackdropBlurSession? = null

internal actual fun createPlatformContentBlurSession(
    node: DrawModifierNode,
    consumer: CompositionLocalConsumerModifierNode,
): PlatformContentBlurSession? = null
