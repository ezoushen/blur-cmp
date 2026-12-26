package io.github.ezoushen.blur.demo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.ezoushen.blur.cmp.BlurOverlay
import io.github.ezoushen.blur.cmp.BlurOverlayConfig
import io.github.ezoushen.blur.cmp.rememberBlurOverlayState

/**
 * Presents a dialog hosted in **separated (window) mode** — the backdrop blur is
 * driven through `LocalBlurOverlayPlatformContext(contentWindow = ...)`: a
 * dedicated Alert-level `UIWindow` holds a ComposeVC whose `BlurOverlay` adds its
 * backdrop to that window.
 *
 * iOS only; Android is a no-op (window mode is an iOS-specific path).
 */
expect fun presentBlurWindowDialog()

/**
 * Whether the platform supports the separated (window) mode demo. iOS hosts the
 * dialog in a dedicated Alert-level `UIWindow`; Android has no equivalent (a second
 * GL backdrop blur cannot coexist with the screen's existing one — shared EGL
 * context), so the entry point is hidden there. See [presentBlurWindowDialog].
 */
expect val supportsWindowMode: Boolean

/** What that window shows. Nothing dims the area around the card, so the blur there, or its absence, is plain to see. */
@Composable
fun WindowModeDialogContent(onClose: () -> Unit) =
    BlurOverlay(rememberBlurOverlayState(BlurOverlayConfig(radius = 24f)), Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().padding(28.dp), Alignment.Center) {
            Column(Modifier.widthIn(max = 360.dp).background(Sheet, RoundedCornerShape(18.dp)).padding(24.dp), Arrangement.spacedBy(10.dp)) {
                Say("A window of its own", Type.title)
                Say("The app made this window and passed it in LocalBlurOverlayPlatformContext.", color = InkSoft)
                Button("Close", Modifier.fillMaxWidth().padding(top = 8.dp), onClick = onClose)
            }
        }
    }
