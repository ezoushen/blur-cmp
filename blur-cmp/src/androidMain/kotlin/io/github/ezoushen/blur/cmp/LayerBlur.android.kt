package io.github.ezoushen.blur.cmp

import android.os.Build
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import io.github.ezoushen.blur.engine.LayerBlurGlEngine

/** Test/benchmark hook to force the API 29–30 off-thread GL path even on Android 12+ hardware. */
internal var forceAsyncLayerBlurForTest: Boolean = false

actual val isLayerBlurSupported: Boolean
    get() = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !forceAsyncLayerBlurForTest -> true
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> LayerBlurGlEngine.available
        else -> false
    }

internal actual val usesNativeLayerBlur: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !forceAsyncLayerBlurForTest

internal actual val blursReducedCopies: Boolean = true

internal actual fun createPlatformBackdropBlurSession(
    node: DrawModifierNode,
    consumer: CompositionLocalConsumerModifierNode,
    sourceProvider: () -> GraphicsLayer?,
): PlatformBackdropBlurSession? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !usesNativeLayerBlur && LayerBlurGlEngine.available) {
        AndroidAsyncBackdropBlurSession(node, consumer, sourceProvider)
    } else {
        null
    }

internal actual fun createPlatformContentBlurSession(
    node: DrawModifierNode,
    consumer: CompositionLocalConsumerModifierNode,
): PlatformContentBlurSession? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !usesNativeLayerBlur && LayerBlurGlEngine.available) {
        AndroidAsyncContentBlurSession(node, consumer)
    } else {
        null
    }
