package io.github.ezoushen.blur.cmp

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.IntSize

/**
 * Draws the default paths of [contentBlur] and [backdropBlur], once each, so that the GPU programs behind them are
 * compiled before a screen needs them. Opt-in [GradientBlurMode.Layered] on iOS and Android 13+ is not rehearsed so
 * apps using the default do not pay extra warm-up.
 *
 * The system compiles a program when it is first drawn with and holds up the frame until it is done. After an install
 * or an update that takes several of them, and on an older phone most of a second. Compiled once, they are kept.
 */
internal class LayerBlurRehearsal(private val graphicsContext: GraphicsContext, private val text: TextLayoutResult) {
    private val contentPainters = mutableListOf<ContentBlurPainter>()
    private val backdropPainters = mutableListOf<BackdropBlurPainter>()

    private val image = ImageBitmap(8, 8)

    /** What screens are made of: iOS needs other programs to draw each of these into a blurred layer than to the screen. */
    private val shapes: List<DrawScope.() -> Unit> = listOf(
        { drawRect(Brush.verticalGradient(listOf(Color.Red, Color.Blue))) },
        { drawCircle(Color.White, radius = size.width / 4) },
        { drawRoundRect(Color.Black, size = size / 3f, cornerRadius = CornerRadius(8f)) },
        { drawImage(image, dstSize = IntSize(40, 40)) },
        { drawText(text) },
    )
    private val picture: DrawScope.() -> Unit = { shapes.forEach { it() } }

    /** To be drawn on an area of [SIZE], those needed most first. */
    val scenes: List<DrawScope.() -> Unit> = listOf(
        content(progress = 1f, clip = true),
        backdrop(BlurGradientType.verticalTopToBottom()),
        backdrop(gradient = null),
        content(progress = 1f, clip = false),
    ) + LIGHT_SIGMAS.flatMap { sigma ->
        val progress = (sigma - blurSigma(0f)) / (HEAVIEST - blurSigma(0f))
        listOf(content(progress, clip = true), content(progress, clip = false))
    }

    /** The first of [scenes], one shape of its picture at a time. */
    fun shapeByShape(): List<DrawScope.() -> Unit> = shapes.map { content(progress = 1f, clip = true, it) }

    fun release() {
        contentPainters.forEach(ContentBlurPainter::release)
        backdropPainters.forEach(BackdropBlurPainter::release)
    }

    // On iOS a recording keeps a layer, not what was in it at the time, so every scene has layers of its own.
    private fun content(progress: Float, clip: Boolean, picture: DrawScope.() -> Unit = this.picture): DrawScope.() -> Unit {
        val painter = ContentBlurPainter(graphicsContext).also(contentPainters::add)
        return { contentBlurStep(progress, RADIUS)?.let { painter.draw(this, HEAVIEST, it, clip, picture = picture) } }
    }

    private fun backdrop(gradient: BlurGradientType?): DrawScope.() -> Unit {
        val painter = BackdropBlurPainter(graphicsContext).also(backdropPainters::add)
        return { painter.draw(this, HEAVIEST, gradient, background = GLASS, tint = GLASS, source = picture) }
    }

    companion object {
        /** No power of two: those fill their textures, and other sizes need programs of their own. */
        val SIZE = IntSize(250, 230)
        private const val RADIUS = 60f
        private val HEAVIEST = blurSigma(RADIUS)
        private val GLASS = Color(0x80FFFFFF)

        /**
         * Where blurs run at full size, Skia has a program of its own for each of these kernel sizes. Reduced copies
         * skip them all; the one light blur they need is mixed into the sharp picture.
         */
        private val LIGHT_SIGMAS = if (blursReducedCopies) listOf(1f) else listOf(3.9f, 3f, 2.3f, 1.6f, 1f, 0.6f)
    }
}
