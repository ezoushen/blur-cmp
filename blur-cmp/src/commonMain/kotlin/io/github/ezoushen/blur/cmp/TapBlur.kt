package io.github.ezoushen.blur.cmp

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Blurs without an effect, for Android 10 and 11, whose layers have none. It draws a reduced copy of the picture onto
 * itself in a few passes. Each pass averages four taps, which are the picture so far moved towards the four corners.
 *
 * These are all layers of the window's own frame. The system draws them again in the frame their picture changes in, so
 * the blur is never behind it.
 *
 * @param passes How far each pass moves its taps, against the others.
 */
internal class TapBlur(private val graphicsContext: GraphicsContext, private val passes: List<Float> = FOUR_PASSES) {
    private val ownCopies = HalvedCopies(graphicsContext)
    private val edged = graphicsContext.createGraphicsLayer()
    private val averages = List(passes.size) { graphicsContext.createGraphicsLayer() }
    private val taps = List(passes.size * TAP_SHARES.size) { graphicsContext.createGraphicsLayer() }

    init {
        (averages + edged).forEach { it.compositingStrategy = CompositingStrategy.Offscreen }
        taps.forEachIndexed { i, tap ->
            tap.compositingStrategy = CompositingStrategy.ModulateAlpha
            // Android cuts this down to a whole number of 255ths, which rounding must not turn into the one below.
            tap.alpha = (TAP_SHARES[i % TAP_SHARES.size] + 0.01f) / 255
        }
    }

    fun release() {
        ownCopies.release()
        (averages + taps + edged).forEach(graphicsContext::releaseGraphicsLayer)
    }

    /** [picture], [size] pixels large, blurred by [sigma]. The layer is smaller than that, to be stretched over all of it. */
    fun record(scope: DrawScope, size: IntSize, sigma: Float, clip: Boolean, picture: DrawScope.() -> Unit): GraphicsLayer {
        val halvings = tapHalvings(sigma)
        ownCopies.record(scope, size, halvings.coerceAtMost(1)..halvings, exact = true, picture)
        return record(scope, ownCopies, sigma, clip)
    }

    /**
     * The picture that [copies] holds at the size for a blur of [sigma], blurred. With [clip] the edges stay as solid as
     * the middle; otherwise the blur fades out towards them.
     */
    fun record(scope: DrawScope, copies: HalvedCopies, sigma: Float, clip: Boolean): GraphicsLayer {
        val halvings = tapHalvings(sigma)
        val copy = copies[halvings]
        val distances = tapDistances(sigma / (1 shl halvings), passes)
        // Each pass reads whole pixels past the edges of what it draws, so those before it draw that much more.
        val margins = distances.indices.map { if (clip) distances.drop(it).sumOf { d -> ceil(d).toInt() } else 0 } + 0
        var last = copy
        if (clip) {
            edged.record(scope, copy.size.grownBy(margins.first())) { drawWithSolidEdges(copy, margins.first()) }
            last = edged
        }
        distances.forEachIndexed { i, distance ->
            val from = last
            // The taps of a pass are added up.
            from.blendMode = BlendMode.Plus
            val taps = taps.subList(i * TAP_SHARES.size, (i + 1) * TAP_SHARES.size)
            for (tap in taps) tap.record(scope, from.size) { drawLayer(from) }
            last = averages[i]
            last.record(scope, copy.size.grownBy(margins[i + 1])) {
                val inset = (margins[i + 1] - margins[i]).toFloat()
                // In turns, or the largest share would pull the picture towards its corner.
                val corners = if (i % 2 == 0) CORNERS else CORNERS.asReversed()
                taps.forEachIndexed { t, tap ->
                    translate(inset + corners[t].x * distance, inset + corners[t].y * distance) { drawLayer(tap) }
                }
            }
        }
        return last
    }

    private fun GraphicsLayer.record(scope: DrawScope, size: IntSize, block: DrawScope.() -> Unit) =
        with(scope) { record(size = size, block = block) }

    /** Draws [copy] with its outermost pixels repeated [margin] times around it. */
    private fun DrawScope.drawWithSolidEdges(copy: GraphicsLayer, margin: Int) {
        for (x in alongEdges(copy.size.width, margin)) for (y in alongEdges(copy.size.height, margin)) {
            clipRect(x.from, y.from, x.to, y.to) {
                translate(x.origin, y.origin) { scale(x.scale, y.scale, Offset.Zero) { drawLayer(copy) } }
            }
        }
    }

