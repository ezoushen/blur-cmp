package io.github.ezoushen.blur.demo

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.cmp.BlurGradientType
import io.github.ezoushen.blur.cmp.backdropBlur
import io.github.ezoushen.blur.cmp.backdropBlurSource
import io.github.ezoushen.blur.cmp.contentBlur
import io.github.ezoushen.blur.cmp.rememberBackdropBlurState
import kotlin.math.abs
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The layer blurs run on reduced copies here, unlike on iOS, so their pixels are checked on a device too. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class LayerBlurDrawingTest {
    @Test
    fun aFlatPictureLooksTheSameAlongAProgressiveBlur() {
        val picture = screenshotOf {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().backdropBlurSource(state).background(FLAT))
                val height = with(LocalDensity.current) { STRIP_PX.toDp() }
                Box(
                    Modifier.fillMaxWidth().height(height)
                        .backdropBlur(state, 43.dp, BlurGradientType.verticalTopToBottom()),
                )
            }
        }
        for (y in 0 until STRIP_PX + 20) assertColor(FLAT, picture.getPixel(picture.width / 2, TOP_PX + y), "row $y")
    }

    @Test
    fun aProgressiveBlurFollowsItsSourceAndEndsSharp() {
        val shift = mutableStateOf(-0.25f)
        // Only the layer inside the source moves, so nothing that draws the blur is recorded again.
        val picture = screenshotOf(then = { shift.value = 0f }) {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().backdropBlurSource(state).background(Color.Red)) {
                    Box(
                        Modifier.fillMaxSize().graphicsLayer { translationX = shift.value * size.width }.drawBehind {
                            drawRect(Color.Blue, Offset(size.width / 2, 0f), size)
                        },
                    )
                }
                val height = with(LocalDensity.current) { STRIP_PX.toDp() }
                Box(
                    Modifier.fillMaxWidth().height(height)
                        .backdropBlur(state, 43.dp, BlurGradientType.verticalTopToBottom()),
                )
            }
        }
        val middle = picture.width / 2
        for (y in listOf(4, STRIP_PX / 2)) {
            val edge = picture.getPixel(middle, TOP_PX + y)
            assertTrue(AndroidColor.red(edge) in 90..165 && AndroidColor.blue(edge) in 90..165, "row $y: ${Integer.toHexString(edge)}")
        }
        fun edgeWidth(row: Int) = (0 until picture.width).count { AndroidColor.red(picture.getPixel(it, TOP_PX + row)) in 13..242 }
        val widths = listOf(4, STRIP_PX / 3, STRIP_PX * 2 / 3, STRIP_PX - 1).map(::edgeWidth)
        assertTrue(widths == widths.sortedDescending() && widths.first() > 100 && widths.last() <= 6, "edge widths $widths")
    }

    /** A sharp picture mixed into a strong blur is only fainter, so text under it can still be read. */
    @Test
    fun fineDetailIsGoneWhereverAGradientBlurs() {
        val picture = screenshotOf {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxSize().backdropBlurSource(state).drawBehind {
                        drawRect(Color.White)
                        for (x in 0 until size.width.toInt() step 8) drawRect(Color.Black, Offset(x.toFloat(), 0f), Size(4f, size.height))
                    },
                )
                val height = with(LocalDensity.current) { STRIP_PX.toDp() }
                Box(
                    Modifier.fillMaxWidth().height(height)
                        .backdropBlur(state, 43.dp, BlurGradientType.verticalTopToBottom()),
                )
            }
        }
        val middle = picture.width / 2 - 40..picture.width / 2 + 40
        fun contrast(row: Int) = middle.map { AndroidColor.red(picture.getPixel(it, TOP_PX + row)) }.let { it.max() - it.min() }

        for (row in STRIP_PX / 4..STRIP_PX * 9 / 10 step 10) assertTrue(contrast(row) <= 40, "contrast ${contrast(row)} in row $row")
        assertTrue(contrast(STRIP_PX - 1) > 200, "contrast ${contrast(STRIP_PX - 1)} at the sharp end")
    }

    @Test
    fun anEvenBlurThatTurnsIntoAGradientEndsSharp() {
        val gradient = mutableStateOf<BlurGradientType?>(null)
        val picture = screenshotOf(then = { gradient.value = BlurGradientType.verticalTopToBottom() }) {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxSize().backdropBlurSource(state).drawBehind {
                        drawRect(Color.Red)
                        drawRect(Color.Blue, Offset(size.width / 2, 0f), size)
                    },
                )
                val height = with(LocalDensity.current) { STRIP_PX.toDp() }
                Box(Modifier.fillMaxWidth().height(height).backdropBlur(state, 43.dp, gradient.value))
            }
        }
        val edge = picture.getPixel(picture.width / 2, TOP_PX + 4)
        assertTrue(AndroidColor.red(edge) in 90..165 && AndroidColor.blue(edge) in 90..165, Integer.toHexString(edge))
        assertColor(Color.Red, picture.getPixel(picture.width / 2 - 8, TOP_PX + STRIP_PX - 2), "the sharp end")
    }

    @Test
    fun aBackdropBlurInADialogOverItsSourceShowsOnlyItsContent() {
        val picture = screenshotOf {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize().backdropBlurSource(state).background(Color.Red))
            Dialog(onDismissRequest = {}, DialogProperties(usePlatformDefaultWidth = false)) {
                Box(Modifier.fillMaxSize().backdropBlur(state, 20.dp, tint = Color.White)) {
                    Box(Modifier.fillMaxWidth(0.5f).fillMaxHeight().background(FLAT))
                }
            }
        }
        val row = picture.height / 2
        assertColor(FLAT, picture.getPixel(picture.width / 4, row), "the content")
        val beside = picture.getPixel(picture.width * 3 / 4, row)
        assertTrue(AndroidColor.red(beside) > 60 && AndroidColor.blue(beside) < 20, "not the dimmed source: ${Integer.toHexString(beside)}")
    }

    @Test
    fun aSeeThroughPictureKeepsItsOpacityAlongAProgressiveBlur() {
        val picture = screenshotOf {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize().background(Color.White)) {
                // The source is recorded but clipped away, so the effect is the only one to show it.
                val hidden = Modifier.drawWithContent { clipRect(0f, 0f, 0f, 0f) { this@drawWithContent.drawContent() } }
                Box(hidden.fillMaxSize().backdropBlurSource(state).background(Color.Black.copy(alpha = 0.5f)))
                val height = with(LocalDensity.current) { STRIP_PX.toDp() }
                Box(
                    Modifier.fillMaxWidth().height(height)
                        .backdropBlur(state, 43.dp, BlurGradientType.verticalTopToBottom()),
                )
            }
        }
        for (y in 0 until STRIP_PX) assertColor(Color(0xFF808080), picture.getPixel(picture.width / 2, TOP_PX + y), "row $y")
    }

    @Test
    fun aFlatPictureLooksTheSameUpToTheEdgesOfAContentBlur() {
        for (progress in listOf(0.1f, 1f)) {
            val picture = screenshotOf {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    val height = with(LocalDensity.current) { STRIP_PX.toDp() }
                    Box(Modifier.fillMaxWidth().height(height).contentBlur(25.dp) { progress }.background(FLAT))
                }
            }
            for (y in 0 until STRIP_PX) assertColor(FLAT, picture.getPixel(picture.width / 2, TOP_PX + y), "progress $progress row $y")
            assertColor(Color.White, picture.getPixel(picture.width / 2, TOP_PX + STRIP_PX + 1), "below")
        }
    }

    @Test
    fun contentBlurSoftensAnEdge() {
        val picture = screenshotOf {
            Box(
                Modifier.fillMaxSize().contentBlur(25.dp).drawBehind {
                    drawRect(Color.Red)
                    drawRect(Color.Blue, Offset(size.width / 2, 0f), Size(size.width / 2, size.height))
                },
            )
        }
        val edge = picture.getPixel(picture.width / 2, picture.height / 2)
        assertTrue(AndroidColor.red(edge) in 60..200 && AndroidColor.blue(edge) in 60..200, Integer.toHexString(edge))
        assertColor(Color.Red, picture.getPixel(4, picture.height / 2), "far from the edge")
    }

    private fun screenshotOf(then: (() -> Unit)? = null, content: @androidx.compose.runtime.Composable () -> Unit): Bitmap =
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                WindowCompat.setDecorFitsSystemWindows(activity.window, false)
                activity.setContent {
                    val top = with(LocalDensity.current) { TOP_PX.toDp() }
                    Box(Modifier.fillMaxSize().padding(top = top)) { content() }
                }
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            Thread.sleep(800)
            then?.let { change ->
                scenario.onActivity { change() }
                Thread.sleep(300)
            }
            requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
                .copy(Bitmap.Config.ARGB_8888, false)
        }

    private fun assertColor(expected: Color, actual: Int, where: String) = assertTrue(
        abs(AndroidColor.red(actual) - expected.red * 255) <= 3 &&
            abs(AndroidColor.green(actual) - expected.green * 255) <= 3 &&
            abs(AndroidColor.blue(actual) - expected.blue * 255) <= 3,
        "$where: ${Integer.toHexString(actual)}",
    )

    private companion object {
        val FLAT = Color(0xFF406080)

        /** Clear of the status bar. */
        const val TOP_PX = 300

        /** No multiple of any scale the blur levels run at. */
        const val STRIP_PX = 331
    }
}
