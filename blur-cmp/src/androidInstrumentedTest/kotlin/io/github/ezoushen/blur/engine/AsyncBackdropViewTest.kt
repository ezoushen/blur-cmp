package io.github.ezoushen.blur.engine

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.BlurConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith

/** Paints the left half red and the right half blue. */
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
            view.layoutParams = FrameLayout.LayoutParams(activity.root.width, activity.root.height / 2)
        }
        Thread.sleep(SETTLE_MS)

        val drawn = Bitmap.createBitmap(activity.root.width, activity.root.height / 2, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync { view.draw(Canvas(drawn)) }
        assertRedThenBlue(drawn)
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
        val view = showBackdrop(radius = 0f)
        instrumentation.runOnMainSync { view.live = true }
        Thread.sleep(SETTLE_MS)
        var draws = 0
        instrumentation.runOnMainSync {
            activity.root.addView(object : View(activity) {
                override fun onDraw(canvas: Canvas) { draws++ }
            }.apply { setWillNotDraw(false) }, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        Thread.sleep(SETTLE_MS)

        assertTrue(draws <= 2, "the window was captured $draws times")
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
