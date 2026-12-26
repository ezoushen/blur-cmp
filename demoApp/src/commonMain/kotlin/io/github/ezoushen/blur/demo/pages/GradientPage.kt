package io.github.ezoushen.blur.demo.pages

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.github.ezoushen.blur.cmp.BlurGradientType
import io.github.ezoushen.blur.cmp.BlurGradientType.Stop
import io.github.ezoushen.blur.cmp.backdropBlur
import io.github.ezoushen.blur.cmp.backdropBlurSource
import io.github.ezoushen.blur.cmp.rememberBackdropBlurState
import io.github.ezoushen.blur.demo.Choice
import io.github.ezoushen.blur.demo.ControlPanel
import io.github.ezoushen.blur.demo.InkSoft
import io.github.ezoushen.blur.demo.Say
import io.github.ezoushen.blur.demo.Slider
import io.github.ezoushen.blur.demo.TestChart
import io.github.ezoushen.blur.demo.dp
import io.github.ezoushen.blur.demo.f
import io.github.ezoushen.blur.demo.percent

private enum class Shape(val label: String) { Spot("Spotlight"), Band("Band"), Edge("From the top") }

/** The blur is strong in one place and gone in another. A finger moves the sharp part. */
@Composable
fun GradientPage() {
    var shape by remember { mutableStateOf(Shape.Spot) }
    var radius by remember { mutableStateOf(32f) }
    var width by remember { mutableStateOf(0.45f) }
    var focus by remember { mutableStateOf(Offset(0.5f, 0.32f)) }
    val state = rememberBackdropBlurState()
    val gradient = when (shape) {
        Shape.Spot -> BlurGradientType.spotlight(focus.x, focus.y, width)
        Shape.Band -> band(focus.y, width / 2)
        Shape.Edge -> BlurGradientType.Linear(startY = 0f, endY = (focus.y + width / 2).coerceIn(0.1f, 1f))
    }

    Box(Modifier.fillMaxSize()) {
        TestChart(Modifier.backdropBlurSource(state))
        Box(
            Modifier.fillMaxSize().backdropBlur(state, radius.dp, gradient).pointerInput(Unit) {
                fun move(to: Offset) { focus = Offset((to.x / size.width).coerceIn(0f, 1f), (to.y / size.height).coerceIn(0f, 1f)) }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    move(down.position)
                    drag(down.id) { it.consume(); move(it.position) }
                }
            },
        )
        ControlPanel(gradientCode(shape, radius, width, focus), Modifier.align(Alignment.BottomCenter)) {
            Say("Drag on the picture to move the sharp part.", color = InkSoft)
            Choice("Shape", Shape.entries, shape, { it.label }) { shape = it }
            Slider("Radius", radius, 0f..60f, ::dp) { radius = it }
            Slider("Width", width, 0.1f..1f, ::percent) { width = it }
        }
    }
}

/** Sharp at [y], and blurred above and below it, as in a photo of a model town. */
private fun band(y: Float, half: Float): BlurGradientType {
    val from = (y - half).coerceIn(0.01f, 0.97f)
    val to = (y + half).coerceIn(from + 0.02f, 0.99f)
    return BlurGradientType.Linear(stops = listOf(Stop(0f, 1f), Stop(from, 0.35f), Stop((from + to) / 2, 0f), Stop(to, 0.35f), Stop(1f, 1f)))
}

private fun gradientCode(shape: Shape, radius: Float, width: Float, focus: Offset): String {
    val gradient = when (shape) {
        Shape.Spot -> "BlurGradientType.spotlight(\n        centerX = ${f(focus.x)}, centerY = ${f(focus.y)}, radius = ${f(width)},\n    )"
        Shape.Band -> (band(focus.y, width / 2) as BlurGradientType.Linear).stops!!
            .joinToString("\n", "BlurGradientType.Linear(\n        stops = listOf(\n", "\n        ),\n    )") { "            Stop(${f(it.position)}, ${f(it.intensity)})," }
        Shape.Edge -> "BlurGradientType.Linear(\n        startY = 0f, endY = ${f((focus.y + width / 2).coerceIn(0.1f, 1f))},\n    )"
    }
    return "Modifier.backdropBlur(\n    blur,\n    radius = ${dp(radius)},\n    gradient = $gradient,\n)"
}