    private class Part(val from: Float, val to: Float, val scale: Float, val origin: Float)

    /**
     * The margin before the copy, the copy and the margin after it. The margins show an eighth of a pixel, from the
     * middle of the outermost one inwards. Outwards, Android 10 mixes it with what is next to the copy in its texture.
     */
    private fun alongEdges(length: Int, margin: Int): List<Part> {
        val start = margin.toFloat()
        val end = start + length
        val stretch = 8 * start
        return listOf(
            Part(0f, start, stretch, -0.5f * stretch),
            Part(start, end, 1f, start),
            Part(end, end + start, stretch, end + start - (length - 0.5f) * stretch),
        )
    }

    private fun IntSize.grownBy(margin: Int) = IntSize(width + 2 * margin, height + 2 * margin)

    private companion object {
        val CORNERS = listOf(Offset(-1f, -1f), Offset(1f, 1f), Offset(1f, -1f), Offset(-1f, 1f))
    }
}

/**
 * A picture in ever smaller copies, each half the size of the one before: drawn any smaller, it would lose whole pixels.
 *
 * Android draws a picture again for every layer it is recorded into. This draws it once.
 */
internal class HalvedCopies(private val graphicsContext: GraphicsContext) {
    private val layers = mutableListOf<GraphicsLayer>()

    operator fun get(halvings: Int): GraphicsLayer = layers[halvings]

    /**
     * Draws [picture], [size] pixels large, into the first copy of [halvings], and each of the others from the one before.
     *
     * Half of an odd size is not a whole number of pixels, and the copy then skips some: under a strong blur, the lines
     * of a text would still show. With [exact] the reduced copies have sizes that never come to that.
     */
    fun record(scope: DrawScope, size: IntSize, halvings: IntRange, exact: Boolean, picture: DrawScope.() -> Unit) = with(scope) {
        while (layers.size <= halvings.last) layers += graphicsContext.createGraphicsLayer()
        val smallest = size.scaledBy(1f / (1 shl halvings.last))
        for (i in halvings) {
            val copy = layers[i]
            copy.compositingStrategy = CompositingStrategy.Offscreen
            copy.record(size = if (exact && i > 0) smallest * (1 shl (halvings.last - i)) else size.scaledBy(1f / (1 shl i))) {
                if (i == halvings.first) {
                    stretched(from = size, block = picture)
                } else {
                    stretched(from = layers[i - 1].size) { drawLayer(layers[i - 1]) }
                }
            }
        }
    }

    fun release() {
        layers.forEach(graphicsContext::releaseGraphicsLayer)
        layers.clear()
    }
}

/** How often to halve a picture before a [TapBlur] of [sigma]. Any smaller, stretching the result would show its pixels. */
internal fun tapHalvings(sigma: Float): Int = halvings((LEAST_TAP_SIGMA / sigma).coerceAtMost(1f))

/** How far each of [passes] moves its taps for a blur of [sigma] pixels, up to twice [LEAST_TAP_SIGMA]. */
internal fun tapDistances(sigma: Float, passes: List<Float>): List<Float> {
    // Drawing between pixels in every pass, halving the picture and stretching the result blur it a little by themselves.
    val left = sigma * sigma - 0.17f * passes.size - 0.25f
    val spread = sqrt(left.coerceAtLeast(0.01f) / passes.sumOf { (it * it).toDouble() }.toFloat())
    return passes.map { it * spread }
}

/**
 * How much of a pass each tap is, in 255ths. Four equal shares would all be rounded the same way and lose two bits of
 * colour. These keep every colour within one.
 */
internal val TAP_SHARES = listOf(66, 64, 63, 62)

/**
 * Close enough to a Gaussian that a growing blur does not visibly change where its picture is halved once more. These
 * distances, and those of [THREE_PASSES], leave the least of lines that a Gaussian would blur away.
 */
internal val FOUR_PASSES = listOf(0.6f, 0.29f, 0.6f, 0.46f)

/**
 * For the levels of a gradient, which do not grow. What a phone keeps up with is the number of layers in a frame: with
 * four passes, two gradients on a screen make a Pixel 4a miss frames.
 */
internal val THREE_PASSES = listOf(0.34f, 0.56f, 0.76f)

private const val LEAST_TAP_SIGMA = 1.5f
