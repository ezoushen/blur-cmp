package io.github.ezoushen.blur.demo

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.NSTextAlignmentCenter
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UILabel
import platform.UIKit.UIView

actual val nativeViews = listOf("UILabel")

actual val blursBesideNativeViews = true

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun NativeView(kind: String, colour: Color, modifier: Modifier) = UIKitView(
    factory = {
        UILabel().apply {
            text = kind
            textAlignment = NSTextAlignmentCenter
            font = UIFont.boldSystemFontOfSize(22.0)
            textColor = colour.onIt.uiColor
            backgroundColor = colour.uiColor
        } as UIView
    },
    modifier = modifier,
)

private val Color.uiColor get() = UIColor(red = red.toDouble(), green = green.toDouble(), blue = blue.toDouble(), alpha = alpha.toDouble())

actual val canFreezeOverlays = false

@Composable
actual fun PlatformBack(enabled: Boolean, onBack: () -> Unit) = Unit
