package io.github.ezoushen.blur.cmp

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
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
    private var surfaceViews: SurfaceViewWatch? = null

    override fun onAttach() {
        surfaceViews = watchSurfaceViews(::invalidateDraw)
    }

    override fun ContentDrawScope.draw() {
        val progress = progress()
        val hasSurfaceView = surfaceViews?.found == true
        // Only what is a whole number of pixels at a quarter of its size comes out in exactly the same place again.
        val canReduce = !hasSurfaceView || clip && size.width % 4 == 0f && size.height % 4 == 0f
        val step = contentBlurStep(progress, radius.toPx(), reduce = blursReducedCopies && canReduce)
        if (step == null || hasNoArea || !isLayerBlurSupported || hasSurfaceView && !hasBlurEffect) return drawContent()
        val painter = painter ?: ContentBlurPainter(requireGraphicsContext()).also { painter = it }
        val content: DrawScope.() -> Unit = { this@draw.drawContent() }
        painter.draw(this, blurSigma(radius.toPx()), step, clip, tint, tintBlendMode.toComposeBlendMode(), progress, content)
    }

    override fun onDetach() {
        surfaceViews?.stop()
        painter?.release()
        painter = null
    }
}

internal class ContentBlurPainter(private val graphicsContext: GraphicsContext) {
    private val content = graphicsContext.createGraphicsLayer()
    private val blurred = graphicsContext.createGraphicsLayer()
    private val mix = graphicsContext.createGraphicsLayer()
    private var shifts: ShiftBlur? = null
    private var tinted: TintLayers? = null

    fun release() {
        listOf(content, blurred, mix).forEach(graphicsContext::releaseGraphicsLayer)
        shifts?.release()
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
            val shifts = shifts ?: ShiftBlur(graphicsContext).also { shifts = it }
            shifts.record(this, full, step.sigma, clip) { drawLayer(content) }
        }
        val asked = if (tint.isSpecified) tint.alpha * progress.coerceIn(0f, 1f) else 0f
        val strength = if (asked < FAINTEST_TINT) 0f else asked
        // Costs no layer of its own. A blend does: it has to be kept off what the picture leaves see-through.
        val filter = if (strength > 0f && tintBlendMode == BlendMode.SrcOver) {
            ColorFilter.tint(tint.copy(alpha = strength), BlendMode.SrcAtop)
        } else {
            null
        }
        blurred.colorFilter = if (step.weight < 1f) null else filter
        blurred.alpha = step.weight
        blurred.blendMode = if (step.weight < 1f) BlendMode.Plus else BlendMode.SrcOver
        if (step.weight < 1f) {
            mix.compositingStrategy = CompositingStrategy.Offscreen
            mix.colorFilter = filter
            mix.record(size = full) {
                // Adding the two shares keeps translucent content exactly as translucent as it is.
                drawLayer(content)
                drawRect(Color.Black, alpha = 1f - step.weight, blendMode = BlendMode.DstIn)
                stretched(from = blurred.size) { drawLayer(blurred) }
            }
        }
        val untinted = if (step.weight < 1f) mix else blurred
        val shown = if (strength > 0f && filter == null) {
            val layers = tinted ?: TintLayers(graphicsContext).also { tinted = it }
            layers.record(this, untinted, tint, tintBlendMode, strength)
        } else {
            untinted
        }
        val drawShown: DrawScope.() -> Unit = { stretched(from = shown.size, to = full.toSize()) { drawLayer(shown) } }
        if (clip) clipRect { drawShown() } else translate(-margin, -margin) { drawShown() }
    }
}

/**
 * The blurred picture with a tint blended over it that colours only what the picture covers. That is the picture with,
 * drawn over it by source-atop, the tint blended with the picture at its strength. Elsewhere the tint alone would show,
 * so the blended copy is opaque and only source-atop keeps it within the picture.
 */
private class TintLayers(private val graphicsContext: GraphicsContext) {
    /** The picture, kept in a layer of its own as the blend draws it twice and a blur would be run for each. */
    private val copy = graphicsContext.createGraphicsLayer()
    private val blended = graphicsContext.createGraphicsLayer()
    private val result = graphicsContext.createGraphicsLayer()

    init {
        for (layer in listOf(copy, blended, result)) layer.compositingStrategy = CompositingStrategy.Offscreen
        blended.blendMode = BlendMode.SrcAtop
    }

    fun release() = listOf(copy, blended, result).forEach(graphicsContext::releaseGraphicsLayer)

    /** The result is as large as [picture], which can be a small copy still to be stretched. */
    fun record(scope: DrawScope, picture: GraphicsLayer, tint: Color, blendMode: BlendMode, strength: Float) = with(scope) {
        copy.record(size = picture.size) { drawLayer(picture) }
        blended.alpha = strength
        blended.record(size = picture.size) {
            drawLayer(copy)
            drawRect(tint.copy(alpha = 1f), blendMode = blendMode)
        }
        result.record(size = picture.size) {
            drawLayer(copy)
            drawLayer(blended)
        }
        result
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

/** One step of an 8-bit alpha. Skia has no colour filter for a tint that rounds to nothing, and Compose fails on iOS. */
private const val FAINTEST_TINT = 1f / 255
