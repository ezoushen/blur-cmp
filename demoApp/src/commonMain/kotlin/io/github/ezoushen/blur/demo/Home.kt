package io.github.ezoushen.blur.demo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ezoushen.blur.cmp.BlurGradientType
import io.github.ezoushen.blur.cmp.BlurGradientType.Stop
import io.github.ezoushen.blur.cmp.backdropBlur
import io.github.ezoushen.blur.cmp.backdropBlurSource
import io.github.ezoushen.blur.cmp.isLayerBlurSupported
import io.github.ezoushen.blur.cmp.rememberBackdropBlurState

@Composable
fun Home(onOpen: (Page) -> Unit) {
    val state = rememberBackdropBlurState()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().backdropBlurSource(state).background(Paper).verticalScroll(rememberScrollState())) {
            Masthead()
            for (page in Page.entries) PageRow(page) { onOpen(page) }
            Box(Modifier.fillMaxWidth().background(patch(Page.entries.last().colour)).navigationBarsPadding())
        }
        // Keeps the clock readable while the page scrolls under it.
        Box(
            Modifier.fillMaxWidth().backdropBlur(state, 20.dp, BlurGradientType.verticalTopToBottom(), tint = Paper.copy(alpha = 0.7f))
                .statusBarsPadding().padding(bottom = 16.dp),
        )
    }
}

/** The name of the library, sharp only where the focus is. Drag across it to move the focus. */
@Composable
private fun Masthead() {
    var focus by remember { mutableStateOf(0.14f) }
    val state = rememberBackdropBlurState()
    Box(
        Modifier.fillMaxWidth().pointerInput(Unit) {
            detectHorizontalDragGestures { change, _ -> focus = (change.position.x / size.width).coerceIn(0f, 1f) }
        },
    ) {
        Column(Modifier.fillMaxWidth().backdropBlurSource(state).background(Paper).statusBarsPadding().padding(20.dp, 28.dp, 20.dp, 44.dp)) {
            Say("blur", Type.display.copy(fontSize = 148.sp, lineHeight = 150.sp), maxLines = 1)
            Canvas(Modifier.fillMaxWidth().padding(top = 10.dp).size(1.dp, 34.dp)) { linePairs(Ink, Offset.Zero, size) }
        }
        Box(Modifier.matchParentSize().backdropBlur(state, radius = 26.dp, gradient = sharpAt(focus)))
    }
    Say(
        "Real-time blur for Compose on Android and iOS. " +
            if (isLayerBlurSupported) "Drag across the word to move the focus." else "On this version of Android, only BlurOverlay works.",
        color = InkSoft, modifier = Modifier.padding(20.dp, 0.dp, 40.dp, 28.dp),
    )
}

private fun sharpAt(x: Float) = BlurGradientType.Linear(
    startX = 0f, startY = 0.5f, endX = 1f, endY = 0.5f,
    stops = listOf(-1f to 1f, -0.5f to 0.55f, -0.16f to 0f, 0.16f to 0f, 0.5f to 0.55f, 1f to 1f)
        .map { (away, strength) -> Stop(x + away, strength) }.within0To1(),
)

/** Cuts stops to the ones from 0 to 1, with the strength they have there. */
private fun List<Stop>.within0To1(): List<Stop> {
    fun at(p: Float): Stop {
        val next = indexOfFirst { it.position >= p }.coerceAtLeast(1)
        val (a, b) = this[next - 1] to this[next]
        return Stop(p, a.intensity + (b.intensity - a.intensity) * (p - a.position) / (b.position - a.position))
    }
    return listOf(at(0f)) + filter { it.position > 0f && it.position < 1f } + at(1f)
}

@Composable
private fun PageRow(page: Page, onClick: () -> Unit) {
    val colour = patch(page.colour)
    val ink = colour.onIt
    Row(
        Modifier.fillMaxWidth().background(colour).clickable(role = Role.Button, onClick = onClick).heightIn(min = 104.dp).padding(20.dp, 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Say(page.title, Type.title, ink)
            Say(page.api, Type.code, ink, Modifier.padding(top = 3.dp))
        }
        Canvas(Modifier.size(56.dp)) { sign(page, ink) }
    }
}

/** A small drawing of what the page shows. */
private fun DrawScope.sign(page: Page, ink: Color) {
    val line = Stroke(2.5.dp.toPx())
    val soft = ink.copy(alpha = 0.35f)
    val w = size.width
    when (page) {
        Page.Bar -> {
            for (i in 1..3) drawRect(ink, Offset(0f, w * (0.1f + i * 0.24f)), Size(w, w * 0.1f))
            drawRect(soft, Offset.Zero, Size(w, w * 0.42f))
        }
        Page.Gradient -> for (i in 0..5) drawRect(ink.copy(alpha = 1f - i * 0.16f), Offset(0f, w * i / 6), Size(w, w / 6 - 2.dp.toPx()))
        Page.Focus -> {
            drawCircle(ink, w * 0.2f)
            drawCircle(soft, w * 0.42f, style = Stroke(6.dp.toPx()))
        }
        Page.Dialog -> {
            drawRoundRect(soft, Offset(w * 0.02f, w * 0.04f), Size(w * 0.7f, w * 0.7f), CornerRadius(w * 0.08f))
            drawRoundRect(ink, Offset(w * 0.3f, w * 0.3f), Size(w * 0.68f, w * 0.66f), CornerRadius(w * 0.08f))
        }
        Page.Tint -> {
            drawCircle(soft, w * 0.3f, Offset(w * 0.32f, w * 0.5f))
            drawCircle(soft, w * 0.3f, Offset(w * 0.68f, w * 0.5f))
            drawCircle(ink, w * 0.3f, Offset(w * 0.32f, w * 0.5f), style = line)
            drawCircle(ink, w * 0.3f, Offset(w * 0.68f, w * 0.5f), style = line)
        }
        Page.Native -> {
            drawRect(ink, Offset(w * 0.04f, w * 0.08f), Size(w * 0.92f, w * 0.84f), style = line)
            focusStar(ink, center, w * 0.28f, wedges = 12)
        }
    }
}
