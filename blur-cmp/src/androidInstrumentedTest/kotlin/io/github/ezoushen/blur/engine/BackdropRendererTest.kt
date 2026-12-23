package io.github.ezoushen.blur.engine

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class BackdropRendererTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun blursTheEdgeAndKeepsTheFlatAreas() {
        val renderer = onGl { assertNotNull(BackdropRenderers.acquire(context, 200, 400)) }

        val picture = blurredHalves(renderer, 200, 400)

        assertEquals(100, picture.width)
        assertEquals(200, picture.height)
        assertColor(Color.RED, picture.getPixel(5, 100))
        assertColor(Color.BLUE, picture.getPixel(94, 100))
        val edge = picture.getPixel(50, 100)
        assertTrue(Color.red(edge) in 60..200 && Color.blue(edge) in 60..200, "edge ${Integer.toHexString(edge)}")
        onGl { BackdropRenderers.release(renderer) }
    }

    @Test
    fun aReusedRendererFollowsTheNewSize() {
        val first = onGl { assertNotNull(BackdropRenderers.acquire(context, 200, 400)) }
        blurredHalves(first, 200, 400)
        onGl { BackdropRenderers.release(first) }

        val rotated = onGl { assertNotNull(BackdropRenderers.acquire(context, 400, 200)) }
        assertSame(first, rotated)
        val picture = blurredHalves(rotated, 400, 200)

        assertEquals(200, picture.width)
        assertEquals(100, picture.height)
        assertColor(Color.RED, picture.getPixel(5, 50))
        assertColor(Color.BLUE, picture.getPixel(194, 50))
        onGl { BackdropRenderers.release(rotated) }
    }

    @Test
    fun twoOverlaysNeverShareARenderer() {
        val lower = onGl { assertNotNull(BackdropRenderers.acquire(context, 200, 400)) }
        val upper = onGl { assertNotNull(BackdropRenderers.acquire(context, 200, 400)) }

        assertNotSame(lower, upper)

        onGl { BackdropRenderers.release(lower) }
        onGl { BackdropRenderers.release(upper) }
        assertSame(lower, onGl { BackdropRenderers.acquire(context, 200, 400) })
        onGl { BackdropRenderers.release(lower) }
    }

    @Test
    fun aReusedRendererHasNothingToShowUntilItsNextCapture() {
        val renderer = onGl { assertNotNull(BackdropRenderers.acquire(context, 200, 400)) }
        onGl { BackdropRenderers.release(renderer) }
        onGl { renderer.rehearse() }
        Thread.sleep(200)

        val reused = onGl { assertNotNull(BackdropRenderers.acquire(context, 200, 400)) }
        assertSame(renderer, reused)
        assertFalse(onGl { reused.hasInput })
        onGl { BackdropRenderers.release(reused) }
    }

    @Test
    fun aPictureOfTheLastPresentationNeverArrivesInTheNext() {
        val renderer = onGl { assertNotNull(BackdropRenderers.acquire(context, 200, 400)) }
        val arrived = CountDownLatch(1)
        onGl {
            // Posted while the GL thread is busy, so it can only arrive after the next presentation has begun.
            val surface = assertNotNull(renderer.inputSurface)
            surface.unlockCanvasAndPost(surface.lockHardwareCanvas().apply { drawColor(Color.GREEN) })
            renderer.onPosted()
            Thread.sleep(200)
            BackdropRenderers.release(renderer)
            assertSame(renderer, BackdropRenderers.acquire(context, 200, 400))
            renderer.onInput = arrived::countDown
        }

        assertFalse(arrived.await(500, TimeUnit.MILLISECONDS), "a picture of the last presentation arrived")
        assertColor(Color.RED, blurredHalves(renderer, 200, 400).getPixel(5, 100))
        onGl { BackdropRenderers.release(renderer) }
    }

    @Test
    fun aRendererWhoseContextIsLostIsReplaced() {
        val lost = onGl { assertNotNull(BackdropRenderers.acquire(context, 200, 400)) }
        blurredHalves(lost, 200, 400)
        onGl { lost.blur.release() }
        onGl { BackdropRenderers.release(lost) }

        val fresh = onGl { assertNotNull(BackdropRenderers.acquire(context, 200, 400)) }
        assertNotSame(lost, fresh)
        assertColor(Color.RED, blurredHalves(fresh, 200, 400).getPixel(5, 100))
        onGl { BackdropRenderers.release(fresh) }
    }

    @Test
    fun aRendererThatCannotBeCreatedIsReportedAsMissing() {
        val broken = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = throw IllegalStateException("broken")
        }
        // Takes the idle renderer, so the calls below have to create one.
        val taken = onGl { assertNotNull(BackdropRenderers.acquire(context, 200, 400)) }

        assertNull(onGl { BackdropRenderers.acquire(broken, 200, 400) })
        val prewarmed = CompletableFuture<Boolean>()
        BackdropRenderers.prewarm(broken, prewarmed::complete)
        assertFalse(prewarmed.get(5, TimeUnit.SECONDS))

        onGl { BackdropRenderers.release(taken) }
    }

    private fun blurredHalves(renderer: BackdropRenderer, width: Int, height: Int): Bitmap {
        val arrived = CountDownLatch(1)
        onGl { renderer.onInput = arrived::countDown }
        val surface = assertNotNull(renderer.inputSurface)
        val canvas = surface.lockHardwareCanvas()
        canvas.drawColor(Color.RED)
        canvas.clipRect(width / 2 / CAPTURE_DOWNSCALE, 0, width, height)
        canvas.drawColor(Color.BLUE)
        surface.unlockCanvasAndPost(canvas)
        renderer.onPosted()
        assertTrue(arrived.await(5, TimeUnit.SECONDS), "capture never arrived")
        return onGl {
            assertNotNull(renderer.render(width / 4, height / 4, 10f)).use {
                it.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            }
        }
    }

    private fun assertColor(expected: Int, actual: Int) = assertTrue(
        abs(Color.red(expected) - Color.red(actual)) < 12 && abs(Color.blue(expected) - Color.blue(actual)) < 12,
        "expected ${Integer.toHexString(expected)}, got ${Integer.toHexString(actual)}",
    )

    private fun <T> onGl(block: () -> T): T {
        val task = FutureTask(block)
        val handler: Handler = BackdropRenderers.handler
        handler.post(task)
        return task.get(10, TimeUnit.SECONDS)
    }
}
