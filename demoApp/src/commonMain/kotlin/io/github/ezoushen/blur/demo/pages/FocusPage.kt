package io.github.ezoushen.blur.demo.pages

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import io.github.ezoushen.blur.cmp.contentBlur
import io.github.ezoushen.blur.demo.ControlPanel
import io.github.ezoushen.blur.demo.InkSoft
import io.github.ezoushen.blur.demo.Patch
import io.github.ezoushen.blur.demo.Patches
import io.github.ezoushen.blur.demo.Say
import io.github.ezoushen.blur.demo.Slider
import io.github.ezoushen.blur.demo.TintChoice
import io.github.ezoushen.blur.demo.Type
import io.github.ezoushen.blur.demo.code
import io.github.ezoushen.blur.demo.dp
import io.github.ezoushen.blur.demo.f
import io.github.ezoushen.blur.demo.focusStar
import io.github.ezoushen.blur.demo.linePairs
import io.github.ezoushen.blur.demo.onIt
import io.github.ezoushen.blur.demo.percent
import io.github.ezoushen.blur.demo.rings

private const val ACROSS = 3

/** Everything but the chosen colour goes out of focus. */
@Composable
fun FocusPage() {
    var chosen by remember { mutableStateOf<Int?>(4) }
    var last by remember { mutableStateOf(4) }
    var radius by remember { mutableStateOf(28f) }
    var tint by remember { mutableStateOf<Patch?>(null) }
    var strength by remember { mutableStateOf(0.35f) }
    val progress = animateFloatAsState(if (chosen == null) 0f else 1f, tween(450))

    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val rows = Patches.size / ACROSS
        val tile = Modifier.size(maxWidth / ACROSS, maxHeight / rows)
        val blur = when (val t = tint) {
            null -> Modifier.contentBlur(radius.dp) { progress.value }
            else -> Modifier.contentBlur(radius.dp, t.color.copy(alpha = strength)) { progress.value }
        }
        Column(blur) {
            Patches.chunked(ACROSS).forEachIndexed { r, row ->
                Row {
                    row.forEachIndexed { c, patch ->
                        Tile(patch, r * ACROSS + c, tile.clickable {
                            val i = r * ACROSS + c
                            if (chosen == null) { chosen = i; last = i } else chosen = null
                        })
                    }
                }
            }
        }
        // The chosen one again, on top and sharp.
        Tile(
            Patches[last], last,
            Modifier.offset(maxWidth / ACROSS * (last % ACROSS), maxHeight / rows * (last / ACROSS)).then(tile).graphicsLayer {
                alpha = (progress.value * 4).coerceAtMost(1f)
                scaleX = 1f + 0.12f * progress.value
                scaleY = scaleX
            },
        )
        ControlPanel(focusCode(radius, tint, strength), Modifier.align(Alignment.BottomCenter)) {
            Say(if (chosen == null) "Tap a colour to focus on it." else "Tap the picture to let go.", color = InkSoft)
            Slider("Radius", radius, 0f..60f, ::dp) { radius = it }
            TintChoice(tint) { tint = it }
            if (tint != null) Slider("Tint strength", strength, 0f..1f, ::percent) { strength = it }
        }
    }
}

@Composable
private fun Tile(patch: Patch, index: Int, modifier: Modifier) = Box(modifier.background(patch.color)) {
    val ink: Color = patch.color.onIt
    Canvas(Modifier.fillMaxWidth().align(Alignment.Center).padding(bottom = 18.dp).size(64.dp)) {
        val middle = Offset(size.width / 2, size.height / 2)
        when (index % 4) {
            0, 3 -> focusStar(ink, middle, size.height / 2)
            1 -> linePairs(ink, Offset(size.width * 0.2f, size.height * 0.2f), Size(size.width * 0.6f, size.height * 0.6f))
            else -> rings(ink, middle, size.height / 2)
        }
    }
    Say(patch.name, Type.label, ink, Modifier.align(Alignment.BottomStart).padding(10.dp), maxLines = 1)
}

private fun focusCode(radius: Float, tint: Patch?, strength: Float) = """
val progress = animateFloatAsState(if (focused) 1f else 0f)

Picture(
    Modifier.contentBlur(
        radius = ${dp(radius)},${if (tint != null) "\n        tint = ${code(tint)}.copy(alpha = ${f(strength)})," else ""}
    ) { progress.value },
)
""".trim()
