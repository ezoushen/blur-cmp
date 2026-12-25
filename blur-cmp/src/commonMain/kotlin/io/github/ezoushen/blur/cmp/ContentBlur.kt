package io.github.ezoushen.blur.cmp

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import kotlin.math.ceil

/**
 * Blurs the content itself, growing to [radius] as [progress] goes from 0 to 1.
 *
 * [progress] is read while drawing, so an animated blur never recomposes. A heavy blur runs on a smaller copy of the
 * content, which drops only detail the blur removes anyway.
 *
 * @param clip Keeps the blur within the content's bounds, with its edges as solid as its middle. Without it the blur
 * spreads past the bounds and fades out, as for a single item floating over something else.
 * @see isLayerBlurSupported
 */
fun Modifier.contentBlur(radius: Dp, clip: Boolean = true, progress: () -> Float = { 1f }): Modifier =
    this then ContentBlurElement(radius, clip, progress)

private data class ContentBlurElement(
    val radius: Dp,
    val clip: Boolean,
    val progress: () -> Float,
) : ModifierNodeElement<ContentBlurNode>() {
    override fun create() = ContentBlurNode(radius, clip, progress)

    override fun update(node: ContentBlurNode) {
        node.radius = radius
        node.clip = clip
        node.progress = progress
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "contentBlur"
        properties["radius"] = radius
        properties["clip"] = clip
    }
}

private class ContentBlurNode(var radius: Dp, var clip: Boolean, var progress: () -> Float) :
    Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {
    private var painter: ContentBlurPainter? = null
    private var platformSession: PlatformContentBlurSession? = null

    override fun ContentDrawScope.draw() {
        val progressValue = progress().coerceIn(0f, 1f)
        val radiusPx = radius.toPx()
        if (progressValue <= 0f || radiusPx <= 0f || hasNoArea || !isLayerBlurSupported) return drawContent()
        if (!usesNativeLayerBlur) {
            val session = platformSession
                ?: createPlatformContentBlurSession(this@ContentBlurNode, this@ContentBlurNode)
                    ?.also { platformSession = it }
            if (session != null) {
                session.draw(this, blurSigma(radiusPx), blurSigma(radiusPx * progressValue), clip)
                return
            }
            return drawContent()
        }
        val step = contentBlurStep(progressValue, radiusPx) ?: return drawContent()
        val painter = painter ?: ContentBlurPainter(requireGraphicsContext()).also { painter = it }
        val content: DrawScope.() -> Unit = { this@draw.drawContent() }
        painter.draw(this, blurSigma(radiusPx), step, clip, content)
    }

    override fun onDetach() {
        painter?.release()
        painter = null
        platformSession?.release()
        platformSession = null
    }
}

internal class ContentBlurPainter(private val graphicsContext: GraphicsContext) {
    private val content = graphicsContext.createGraphicsLayer()
    private val blurred = graphicsContext.createGraphicsLayer()
    private val mix = graphicsContext.createGraphicsLayer()

    fun release() = listOf(content, blurred, mix).forEach(graphicsContext::releaseGraphicsLayer)

    /** Draws [picture], as large as [scope], blurred as [step] says, out of a blur that grows to [heaviest]. */
    fun draw(scope: DrawScope, heaviest: Float, step: ContentBlurStep, clip: Boolean, picture: DrawScope.() -> Unit) = with(scope) {
        val margin = if (clip) 0f else ceil(heaviest * SIGMAS_IN_KERNEL)
        val full = IntSize(ceil(size.width + 2 * margin).toInt(), ceil(size.height + 2 * margin).toInt())

        content.record(size = full) { translate(margin, margin) { picture(scope) } }
        blurred.recordBlurred(this, full, step.sigma, step.scale, clip) { drawLayer(content) }
        blurred.alpha = step.weight
        blurred.blendMode = if (step.weight < 1f) BlendMode.Plus else BlendMode.SrcOver
        val drawBlurred: DrawScope.() -> Unit = {
            stretched(from = blurred.size, to = full.toSize()) { drawLayer(blurred) }
        }
        if (step.weight < 1f) {
            mix.compositingStrategy = CompositingStrategy.Offscreen
            mix.record(size = full) {
                // Adding the two shares keeps translucent content exactly as translucent as it is.
                drawLayer(content)
                drawRect(Color.Black, alpha = 1f - step.weight, blendMode = BlendMode.DstIn)
                drawBlurred()
            }
        }
        val drawPicture: DrawScope.() -> Unit = { if (step.weight < 1f) drawLayer(mix) else drawBlurred() }
        if (clip) clipRect { drawPicture() } else translate(-margin, -margin) { drawPicture() }
    }
}

/** A blur of [sigma] pixels, run on a copy at [scale] and mixed into the sharp content by [weight]. */
internal data class ContentBlurStep(val sigma: Float, val scale: Float, val weight: Float)

/**
 * Null while there is nothing to blur. On a reduced copy, a blur lighter than [MIN_BLUR_SIGMA] is that one, mixed in as
 * far. Otherwise the blur is drawn as it is: mixing would take GPU programs of its own, and compiling those shows.
 */
internal fun contentBlurStep(progress: Float, radiusPx: Float, reduce: Boolean = blursReducedCopies): ContentBlurStep? {
    if (progress <= 0f || radiusPx <= 0f) return null
    val sigma = blurSigma(radiusPx * progress.coerceAtMost(1f))
    if (!reduce) return ContentBlurStep(sigma, scale = 1f, weight = 1f)
    val heaviest = blurSigma(radiusPx)
    val scale = CONTENT_SCALES.first { it == 1f || heaviest * it >= 2 * MIN_BLUR_SIGMA }
    val lightest = MIN_BLUR_SIGMA / scale
    return ContentBlurStep(sigma.coerceAtLeast(lightest), scale, (sigma / lightest).coerceAtMost(1f))
}

private val CONTENT_SCALES = floatArrayOf(0.25f, 0.5f, 1f)
private const val SIGMAS_IN_KERNEL = 3f
