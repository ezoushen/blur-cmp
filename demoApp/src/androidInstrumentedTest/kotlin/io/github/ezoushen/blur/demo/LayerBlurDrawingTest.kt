package io.github.ezoushen.blur.demo

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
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
@SdkSuppress(minSdkVersion = 31)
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

    private fun screenshotOf(content: @androidx.compose.runtime.Composable () -> Unit): Bitmap =
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.window.setDecorFitsSystemWindows(false)
                activity.setContent {
                    val top = with(LocalDensity.current) { TOP_PX.toDp() }
                    Box(Modifier.fillMaxSize().padding(top = top)) { content() }
                }
            }
            Thread.sleep(800)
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
