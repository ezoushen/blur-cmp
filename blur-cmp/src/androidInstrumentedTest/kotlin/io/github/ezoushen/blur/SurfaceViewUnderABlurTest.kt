package io.github.ezoushen.blur

import android.graphics.Bitmap
import android.os.Build
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.cmp.BlurGradientType
import io.github.ezoushen.blur.cmp.backdropBlur
import io.github.ezoushen.blur.cmp.backdropBlurSource
import io.github.ezoushen.blur.cmp.contentBlur
import io.github.ezoushen.blur.cmp.rememberBackdropBlurState
import kotlin.test.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A SurfaceView is told where it is once for every place that a blur draws it in. Up to Android 13 two threads do that at
 * once, and the app crashes unless all places are the same.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class SurfaceViewUnderABlurTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val hasSurfaceView = mutableStateOf(true)
    private val y = mutableStateOf(0)
    private val progress = mutableStateOf(1f)

    @Test
    fun underAnEvenBackdropBlur() = assertBlurs { UnderABackdropBlur(gradient = null) }

    @Test
    fun underAGradientBackdropBlur() = assertBlurs { UnderABackdropBlur(BlurGradientType.verticalTopToBottom()) }

    /** As a card that comes in does. */
    @Test
    fun underABackdropBlurThatGrows() = assertBlurs {
        UnderABackdropBlur(gradient = null, Modifier.graphicsLayer { scaleX = progress.value; scaleY = progress.value })
    }

    /** With what it blurs, as a screen that comes in does. */
    @Test
    fun onAScreenThatGrows() = assertBlurs {
        Box(Modifier.graphicsLayer { scaleX = progress.value; scaleY = progress.value }) { UnderABackdropBlur(gradient = null) }
    }

    /** By its layer alone, which places nothing again. */
    @Test
    fun underABackdropBlurThatMoves() = assertBlurs {
        UnderABackdropBlur(gradient = null, Modifier.graphicsLayer { translationY = (1f - progress.value) * 300.7f })
    }

    @Test
    fun inAContentBlur() = assertBlurs { Picture(Modifier.contentBlur(24.dp) { progress.value }) }

    @Composable
    private fun UnderABackdropBlur(gradient: BlurGradientType?, modifier: Modifier = Modifier) {
        val state = rememberBackdropBlurState()
        Box(Modifier.fillMaxSize()) {
            Picture(Modifier.backdropBlurSource(state))
            // Half of an odd size is not a whole number of pixels.
            Box(modifier.size(301.dp, 401.dp).backdropBlur(state, 24.dp, gradient))
        }
    }

    /** Red on the left of [EDGE], white on the right, and a SurfaceView. */
    @Composable
    private fun Picture(modifier: Modifier) {
        Box(modifier.fillMaxSize().background(Color.White)) {
            Box(Modifier.size(EDGE.dp, 900.dp).background(Color.Red))
            if (hasSurfaceView.value) {
                // Up to Android 11 a SurfaceView clears all of the window that it is not kept from.
                AndroidView(::SurfaceView, Modifier.offset { IntOffset(40, y.value) }.size(90.dp, 70.dp).clipToBounds())
            }
        }
    }

    private fun assertBlurs(content: @Composable () -> Unit) {
        ActivityScenario.launch(TestActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                it.setContent(content = content)
            }
            Thread.sleep(800)
            repeat(150) { i ->
                instrumentation.runOnMainSync {
                    y.value = i * 5
                    progress.value = i % 50 / 50f
                }
                Thread.sleep(16)
            }
            instrumentation.runOnMainSync { progress.value = 1f }
            assertEquals(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S, isBlurred(), "blurred with a SurfaceView")

            instrumentation.runOnMainSync { hasSurfaceView.value = false }
            assertEquals(true, isBlurred(), "blurred without one")
        }
    }

    /** Whether some red has spread to the right of [EDGE]. */
    private fun isBlurred(): Boolean {
        Thread.sleep(500)
        val density = instrumentation.targetContext.resources.displayMetrics.density
        val screen = instrumentation.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        return android.graphics.Color.green(screen.getPixel(((EDGE + 5) * density).toInt(), (60 * density).toInt())) < 230
    }

    private companion object {
        const val EDGE = 150
    }
}
