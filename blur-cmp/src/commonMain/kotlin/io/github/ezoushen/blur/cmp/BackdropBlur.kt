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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toIntSize
import androidx.compose.ui.unit.toSize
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
): Modifier = this then BackdropBlurElement(state, radius, gradient, background, tint, tintBlendMode)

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
) : ModifierNodeElement<BackdropBlurNode>() {
    override fun create() = BackdropBlurNode(state, radius, gradient, background, tint, tintBlendMode)

    override fun update(node: BackdropBlurNode) {
        node.moveTo(state)
        node.radius = radius
        node.gradient = gradient
        node.background = background
        node.tint = tint
        node.tintBlendMode = tintBlendMode
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "backdropBlur"
        properties["radius"] = radius
        properties["gradient"] = gradient
        properties["background"] = background
        properties["tint"] = tint
        properties["tintBlendMode"] = tintBlendMode
    }
}

internal class BackdropBlurNode(
    private var state: BackdropBlurState,
    var radius: Dp,
    var gradient: BlurGradientType?,
    var background: Color,
    var tint: Color,
    var tintBlendMode: BlurBlendMode,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private var here: LayoutCoordinates? = null

    /** Unspecified for a source in another window: nothing says when to draw its picture again there. */
    private var sourceOffset by mutableStateOf(Offset.Zero)
    private var painter: BackdropBlurPainter? = null

    override fun onAttach() = state.add(this)

    override fun onDetach() {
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
    }

    override fun ContentDrawScope.draw() {
        val picture = state.source?.picture
        if (picture != null && sourceOffset.isSpecified && !hasNoArea) {
            val painter = painter ?: BackdropBlurPainter(requireGraphicsContext()).also { painter = it }
            painter.draw(this, blurSigma(radius.toPx()), gradient, background, tint, tintBlendMode.toComposeBlendMode()) {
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

    fun draw(
        scope: DrawScope,
        sigma: Float,
        gradient: BlurGradientType?,
        background: Color,
        tint: Color,
        tintBlendMode: BlendMode = BlendMode.SrcOver,
        source: DrawScope.() -> Unit,
    ) = with(scope) {
        clipRect {
            if (background.isSpecified) drawRect(background)
            drawBlurred(sigma, gradient, source)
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

    private fun DrawScope.drawBlurred(sigma: Float, fade: BlurGradientType?, source: DrawScope.() -> Unit) {
        val levels = blurLevels(sigma, progressive = fade != null)
        val area = size.toIntSize()
        if (fade == null) {
            val blurred = if (hasBlurEffect) {
                layer(0).apply { recordBlurred(this@drawBlurred, area, sigma, levels.single().scale, clip = true, source) }
            } else {
                val shifts = evenShifts ?: ShiftBlur(graphicsContext).also { evenShifts = it }
                shifts.record(this, area, sigma, clip = true, source)
            }
            return stretched(from = blurred.size) { drawLayer(blurred) }
        }

        // Each level counts where the gradient asks for about its strength. The shares add up to one everywhere, so
        // adding the levels also leaves a see-through picture as see-through as it is.
        val sum = layer(0)
        // An even blur, drawn before there was a gradient, leaves its effect on this layer.
        sum.renderEffect = null
        sum.clip = false
        sum.compositingStrategy = CompositingStrategy.Offscreen
        val strongest = levels.first().sigma
        val masks = masks.get(Triple(area, sigma, fade)) {
            levels.mapIndexed { i, level ->
                fade.brush(area.scaledBy(level.fadedAt).toSize()) { Color.Black.copy(alpha = levels.shareOf(i, it * strongest)) }
            }
        }
        if (blursReducedCopies) {
            val steps = if (hasBlurEffect) null else ShiftSteps(sigma)
            copies.record(this, area, 0..(steps?.copied ?: halvings(levels.first().scale)), evenFor = steps?.halvings, source)
        }
        levels.forEachIndexed { i, level ->
            val share = layer(2 * i + 1)
            share.compositingStrategy = CompositingStrategy.Offscreen
            share.blendMode = BlendMode.Plus
            share.record(size = area.scaledBy(level.fadedAt)) {
                val picture = if (blursReducedCopies) copyFor(area, level.scale) else source
                if (level.sigma > 0f) {
                    val blurred = if (hasBlurEffect) {
                        layer(2 * i + 2).also { it.recordBlurred(this, area, level.sigma, level.scale, clip = true, picture) }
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
        sum.record {
            levels.indices.map { layer(2 * it + 1) }.forEach { share -> stretched(from = share.size) { drawLayer(share) } }
        }
        drawLayer(sum)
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
internal fun blurLevels(strongest: Float, progressive: Boolean, reduce: Boolean = blursReducedCopies): List<BlurLevel> {
    fun level(sigma: Float) = BlurLevel(sigma, (MIN_BLUR_SIGMA / sigma).coerceAtMost(1f))
    if (!progressive) return listOf(level(strongest))
    val steps = (ln(strongest / MIN_BLUR_SIGMA) / ln(SIGMA_STEP)).roundToInt().coerceAtLeast(if (strongest > MIN_BLUR_SIGMA) 1 else 0)
    val ratio = if (steps == 0) 1f else (strongest / MIN_BLUR_SIGMA).pow(1f / steps)
    val blurs = List(steps + 1) { level(strongest / ratio.pow(it)) }
    val lightest = blurs.last().run { if (reduce && strongest >= MIN_BLUR_SIGMA) copy(scale = LIGHTEST_SCALE) else this }
    return blurs.dropLast(1) + lightest + BlurLevel(0f, 1f)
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
private const val GRADIENT_STOPS = 33
