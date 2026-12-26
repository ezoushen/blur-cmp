package io.github.ezoushen.blur.cmp

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Blurs without an effect, for Android 10 and 11, whose layers have none. It draws a reduced copy of the picture part of a
 * pixel off, again and again. Whatever is drawn between pixels is a mix of the ones around it.
 *
 * Every pass draws the one before it in one place only, and has to. The system goes through a layer, and everything in it,
 * once for every place it is drawn in. Two places would double that with every pass, and a blur within a blur multiplies
 * it by its own. Only the first copy is drawn in three places: for the blur and for each pair of [SolidEdges].
 *
 * These are all layers of the window's own frame. The system draws them again in the frame their picture changes in, so
 * the blur is never behind it.
 */
internal class ShiftBlur(private val graphicsContext: GraphicsContext) {
    private val ownCopies = HalvedCopies(graphicsContext)
    private val passes = mutableListOf<GraphicsLayer>()

    /** Kept apart from the passes, as whoever draws it may give it a tint or a blend mode. */
    private val result = graphicsContext.offscreenLayer()
    private var edges: SolidEdges? = null

    fun release() {
        ownCopies.release()
        (passes + result).forEach(graphicsContext::releaseGraphicsLayer)
        passes.clear()
        edges?.release()
    }

    /** [picture], [size] pixels large, blurred by [sigma]. The layer is smaller than that, to be stretched over all of it. */
    fun record(scope: DrawScope, size: IntSize, sigma: Float, clip: Boolean, picture: DrawScope.() -> Unit): GraphicsLayer {
        val steps = ShiftSteps(sigma)
        ownCopies.record(scope, size, steps.copied.coerceAtMost(1)..steps.copied, evenFor = steps.halvings, picture)
        return record(scope, ownCopies, sigma, clip)
    }

    /**
     * The picture that [copies] holds at the size for a blur of [sigma], blurred. With [clip] the edges stay as solid as
     * the middle; otherwise the blur fades out towards them.
     */
    fun record(scope: DrawScope, copies: HalvedCopies, sigma: Float, clip: Boolean): GraphicsLayer {
        val steps = ShiftSteps(sigma)
        val copy = copies[steps.copied]
        // The blur spreads into it, and fades out towards its edges.
        var margin = if (clip) steps.margin shl (steps.halvings - steps.copied) else 0
        var used = 0
        var last = copy

        fun pass(size: IntSize, block: DrawScope.() -> Unit): GraphicsLayer {
            if (used == passes.size) passes += graphicsContext.offscreenLayer()
            return passes[used++].also { it.record(scope, size, block) }
        }

        fun stretch(to: IntSize) {
            val from = last
            last = pass(to) { stretched(from = from.size) { drawLayer(from) } }
        }

        fun shift(by: Float) {
            val from = last
            last = pass(from.size) { translate(by, by) { drawLayer(from) } }
        }

        if (clip) {
            last = pass(IntSize(copy.size.width + 2 * margin, copy.size.height + 2 * margin)) {
                translate(margin.toFloat(), margin.toFloat()) { drawLayer(copy) }
            }
        }
        if (steps.halvings > steps.copied) {
            shift(0.5f)
            shift(-0.5f)
            stretch(to = last.size / 2)
            margin /= 2
        }
        repeat(steps.shifts) { shift(if (it % 2 == 0) steps.distance else -steps.distance) }

        if (steps.halvings > 0) {
            // Whoever draws the result stretches it the rest of the way. All at once would show its pixels.
            stretch(to = last.size * 2)
            margin *= 2
        }
        val blurred = last
        val size = IntSize(blurred.size.width - 2 * margin, blurred.size.height - 2 * margin)
        val edges = if (clip) edges ?: SolidEdges(graphicsContext).also { edges = it } else null
        val lacking = edges?.record(scope, size, copy, steps)
        result.record(scope, size) {
            // Cut off only now. A layer that is stretched too, Android 10 reads only up to half a pixel before the cut.
            translate(-margin.toFloat(), -margin.toFloat()) { drawLayer(blurred) }
            if (lacking != null) drawLayer(lacking)
        }
        return result
    }
}

/**
 * What a blur lacks towards its edges, for having spread past them. In its place comes what would have spread in from
 * outside if the outermost pixels of the picture went on there, as they do for a blur with an effect. Along the edges
 * they are blurred a little less than the rest, by being made smaller only.
 */
