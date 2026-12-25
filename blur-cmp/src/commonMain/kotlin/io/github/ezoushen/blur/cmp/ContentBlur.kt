package io.github.ezoushen.blur.cmp

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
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
    this then ContentBlurElement(radius, Color.Unspecified, BlurBlendMode.Normal, clip, progress)

/**
 * Blurs the content and tints it, as [contentBlur] does without a tint.
 *
 * The tint colours only what the content covers: where the content is see-through, what is under it shows through as
 * much as without the tint. Its strength is the alpha of [tint] times [progress], so the content is untouched at 0.
 *
 * @param tint Drawn over the blurred content, with the alpha it has.
 * @param tintBlendMode How [tint] combines with the blurred content under it.
 */
fun Modifier.contentBlur(
    radius: Dp,
    tint: Color,
    tintBlendMode: BlurBlendMode = BlurBlendMode.Normal,
    clip: Boolean = true,
    progress: () -> Float = { 1f },
): Modifier = this then ContentBlurElement(radius, tint, tintBlendMode, clip, progress)

private data class ContentBlurElement(
    val radius: Dp,
    val tint: Color,
    val tintBlendMode: BlurBlendMode,
    val clip: Boolean,
    val progress: () -> Float,
) : ModifierNodeElement<ContentBlurNode>() {
    override fun create() = ContentBlurNode(radius, tint, tintBlendMode, clip, progress)

    override fun update(node: ContentBlurNode) {
        node.radius = radius
        node.tint = tint
        node.tintBlendMode = tintBlendMode
        node.clip = clip
        node.progress = progress
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "contentBlur"
        properties["radius"] = radius
        properties["tint"] = tint
        properties["tintBlendMode"] = tintBlendMode
        properties["clip"] = clip
    }
}

private class ContentBlurNode(
    var radius: Dp,
    var tint: Color,
    var tintBlendMode: BlurBlendMode,
    var clip: Boolean,
    var progress: () -> Float,
) :
    Modifier.Node(),
    DrawModifierNode {
    private var painter: ContentBlurPainter? = null

    override fun ContentDrawScope.draw() {
        val progress = progress()
        val step = contentBlurStep(progress, radius.toPx())
        if (step == null || hasNoArea || !isLayerBlurSupported) return drawContent()
        val painter = painter ?: ContentBlurPainter(requireGraphicsContext()).also { painter = it }
        val content: DrawScope.() -> Unit = { this@draw.drawContent() }
        painter.draw(this, blurSigma(radius.toPx()), step, clip, tint, tintBlendMode.toComposeBlendMode(), progress, content)
    }

    override fun onDetach() {
        painter?.release()
        painter = null
    }
}

internal class ContentBlurPainter(private val graphicsContext: GraphicsContext) {
    private val content = graphicsContext.createGraphicsLayer()
    private val blurred = graphicsContext.createGraphicsLayer()
    private val mix = graphicsContext.createGraphicsLayer()
    private var taps: TapBlur? = null
    private var tinted: TintLayers? = null

    fun release() {
        listOf(content, blurred, mix).forEach(graphicsContext::releaseGraphicsLayer)
        taps?.release()
        tinted?.release()
    }

    /**
     * Draws [picture], as large as [scope], blurred as [step] says, out of a blur that grows to [heaviest]. The tint
     * is drawn over the blurred picture at the strength of its alpha times [progress].
     */
    fun draw(
        scope: DrawScope,
        heaviest: Float,
        step: ContentBlurStep,
        clip: Boolean,
        tint: Color = Color.Unspecified,
        tintBlendMode: BlendMode = BlendMode.SrcOver,
        progress: Float = 1f,
        picture: DrawScope.() -> Unit,
    ) = with(scope) {
        val margin = if (clip) 0f else ceil(heaviest * SIGMAS_IN_KERNEL)
        val full = IntSize(ceil(size.width + 2 * margin).toInt(), ceil(size.height + 2 * margin).toInt())

        content.record(size = full) { translate(margin, margin) { picture(scope) } }
        val blurred = if (hasBlurEffect) {
            blurred.apply { recordBlurred(scope, full, step.sigma, step.scale, clip) { drawLayer(content) } }
        } else {
            val taps = taps ?: TapBlur(graphicsContext).also { taps = it }
            taps.record(this, full, step.sigma, clip) { drawLayer(content) }
        }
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
        val strength = tint.alpha * progress.coerceIn(0f, 1f)
        val drawTinted: DrawScope.() -> Unit = if (tint.isSpecified && strength > 0f) {
            val layers = tinted ?: TintLayers(graphicsContext).also { tinted = it }
            layers.record(this, full, tint, tintBlendMode, strength, drawPicture)
            val drawResult: DrawScope.() -> Unit = { drawLayer(layers.result) }
            drawResult
        } else {
            drawPicture
        }
        if (clip) clipRect { drawTinted() } else translate(-margin, -margin) { drawTinted() }
    }
}

/**
 * The blurred picture with a tint over it that colours only what the picture covers. That is the picture with, drawn
 * over it by source-atop, the tint blended with the picture at its strength. Elsewhere the tint alone would show, so
 * the blended copy is opaque and only source-atop keeps it within the picture.
 */
private class TintLayers(private val graphicsContext: GraphicsContext) {
    /** The picture, kept in a layer of its own as the blend draws it twice and a blur would be run for each. */
    private val picture = graphicsContext.createGraphicsLayer()
    private val blended = graphicsContext.createGraphicsLayer()
    val result = graphicsContext.createGraphicsLayer()

    fun release() = listOf(picture, blended, result).forEach(graphicsContext::releaseGraphicsLayer)

    fun record(
        scope: DrawScope,
        size: IntSize,
        tint: Color,
        blendMode: BlendMode,
        strength: Float,
        drawPicture: DrawScope.() -> Unit,
    ) = with(scope) {
        result.compositingStrategy = CompositingStrategy.Offscreen
        if (blendMode == BlendMode.SrcOver) {
            result.record(size = size) {
                drawPicture()
                drawRect(tint.copy(alpha = strength), blendMode = BlendMode.SrcAtop)
            }
            return@with
        }
        picture.compositingStrategy = CompositingStrategy.Offscreen
        picture.record(size = size) { drawPicture() }
        blended.compositingStrategy = CompositingStrategy.Offscreen
        blended.alpha = strength
        blended.blendMode = BlendMode.SrcAtop
        blended.record(size = size) {
            drawLayer(picture)
            drawRect(tint.copy(alpha = 1f), blendMode = blendMode)
        }
        result.record(size = size) {
            drawLayer(picture)
            drawLayer(blended)
        }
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
