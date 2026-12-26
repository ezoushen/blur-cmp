package io.github.ezoushen.blur.demo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class Patch(val name: String, val hex: String) {
    val color = Color(0xFF000000 or hex.toLong(16))
}

/** The 18 colours of a ColorChecker, the card photographers use to judge colour. */
val Patches = listOf(
    Patch("Orange", "D67E2C"), Patch("Purplish blue", "505BA6"), Patch("Moderate red", "C15A63"),
    Patch("Purple", "5E3C6C"), Patch("Yellow green", "9DBC40"), Patch("Orange yellow", "E0A32E"),
    Patch("Blue", "383D96"), Patch("Green", "469449"), Patch("Red", "AF363C"),
    Patch("Yellow", "E7C71F"), Patch("Magenta", "BB5695"), Patch("Cyan", "0885A1"),
    Patch("Dark skin", "735244"), Patch("Light skin", "C29682"), Patch("Blue sky", "627A9D"),
    Patch("Foliage", "576C43"), Patch("Blue flower", "8580B1"), Patch("Bluish green", "67BDAA"),
)

fun patch(name: String): Color = Patches.first { it.name == name }.color

/** A star of thin wedges. Where they melt together is as far as the picture is sharp. */
fun DrawScope.focusStar(color: Color, center: Offset, radius: Float, turn: Float = 0f, wedges: Int = 24) {
    val step = 2 * PI / wedges
    val path = Path()
    for (i in 0 until wedges) {
        val from = i * step + turn
        val to = from + step / 2
        path.moveTo(center.x, center.y)
        path.lineTo(center.x + radius * cos(from).toFloat(), center.y + radius * sin(from).toFloat())
        path.lineTo(center.x + radius * cos(to).toFloat(), center.y + radius * sin(to).toFloat())
        path.close()
    }
    drawPath(path, color)
}

/** Groups of lines that get finer to the right. */
fun DrawScope.linePairs(color: Color, topLeft: Offset, size: Size) {
    var x = topLeft.x
    var width = size.width / 14
    while (width > 1f && x < topLeft.x + size.width) {
        repeat(3) {
            if (x + width <= topLeft.x + size.width) drawRect(color, Offset(x, topLeft.y), Size(width, size.height))
            x += width * 2
        }
        x += width
        width *= 0.7f
    }
}

fun DrawScope.rings(color: Color, center: Offset, radius: Float, count: Int = 7) {
    val gap = radius / count
    for (i in 1..count) drawCircle(color, gap * i - gap / 4, center, style = Stroke(gap / 2))
}

/** A whole test chart, to blur. [turn] is read while drawing, so a turning star never recomposes. */
@Composable
fun TestChart(modifier: Modifier = Modifier, turn: () -> Float = { 0f }) = Column(modifier.fillMaxSize().background(Sheet)) {
    val rows = Patches.take(12).chunked(3)
    rows.forEachIndexed { r, row ->
        Row(Modifier.weight(1f).fillMaxWidth()) {
            row.forEachIndexed { c, patch ->
                Canvas(Modifier.weight(1f).fillMaxSize().background(patch.color)) {
                    val ink = if ((r + c) % 2 == 0) Sheet else Ink
                    val middle = Offset(size.width / 2, size.height / 2)
                    val r0 = size.minDimension * 0.4f
                    when ((r * 3 + c) % 4) {
                        0 -> focusStar(ink, middle, r0, turn())
                        1 -> linePairs(ink, Offset(size.width * 0.12f, size.height * 0.25f), Size(size.width * 0.76f, size.height * 0.5f))
                        2 -> rings(ink, middle, r0)
                        else -> focusStar(ink, middle, r0, -turn(), wedges = 12)
                    }
                }
            }
        }
    }
}

/** One colour of the chart as a row of a list. */
@Composable
fun PatchRow(patch: Patch, index: Int, modifier: Modifier = Modifier) {
    val ink = patch.color.onIt
    Row(modifier.fillMaxWidth().height(104.dp).background(patch.color).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Say(patch.name, Type.title, ink)
            Say("#${patch.hex}", Type.code, ink)
        }
        Box(Modifier.size(68.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                val middle = Offset(size.width / 2, size.height / 2)
                when (index % 3) {
                    0 -> focusStar(ink, middle, size.minDimension / 2)
                    1 -> linePairs(ink, Offset(0f, size.height * 0.2f), Size(size.width, size.height * 0.6f))
                    else -> rings(ink, middle, size.minDimension / 2)
                }
            }
        }
    }
}
