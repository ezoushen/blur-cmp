package io.github.ezoushen.blur.demo.pages

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.ezoushen.blur.cmp.BlurGradientType
import io.github.ezoushen.blur.cmp.backdropBlur
import io.github.ezoushen.blur.cmp.backdropBlurSource
import io.github.ezoushen.blur.cmp.rememberBackdropBlurState
import io.github.ezoushen.blur.demo.Choice
import io.github.ezoushen.blur.demo.ControlPanel
import io.github.ezoushen.blur.demo.Ink
import io.github.ezoushen.blur.demo.Patch
import io.github.ezoushen.blur.demo.PatchRow
import io.github.ezoushen.blur.demo.Patches
import io.github.ezoushen.blur.demo.Say
import io.github.ezoushen.blur.demo.Slider
import io.github.ezoushen.blur.demo.TintChoice
import io.github.ezoushen.blur.demo.Type
import io.github.ezoushen.blur.demo.code
import io.github.ezoushen.blur.demo.dp
import io.github.ezoushen.blur.demo.f
import io.github.ezoushen.blur.demo.onIt
import io.github.ezoushen.blur.demo.percent

/** The list scrolls under a bar that shows it blurred. */
@Composable
fun BarPage() {
    var radius by remember { mutableStateOf(24f) }
    var fades by remember { mutableStateOf(true) }
    var tint by remember { mutableStateOf<Patch?>(Patch("White", "FFFFFF")) }
    var strength by remember { mutableStateOf(0.55f) }
    val state = rememberBackdropBlurState()

    Box(Modifier.fillMaxSize()) {
        // Starts a little way down, with rows under the bar.
        LazyColumn(
            Modifier.fillMaxSize().backdropBlurSource(state), rememberLazyListState(initialFirstVisibleItemIndex = 2),
            contentPadding = PaddingValues(top = 150.dp, bottom = 380.dp),
        ) {
            items(Patches.size * 3) { PatchRow(Patches[it % Patches.size], it) }
        }
        Box(
            Modifier.fillMaxWidth().backdropBlur(
                state, radius.dp,
                gradient = if (fades) BlurGradientType.verticalTopToBottom() else null,
                tint = tint?.color?.copy(alpha = strength) ?: Color.Unspecified,
            ).statusBarsPadding().padding(start = 76.dp, top = 17.dp, end = 20.dp, bottom = if (fades) 56.dp else 20.dp),
        ) {
            val dark = tint != null && strength > 0.4f && tint!!.color.onIt == Color.White
            Say("Colours", Type.display, if (dark) Color.White else Ink)
        }
        ControlPanel(barCode(radius, fades, tint, strength), Modifier.align(Alignment.BottomCenter)) {
            Slider("Radius", radius, 0f..60f, ::dp) { radius = it }
            Choice("Blur", listOf(true, false), fades, { if (it) "Fades out" else "Even" }) { fades = it }
            TintChoice(tint) { tint = it }
            if (tint != null) Slider("Tint strength", strength, 0f..1f, ::percent) { strength = it }
        }
    }
}

private fun barCode(radius: Float, fades: Boolean, tint: Patch?, strength: Float) = """
val blur = rememberBackdropBlurState()

Box {
    LazyColumn(Modifier.backdropBlurSource(blur)) { … }

    TopBar(
        Modifier.backdropBlur(
            blur,
            radius = ${dp(radius)},${if (fades) "\n            gradient = BlurGradientType.verticalTopToBottom()," else ""}${if (tint != null) "\n            tint = ${code(tint)}.copy(alpha = ${f(strength)})," else ""}
        ),
    )
}
""".trim()
