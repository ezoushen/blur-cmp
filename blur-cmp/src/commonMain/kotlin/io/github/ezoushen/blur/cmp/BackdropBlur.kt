package io.github.ezoushen.blur.cmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.isIdentity
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toIntSize
import androidx.compose.ui.unit.toSize
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Connects what is blurred, marked with [backdropBlurSource], to the elements above it that show it blurred, drawn
 * with [backdropBlur]. Both are in the same window: in a dialog over its source, or in another ComposeView, an
 * element shows no blur.
 *
 * This blurs one part of a screen under another part, such as a list under a toolbar. For a layer over everything
 * beneath it, such as a dialog, use [BlurOverlay].
 */
@Stable
class BackdropBlurState internal constructor() {
    private val sources = mutableStateListOf<BackdropBlurSourceNode>()
    private val effects = mutableListOf<BackdropBlurNode>()

    /** The newest source that has drawn, as while one screen fades into the next there are two. */
    internal val source: BackdropBlurSourceNode? get() = sources.lastOrNull { it.picture != null }

    internal fun add(source: BackdropBlurSourceNode) {
        sources += source
        onSourceMoved()
    }

    internal fun remove(source: BackdropBlurSourceNode) {
        sources -= source
        onSourceMoved()
    }

    internal fun onSourceMoved() = effects.forEach(BackdropBlurNode::onSourceMoved)

    internal fun add(effect: BackdropBlurNode) { effects += effect }
    internal fun remove(effect: BackdropBlurNode) { effects -= effect }
}

@Composable
fun rememberBackdropBlurState(): BackdropBlurState = remember { BackdropBlurState() }

/**
 * Makes the content the picture that [backdropBlur] blurs. Whatever clips or fades it from outside is not part of it, nor
 * are views that do not draw into Compose: a UIKit view on iOS and a SurfaceView on Android stay sharp.
 *
 * While a SurfaceView is anywhere in the same ComposeView, [backdropBlur] and [contentBlur] do not blur on Android 10 and
 * 11, and [backdropBlur] does not on Android 12 and 13 if it or its source is scaled or turned. The system would crash the
 * app.
 */
fun Modifier.backdropBlurSource(state: BackdropBlurState): Modifier = this then BackdropBlurSourceElement(state)

/**
 * Draws the part of the [state]'s source that lies under this element, blurred, beneath the content.
 *
 * @param radius How strong the blur is where it is strongest, as in [contentBlur].
 * @param gradient How the strength changes across the element; null blurs all of it equally.
 * @param background Drawn under the blurred picture, for a source that is itself see-through.
 * @param tint Drawn over it, fading where the blur does.
 * @param tintBlendMode How [tint] combines with the blurred picture and [background] under it.
 * @param gradientMode How a [gradient] blur is drawn on iOS and Android 13+. Defaults to [GradientBlurMode.TwoPass];
 *   choose [GradientBlurMode.Layered] to avoid axis-aligned streaking on strong radial or diagonal gradients.
 *
 * Where [isLayerBlurSupported] is false, or the source is in another window, it draws none of these, only the content.
 */
fun Modifier.backdropBlur(
    state: BackdropBlurState,
    radius: Dp,
    gradient: BlurGradientType? = null,
    background: Color = Color.Unspecified,
    tint: Color = Color.Unspecified,
    tintBlendMode: BlurBlendMode = BlurBlendMode.Normal,
    gradientMode: GradientBlurMode = GradientBlurMode.TwoPass,
): Modifier = this then BackdropBlurElement(state, radius, gradient, background, tint, tintBlendMode, gradientMode)

private data class BackdropBlurSourceElement(val state: BackdropBlurState) :
    ModifierNodeElement<BackdropBlurSourceNode>() {
    override fun create() = BackdropBlurSourceNode(state)
    override fun update(node: BackdropBlurSourceNode) = node.update(state)
    override fun InspectorInfo.inspectableProperties() { name = "backdropBlurSource" }
}

