package io.github.ezoushen.blur.demo.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.ezoushen.blur.cmp.BlurBlendMode
import io.github.ezoushen.blur.cmp.backdropBlur
import io.github.ezoushen.blur.cmp.backdropBlurSource
import io.github.ezoushen.blur.cmp.rememberBackdropBlurState
import io.github.ezoushen.blur.demo.ControlPanel
import io.github.ezoushen.blur.demo.Ink
import io.github.ezoushen.blur.demo.Patch
import io.github.ezoushen.blur.demo.Patches
import io.github.ezoushen.blur.demo.Say
import io.github.ezoushen.blur.demo.Sheet
import io.github.ezoushen.blur.demo.Slider
import io.github.ezoushen.blur.demo.TestChart
import io.github.ezoushen.blur.demo.TintChoice
import io.github.ezoushen.blur.demo.TintColours
import io.github.ezoushen.blur.demo.Type
import io.github.ezoushen.blur.demo.code
import io.github.ezoushen.blur.demo.dp
import io.github.ezoushen.blur.demo.f
import io.github.ezoushen.blur.demo.percent

/** One pane of glass for each way a tint can combine with the blur. */
@Composable
fun TintPage() {
    var mode by remember { mutableStateOf(BlurBlendMode.ColorDodge) }
    var tint by remember { mutableStateOf(Patches.first { it.name == "Orange yellow" }) }
    var strength by remember { mutableStateOf(0.6f) }
    var radius by remember { mutableStateOf(18f) }
    val state = rememberBackdropBlurState()
    val shape = RoundedCornerShape(12.dp)

    Box(Modifier.fillMaxSize()) {
        TestChart(Modifier.backdropBlurSource(state))
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(14.dp, 72.dp, 14.dp, 330.dp), Arrangement.spacedBy(10.dp)) {
            for (row in BlurBlendMode.entries.chunked(3)) {
                Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                    for (m in row) {
                        Box(
                            Modifier.weight(1f).fillMaxSize().clip(shape)
                                .backdropBlur(state, radius.dp, tint = tint.color.copy(alpha = strength), tintBlendMode = m)
                                .border(if (m == mode) 3.dp else 0.dp, if (m == mode) Sheet else Color.Transparent, shape)
                                .selectable(m == mode, role = Role.RadioButton) { mode = m },
                            Alignment.BottomStart,
                        ) {
                            Say(m.name, Type.label, Sheet, Modifier.padding(8.dp).background(Ink, RoundedCornerShape(4.dp)).padding(6.dp, 2.dp), maxLines = 1)
                        }
                    }
                }
            }
        }
        ControlPanel(tintCode(radius, tint, strength, mode), Modifier.align(Alignment.BottomCenter)) {
            TintChoice(tint, TintColours.drop(1)) { tint = it!! }
            Slider("Tint strength", strength, 0f..1f, ::percent) { strength = it }
            Slider("Radius", radius, 0f..60f, ::dp) { radius = it }
        }
    }
}

private fun tintCode(radius: Float, tint: Patch, strength: Float, mode: BlurBlendMode) = """
Modifier.backdropBlur(
    blur,
    radius = ${dp(radius)},
    tint = ${code(tint)}.copy(alpha = ${f(strength)}),
    tintBlendMode = BlurBlendMode.${mode.name},
)
""".trim()
