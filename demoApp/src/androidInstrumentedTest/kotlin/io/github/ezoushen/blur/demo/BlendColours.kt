package io.github.ezoushen.blur.demo

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.cmp.BlurBlendMode
import kotlin.math.abs
import kotlin.test.assertTrue

/** A flat picture and a half transparent tint over it: a blur leaves the picture as it is, so only the tint shows. */
internal val PICTURE = Color(204, 102, 51)
internal val TINT = Color(0.4f, 0.6f, 0.9f, 0.5f)

/** What the blend formulas of the W3C compositing specification give for [TINT] over [PICTURE]. */
internal val BLENDED = mapOf(
    BlurBlendMode.Normal to Color(153, 128, 140),
    BlurBlendMode.ColorDodge to Color(230, 178, 153),
    BlurBlendMode.ColorBurn to Color(166, 51, 40),
    BlurBlendMode.Multiply to Color(143, 82, 48),
    BlurBlendMode.Screen to Color(214, 148, 143),
    BlurBlendMode.Overlay to Color(199, 112, 71),
    BlurBlendMode.SoftLight to Color(200, 108, 76),
    BlurBlendMode.HardLight to Color(184, 117, 133),
    BlurBlendMode.Darken to Color(153, 102, 51),
    BlurBlendMode.Lighten to Color(204, 128, 140),
    BlurBlendMode.Difference to Color(153, 76, 115),
    BlurBlendMode.Exclusion to Color(173, 117, 120),
)

/**
 * Waits for the screen to be [expected] in its middle and at its left and right edge, as some blurs arrive a few frames
 * late. At an edge, a blur can draw in what lies outside the picture.
 */
internal fun assertScreenShows(expected: Color, message: String) {
    val end = System.currentTimeMillis() + 2_000
    var shown = samples()
    while (shown.any { !it.isNear(expected) } && System.currentTimeMillis() < end) shown = samples()
    assertTrue(shown.all { it.isNear(expected) }, "$message: expected ${expected.describe()}, got ${shown.map { it.describe() }}")
}

private fun samples(): List<Color> {
    val screen = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        .copy(Bitmap.Config.ARGB_8888, false)
    return listOf(1, screen.width / 2, screen.width - 2).flatMap { x ->
        listOf(0.3f, 0.5f, 0.8f).map { Color(screen.getPixel(x, (screen.height * it).toInt())) }
    }
}

private fun Color.isNear(other: Color) =
    listOf(red - other.red, green - other.green, blue - other.blue).all { abs(it) <= 5 / 255f }

private fun Color.describe() = toArgb().let { "(${AndroidColor.red(it)}, ${AndroidColor.green(it)}, ${AndroidColor.blue(it)})" }