internal class BackdropBlurSourceNode(private var state: BackdropBlurState) :
    Modifier.Node(),
    DrawModifierNode,
    GlobalPositionAwareModifierNode {
    var picture: GraphicsLayer? by mutableStateOf(null)
        private set
    var coordinates: LayoutCoordinates? = null
        private set

    override fun onAttach() = state.add(this)

    fun update(newState: BackdropBlurState) {
        if (newState === state) return
        state.remove(this)
        state = newState
        state.add(this)
    }

    override fun ContentDrawScope.draw() {
        if (!isLayerBlurSupported) return drawContent()
        val layer = Snapshot.withoutReadObservation { picture } ?: requireGraphicsContext().createGraphicsLayer().also {
            picture = it
            // Observed, this would draw the source again for its own picture.
            Snapshot.withoutReadObservation(state::onSourceMoved)
        }
        layer.record { this@draw.drawContent() }
        drawLayer(layer)
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        state.onSourceMoved()
    }

    override fun onDetach() {
        state.remove(this)
        picture?.let(requireGraphicsContext()::releaseGraphicsLayer)
        picture = null
        coordinates = null
    }
}

private data class BackdropBlurElement(
    val state: BackdropBlurState,
    val radius: Dp,
    val gradient: BlurGradientType?,
    val background: Color,
    val tint: Color,
    val tintBlendMode: BlurBlendMode,
    val gradientMode: GradientBlurMode,
) : ModifierNodeElement<BackdropBlurNode>() {
    override fun create() = BackdropBlurNode(state, radius, gradient, background, tint, tintBlendMode, gradientMode)

    override fun update(node: BackdropBlurNode) {
        node.moveTo(state)
        node.radius = radius
        node.gradient = gradient
        node.background = background
        node.tint = tint
        node.tintBlendMode = tintBlendMode
        node.gradientMode = gradientMode
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "backdropBlur"
        properties["radius"] = radius
        properties["gradient"] = gradient
        properties["background"] = background
        properties["tint"] = tint
        properties["tintBlendMode"] = tintBlendMode
        properties["gradientMode"] = gradientMode
    }
}

internal class BackdropBlurNode(
    private var state: BackdropBlurState,
    var radius: Dp,
    var gradient: BlurGradientType?,
    var background: Color,
    var tint: Color,
    var tintBlendMode: BlurBlendMode,
    var gradientMode: GradientBlurMode,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private var here: LayoutCoordinates? = null

    /** Unspecified for a source in another window: nothing says when to draw its picture again there. */
    private var sourceOffset by mutableStateOf(Offset.Zero)

    /** Where the source or this is scaled or turned, a SurfaceView would not be in exactly the same place in both. */
    private var bothOnlyMoved by mutableStateOf(true)
    private var painter: BackdropBlurPainter? = null
    private var surfaceViews: SurfaceViewWatch? = null

    override fun onAttach() {
        state.add(this)
        surfaceViews = watchSurfaceViews(::invalidateDraw)
    }

    override fun onDetach() {
        surfaceViews?.stop()
        state.remove(this)
        painter?.release()
        painter = null
    }

    fun moveTo(newState: BackdropBlurState) {
        if (newState === state) return
        state.remove(this)
        state = newState
        state.add(this)
        onSourceMoved()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        here = coordinates
        onSourceMoved()
    }

    /** Both usually move together, and then nothing has to be drawn again. */
    fun onSourceMoved() {
        val from = state.source?.coordinates?.takeIf { it.isAttached } ?: return
        val to = here?.takeIf { it.isAttached } ?: return
        val sameWindow = to.findRootCoordinates() == from.findRootCoordinates()
        sourceOffset = if (sameWindow) to.localPositionOf(from, Offset.Zero) else Offset.Unspecified
        bothOnlyMoved = surfaceViews == null || from.isOnlyMoved() && to.isOnlyMoved()
    }

    private fun LayoutCoordinates.isOnlyMoved(): Boolean {
        val toWindow = Matrix().also { findRootCoordinates().transformFrom(this, it) }
        toWindow[3, 0] = 0f
        toWindow[3, 1] = 0f
        return toWindow.isIdentity()
    }

    override fun ContentDrawScope.draw() {
        val picture = state.source?.picture
        val hasSurfaceView = surfaceViews?.found == true
        val canBlur = !hasSurfaceView || hasBlurEffect && bothOnlyMoved
        if (picture != null && sourceOffset.isSpecified && !hasNoArea && canBlur) {
            val painter = painter ?: BackdropBlurPainter(requireGraphicsContext()).also { painter = it }
            val mode = tintBlendMode.toComposeBlendMode()
            val exact = if (hasSurfaceView) ExactArea.of(size.toIntSize(), Rect(sourceOffset, picture.size.toSize())) else null
            painter.draw(this, blurSigma(radius.toPx()), gradient, background, tint, mode, exact, gradientMode) {
                translate(sourceOffset.x, sourceOffset.y) { drawLayer(picture) }
            }
        }
        drawContent()
    }
}

