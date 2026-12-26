package io.github.ezoushen.blur.demo

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val Corner = RoundedCornerShape(6.dp)
private enum class Tab(val label: String) { Adjust("Adjust"), Code("Code") }

/** Sits at the bottom of every page: what can be changed, and the code for what is on the screen now. */
@Composable
fun ControlPanel(code: String, modifier: Modifier = Modifier, controls: @Composable ColumnScope.() -> Unit) {
    var tab by remember { mutableStateOf<Tab?>(Tab.Adjust) }
    Column(
        modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).background(Sheet)
            // Nothing under the panel should react to it.
            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown() } }
            .navigationBarsPadding().animateContentSize(),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            for (t in Tab.entries) {
                Column(
                    Modifier.selectable(t == tab, role = Role.Tab) { tab = if (tab == t) null else t }.padding(horizontal = 8.dp),
                ) {
                    Say(t.label, Type.label, if (t == tab) Ink else InkSoft, Modifier.padding(top = 15.dp, bottom = 12.dp))
                    Box(Modifier.width(24.dp).height(3.dp).background(if (t == tab) Ink else Color.Transparent))
                }
            }
            Box(Modifier.weight(1f))
            if (tab == Tab.Code) CopyButton(code)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
        when (tab) {
            Tab.Adjust -> Column(
                Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(20.dp, 14.dp, 20.dp, 18.dp),
                Arrangement.spacedBy(14.dp),
                content = controls,
            )
            Tab.Code -> Box(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                Say(code, Type.code.copy(fontSize = 12.sp), modifier = Modifier.padding(20.dp, 16.dp, 20.dp, 20.dp))
            }
            null -> Unit
        }
    }
}

@Suppress("DEPRECATION") // Its successor has no way to make a text entry in common code.
@Composable
private fun CopyButton(code: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1_500); copied = false } }
    Say(
        if (copied) "Copied" else "Copy", Type.label,
        modifier = Modifier.clip(Corner).clickable(role = Role.Button) { clipboard.setText(AnnotatedString(code)); copied = true }.padding(12.dp, 14.dp),
    )
}

/** A label with its control under it. */
@Composable
fun Setting(label: String, value: String? = null, control: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(Modifier.fillMaxWidth()) {
        Say(label, Type.label, modifier = Modifier.weight(1f))
        if (value != null) Say(value, Type.code, InkSoft)
    }
    control()
}

@Composable
fun Slider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, show: (Float) -> String, onChange: (Float) -> Unit) =
    Setting(label, show(value)) {
        val change by rememberUpdatedState(onChange)
        val share = (value - range.start) / (range.endInclusive - range.start)
        Canvas(
            Modifier.fillMaxWidth().height(36.dp)
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(value, range)
                    setProgress { change(it.coerceIn(range)); true }
                }
                .pointerInput(range) {
                    fun at(x: Float) = change(range.start + (x / size.width).coerceIn(0f, 1f) * (range.endInclusive - range.start))
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        at(down.position.x)
                        horizontalDrag(down.id) { it.consume(); at(it.position.x) }
                    }
                },
        ) {
            // A ruler, as on a lens: a tick for every tenth, and the needle.
            val base = size.height * 0.72f
            for (i in 0..40) {
                val x = 1.dp.toPx() + (size.width - 2.dp.toPx()) * i / 40
                val tall = if (i % 10 == 0) 14.dp.toPx() else 8.dp.toPx()
                drawLine(if (i / 40f <= share) Ink else Hairline, Offset(x, base), Offset(x, base - tall), 1.5.dp.toPx())
            }
            val x = 1.dp.toPx() + (size.width - 2.dp.toPx()) * share
            drawRect(Needle, Offset(x - 2.dp.toPx(), base - 22.dp.toPx()), Size(4.dp.toPx(), 28.dp.toPx()))
        }
    }

private val Needle = Color(0xFFC8362B)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Choice(label: String, options: List<T>, chosen: T, name: (T) -> String, onChoose: (T) -> Unit) = Setting(label) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in options) {
            val on = option == chosen
            Say(
                name(option), Type.label, if (on) Sheet else Ink,
                Modifier.clip(Corner).background(if (on) Ink else Sheet).border(1.dp, if (on) Ink else Hairline, Corner)
                    .selectable(on, role = Role.RadioButton) { onChoose(option) }.padding(13.dp, 10.dp),
            )
        }
    }
}

/** Colours to tint with; null is no tint. */
val TintColours = listOf(null, Patch("White", "FFFFFF"), Patch("Black", "000000")) +
    listOf("Orange yellow", "Red", "Magenta", "Blue", "Cyan", "Green").map { n -> Patches.first { it.name == n } }

@Composable
fun TintChoice(chosen: Patch?, options: List<Patch?> = TintColours, onChoose: (Patch?) -> Unit) = Setting("Tint", chosen?.name ?: "None") {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
        for (option in options) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).selectable(option == chosen, role = Role.RadioButton) { onChoose(option) }
                    .semantics { contentDescription = option?.name ?: "No tint" }
                    .border(2.dp, if (option == chosen) Ink else Color.Transparent, CircleShape).padding(6.dp),
            ) {
                Canvas(Modifier.size(32.dp).clip(CircleShape).background(option?.color ?: Sheet).border(1.dp, Hairline, CircleShape)) {
                    if (option == null) drawLine(Needle, Offset(0f, size.height), Offset(size.width, 0f), 2.dp.toPx())
                }
            }
        }
    }
}

@Composable
fun Toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Say(label, Type.label, modifier = Modifier.weight(1f))
    Box(
        Modifier.size(48.dp, 28.dp).clip(CircleShape).background(if (on) Ink else Hairline).padding(3.dp),
        if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) { Box(Modifier.size(22.dp).background(Sheet, CircleShape)) }
}

@Composable
fun Button(text: String, modifier: Modifier = Modifier, quiet: Boolean = false, onClick: () -> Unit) = Box(
    modifier.clip(Corner).background(if (quiet) Color.Transparent else Ink).border(1.5.dp, Ink, Corner)
        .clickable(role = Role.Button, onClick = onClick).padding(18.dp, 14.dp),
    Alignment.Center,
) { Say(text, Type.label, if (quiet) Ink else Sheet) }

fun dp(value: Float) = "${value.roundToInt()}.dp"
fun percent(value: Float) = "${(value * 100).roundToInt()}%"

/** A number as Kotlin code, such as 0.35f. */
fun f(value: Float): String {
    val hundredths = (value * 100).roundToInt()
    return "${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0').trimEnd('0').ifEmpty { "0" }}f"
}

fun code(patch: Patch) = when (patch.name) {
    "White" -> "Color.White"
    "Black" -> "Color.Black"
    else -> "Color(0xFF${patch.hex})"
}
