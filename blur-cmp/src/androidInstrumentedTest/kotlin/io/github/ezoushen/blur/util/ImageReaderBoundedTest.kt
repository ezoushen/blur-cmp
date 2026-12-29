package io.github.ezoushen.blur.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class ImageReaderBoundedTest {
    @Test
    fun returnsTheNewestImageThenNothing() {
        val usage = HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT
        val reader = ImageReader.newInstance(64, 64, PixelFormat.RGBA_8888, 4, usage)
        val renderer = HardwareRenderer()
        val node = RenderNode("bounded").apply { setPosition(0, 0, 64, 64) }
        renderer.setContentRoot(node)
        renderer.setSurface(reader.surface)
        try {
            draw(renderer, node, Color.RED)
            draw(renderer, node, Color.GREEN)
            draw(renderer, node, Color.BLUE)

            val latest = reader.acquireLatestImageBounded()
            assertNotNull(latest)
            val bitmap = latest.hardwareBuffer?.use {
                Bitmap.wrapHardwareBuffer(it, ColorSpace.get(ColorSpace.Named.SRGB))
            }
            assertNotNull(bitmap)
            val pixel = bitmap.copy(Bitmap.Config.ARGB_8888, false).getPixel(32, 32)
            latest.close()
            assertTrue(
                abs(Color.red(pixel) - Color.red(Color.BLUE)) < 12 && Color.green(pixel) < 12 &&
                    abs(Color.blue(pixel) - Color.blue(Color.BLUE)) < 12,
                "expected the newest blue frame, got ${Integer.toHexString(pixel)}",
            )
            assertNull(reader.acquireLatestImageBounded())
        } finally {
            renderer.destroy()
            reader.close()
        }
    }

    private fun draw(renderer: HardwareRenderer, node: RenderNode, color: Int) {
        val canvas: Canvas = node.beginRecording()
        canvas.drawRect(0f, 0f, 64f, 64f, Paint().apply { setColor(color) })
        node.endRecording()
        renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
    }
}
