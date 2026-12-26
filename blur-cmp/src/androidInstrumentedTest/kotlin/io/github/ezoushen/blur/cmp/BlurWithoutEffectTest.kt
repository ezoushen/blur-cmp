package io.github.ezoushen.blur.cmp

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.engine.BackdropTestActivity
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.system.measureNanoTime
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.runner.RunWith

/** How Android 10 and 11 blur, on any device. Every picture here is a single frame, drawn into a buffer. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class BlurWithoutEffectTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val activity = instrumentation.startActivitySync(
        Intent(instrumentation.targetContext, BackdropTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    ) as BackdropTestActivity
    private val graphicsContext = GraphicsContext(activity.root)
    private val hadEffect = usesBlurEffect

    private val root = RenderNode("window").apply { setPosition(0, 0, WIDTH, HEIGHT) }
    private val target = ImageReader.newInstance(
        WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2,
        HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
    )
    private val renderer = HardwareRenderer().apply {
        setContentRoot(root)
        setSurface(target.surface)
        start()
    }

    @BeforeTest
    fun blurWithoutEffect() { usesBlurEffect = false }

    @AfterTest
    fun finish() {
        usesBlurEffect = hadEffect
        renderer.destroy()
        target.close()
        instrumentation.runOnMainSync(activity::finish)
    }

    @Test
    fun anEvenBlurComesCloseToAGaussian() {
        val painter = BackdropBlurPainter(graphicsContext)
        for (sigma in listOf(2f, 3.9f, 4.25f, 8f, 27f, 69f)) {
            val picture = frame { painter.draw(this, sigma, null, Color.Unspecified, Color.Unspecified, source = halves) }
            for (x in 0 until WIDTH step 7) {
                val expected = 255 * (1 - normal((x + 0.5f - WIDTH / 2) / sigma))
                assertNear(expected, red(picture, x), 14f, "sigma $sigma at $x")
            }
        }
    }

    @Test
    fun aBlurShowsItsSourceAsItIsInTheSameFrame() {
        val source = graphicsContext.createGraphicsLayer()
        val even = BackdropBlurPainter(graphicsContext)
        val gradient = BackdropBlurPainter(graphicsContext)
        val content = ContentBlurPainter(graphicsContext)
        val step = requireNotNull(contentBlurStep(1f, 60f))
        val blurs = listOf<DrawScope.() -> Unit>(
            { even.draw(this, 20f, null, Color.Unspecified, Color.Unspecified) { drawLayer(source) } },
            { gradient.draw(this, 69f, FADE, Color.Unspecified, Color.Unspecified) { drawLayer(source) } },
            { content.draw(this, step.sigma, step, clip = true) { drawLayer(source) } },
        )
        for ((i, blur) in blurs.withIndex()) {
            record { source.record { drawRect(Color.Red) }; blur() }
            assertNear(255f, red(drawn(), WIDTH / 2), 4f, "blur $i, first frame")
            // Only the source is drawn again, as when a list scrolls under a bar.
            instrumentation.runOnMainSync {
                CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(RenderNode("none").beginRecording()), SIZE) {
                    source.record { drawRect(Color.Black) }
                }
            }
            assertNear(0f, red(drawn(), WIDTH / 2), 4f, "blur $i, the frame its source turned black in")
        }
    }

    @Test
    fun aFlatPictureKeepsItsColourUpToTheEdges() {
        val painter = BackdropBlurPainter(graphicsContext)
        val content = ContentBlurPainter(graphicsContext)
        val flat: DrawScope.() -> Unit = { drawRect(FLAT, size = SIZE) }
        for (sigma in listOf(5f, 27f, 69f)) {
            assertFlat("even $sigma", 4f) { painter.draw(this, sigma, null, Color.Unspecified, Color.Unspecified, source = flat) }
            // In its first rows, the shares of a strong gradient add up to a little less than one.
            assertFlat("gradient $sigma", 7f) { painter.draw(this, sigma, FADE, Color.Unspecified, Color.Unspecified, source = flat) }
        }
        for (progress in listOf(0.1f, 0.5f, 1f)) {
            val step = requireNotNull(contentBlurStep(progress, 69f))
            assertFlat("content $progress", 4f) { content.draw(this, blurSigma(69f), step, clip = true, picture = flat) }
        }
    }

    /** The system goes through all layers of a frame first, and through one again for each place it is drawn in. */
    @Test
    fun blursWithinEachOtherAreDrawnWithoutDelay() {
        val rows = List(100) { graphicsContext.createGraphicsLayer() }
        val bar = BackdropBlurPainter(graphicsContext)
        val sheet = BackdropBlurPainter(graphicsContext)
        val screen = ContentBlurPainter(graphicsContext)
        val step = requireNotNull(contentBlurStep(1f, 60f))
        val fastest = List(5) { i ->
            val list: DrawScope.() -> Unit = {
                for (row in rows) {
                    row.record { drawRect(if (i % 2 == 0) Color.Red else Color.Black) }
                    drawLayer(row)
                }
            }
            record {
                screen.draw(this, step.sigma, step, clip = true) {
                    sheet.draw(this, 69f, FADE, Color.Unspecified, Color.Unspecified) {
                        bar.draw(this, 69f, FADE, Color.Unspecified, Color.Unspecified, source = list)
                    }
                }
            }
            measureNanoTime { drawn() } / 1_000_000
        }.min()
        assertTrue(fastest < 100, "a frame took $fastest ms")
    }

    private fun assertFlat(name: String, tolerance: Float, blur: DrawScope.() -> Unit) {
        // Anything less than opaque would let the white through.
        val picture = frame { drawRect(Color.White); blur() }
        for (x in listOf(0, 1, WIDTH / 2, WIDTH - 2, WIDTH - 1)) for (y in 0 until HEIGHT) {
            val pixel = Color(picture.getPixel(x, y))
            assertNear(FLAT.red * 255, pixel.red * 255, tolerance, "$name, red at $x, $y")
            assertNear(FLAT.green * 255, pixel.green * 255, tolerance, "$name, green at $x, $y")
            assertNear(FLAT.blue * 255, pixel.blue * 255, tolerance, "$name, blue at $x, $y")
        }
    }

    @Test
    fun aSeeThroughPictureKeepsItsOpacity() {
        val painter = BackdropBlurPainter(graphicsContext)
        for (gradient in listOf(null, FADE)) {
            val picture = frame {
                painter.draw(this, 69f, gradient, Color.White, Color.Unspecified) { drawRect(Color.Black.copy(alpha = 0.5f), size = SIZE) }
            }
            for (y in 0 until HEIGHT) assertNear(127.5f, red(picture, WIDTH / 2, y), 4f, "$gradient at $y")
        }
    }

    @Test
    fun aGradientEndsSharp() {
        val painter = BackdropBlurPainter(graphicsContext)
        val picture = frame { painter.draw(this, 69f, FADE, Color.Unspecified, Color.Unspecified, source = halves) }
        val widths = listOf(2, HEIGHT / 3, HEIGHT * 2 / 3, HEIGHT - 1).map { y ->
            (0 until WIDTH).count { red(picture, it, y) in 13f..242f }
        }
        assertTrue(widths == widths.sortedDescending() && widths.first() > 100 && widths.last() <= 4, "edge widths $widths")
    }

    @Test
    fun withoutClipABlurSpreadsPastItsBounds() {
        val painter = ContentBlurPainter(graphicsContext)
        val step = requireNotNull(contentBlurStep(1f, 60f))
        val picture = frame {
            drawRect(Color.Black)
            inset(100f, 100f) { painter.draw(this, step.sigma, step, clip = false) { drawRect(Color.Red) } }
        }
        // Halfway through the edge, half of what lies around it is red.
        assertNear(127f, red(picture, 100, HEIGHT / 2), 25f, "at the edge")
        assertTrue(red(picture, 80, HEIGHT / 2) in 40f..110f, "past the edge: ${red(picture, 80, HEIGHT / 2)}")
        assertNear(0f, red(picture, 1, HEIGHT / 2), 4f, "far from it")
    }

    @Test
    fun aGrowingBlurChangesItsCopyUnnoticed() {
        val painter = ContentBlurPainter(graphicsContext)
        val stripes: DrawScope.() -> Unit = {
            drawRect(Color.Black)
            for (x in 0 until WIDTH step 50) drawRect(Color.Red, Offset(x.toFloat(), 0f), Size(22f, size.height))
        }
        for (sigma in listOf(24f, 48f)) {
            val (before, after) = listOf(sigma - 0.1f, sigma + 0.1f).map {
                frame { painter.draw(this, 69f, ContentBlurStep(it, 0.25f, 1f), clip = true, picture = stripes) }
            }
            // Along the edges a copy repeats its outermost pixel, which covers more of the picture the smaller the copy is.
            for (x in 96 until WIDTH - 96) assertNear(red(before, x), red(after, x), 10f, "sigma $sigma at $x")
        }
    }

    private val halves: DrawScope.() -> Unit = {
        drawRect(Color.Red, size = SIZE)
        drawRect(Color.Black, Offset(WIDTH / 2f, 0f), SIZE)
    }

    private fun frame(draw: DrawScope.() -> Unit): Bitmap {
        record(draw)
        return drawn()
    }

    private fun record(draw: DrawScope.() -> Unit) = instrumentation.runOnMainSync {
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(root.beginRecording()), SIZE) { draw() }
        root.endRecording()
    }

    private fun drawn(): Bitmap {
        instrumentation.runOnMainSync { renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw() }
        return requireNotNull(target.acquireLatestImage()).use { image ->
            requireNotNull(image.hardwareBuffer).use { buffer ->
                requireNotNull(Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB)))
                    .copy(Bitmap.Config.ARGB_8888, false)
            }
        }
    }

    private fun red(picture: Bitmap, x: Int, y: Int = HEIGHT / 2) = android.graphics.Color.red(picture.getPixel(x, y)).toFloat()

    private fun assertNear(expected: Float, actual: Float, tolerance: Float, where: String) =
        assertTrue(abs(expected - actual) <= tolerance, "$where: expected $expected, was $actual")

    /** The share of a Gaussian of sigma 1 that lies below [x]. */
    private fun normal(x: Float): Float {
        var sum = 0.0
        var t = -6.0
        while (t < x) { sum += exp(-t * t / 2) * 0.01; t += 0.01 }
        return (sum / sqrt(2 * Math.PI)).toFloat()
    }

    private companion object {
        const val WIDTH = 600
        const val HEIGHT = 331
        val SIZE = Size(WIDTH.toFloat(), HEIGHT.toFloat())
        val FLAT = Color(0xFF406080)
        val FADE = BlurGradientType.verticalTopToBottom()
    }
}
