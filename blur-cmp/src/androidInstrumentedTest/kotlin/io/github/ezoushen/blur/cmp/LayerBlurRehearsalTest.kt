package io.github.ezoushen.blur.cmp

import android.content.Intent
import android.os.SystemClock
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.engine.BackdropTestActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class LayerBlurRehearsalTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val activity = instrumentation.startActivitySync(
        Intent(instrumentation.targetContext, BackdropTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    ) as BackdropTestActivity
    private val scope = MainScope()

    @AfterTest
    fun finish() {
        scope.cancel()
        instrumentation.runOnMainSync(activity::finish)
    }

    @Test
    fun noWindowWaitsWhileEveryBlurIsDrawn() {
        val fonts = createFontFamilyResolver(activity)
        val text = TextMeasurer(fonts, Density(1f), LayoutDirection.Ltr).measure("Aa")
        val rehearsal = scope.launch { rehearseLayerBlurs(activity.root, GraphicsContext(activity.root), text) }
        var slowest = 0L
        while (rehearsal.isActive) slowest = maxOf(slowest, drawFrame())
        slowest = maxOf(slowest, drawFrame())

        assertTrue(slowest < 1_000, "a frame took $slowest ms")
    }

    @Test
    fun fastAnimationsHaveNoPauseAndSlowOnesDo() {
        val pause = scope.launch { activity.root.awaitPause() }
        drawFrames(every = 16)
        assertFalse(pause.isCompleted, "resumed between two frames of a fast animation")

        drawFrames(every = 70)
        assertTrue(pause.isCompleted, "did not resume between two frames of a slow animation")
    }

    @Test
    fun aStillScreenIsAPause() {
        val pause = scope.launch { activity.root.awaitPause() }
        Thread.sleep(500)

        assertTrue(pause.isCompleted)
    }

    private fun drawFrames(every: Long) = repeat(20) {
        instrumentation.runOnMainSync(activity.root::invalidate)
        Thread.sleep(every)
    }

    private fun drawFrame(): Long {
        val drawn = CountDownLatch(1)
        val start = SystemClock.uptimeMillis()
        instrumentation.runOnMainSync {
            activity.root.viewTreeObserver.registerFrameCommitCallback(drawn::countDown)
            activity.root.invalidate()
        }
        drawn.await(10, TimeUnit.SECONDS)
        // Leaves the main thread idle, which the rehearsal waits for.
        Thread.sleep(50)
        return SystemClock.uptimeMillis() - start
    }
}