internal class BackdropBlurPainter(private val graphicsContext: GraphicsContext) {
    private val layers = mutableListOf<GraphicsLayer>()
    private val copies = HalvedCopies(graphicsContext)
    private var evenShifts: ShiftBlur? = null
    private val shifts = mutableListOf<ShiftBlur>()
    private val gradientEffect = LastValue<RenderEffect>()
    private val gradientPasses = LastValue<Pair<RenderEffect, RenderEffect>>()
    private val gradientMasks = LastValue<Pair<Brush, Brush>>()
    private val masks = LastValue<List<Brush>>()
    private val tintBrush = LastValue<Brush>()

    fun release() {
        layers.forEach(graphicsContext::releaseGraphicsLayer)
        layers.clear()
        copies.release()
        evenShifts?.release()
        shifts.forEach(ShiftBlur::release)
        shifts.clear()
    }

    /** With [exact], every copy of [source] comes out in exactly the same place, however much smaller it was in between. */
    fun draw(
        scope: DrawScope,
        sigma: Float,
        gradient: BlurGradientType?,
        background: Color,
        tint: Color,
        tintBlendMode: BlendMode = BlendMode.SrcOver,
        exact: ExactArea? = null,
        gradientMode: GradientBlurMode = GradientBlurMode.TwoPass,
        source: DrawScope.() -> Unit,
    ) = with(scope) {
        clipRect {
            if (background.isSpecified) drawRect(background)
            val levels = blurLevels(sigma, progressive = gradient != null, step = if (exact == null) SIGMA_STEP else EXACT_SIGMA_STEP)
            if (exact == null) {
                drawBlurred(size.toIntSize(), sigma, levels, gradient, gradientMode, source)
            } else {
                val start = exact.start
                translate(start.x.toFloat(), start.y.toFloat()) {
                    drawBlurred(exact.size, sigma, levels.map { it.halvedAtMost(exact.halvings) }, gradient, gradientMode) {
                        translate(-start.x.toFloat(), -start.y.toFloat()) { source() }
                    }
                }
            }
            if (tint.isSpecified) {
                if (gradient == null) {
                    drawRect(tint, blendMode = tintBlendMode)
                } else {
                    drawRect(
                        tintBrush.get(Triple(size, gradient, tint)) { gradient.brush(size) { tint.copy(alpha = tint.alpha * it) } },
                        blendMode = tintBlendMode,
                    )
                }
            }
        }
    }

