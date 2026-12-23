package io.github.ezoushen.blur.engine

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.BlurConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith

class BackdropTestActivity : Activity() {
    lateinit var root: FrameLayout

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        )
        root = FrameLayout(this).apply {
            addOnLayoutChangeListener { view, l, t, r, b, _, _, _, _ ->
                view.background = LayerDrawable(arrayOf(ColorDrawable(Color.RED), ColorDrawable(Color.BLUE))).apply {
                    setLayerInset(1, (r - l) / 2, 0, 0, 0)
                }
            }
        }
        setContentView(root)
    }
}

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class AsyncBackdropViewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val activity = instrumentation.startActivitySync(
        Intent(instrumentation.targetContext, BackdropTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    ) as BackdropTestActivity

    @AfterTest
    fun finish() = instrumentation.runOnMainSync(activity::finish)

    @Test
    fun aSoftwareCaptureOfTheWindowStillShowsTheBlur() {
        showBackdrop()

        assertRedThenBlue(softwareCapture())
    }

    @Test
    fun resizingWhileShownBlursTheNewSize() {
        val view = showBackdrop()

        instrumentation.runOnMainSync {
            view.layoutParams = FrameLayout.LayoutParams(activity.root.width / 2, activity.root.height)
        }
        Thread.sleep(SETTLE_MS)

        val drawn = Bitmap.createBitmap(activity.root.width / 2, activity.root.height, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync { view.draw(Canvas(drawn)) }
        // The left half of the window is all red. The old picture squeezed into it would still end in blue.
        assertColor(Color.RED, drawn.getPixel(drawn.width * 7 / 8, drawn.height / 2))
    }

    @Test
    fun everyWindowBelowIsBlurredInOrder() {
        lateinit var dialog: Dialog
        instrumentation.runOnMainSync {
            dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar).apply {
                setContentView(
                    FrameLayout(activity).apply {
                        addView(View(activity).apply { setBackgroundColor(Color.GREEN) }, FrameLayout.LayoutParams(MATCH_PARENT, activity.root.height / 4))
                    },
                )
                window!!.setLayout(MATCH_PARENT, MATCH_PARENT)
                window!!.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
                show()
            }
        }
        Thread.sleep(SETTLE_MS)
        try {
            showBackdrop(listOf(activity.window.decorView, dialog.window!!.decorView))

            val picture = softwareCapture()
            assertRedThenBlue(picture)
            val covered = picture.getPixel(picture.width / 8, picture.height / 8)
            assertTrue(Color.green(covered) > 240 && Color.red(covered) < 15, "covered ${Integer.toHexString(covered)}")
        } finally {
            instrumentation.runOnMainSync(dialog::dismiss)
        }
    }

    @Test
    fun nothingIsCapturedUntilTheLayersBelowAreReady() {
        val ready = CountDownLatch(1)
        lateinit var view: AsyncBackdropView
        instrumentation.runOnMainSync {
            view = AsyncBackdropView(activity, listOf(activity.window.decorView)).apply {
                setConfig(BlurConfig(radius = 16f))
                canCapture = false
                onFirstFrame = ready::countDown
            }
            activity.root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        assertFalse(ready.await(SETTLE_MS, TimeUnit.MILLISECONDS), "captured too early")

        instrumentation.runOnMainSync { view.canCapture = true }

        assertTrue(ready.await(5, TimeUnit.SECONDS), "no blurred frame")
    }

    @Test
    fun anOverlayMountedWithoutBlurIsReadyToBlurAtOnce() {
        val view = showBackdrop(radius = 0f)
        assertSharp(softwareCapture())

        instrumentation.runOnMainSync { view.setConfig(BlurConfig(radius = 16f)) }
        Thread.sleep(SETTLE_MS)

        assertRedThenBlue(softwareCapture())
    }

    @Test
    fun aLiveOverlayCapturesNothingWhileItsBlurIsInvisible() {
        val source = addSource()
        val view = showBackdrop(listOf(source), radius = 0f)
        instrumentation.runOnMainSync { view.live = true }
        Thread.sleep(SETTLE_MS)
        val before = source.captures
        repeat(5) {
            instrumentation.runOnMainSync(view::invalidate)
            Thread.sleep(50)
        }
        assertEquals(before, source.captures)

        instrumentation.runOnMainSync { view.setConfig(BlurConfig(radius = 16f)) }
        Thread.sleep(SETTLE_MS)
        assertTrue(source.captures > before + 2, "a visible live blur was captured ${source.captures - before} times")
    }

    @Test
    fun aFrameOfOtherWindowsIsReportedAsANewFirstFrame() {
        val view = showBackdrop()
        val ready = CountDownLatch(1)

        instrumentation.runOnMainSync {
            view.onFirstFrame = ready::countDown
            view.requestCapture()
        }
        assertFalse(ready.await(SETTLE_MS, TimeUnit.MILLISECONDS), "the same windows were reported twice")

        instrumentation.runOnMainSync { view.sources = listOf(activity.root) }
        assertTrue(ready.await(5, TimeUnit.SECONDS), "no frame of the new window")
    }

    @Test
    fun windowsThatChangeAfterTheFirstCaptureWasRecordedAreCapturedAgain() {
        val first = addSource(Color.TRANSPARENT)
        val ready = CountDownLatch(1)
        lateinit var view: AsyncBackdropView
        instrumentation.runOnMainSync {
            view = AsyncBackdropView(activity, listOf(first)).apply {
                setConfig(BlurConfig(radius = 16f))
                onFirstFrame = ready::countDown
            }
            first.onCaptured = { view.sources = listOf(activity.window.decorView) }
            activity.root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS), "no frame of the new windows")
        assertRedThenBlue(softwareCapture())
    }

    @Test
    fun aLiveBlurThatComesBackNeverShowsTheOldScreen() {
        val source = addSource()
        val view = showBackdrop(listOf(source))
        instrumentation.runOnMainSync { view.setConfig(BlurConfig(radius = 0f)) }
        instrumentation.runOnMainSync { view.live = true }
        Thread.sleep(SETTLE_MS)
        val shown = mutableListOf<Int>()
        instrumentation.runOnMainSync {
            source.color = Color.GREEN
            view.canCapture = false
            view.setConfig(BlurConfig(radius = 16f))
        }
        repeat(10) {
            instrumentation.runOnMainSync { shown += pixelOf(view) }
            Thread.sleep(30)
        }
        instrumentation.runOnMainSync { view.canCapture = true }
        Thread.sleep(SETTLE_MS)

        assertTrue(shown.none { Color.alpha(it) != 0 }, "showed ${shown.map(Integer::toHexString)}")
        instrumentation.runOnMainSync { shown += pixelOf(view) }
        assertTrue(Color.green(shown.last()) > 240, "the fresh capture did not show")
    }

    @Test
    fun aBlurWhoseContextIsLostRecovers() {
        val renderer = onGl { BackdropRenderers.acquire(activity, 200, 400)!!.also(BackdropRenderers::release) }
        val source = addSource()
        val view = showBackdrop(listOf(source))

        source.color = Color.BLUE
        onGl { renderer.blur.release() }
        instrumentation.runOnMainSync { view.setConfig(BlurConfig(radius = 24f)) }
        Thread.sleep(SETTLE_MS)

        assertTrue(BackdropRenderers.available, "one failure gave up")
        instrumentation.runOnMainSync { assertColor(Color.BLUE, pixelOf(view)) }
    }

    @Test
    fun aLiveBlurThatFadesBackInNeverShowsTheOldScreen() {
        val source = addSource()
        val view = showBackdrop(listOf(source))
        instrumentation.runOnMainSync { view.setConfig(BlurConfig(radius = 0f)) }
        instrumentation.runOnMainSync { view.live = true }
        Thread.sleep(SETTLE_MS)
        val shown = mutableListOf<Int>()
        instrumentation.runOnMainSync {
            source.color = Color.GREEN
            view.canCapture = false
            view.setConfig(BlurConfig(radius = 0.5f))
        }
        Thread.sleep(100)
        instrumentation.runOnMainSync { view.setConfig(BlurConfig(radius = 16f)) }
        repeat(5) {
            instrumentation.runOnMainSync { shown += pixelOf(view) }
            Thread.sleep(30)
        }
        instrumentation.runOnMainSync { view.canCapture = true }
        Thread.sleep(SETTLE_MS)

        assertTrue(shown.none { Color.alpha(it) != 0 }, "showed ${shown.map(Integer::toHexString)}")
        instrumentation.runOnMainSync { shown += pixelOf(view) }
        assertTrue(Color.green(shown.last()) > 240, "the fresh capture did not show")
    }

    @Test
    fun newWindowsAreNotReportedWithThePictureOfTheOldOnes() {
        val red = addSource(Color.RED)
        val green = addSource(Color.GREEN)
        val view = showBackdrop(listOf(red))
        Thread.sleep(SETTLE_MS)
        val glIsFree = CountDownLatch(1)
        val captured = CountDownLatch(1)
        val ready = CountDownLatch(1)
        var reported = 0
        BackdropRenderers.handler.post { glIsFree.await(5, TimeUnit.SECONDS) }
        instrumentation.runOnMainSync {
            green.onCaptured = captured::countDown
            view.onFirstFrame = {
                reported = pixelOf(view)
                ready.countDown()
            }
            // Queued ahead of the capture, so it blurs the picture of the old window again.
            view.setConfig(BlurConfig(radius = 24f))
            view.sources = listOf(green)
        }
        assertTrue(captured.await(5, TimeUnit.SECONDS), "the new window was not captured")
        glIsFree.countDown()

        assertTrue(ready.await(5, TimeUnit.SECONDS), "never ready")
        assertTrue(Color.green(reported) > 240, "reported while showing ${Integer.toHexString(reported)}")
    }

    @Test
    fun windowsThatChangeBackBeforeTheirCaptureAreReportedAgain() {
        val red = addSource(Color.RED)
        val green = addSource(Color.GREEN)
        val view = showBackdrop(listOf(red))
        val ready = CountDownLatch(1)

        instrumentation.runOnMainSync {
            view.onFirstFrame = ready::countDown
            view.sources = listOf(green)
            view.sources = listOf(red)
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS), "never ready again")
    }

    @Test
    fun aRadiusSetWhileTheReplacingCaptureIsBlurredIsNotLost() {
        val source = addSource(Color.TRANSPARENT)
        val view = showBackdrop(listOf(activity.window.decorView, source), radius = 24f)
        val expected = blueLeftOfTheEdge(view)
        instrumentation.runOnMainSync { view.setConfig(BlurConfig(radius = 0f)) }
        instrumentation.runOnMainSync { view.live = true }
        Thread.sleep(SETTLE_MS)

        val changed = CountDownLatch(1)
        instrumentation.runOnMainSync {
            source.onCaptured = {
                // Holds the finished frame back, so the radius changes after it was rendered and before it shows.
                Handler(Looper.getMainLooper()).postAtFrontOfQueue {
                    Thread.sleep(200)
                    view.setConfig(BlurConfig(radius = 24f))
                    changed.countDown()
                }
            }
            view.setConfig(BlurConfig(radius = 2f))
            view.live = false
            view.requestCapture()
        }
        assertTrue(changed.await(5, TimeUnit.SECONDS), "not captured")
        Thread.sleep(SETTLE_MS)

        val shown = blueLeftOfTheEdge(view)
        assertTrue(expected > 40 && abs(expected - shown) < 12, "expected $expected, got $shown")
    }

    @Test
    fun aCaptureThatCannotBeReadIsMadeAgain() {
        val renderer = onGl { BackdropRenderers.acquire(activity, 200, 400)!!.also(BackdropRenderers::release) }
        val source = addSource()
        val view = showBackdrop(listOf(source))
        Thread.sleep(SETTLE_MS)
        val captured = CountDownLatch(1)
        source.color = Color.BLUE
        source.onCaptured = captured::countDown
        BackdropRenderers.handler.post {
            captured.await(5, TimeUnit.SECONDS)
            // The capture is posted right after it is drawn. Reading from a released texture throws.
            Thread.sleep(100)
            renderer.input!!.release()
        }
        instrumentation.runOnMainSync(view::requestCapture)
        Thread.sleep(2 * SETTLE_MS)

        assertTrue(BackdropRenderers.available, "one failure gave up")
        instrumentation.runOnMainSync { assertColor(Color.BLUE, pixelOf(view)) }
    }

    /** Its [draw] runs once when it is added, and then once per capture: the window replays its display list. */
    private class Source(activity: Activity, var color: Int) : View(activity) {
        var captures = 0
        var onCaptured: (() -> Unit)? = null

        override fun draw(canvas: Canvas) {
            super.draw(canvas)
            canvas.drawColor(color)
            captures++
            onCaptured?.also { onCaptured = null }?.invoke()
        }
    }

    private fun addSource(color: Int = Color.RED): Source {
        val source = Source(activity, color)
        instrumentation.runOnMainSync {
            activity.root.addView(source, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        Thread.sleep(SETTLE_MS)
        return source
    }

    private fun <T> onGl(block: () -> T): T {
        val task = FutureTask(block)
        BackdropRenderers.handler.post(task)
        return task.get(10, TimeUnit.SECONDS)
    }

    private fun pixelOf(view: View): Int {
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        return picture.getPixel(view.width / 2, view.height / 2)
    }

    private fun showBackdrop(
        sources: List<View> = listOf(activity.window.decorView),
        radius: Float = 16f,
    ): AsyncBackdropView {
        val ready = CountDownLatch(1)
        lateinit var view: AsyncBackdropView
        instrumentation.runOnMainSync {
            view = AsyncBackdropView(activity, sources).apply {
                setConfig(BlurConfig(radius = radius))
                onFirstFrame = ready::countDown
            }
            activity.root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS), "no blurred frame")
        return view
    }

    /** The wider the blur, the more of the blue half reaches the red one. */
    private fun blueLeftOfTheEdge(view: View): Int {
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync { view.draw(Canvas(picture)) }
        return Color.blue(picture.getPixel(view.width / 2 - 20, view.height / 2))
    }

    private fun softwareCapture(): Bitmap {
        val decor = activity.window.decorView
        val picture = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync { decor.draw(Canvas(picture)) }
        return picture
    }

    private fun assertRedThenBlue(picture: Bitmap) {
        val y = picture.height / 2
        assertColor(Color.RED, picture.getPixel(picture.width / 8, y))
        assertColor(Color.BLUE, picture.getPixel(picture.width * 7 / 8, y))
        val edge = picture.getPixel(picture.width / 2, y)
        assertTrue(Color.red(edge) in 40..215 && Color.blue(edge) in 40..215, "edge ${Integer.toHexString(edge)}")
    }

    private fun assertSharp(picture: Bitmap) {
        val y = picture.height / 2
        assertColor(Color.RED, picture.getPixel(picture.width / 2 - 4, y))
        assertColor(Color.BLUE, picture.getPixel(picture.width / 2 + 4, y))
    }

    private fun assertColor(expected: Int, actual: Int) = assertTrue(
        abs(Color.red(expected) - Color.red(actual)) < 12 && abs(Color.blue(expected) - Color.blue(actual)) < 12,
        "expected ${Integer.toHexString(expected)}, got ${Integer.toHexString(actual)}",
    )

    private companion object {
        const val SETTLE_MS = 500L
    }
}
