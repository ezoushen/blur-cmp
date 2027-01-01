package io.github.ezoushen.blur.cmp

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.engine.BackdropTestActivity
import kotlin.test.AfterTest

/** Draws single frames into a buffer, as the system would draw them to a window. */
abstract class FrameTest {
    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val activity = instrumentation.startActivitySync(
        Intent(instrumentation.targetContext, BackdropTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    ) as BackdropTestActivity
    protected val graphicsContext = GraphicsContext(activity.root)

    private val root = RenderNode("window").apply { setPosition(0, 0, WIDTH, HEIGHT) }
    private val target = ImageReader.newInstance(
        WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2,
        HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
    )
    private val renderer = HardwareRenderer().apply {
        setOpaque(false)
        setContentRoot(root)
        setSurface(target.surface)
        start()
    }

    @AfterTest
    fun finish() {
        renderer.destroy()
        target.close()
        instrumentation.runOnMainSync(activity::finish)
    }

    protected fun frame(draw: DrawScope.() -> Unit): Bitmap {
        record(draw)
        return drawn()
    }

    protected fun record(draw: DrawScope.() -> Unit) = instrumentation.runOnMainSync {
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(root.beginRecording()), SIZE) { draw() }
        root.endRecording()
    }

    protected fun drawn(): Bitmap {
        instrumentation.runOnMainSync { renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw() }
        return requireNotNull(target.acquireLatestImage()).use { image ->
            requireNotNull(image.hardwareBuffer).use { buffer ->
                requireNotNull(Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB)))
                    .copy(Bitmap.Config.ARGB_8888, false)
            }
        }
    }

    protected companion object {
        const val WIDTH = 600
        const val HEIGHT = 331
        val SIZE = Size(WIDTH.toFloat(), HEIGHT.toFloat())
    }
}