private class SolidEdges(private val graphicsContext: GraphicsContext) {
    private val leftAndRight = EdgePair(graphicsContext, upright = true)
    private val topAndBottom = EdgePair(graphicsContext, upright = false)
    private val lacking = graphicsContext.offscreenLayer().also { it.blendMode = BlendMode.Plus }

    fun release() {
        leftAndRight.release()
        topAndBottom.release()
        graphicsContext.releaseGraphicsLayer(lacking)
    }

    /** For a result of [size], blurred from [copy]. To be added to it. */
    fun record(scope: DrawScope, size: IntSize, copy: GraphicsLayer, steps: ShiftSteps): GraphicsLayer {
        val beside = leftAndRight.record(scope, size, copy, steps)
        val above = topAndBottom.record(scope, size, copy, steps)
        lacking.record(scope, size) {
            drawLayer(beside)
            drawLayer(above)
        }
        return lacking
    }
}

/** The part of [SolidEdges] for two opposite edges: with [upright] the left and the right one, else the top and the bottom. */
private class EdgePair(private val graphicsContext: GraphicsContext, private val upright: Boolean) {
    private val ends = List(2) { graphicsContext.offscreenLayer() }
    private val lacking = graphicsContext.offscreenLayer()

    /** What the blur does not lack. It changes only with the size and the strength of the blur. */
    private val covered = graphicsContext.offscreenLayer().also { it.blendMode = BlendMode.DstOut }
    private var coveredFor: Any? = null

    fun release() = (ends + lacking + covered).forEach(graphicsContext::releaseGraphicsLayer)

    fun record(scope: DrawScope, size: IntSize, copy: GraphicsLayer, steps: ShiftSteps): GraphicsLayer {
        recordCovered(scope, size, steps)
        // The outermost pixels of the copy, next to each other. In one step, a GPU rounds the last one of a long side away.
        val gaps = turned(copy.size).width - 1
        ends[0].recordEnds(scope, of = copy, across = ceil(sqrt(gaps.toFloat())).toInt() + 1, smooth = true)
        // Along the edges they are as small as the smallest copy.
        ends[1].recordEnds(scope, of = ends[0], across = min(gaps, 1) + 1, smooth = steps.halvings > steps.copied)
        lacking.record(scope, size) {
            stretched(from = ends[1].size) { drawLayer(ends[1]) }
            drawLayer(covered)
        }
        return lacking
    }

    /**
     * Shrinks [of] to [across] pixels from one edge to the other. Each shows what is at its middle, as a GPU does not mix
     * the pixels it leaves out, and the outermost ones show the outermost ones.
     */
    private fun GraphicsLayer.recordEnds(scope: DrawScope, of: GraphicsLayer, across: Int, smooth: Boolean) {
        val (from, along) = turned(of.size)
        val shorter = if (smooth) (along + 1) / 2 else along
        val step = if (from > 1) (across - 1) / (from - 1f) else 1f
        val start = turned(Offset(0.5f - 0.5f * step, 0f))
        val scale = turned(Offset(step, shorter / along.toFloat()))
        record(scope, turned(IntSize(across, shorter))) {
            translate(start.x, start.y) { scale(scale.x, scale.y, Offset.Zero) { drawLayer(of) } }
        }
    }

    private fun recordCovered(scope: DrawScope, size: IntSize, steps: ShiftSteps) {
        val key = size to steps.sigma
        if (coveredFor == key) return
        coveredFor = key
        val edge = steps.edge()
        val (across, along) = turned(size)
        covered.record(scope, size) {
            fun cover(from: Int, width: Int, share: Float) =
                drawRect(Color.Black, turned(Offset(from.toFloat(), 0f)), turned(IntSize(width, along)).toSize(), share)
            for (i in 0 until across) {
                val other = across - 1 - i
                if (min(i, other) < edge.size) cover(i, 1, edge.getOrElse(i) { 1f } + edge.getOrElse(other) { 1f } - 1)
            }
            if (across > 2 * edge.size) cover(edge.size, across - 2 * edge.size, 1f)
        }
    }

    private fun turned(size: IntSize) = if (upright) size else IntSize(size.height, size.width)

    private fun turned(offset: Offset) = if (upright) offset else Offset(offset.y, offset.x)
}