    private fun DrawScope.drawBlurred(
        area: IntSize,
        sigma: Float,
        levels: List<BlurLevel>,
        fade: BlurGradientType?,
        gradientMode: GradientBlurMode,
        source: DrawScope.() -> Unit,
    ) {
        if (fade == null) {
            val blurred = if (hasBlurEffect) {
                layer(0).apply {
                    blendMode = BlendMode.SrcOver
                    compositingStrategy = CompositingStrategy.Auto
                    recordBlurred(this@drawBlurred, area, sigma, levels.single().scale, clip = true, source)
                }
            } else {
                val shifts = evenShifts ?: ShiftBlur(graphicsContext).also { evenShifts = it }
                shifts.record(this, area, sigma, clip = true, source)
            }
            return stretched(from = blurred.size, to = area.toSize()) { drawLayer(blurred) }
        }

        if (gradientMode == GradientBlurMode.TwoPass && blursGradientInOneEffect) {
            val strongest = levels.first().sigma
            if (blurRadius(strongest) == 0f) return drawIsolated(area, source)
            val blurred = layer(0)
            blurred.renderEffect = gradientEffect.get(Triple(area, levels, fade)) {
                gradientBlurEffect(strongest, fade, area)
            }
            blurred.clip = true
            blurred.compositingStrategy = CompositingStrategy.Auto
            blurred.blendMode = BlendMode.SrcOver
            blurred.setRectOutline(size = area.toSize())
            blurred.record(size = area, block = source)
            return drawLayer(blurred)
        }

        if (gradientMode == GradientBlurMode.TwoPass && blursGradientInPasses) {
            val strongest = levels.first().sigma
            if (blurRadius(strongest) == 0f) return drawIsolated(area, source)
            val lightest = minOf(MIN_BLUR_SIGMA, strongest)
            val halvings = when {
                strongest >= 4 * MIN_BLUR_SIGMA -> 2
                strongest >= MIN_BLUR_SIGMA -> 1
                else -> 0
            }
            val small = area.scaledBy(1f / (1 shl halvings))
            val copyIndex = (halvings - 1).coerceAtLeast(0)
            copies.record(this, area, 0..copyIndex, evenFor = null, source)
            val (first, last) = gradientPasses.get(Triple(area, levels, fade)) {
                gradientBlurPasses(strongest, lightest, fade, area, small)
            }
            val pass1 = layer(0)
            pass1.renderEffect = first
            pass1.clip = true
            pass1.compositingStrategy = CompositingStrategy.Auto
            pass1.blendMode = BlendMode.SrcOver
            pass1.setRectOutline(size = small.toSize())
            pass1.record(size = small) {
                val input = copies[copyIndex]
                stretched(from = input.size) { drawLayer(input) }
            }
            val pass2 = layer(1)
            pass2.renderEffect = last
            pass2.clip = true
            pass2.compositingStrategy = CompositingStrategy.Auto
            pass2.blendMode = BlendMode.SrcOver
            pass2.setRectOutline(size = small.toSize())
            pass2.record(size = small) { drawLayer(pass1) }

            val (blurMask, sharpMask) = gradientMasks.get(Triple(area, levels, fade)) {
                fade.brush(area.toSize()) { Color.Black.copy(alpha = (it * strongest / lightest).coerceIn(0f, 1f)) } to
                    fade.brush(area.toSize()) { Color.Black.copy(alpha = 1f - (it * strongest / lightest).coerceIn(0f, 1f)) }
            }
            val blurredShare = layer(2)
            blurredShare.renderEffect = null
            blurredShare.clip = false
            blurredShare.compositingStrategy = CompositingStrategy.Offscreen
            blurredShare.blendMode = BlendMode.Plus
            blurredShare.record(size = area) {
                stretched(from = pass2.size) { drawLayer(pass2) }
                drawRect(
                    blurMask,
                    topLeft = Offset(-1f, -1f),
                    size = Size(size.width + 2, size.height + 2),
                    blendMode = BlendMode.DstIn,
                )
            }
            val sum = layer(3)
            sum.renderEffect = null
            sum.clip = false
            sum.compositingStrategy = CompositingStrategy.Offscreen
            sum.blendMode = BlendMode.SrcOver
            sum.record(size = area) {
                drawLayer(copies[0])
                drawRect(
                    sharpMask,
                    topLeft = Offset(-1f, -1f),
                    size = Size(size.width + 2, size.height + 2),
                    blendMode = BlendMode.DstIn,
                )
                drawLayer(blurredShare)
            }
            return drawLayer(sum)
        }

        // Each level counts where the gradient asks for about its strength. The shares add up to one everywhere, so
        // adding the levels also leaves a see-through picture as see-through as it is.
        val sum = layer(0)
        // An even blur, drawn before there was a gradient, leaves its effect on this layer.
        sum.renderEffect = null
        sum.clip = false
        sum.compositingStrategy = CompositingStrategy.Offscreen
        sum.blendMode = BlendMode.SrcOver
        val strongest = levels.first().sigma
        val masks = masks.get(Triple(area, levels, fade)) {
            levels.mapIndexed { i, level ->
                fade.brush(area.scaledBy(level.fadedAt).toSize()) { Color.Black.copy(alpha = levels.shareOf(i, it * strongest)) }
            }
        }
        if (blursReducedCopies) {
            val steps = if (hasBlurEffect) null else ShiftSteps(sigma)
            copies.record(this, area, 0..(steps?.copied ?: levels.maxOf { halvings(it.scale) }), evenFor = steps?.halvings, source)
        }
        levels.forEachIndexed { i, level ->
            val share = layer(2 * i + 1)
            share.renderEffect = null
            share.clip = false
            share.compositingStrategy = CompositingStrategy.Offscreen
            share.blendMode = BlendMode.Plus
            share.record(size = area.scaledBy(level.fadedAt)) {
                val picture = if (blursReducedCopies) copyFor(area, level.scale) else source
                if (level.sigma > 0f) {
                    val blurred = if (hasBlurEffect) {
                        layer(2 * i + 2).also {
                            it.compositingStrategy = CompositingStrategy.Auto
                            it.blendMode = BlendMode.SrcOver
                            it.recordBlurred(this, area, level.sigma, level.scale, clip = true, picture)
                        }
                    } else {
                        shifts(i).record(this, copies, level.sigma, clip = true)
                    }
                    stretched(from = blurred.size) { drawLayer(blurred) }
                } else {
                    picture()
                }
                // Past the edges: a scaled mask can end within the last pixel, which it would then fade only in part.
                drawRect(
                    masks[i],
                    topLeft = Offset(-1f, -1f),
                    size = Size(size.width + 2, size.height + 2),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
        sum.record(size = area) {
            // Draw the sharp level first so HWUI visits copies[0] before any blurred level and expands partial damage
            // across each blurred level's offscreen surface.
            levels.indices.reversed().map { layer(2 * it + 1) }.forEach { share -> stretched(from = share.size) { drawLayer(share) } }
        }
        drawLayer(sum)
    }

    /** Draws [source] into its own offscreen layer so blend modes inside it cannot act on what lies beneath. */
    private fun DrawScope.drawIsolated(area: IntSize, source: DrawScope.() -> Unit) {
        val isolated = layer(0)
        isolated.renderEffect = null
        isolated.clip = false
        isolated.compositingStrategy = CompositingStrategy.Offscreen
        isolated.blendMode = BlendMode.SrcOver
        isolated.record(size = area, block = source)
        drawLayer(isolated)
    }

    /**
     * Draws the smallest copy that is no smaller than [scale] asks for, over all of [area].
     *
     * Making a stronger blur from a lighter one instead costs more than it saves. Android runs the blur of a layer again
     * for each place the layer is drawn in.
     */
    private fun copyFor(area: IntSize, scale: Float): DrawScope.() -> Unit {
        val copy = copies[halvings(scale)]
        return { stretched(from = copy.size, to = area.toSize()) { drawLayer(copy) } }
    }

    private fun layer(index: Int): GraphicsLayer {
        while (layers.size <= index) layers += graphicsContext.createGraphicsLayer()
        return layers[index]
    }

    private fun shifts(index: Int): ShiftBlur {
        while (shifts.size <= index) shifts += ShiftBlur(graphicsContext)
        return shifts[index]
    }
}

/** Keeps the last value made, for as long as it is asked for with what it was made from. */
internal class LastValue<T : Any> {
    private var from: Any? = null
    private var value: T? = null

    fun get(from: Any, make: () -> T): T =
        value?.takeIf { this.from == from } ?: make().also {
            this.from = from
            value = it
        }
}

/** A blur of [sigma] pixels, run on a copy at [scale] and cut to its share at [fadedAt]. Sigma 0 is the sharp picture. */
internal data class BlurLevel(val sigma: Float, val scale: Float, val fadedAt: Float = scale)

/**
 * The blurs a gradient up to [strongest] is made of, strongest first. All of them have the same sigma in the pixels
 * they run on, so they share one shader and cost less the stronger they are.
 *
 * With [reduce] the lightest runs at half size instead. It looks the same there, as it leaves no detail that fine, but
 * at full size it takes as much GPU time as all the rest of the gradient. Its share still ends within a few pixels, so
 * that one is cut at full size: at half, the shares would no longer add up to one.
 */
internal fun blurLevels(
    strongest: Float,
    progressive: Boolean,
    reduce: Boolean = blursReducedCopies,
    step: Float = SIGMA_STEP,
): List<BlurLevel> {
    fun level(sigma: Float) = BlurLevel(sigma, (MIN_BLUR_SIGMA / sigma).coerceAtMost(1f))
    if (!progressive) return listOf(level(strongest))
    val steps = (ln(strongest / MIN_BLUR_SIGMA) / ln(step)).roundToInt().coerceAtLeast(if (strongest > MIN_BLUR_SIGMA) 1 else 0)
    val ratio = if (steps == 0) 1f else (strongest / MIN_BLUR_SIGMA).pow(1f / steps)
    val blurs = List(steps + 1) { level(strongest / ratio.pow(it)) }
    val lightest = blurs.last().run { if (reduce && strongest >= MIN_BLUR_SIGMA) copy(scale = LIGHTEST_SCALE) else this }
    return blurs.dropLast(1) + lightest + BlurLevel(0f, 1f)
}

/** The same blur, with both sizes halved a whole number of times, up to [times]. */
internal fun BlurLevel.halvedAtMost(times: Int): BlurLevel {
    fun Float.halved() = 1f / (1 shl halvings(this).coerceAtMost(times))
    return copy(scale = scale.halved(), fadedAt = fadedAt.halved())
}

/**
 * What to blur for an area so that a picture halved up to [halvings] times and stretched again is in exactly the same place:
 * [size] is a whole number of pixels then, too. It begins at [start], in or before the area.
 */
internal class ExactArea(val start: IntOffset, val size: IntSize, val halvings: Int) {
    companion object {
        /**
         * A little larger than [area], and within [picture], past which there is nothing to blur. If that leaves no room,
         * it is up to three pixels smaller instead.
         */
        fun of(area: IntSize, picture: Rect): ExactArea {
            fun span(halvings: Int, length: Int, from: Float, to: Float): IntRange? {
                val pixel = 1 shl halvings
                val larger = (length + pixel - 1) / pixel * pixel
                return when {
                    larger <= to -> 0..larger
                    length - larger >= from -> length - larger..length
                    halvings > LEAST_EXACT_HALVINGS -> null
                    else -> 0..(length / pixel * pixel).coerceAtLeast(pixel)
                }
            }
            for (halvings in MOST_EXACT_HALVINGS downTo LEAST_EXACT_HALVINGS) {
                val x = span(halvings, area.width, picture.left, picture.right) ?: continue
                val y = span(halvings, area.height, picture.top, picture.bottom) ?: continue
                return ExactArea(IntOffset(x.first, y.first), IntSize(x.last - x.first, y.last - y.first), halvings)
            }
            error("The last one fits any area")
        }

        private const val MOST_EXACT_HALVINGS = 4
        private const val LEAST_EXACT_HALVINGS = 2
    }
}

/** How often a picture can be halved before it is smaller than [scale]. */
internal fun halvings(scale: Float): Int = log2(1f / scale).toInt()

/** How much level [index] contributes where the blur should be [sigma]: 1 at its own strength, 0 at its neighbours'. */
internal fun List<BlurLevel>.shareOf(index: Int, sigma: Float): Float {
    val own = this[index].sigma
    return when {
        sigma > own -> if (index == 0) 1f else 1f - (sigma - own) / (this[index - 1].sigma - own)
        sigma < own -> if (index == lastIndex) 1f else (sigma - this[index + 1].sigma) / (own - this[index + 1].sigma)
        else -> 1f
    }.coerceIn(0f, 1f)
}

private const val SIGMA_STEP = 2.5f

/** For the blurs of an [ExactArea]. They run on larger copies, and this leaves one out where that would take too long. */
private const val EXACT_SIGMA_STEP = 3.2f

internal const val LIGHTEST_SCALE = 0.5f

internal fun BlurGradientType.brush(size: Size, color: (intensity: Float) -> Color): Brush {
    val stops = Array(GRADIENT_STOPS) { i ->
        val position = i / (GRADIENT_STOPS - 1f)
        position to color(intensityAt(position))
    }
    return when (this) {
        is BlurGradientType.Linear -> Brush.linearGradient(
            colorStops = stops,
            start = Offset(startX * size.width, startY * size.height),
            end = Offset(endX * size.width, endY * size.height),
        )
        is BlurGradientType.Radial -> Brush.radialGradient(
            colorStops = stops,
            center = Offset(centerX * size.width, centerY * size.height),
            radius = (radius * size.maxDimension).coerceAtLeast(1f),
        )
    }
}

/**
 * Whether a blur whose strength follows this gradient over [area] has to run down before it runs across. The first of the
 * two passes has to go along the gradient and the last across it, where the strength stays the same. The other way round,
 * colors are not yet mixed where the gradient is weak, and the strong blur draws them out into streaks. A radial gradient
 * varies in every direction, so callers that want streak-free strong radial blurs can opt into [GradientBlurMode.Layered].
 */
internal fun BlurGradientType.blursDownFirst(area: IntSize): Boolean =
    this is BlurGradientType.Linear && abs(endY - startY) * area.height > abs(endX - startX) * area.width

internal fun BlurGradientType.intensityAt(position: Float): Float {
    val (own, first, last) = when (this) {
        is BlurGradientType.Linear -> Triple(stops, startIntensity, endIntensity)
        is BlurGradientType.Radial -> Triple(stops, centerIntensity, edgeIntensity)
    }
    val sorted = own?.takeIf { it.size >= 2 }?.sortedBy { it.position }
        ?: listOf(BlurGradientType.Stop(0f, first), BlurGradientType.Stop(1f, last))
    val next = sorted.indexOfFirst { it.position >= position }
    if (next <= 0) return (if (next == 0) sorted.first() else sorted.last()).intensity.coerceIn(0f, 1f)
    val (from, to) = sorted[next - 1] to sorted[next]
    val part = (position - from.position) / (to.position - from.position)
    return (from.intensity + (to.intensity - from.intensity) * part).coerceIn(0f, 1f)
}

/** Enough to follow the blur levels' shares, which bend where the gradient passes from one level to the next. */
internal const val GRADIENT_STOPS = 33
