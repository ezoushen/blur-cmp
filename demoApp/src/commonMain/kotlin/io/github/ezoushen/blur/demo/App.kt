package io.github.ezoushen.blur.demo

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.ezoushen.blur.cmp.contentBlur
import io.github.ezoushen.blur.demo.pages.BarPage
import io.github.ezoushen.blur.demo.pages.DialogPage
import io.github.ezoushen.blur.demo.pages.FocusPage
import io.github.ezoushen.blur.demo.pages.GradientPage
import io.github.ezoushen.blur.demo.pages.NativePage
import io.github.ezoushen.blur.demo.pages.TintPage

enum class Page(val title: String, val api: String, val colour: String, val content: @Composable () -> Unit) {
    Bar("A bar over a list", "Modifier.backdropBlur", "Orange", { BarPage() }),
    Gradient("Blur part of the way", "BlurGradientType", "Purplish blue", { GradientPage() }),
    Focus("Pull focus", "Modifier.contentBlur", "Yellow green", { FocusPage() }),
    Dialog("Dialogs, stacked", "BlurOverlay", "Red", { DialogPage() }),
    Tint("Tinted glass", "BlurBlendMode", "Orange yellow", { TintPage() }),
    Native("What gets blurred", "Native views", "Cyan", { NativePage() }),
}

@Composable
fun BlurCmpDemoApp() {
    var page by remember { mutableStateOf<Page?>(null) }
    PlatformBack(enabled = page != null) { page = null }

    // Pages change as a camera pulls focus: the old one blurs away while the new one gets sharp.
    AnimatedContent(
        page,
        Modifier.fillMaxSize().background(Paper),
        transitionSpec = { fadeIn(tween(260, 90)) togetherWith fadeOut(tween(260)) },
    ) { shown ->
        val blur = transition.animateFloat({ tween(420, easing = FastOutSlowInEasing) }) { if (it == EnterExitState.Visible) 0f else 1f }
        Box(Modifier.fillMaxSize().contentBlur(28.dp) { blur.value }) {
            if (shown == null) {
                Home(onOpen = { page = it })
            } else {
                shown.content()
                BackButton(Modifier.statusBarsPadding().padding(12.dp)) { page = null }
            }
        }
    }
}

@Composable
private fun BackButton(modifier: Modifier, onClick: () -> Unit) = Box(
    modifier.size(48.dp).clip(CircleShape).background(Sheet).clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = "Back" }
        .drawBehind {
            val tip = Offset(size.width * 0.41f, size.height / 2)
            val arm = size.width * 0.15f
            for (y in listOf(-arm, arm)) drawLine(Ink, tip, tip + Offset(arm, y), 2.5.dp.toPx(), StrokeCap.Round)
        },
    Alignment.Center,
) {}
