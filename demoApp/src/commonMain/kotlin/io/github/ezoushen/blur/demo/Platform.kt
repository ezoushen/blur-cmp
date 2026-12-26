package io.github.ezoushen.blur.demo

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** The kinds of view of this platform worth trying under a blur. */
expect val nativeViews: List<String>

@Composable
expect fun NativeView(kind: String, colour: Color, modifier: Modifier)

/** Whether `isLive = false` makes a difference: on iOS an overlay always follows what is beneath it. */
expect val canFreezeOverlays: Boolean

/** The system's own way back, where there is one. */
@Composable
expect fun PlatformBack(enabled: Boolean, onBack: () -> Unit)
