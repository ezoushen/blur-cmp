package io.github.ezoushen.blur.cmp

import android.graphics.Bitmap
import android.graphics.RenderNode
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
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
    fun useOneEffect() {
        usesOneEffect = true
        usesBlurEffect = true
    }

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
        for ((i, gradient) in gradients.withIndex()) for (sigma in listOf(0.5f, 1.5f, 2f, 5f, 12f, 69f)) for (alpha in listOf(1f, 0.5f)) {
            val one = blurred(sigma, gradient, alpha)
            usesOneEffect = false
            val layered = blurred(sigma, gradient, alpha)
            usesOneEffect = true
            var worst = 0
            var total = 0L
            val step = if (sigma < MIN_BLUR_SIGMA) 1 else 3
            var count = 0
            for (x in 0 until WIDTH step step) for (y in 0 until HEIGHT step step) {
                val off = CHANNELS.maxOf { abs((one.getPixel(x, y) shr it and 255) - (layered.getPixel(x, y) shr it and 255)) }
                worst = maxOf(worst, off)
                total += off
                count++
            }
            val mean = total / count.toFloat()
            val limit = if (sigma < MIN_BLUR_SIGMA) 8 else 24
            assertTrue(worst <= limit && mean <= 3, "gradient $i, sigma $sigma, alpha $alpha: off by $worst, $mean on average")
        }
    }

    /** Clipping the top or left (such as a bar sliding out of the window) must not blank the blur. */
    @Test
    fun itKeepsBlurringWhenPartlyClipped() {
        val gradient = BlurGradientType.verticalTopToBottom()
        val whole = blurred(69f, gradient, alpha = 1f)
        for ((left, top) in listOf(0 to 40, 60 to 0, 120 to 120)) {
            lateinit var painter: BackdropBlurPainter
            instrumentation.runOnMainSync { painter = BackdropBlurPainter(graphicsContext) }
            val clipped = frame {
                drawRect(Color.White)
                clipRect(left = left.toFloat(), top = top.toFloat(), right = WIDTH.toFloat(), bottom = HEIGHT.toFloat()) {
                    painter.draw(this, 69f, gradient, Color.Unspecified, Color.Unspecified) { dots(1f) }
                }
            }
            instrumentation.runOnMainSync(painter::release)
            var worst = 0
            for (x in (left + 4) until WIDTH step 6) for (y in (top + 4) until HEIGHT step 6) {
                val off = CHANNELS.maxOf { abs((clipped.getPixel(x, y) shr it and 255) - (whole.getPixel(x, y) shr it and 255)) }
                worst = maxOf(worst, off)
            }
            assertTrue(worst <= 4, "clipped ($left, $top): off by $worst of 255")
        }
    }

    /** A partial redraw of a child node inside the source must update the blur across its halo without blanking. */
    @Test
    fun aPartialSourceUpdateKeepsBlurring() {
        val gradient = BlurGradientType.verticalTopToBottom()
        for ((oneEffect, blurEffect) in listOf(true to true, false to true, false to false)) {
            usesOneEffect = oneEffect
            usesBlurEffect = blurEffect
            val patch = RenderNode("patch").apply { setPosition(WIDTH / 2 - 40, 20, WIDTH / 2 + 40, 100) }
            fun drawPatch(color: Color) = instrumentation.runOnMainSync {
                CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(patch.beginRecording()), Size(80f, 80f)) {
                    drawRect(color)
                }
                patch.endRecording()
            }
            drawPatch(Color.Blue)
            lateinit var painter: BackdropBlurPainter
            instrumentation.runOnMainSync { painter = BackdropBlurPainter(graphicsContext) }
            frame {
                drawRect(Color.White)
                painter.draw(this, 69f, gradient, Color.Unspecified, Color.Unspecified) {
                    drawRect(Color.Black)
                    drawContext.canvas.nativeCanvas.drawRenderNode(patch)
                }
            }
            drawPatch(Color.Red)
            val updated = drawn()
            val full = frame {
                drawRect(Color.White)
                painter.draw(this, 69f, gradient, Color.Unspecified, Color.Unspecified) {
                    drawRect(Color.Black)
                    drawContext.canvas.nativeCanvas.drawRenderNode(patch)
                }
            }
            instrumentation.runOnMainSync(painter::release)
            for ((x, y) in listOf(
                WIDTH / 2 to 60,
                WIDTH / 2 - 50 to 60,
                WIDTH / 2 - 65 to 60,
                WIDTH / 2 + 65 to 60,
                WIDTH / 2 to 125,
            )) {
                val actual = updated.getPixel(x, y)
                val expected = full.getPixel(x, y)
                assertTrue(
                    (expected shr 16 and 255) >= 30 && (expected shr 8 and 255) <= 4 && (expected and 255) <= 4,
                    "oneEffect=$oneEffect blurEffect=$blurEffect expected red halo at ($x,$y), got 0x${expected.toUInt().toString(16)}",
                )
                val off = CHANNELS.maxOf { abs((actual shr it and 255) - (expected shr it and 255)) }
                assertTrue(
                    off <= 4,
                    "oneEffect=$oneEffect blurEffect=$blurEffect at ($x,$y): got 0x${actual.toUInt().toString(16)} expected 0x${expected.toUInt().toString(16)} (off by $off)",
                )
            }
        }
    }

    /** Elements 1 to 3 px wide or high must stay solid instead of turning see-through. */
    @Test
    fun aTinyElementStaysSolid() {
        val gradient = BlurGradientType.verticalTopToBottom()
        for ((w, h) in listOf(1f to 100f, 2f to 100f, 3f to 100f, 100f to 1f, 100f to 2f, 100f to 3f)) {
            lateinit var painter: BackdropBlurPainter
            instrumentation.runOnMainSync { painter = BackdropBlurPainter(graphicsContext) }
            val picture = frame {
                clipRect(0f, 0f, w, h) {
                    CanvasDrawScope().draw(this, layoutDirection, drawContext.canvas, Size(w, h)) {
                        painter.draw(this, 69f, gradient, Color.Unspecified, Color.Unspecified) {
                            drawRect(Color(0xFF204080))
                        }
                    }
                }
            }
            instrumentation.runOnMainSync(painter::release)
            val pixel = picture.getPixel((w / 2).toInt(), (h / 2).toInt())
            val expected = 0xFF204080.toInt()
            val off = CHANNELS.maxOf { abs((pixel shr it and 255) - (expected shr it and 255)) }
            assertTrue(off <= 4, "${w.toInt()}x${h.toInt()}: got 0x${pixel.toUInt().toString(16)}, off by $off")
        }
    }

    /** At radius 0, a gradient blur must still isolate blend modes inside its source from the background beneath it. */
    @Test
    fun aRadiusZeroGradientIsolatesBlendModesInItsSource() {
        val background = Color(0xFF406080)
        lateinit var painter: BackdropBlurPainter
        instrumentation.runOnMainSync { painter = BackdropBlurPainter(graphicsContext) }
        val picture = frame {
            painter.draw(this, blurSigma(0f), BlurGradientType.verticalTopToBottom(), background, Color.Unspecified) {
                drawRect(Color.Transparent, blendMode = BlendMode.Clear)
            }
        }
        instrumentation.runOnMainSync(painter::release)
        val pixel = picture.getPixel(WIDTH / 2, HEIGHT / 2)
        val expected = 0xFF406080.toInt()
        val off = CHANNELS.maxOf { abs((pixel shr it and 255) - (expected shr it and 255)) }
        assertTrue(off <= 4, "radius 0 Clear punched through background: got 0x${pixel.toUInt().toString(16)}, off by $off")
    }

    /** Colors that are mixed too late reach into the strong blur as streaks. */
    @Test
    fun strongColorsLeaveNoStreaks() {
        val picture = blurred(sigma = 120f, BlurGradientType.verticalTopToBottom { it * it * (3 - 2 * it) }, alpha = 1f)
        val row = (60 until WIDTH - 60).map { picture.getPixel(it, 150) }
        val streaks = CHANNELS.take(3).maxOf { c -> row.maxOf { it shr c and 255 } - row.minOf { it shr c and 255 } }
        assertTrue(streaks <= 4, "$streaks of 255")
    }

    /** Opting into [GradientBlurMode.Layered] uses the layered path on Android 13+ and switches cleanly on one painter. */
    @Test
    fun layeredGradientModeUsesLayeredPathAndSwitchesCleanly() {
        val gradient = BlurGradientType.spotlight()
        usesOneEffect = false
        val referenceLayered = blurred(sigma = 69f, gradient, alpha = 1f)
        usesOneEffect = true
        val referenceTwoPass = blurred(sigma = 69f, gradient, alpha = 1f)

        lateinit var painter: BackdropBlurPainter
        instrumentation.runOnMainSync { painter = BackdropBlurPainter(graphicsContext) }
        val firstTwoPass = frame {
            painter.draw(this, 69f, gradient, Color.Unspecified, Color.Unspecified, gradientMode = GradientBlurMode.TwoPass) { dots(1f) }
        }
        val switchedLayered = frame {
            painter.draw(this, 69f, gradient, Color.Unspecified, Color.Unspecified, gradientMode = GradientBlurMode.Layered) { dots(1f) }
        }
        val switchedTwoPass = frame {
            painter.draw(this, 69f, gradient, Color.Unspecified, Color.Unspecified, gradientMode = GradientBlurMode.TwoPass) { dots(1f) }
        }
        instrumentation.runOnMainSync(painter::release)

        fun maxDiff(a: Bitmap, b: Bitmap): Int {
            var worst = 0
            for (x in 0 until WIDTH step 3) for (y in 0 until HEIGHT step 3) {
                val off = CHANNELS.maxOf { abs((a.getPixel(x, y) shr it and 255) - (b.getPixel(x, y) shr it and 255)) }
                worst = maxOf(worst, off)
            }
            return worst
        }

        val layeredDiff = maxDiff(switchedLayered, referenceLayered)
        val twoPassDiff = maxDiff(switchedTwoPass, referenceTwoPass)
        val modeDiff = maxDiff(switchedLayered, firstTwoPass)
        assertTrue(layeredDiff <= 2, "Layered mode differed from layered reference by $layeredDiff of 255")
        assertTrue(twoPassDiff <= 2, "Switched TwoPass differed from fresh TwoPass by $twoPassDiff of 255")
        assertTrue(modeDiff >= 6, "Expected TwoPass and Layered outputs to differ, got only $modeDiff of 255")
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
        // Integer-pixel 1 px line so half-size downsampling softens it noticeably at light sigmas across all three gradients.
        drawRect(Color.Black, Offset(0f, (HEIGHT / 2).toFloat()), Size(size.width, 1f), alpha = alpha)
        for (i in 0 until 12) drawCircle(COLORS[i % COLORS.size], radius = 20f, Offset(25f + i * 50, size.height - 50), alpha = alpha)
    }

    private companion object {
        val CHANNELS = listOf(16, 8, 0, 24)
        val COLORS = listOf(Color(0xFF2020D0), Color(0xFFD02060), Color(0xFF20C040), Color(0xFFE07020))
    }
}
