package io.github.ezoushen.blur.cmp

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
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
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.runner.RunWith

/**
 * Verifies the API 29–30 off-thread OpenGL layer blur path for both [Modifier.backdropBlur] and
 * [Modifier.contentBlur]. Uses [forceAsyncLayerBlurForTest] so the API 29–30 engine is also
 * exercised on API 31+ test devices.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class AsyncLayerBlurVerificationTest {

    @BeforeTest
    fun enableAsyncPath() {
        forceAsyncLayerBlurForTest = true
    }

    @AfterTest
    fun restoreDefaultPath() {
        onAsyncLayerBlurCaptureForTest = null
        forceAsyncLayerBlurForTest = false
    }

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
        for (y in 0 until STRIP_PX + 20) {
            assertColor(FLAT, picture.getPixel(picture.width / 2, TOP_PX + y), "row $y")
        }
    }

    @Test
    fun aProgressiveBlurFollowsItsSourceAndEndsSharp() {
        val shift = mutableStateOf(-0.25f)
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
            assertTrue(
                AndroidColor.red(edge) in 85..170 && AndroidColor.blue(edge) in 85..170,
                "row $y: ${Integer.toHexString(edge)}",
            )
        }
        fun edgeWidth(row: Int) = (0 until picture.width).count {
            AndroidColor.red(picture.getPixel(it, TOP_PX + row)) in 13..242
        }
        val widths = listOf(4, STRIP_PX / 3, STRIP_PX * 2 / 3, STRIP_PX - 1).map(::edgeWidth)
        assertTrue(
            widths == widths.sortedDescending() && widths.first() > 100 && widths.last() <= 6,
            "edge widths $widths",
        )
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
        assertTrue(AndroidColor.red(edge) in 85..170 && AndroidColor.blue(edge) in 85..170, Integer.toHexString(edge))
        assertColor(Color.Red, picture.getPixel(picture.width / 2 - 8, TOP_PX + STRIP_PX - 2), "the sharp end")
    }

    @Test
    fun aSeeThroughPictureKeepsItsOpacityAlongAProgressiveBlur() {
        val picture = screenshotOf {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize().background(Color.White)) {
                val hidden = Modifier.drawWithContent {
                    clipRect(0f, 0f, 0f, 0f) { this@drawWithContent.drawContent() }
                }
                Box(hidden.fillMaxSize().backdropBlurSource(state).background(Color.Black.copy(alpha = 0.5f)))
                val height = with(LocalDensity.current) { STRIP_PX.toDp() }
                Box(
                    Modifier.fillMaxWidth().height(height)
                        .backdropBlur(state, 43.dp, BlurGradientType.verticalTopToBottom()),
                )
            }
        }
        for (y in 0 until STRIP_PX) {
            assertColor(Color(0xFF808080), picture.getPixel(picture.width / 2, TOP_PX + y), "row $y")
        }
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
            for (y in 0 until STRIP_PX) {
                assertColor(FLAT, picture.getPixel(picture.width / 2, TOP_PX + y), "progress $progress row $y")
            }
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

    @Test
    fun contentBlurUnclippedBleedsOutsideBounds() {
        val picture = screenshotOf {
            Box(Modifier.fillMaxSize().background(Color.White), contentAlignment = Alignment.Center) {
                Box(Modifier.size(100.dp).contentBlur(20.dp, clip = false).background(Color.Red))
            }
        }
        val cx = picture.width / 2
        val cy = TOP_PX + (picture.height - TOP_PX) / 2
        val center = picture.getPixel(cx, cy)
        assertTrue(AndroidColor.red(center) > 200 && AndroidColor.blue(center) < 120, "center: ${Integer.toHexString(center)}")
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        val halfBoxPx = (50f * density).toInt()
        val justOutside = picture.getPixel(cx, cy + halfBoxPx + 6)
        assertTrue(
            AndroidColor.red(justOutside) > 240 && AndroidColor.blue(justOutside) < 245,
            "expected red bleed outside bounds, got ${Integer.toHexString(justOutside)}",
        )
    }

    @Test
    fun idleScreenPerformsZeroCapturesAfterInitialFrame() {
        val captures = AtomicInteger(0)
        onAsyncLayerBlurCaptureForTest = { captures.incrementAndGet() }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                WindowCompat.setDecorFitsSystemWindows(activity.window, false)
                activity.setContent {
                    val state = rememberBackdropBlurState()
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().backdropBlurSource(state).background(FLAT))
                        Box(Modifier.fillMaxWidth().height(120.dp).backdropBlur(state, 20.dp))
                    }
                }
            }
            Thread.sleep(600)
            val afterSettle = captures.get()
            assertTrue(afterSettle in 1..4, "expected 1..4 initial captures, got $afterSettle")
            Thread.sleep(600)
            val afterIdle = captures.get()
            assertTrue(afterIdle == afterSettle, "expected 0 captures while idle, got ${afterIdle - afterSettle}")
        }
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
            Thread.sleep(800)
            then?.let { change ->
                scenario.onActivity { change() }
                Thread.sleep(400)
            }
            requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
                .copy(Bitmap.Config.ARGB_8888, false)
        }

    private fun assertColor(expected: Color, actual: Int, where: String) = assertTrue(
        abs(AndroidColor.red(actual) - expected.red * 255) <= 4 &&
            abs(AndroidColor.green(actual) - expected.green * 255) <= 4 &&
            abs(AndroidColor.blue(actual) - expected.blue * 255) <= 4,
        "$where: ${Integer.toHexString(actual)}",
    )

    private companion object {
        val FLAT = Color(0xFF406080)
        const val TOP_PX = 300
        const val STRIP_PX = 331
    }
}
