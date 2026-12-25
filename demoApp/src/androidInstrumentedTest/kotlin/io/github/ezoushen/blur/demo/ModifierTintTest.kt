package io.github.ezoushen.blur.demo

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.cmp.BlurBlendMode
import io.github.ezoushen.blur.cmp.BlurGradientType
import io.github.ezoushen.blur.cmp.backdropBlur
import io.github.ezoushen.blur.cmp.backdropBlurSource
import io.github.ezoushen.blur.cmp.contentBlur
import io.github.ezoushen.blur.cmp.rememberBackdropBlurState
import kotlin.math.abs
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What the blur modifiers draw is checked on the screen, over a flat picture that a blur leaves as it is. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class ModifierTintTest {
    private val mode = mutableStateOf(BlurBlendMode.Normal)
    private val progress = mutableStateOf(1f)
    private val tinted = mutableStateOf(true)

    @Test
    fun backdropBlurTintsWithEachBlendMode() {
        show {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().backdropBlurSource(state).background(PICTURE))
                Box(Modifier.fillMaxSize().backdropBlur(state, 25.dp, tint = TINT, tintBlendMode = mode.value))
            }
        }
        forEachMode { assertScreenShows(BLENDED.getValue(it), "backdropBlur in $it") }
    }

    @Test
    fun aGradientBlurTintsWithEachBlendModeAndTheTintFadesWithTheBlur() {
        show {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().backdropBlurSource(state).background(PICTURE))
                val gradient = BlurGradientType.verticalTopToBottom()
                Box(Modifier.fillMaxSize().padding(top = 80.dp, bottom = 60.dp).backdropBlur(state, 25.dp, gradient, tint = TINT, tintBlendMode = mode.value))
            }
        }
        forEachMode {
            // The gradient is at full strength at the top and gone at the bottom, clear of the system bars.
            val screen = screenshot()
            assertNear(BLENDED.getValue(it), screen.atDp(84f), "top of a gradient in $it")
            assertNear(PICTURE, screen.atDp(-64f), "bottom of a gradient in $it")
        }
    }

    @Test
    fun contentBlurTintsWithEachBlendMode() {
        show { Box(Modifier.fillMaxSize().contentBlur(25.dp, TINT, mode.value) { progress.value }.background(PICTURE)) }
        forEachMode { assertScreenShows(BLENDED.getValue(it), "contentBlur in $it") }
    }

    @Test
    fun theTintOfAContentBlurIsItsAlphaTimesProgress() {
        show { Box(Modifier.fillMaxSize().contentBlur(25.dp, TINT, mode.value) { progress.value }.background(PICTURE)) }
        forEachMode(BlurBlendMode.Normal, BlurBlendMode.Multiply, BlurBlendMode.Difference) {
            // Up to 0.1 the blur is still being mixed in, so the tint has to be right there too.
            for (p in listOf(0f, 0.03f, 0.1f, 0.5f)) {
                onMain { progress.value = p }
                assertScreenShows(expected(it, progress = p), "$it at progress $p")
            }
        }
    }

    @Test
    fun aSeeThroughContentBlurShowsAsMuchOfWhatIsUnderItAsWithoutTheTint() {
        show {
            Box(Modifier.fillMaxSize().background(Color.White)) {
                Box(Modifier.fillMaxSize().contentBlur(25.dp, TINT, mode.value).background(PICTURE.copy(alpha = 0.5f)))
            }
        }
        forEachMode { assertScreenShows(expected(it, coverage = 0.5f), "half see-through content in $it") }
    }

    @Test
    fun anUnclippedContentBlurTintsOnlyWhatItCovers() {
        show {
            Box(Modifier.fillMaxSize().background(Color.White), contentAlignment = Alignment.Center) {
                val blur = if (tinted.value) {
                    Modifier.contentBlur(25.dp, TINT, mode.value, clip = false)
                } else {
                    Modifier.contentBlur(25.dp, clip = false)
                }
                Box(Modifier.size(200.dp).then(blur).background(PICTURE))
            }
        }
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        forEachMode {
            onMain { tinted.value = false }
            Thread.sleep(600)
            val plain = screenshot()
            onMain { tinted.value = true }
            Thread.sleep(600)
            val tintedScreen = screenshot()
            // Out from the middle of the edge, the blur has spread and covers the white only in part.
            for (dp in listOf(60f, 92f, 100f, 108f, 120f)) {
                val x = (plain.width / 2 + dp * density).toInt()
                val y = plain.height / 2
                val without = Color(plain.getPixel(x, y))
                // The blue channel has the most room between the picture and the white.
                val coverage = ((1f - without.blue) / (1f - PICTURE.blue)).coerceIn(0f, 1f)
                assertNear(expected(it, coverage), Color(tintedScreen.getPixel(x, y)), "unclipped in $it, $dp dp out")
            }
        }
        onMain { tinted.value = true }
    }

    /** The tint over [PICTURE] as W3C source-atop gives it: where the picture is see-through the tint is only partly blended. */
    private fun expected(mode: BlurBlendMode, coverage: Float = 1f, progress: Float = 1f): Color {
        // Half transparent, so what the table gives is the middle of the picture and the fully blended colour.
        val blended = BLENDED.getValue(mode)
        fun channel(picture: Float, tinted: Float, tint: Float): Float {
            val full = (2 * tinted - picture).coerceIn(0f, 1f)
            val under = (1 - coverage) * tint + coverage * full
            val shown = TINT.alpha * progress * under + (1 - TINT.alpha * progress) * picture
            return (1 - coverage) + coverage * shown
        }
        return Color(
            channel(PICTURE.red, blended.red, TINT.red),
            channel(PICTURE.green, blended.green, TINT.green),
            channel(PICTURE.blue, blended.blue, TINT.blue),
        )
    }

    private fun show(content: @Composable () -> Unit) {
        mode.value = BlurBlendMode.Normal
        ActivityScenario.launch(ComponentActivity::class.java).onActivity { activity ->
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            WindowCompat.setDecorFitsSystemWindows(activity.window, false)
            activity.setContent(content = content)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(800)
    }

    private fun forEachMode(vararg modes: BlurBlendMode = BlurBlendMode.entries.toTypedArray(), check: (BlurBlendMode) -> Unit) {
        for (m in modes) {
            onMain { mode.value = m }
            check(m)
        }
    }

    private fun onMain(change: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(change)

    private fun screenshot(): Bitmap {
        Thread.sleep(300)
        return requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            .copy(Bitmap.Config.ARGB_8888, false)
    }

    /** In the middle of the screen, [y] dp from the top, or from the bottom if negative. */
    private fun Bitmap.atDp(y: Float): Color {
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        return Color(getPixel(width / 2, if (y >= 0) (y * density).toInt() else height + (y * density).toInt()))
    }

    private fun assertNear(expected: Color, actual: Color, message: String) = assertTrue(
        listOf(expected.red - actual.red, expected.green - actual.green, expected.blue - actual.blue).all { abs(it) <= 5 / 255f },
        "$message: expected ${expected.bytes()}, got ${actual.bytes()}",
    )

    private fun Color.bytes() = listOf(red, green, blue).map { (it * 255).toInt() }
}
