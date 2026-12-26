package io.github.ezoushen.blur.demo.pages

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import io.github.ezoushen.blur.cmp.BlurOverlay
import io.github.ezoushen.blur.cmp.BlurOverlayConfig
import io.github.ezoushen.blur.cmp.rememberBlurOverlayState
import io.github.ezoushen.blur.cmp.withTint
import io.github.ezoushen.blur.demo.Button
import io.github.ezoushen.blur.demo.ControlPanel
import io.github.ezoushen.blur.demo.InkSoft
import io.github.ezoushen.blur.demo.Patch
import io.github.ezoushen.blur.demo.Patches
import io.github.ezoushen.blur.demo.Say
import io.github.ezoushen.blur.demo.Sheet
import io.github.ezoushen.blur.demo.Slider
import io.github.ezoushen.blur.demo.TestChart
import io.github.ezoushen.blur.demo.TintChoice
import io.github.ezoushen.blur.demo.Toggle
import io.github.ezoushen.blur.demo.Type
import io.github.ezoushen.blur.demo.canFreezeOverlays
import io.github.ezoushen.blur.demo.code
import io.github.ezoushen.blur.demo.f
import io.github.ezoushen.blur.demo.percent
import io.github.ezoushen.blur.demo.presentBlurWindowDialog
import io.github.ezoushen.blur.demo.presentNativeChildScreen
import io.github.ezoushen.blur.demo.supportsWindowMode
import kotlin.math.PI
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** A layer over everything on the screen, this page's own controls too, and over other such layers. */
@Composable
fun DialogPage() {
    var open by remember { mutableStateOf(false) }
    var radius by remember { mutableStateOf(22f) }
    var tint by remember { mutableStateOf<Patch?>(Patch("Black", "000000")) }
    var strength by remember { mutableStateOf(0.25f) }
    var live by remember { mutableStateOf(true) }
    val turn = rememberInfiniteTransition().animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(24_000, easing = LinearEasing)))
    val config = BlurOverlayConfig(radius = radius, isLive = live).withTint(tint?.color?.copy(alpha = strength))

    Box(Modifier.fillMaxSize()) {
        TestChart { turn.value }
        ControlPanel(dialogCode(radius, tint, strength, live), Modifier.align(Alignment.BottomCenter)) {
            Button("Open a dialog", Modifier.fillMaxWidth()) { open = true }
            Slider("Radius", radius, 0f..60f, ::f) { radius = it }
            TintChoice(tint) { tint = it }
            if (tint != null) Slider("Tint strength", strength, 0f..1f, ::percent) { strength = it }
            if (supportsWindowMode) Button("Open one in a window of its own", Modifier.fillMaxWidth(), quiet = true) { presentBlurWindowDialog() }
            if (canFreezeOverlays) Toggle("Follow what is beneath", live) { live = it }
        }
        if (open) Layer(1, config) { open = false }
    }
}

@Composable
private fun Layer(level: Int, config: BlurOverlayConfig, onClosed: () -> Unit) {
    val state = rememberBlurOverlayState(config)
    SideEffect { state.config = config }
    val shown = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var more by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        snapshotFlow { state.isReady }.first { it }
        shown.animateTo(1f, tween(280))
    }
    LaunchedEffect(Unit) { snapshotFlow { shown.value }.collect { state.alpha = it } }
    fun close() {
        state.isInteractionEnabled = false
        scope.launch { shown.animateTo(0f, tween(200)); onClosed() }
    }

    BlurOverlay(state, Modifier.fillMaxSize(), onDismissRequest = ::close) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }, Alignment.Center) {
            Column(
                Modifier.offset(y = (level * 26 - 40).dp).padding(28.dp).widthIn(max = 360.dp)
                    .background(Sheet, RoundedCornerShape(18.dp)).padding(24.dp),
                Arrangement.spacedBy(10.dp),
            ) {
                Say(if (level == 1) "A dialog" else "Dialog $level", Type.title)
                Say(if (level == 1) "All that is under it is blurred. Nothing there had to be marked." else "It blurs the dialogs under it too.", color = InkSoft)
                Button("Open one more", Modifier.fillMaxWidth().padding(top = 8.dp)) { more = true }
                Button("Open a system screen", Modifier.fillMaxWidth(), quiet = true) { presentNativeChildScreen() }
                Button("Close", Modifier.fillMaxWidth(), quiet = true) { close() }
            }
        }
        if (more) Layer(level + 1, config.withTint(Patches[(level * 5) % Patches.size].color.copy(alpha = 0.3f))) { more = false }
    }
}

private fun dialogCode(radius: Float, tint: Patch?, strength: Float, live: Boolean) = """
val blur = rememberBlurOverlayState(
    BlurOverlayConfig(radius = ${f(radius)}${if (live) "" else ", isLive = false"})${if (tint != null) "\n        .withTint(${code(tint)}.copy(alpha = ${f(strength)}))" else ""},
)

BlurOverlay(blur, onDismissRequest = { … }) {
    DialogContent()
}
""".trim()
