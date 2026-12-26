package io.github.ezoushen.blur.demo.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import io.github.ezoushen.blur.cmp.BlurOverlay
import io.github.ezoushen.blur.cmp.BlurOverlayConfig
import io.github.ezoushen.blur.cmp.backdropBlur
import io.github.ezoushen.blur.cmp.backdropBlurSource
import io.github.ezoushen.blur.cmp.rememberBackdropBlurState
import io.github.ezoushen.blur.cmp.rememberBlurOverlayState
import io.github.ezoushen.blur.demo.Button
import io.github.ezoushen.blur.demo.Choice
import io.github.ezoushen.blur.demo.ControlPanel
import io.github.ezoushen.blur.demo.InkSoft
import io.github.ezoushen.blur.demo.NativeView
import io.github.ezoushen.blur.demo.Paper
import io.github.ezoushen.blur.demo.Patches
import io.github.ezoushen.blur.demo.Say
import io.github.ezoushen.blur.demo.Sheet
import io.github.ezoushen.blur.demo.Type
import io.github.ezoushen.blur.demo.blursBesideNativeViews
import io.github.ezoushen.blur.demo.nativeViews
import io.github.ezoushen.blur.demo.onIt

/** The same parts under a modifier and under an overlay: a modifier misses what does not draw into Compose. */
@Composable
fun NativePage() {
    var modifierOn by remember { mutableStateOf(true) }
    var overlayOn by remember { mutableStateOf(false) }
    val state = rememberBackdropBlurState()

    Box(Modifier.fillMaxSize().background(Paper)) {
        Column(Modifier.fillMaxSize().backdropBlurSource(state).background(Paper).statusBarsPadding().padding(20.dp, 76.dp, 20.dp, 0.dp), Arrangement.spacedBy(12.dp)) {
            val band = Modifier.fillMaxWidth().height(84.dp).clipToBounds()
            val first = Patches[0].color
            Box(band.background(first), Alignment.Center) { Say("Compose text", Type.title, first.onIt) }
            nativeViews.forEachIndexed { i, kind -> NativeView(kind, Patches[i * 3 + 7].color, band) }
        }
        if (modifierOn) Box(Modifier.fillMaxSize().backdropBlur(state, radius = 14.dp))
        ControlPanel(if (modifierOn) MODIFIER_CODE else OVERLAY_CODE, Modifier.align(Alignment.BottomCenter)) {
            Choice("Over these views", listOf(true, false), modifierOn, { if (it) "backdropBlur" else "Nothing" }) { modifierOn = it }
            Say(
                if (blursBesideNativeViews) {
                    "The modifier blurs what Compose draws. The overlay blurs whatever is on the screen."
                } else {
                    "On this version of Android, the modifier does not blur beside a SurfaceView. The overlay blurs all of it."
                },
                color = InkSoft,
            )
            Button("Open a BlurOverlay", Modifier.fillMaxWidth()) { modifierOn = false; overlayOn = true }
        }
        if (overlayOn) {
            // Read outside the overlay: within it, Android 10 does not say where the bars are.
            val bars = WindowInsets.navigationBars.asPaddingValues()
            BlurOverlay(rememberBlurOverlayState(BlurOverlayConfig(radius = 14f)), Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().padding(bars).padding(20.dp), Alignment.BottomCenter) {
                    Column(Modifier.fillMaxWidth().background(Sheet, RoundedCornerShape(18.dp)).padding(24.dp), Arrangement.spacedBy(12.dp)) {
                        Say("Every one of them is blurred now", Type.title)
                        Button("Close", Modifier.fillMaxWidth()) { overlayOn = false }
                    }
                }
            }
        }
    }
}

private const val MODIFIER_CODE = """val blur = rememberBackdropBlurState()

Box {
    Screen(Modifier.backdropBlurSource(blur))
    Box(Modifier.matchParentSize().backdropBlur(blur, radius = 14.dp))
}"""

private const val OVERLAY_CODE = """Box {
    Screen()
    BlurOverlay(rememberBlurOverlayState(BlurOverlayConfig(radius = 14f))) {
        Card()
    }
}"""