private fun GraphicsContext.offscreenLayer() =
    createGraphicsLayer().also { it.compositingStrategy = CompositingStrategy.Offscreen }

private fun GraphicsLayer.record(scope: DrawScope, size: IntSize, block: DrawScope.() -> Unit) =
    with(scope) { record(size = size, block = block) }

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
     * of a text would still show. Sizes that can be halved [evenFor] times in all come to that only in the first copy of a
     * picture hardly larger than one pixel of the last.
     */
    fun record(scope: DrawScope, size: IntSize, halvings: IntRange, evenFor: Int?, picture: DrawScope.() -> Unit) = with(scope) {
        while (layers.size <= halvings.last) layers += graphicsContext.createGraphicsLayer()
        // To the nearest size. The picture is stretched to it, and a thin one would lose much of its blur if it always grew.
        val smallest = evenFor?.let {
            val pixel = (1 shl it).toFloat()
            IntSize((size.width / pixel).roundToInt().coerceAtLeast(1), (size.height / pixel).roundToInt().coerceAtLeast(1))
        }
        for (i in halvings) {
            val copy = layers[i]
            copy.compositingStrategy = CompositingStrategy.Offscreen
            copy.record(size = if (smallest != null && i > 0) smallest * (1 shl (evenFor - i)) else size.scaledBy(1f / (1 shl i))) {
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

/** What a [ShiftBlur] of [sigma] pixels does. */
internal class ShiftSteps(val sigma: Float) {
    /** How often to halve the picture. Any smaller, moving detail would not keep its place in the blur. */
    val halvings: Int = halvings((LEAST_SHIFT_SIGMA / sigma).coerceAtMost(1f))

    /** The halvings to do without smoothing the picture first. What pixels are left out matters only before the last one. */
    val copied: Int = if (halvings > 1) halvings - 1 else halvings

    /** How often to shift the smallest copy, forth and back in turns. */
    val shifts: Int

    /** By how much of a pixel. Half of one mixes the most. */
    val distance: Float

    init {
        // Halving a picture mixes two pixels each way, as a shift by half of one does. Both add a quarter of its area.
        var added = (0 until halvings).sumOf { area(it) / 4 }
        if (halvings > copied) added += 2 * area(copied) / 4
        // Stretching to twice the size and then to all of it adds this much, on average.
        if (halvings > 0) added += area(halvings) * 3 / 16
        if (halvings > 1) added += area(halvings - 1) / 6
        val missing = ((sigma * sigma - added) / area(halvings)).coerceAtLeast(0.01)
        shifts = 2 * ceil(2 * missing).toInt()
        // A shift by d adds d * (1 - d).
        distance = (0.5 - sqrt(0.25 - missing / shifts)).toFloat()
    }

    /**
     * How far the blur spreads past an edge, in pixels of the smallest copy: one for every two shifts, and what smoothing
     * the picture and stretching the result add.
     */
    val margin: Int = shifts / 2 + 3

    /** How much of the blur is left at each pixel of the result from an edge inwards, until all of it is. */
    fun edge(): FloatArray {
        val reach = margin shl (halvings - copied)
        var line = FloatArray(4 * reach) { if (it < reach) 0f else 1f }
        if (halvings > copied) line = line.drawn(1f, 0.5f).drawn(1f, -0.5f).drawn(0.5f, 0f)
        repeat(shifts) { line = line.drawn(1f, if (it % 2 == 0) distance else -distance) }
        val scale = if (halvings > 0) 2 else 1
        line = line.drawn(scale.toFloat(), 0f)
        return line.copyOfRange(scale * margin, line.indexOfFirst { it > 0.999f })
    }

    /** The line drawn [scale] times as long and moved [by] pixels. Past its end it goes on as it ends. */
    private fun FloatArray.drawn(scale: Float, by: Float) = FloatArray((size * scale).toInt()) {
        val position = (it + 0.5f - by) / scale - 0.5f
        val left = floor(position).toInt()
        val part = position - left
        this[left.coerceIn(indices)] * (1 - part) + this[(left + 1).coerceIn(indices)] * part
    }

    /** How many pixels of the picture are in one of a copy, halved [times] times. */
    private fun area(times: Int): Double = (1 shl (2 * times)).toDouble()
}

private const val LEAST_SHIFT_SIGMA = 1f
