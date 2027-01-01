package io.github.ezoushen.blur.cmp

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.runner.RunWith

/** How Android 13 and later blur with a gradient. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class GradientInOneEffectTest : FrameTest() {
    @AfterTest
    fun useOneEffect() { usesOneEffect = true }

    /**
     * Not exactly the same: between two levels the layers mix a lighter and a stronger blur instead of one in between, which
     * strays farther from a Gaussian.
     */
    @Test
    fun itLooksTheSameAsWithALayerForEachLevel() {
        val gradients = listOf(
            BlurGradientType.verticalTopToBottom(),
            BlurGradientType.Linear(startX = 0f, startY = 0f, endX = 1f, endY = 0f, startIntensity = 1f, endIntensity = 0f),
            BlurGradientType.spotlight(),
        )
        for ((i, gradient) in gradients.withIndex()) for (sigma in listOf(2f, 5f, 12f, 69f)) for (alpha in listOf(1f, 0.5f)) {
            val one = blurred(sigma, gradient, alpha)
            usesOneEffect = false
            val layered = blurred(sigma, gradient, alpha)
            usesOneEffect = true
            var worst = 0
            var total = 0L
            for (x in 0 until WIDTH step 3) for (y in 0 until HEIGHT step 3) {
                val off = CHANNELS.maxOf { abs((one.getPixel(x, y) shr it and 255) - (layered.getPixel(x, y) shr it and 255)) }
                worst = maxOf(worst, off)
                total += off
            }
            val mean = total / (WIDTH / 3 * (HEIGHT / 3)).toFloat()
            assertTrue(worst <= 24 && mean <= 3, "gradient $i, sigma $sigma, alpha $alpha: off by $worst, $mean on average")
        }
    }

    /** Colors that are mixed too late reach into the strong blur as streaks. */
    @Test
    fun strongColorsLeaveNoStreaks() {
        val picture = blurred(sigma = 120f, BlurGradientType.verticalTopToBottom { it * it * (3 - 2 * it) }, alpha = 1f)
        val row = (60 until WIDTH - 60).map { picture.getPixel(it, 10) }
        val streaks = CHANNELS.take(3).maxOf { c -> row.maxOf { it shr c and 255 } - row.minOf { it shr c and 255 } }
        assertTrue(streaks <= 4, "$streaks of 255")
    }

    private fun blurred(sigma: Float, gradient: BlurGradientType, alpha: Float): Bitmap {
        lateinit var painter: BackdropBlurPainter
        instrumentation.runOnMainSync { painter = BackdropBlurPainter(graphicsContext) }
        val picture = frame { painter.draw(this, sigma, gradient, Color.Unspecified, Color.Unspecified) { dots(alpha) } }
        instrumentation.runOnMainSync(painter::release)
        return picture
    }

    private fun DrawScope.dots(alpha: Float) {
        drawRect(Color(0xFFE4F0EC), alpha = alpha)
        drawRect(Color.Black, Offset(0f, size.height / 2), Size(size.width, 2f), alpha = alpha)
        for (i in 0 until 12) drawCircle(COLORS[i % COLORS.size], radius = 20f, Offset(25f + i * 50, size.height - 50), alpha = alpha)
    }

    private companion object {
        val CHANNELS = listOf(16, 8, 0, 24)
        val COLORS = listOf(Color(0xFF2020D0), Color(0xFFD02060), Color(0xFF20C040), Color(0xFFE07020))
    }
}
