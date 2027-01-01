package io.github.ezoushen.blur.cmp

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import kotlin.math.ceil

/**
 * Whether [contentBlur] and [backdropBlur] blur on this device. Android can only from version 10 on. Before that the
 * content stays sharp and [backdropBlur] draws nothing, so a design that relies on either needs a fallback.
 */
val isLayerBlurSupported: Boolean get() = hasBlurEffect || blursWithoutEffect

/** Whether a layer can have an effect that blurs it. */
internal expect val hasBlurEffect: Boolean

/** Whether a layer drawn into others is up to date in all of them in the same frame, as a [ShiftBlur] needs. */
internal expect val blursWithoutEffect: Boolean

/**
 * Whether a layer drawn smaller really has fewer pixels to blur. Android gives each layer with an effect a texture of its
 * own size. Skia on iOS works out the effect at the size it ends up on screen, and shrinks the work itself.
 */
internal expect val blursReducedCopies: Boolean

/**
 * Whether [gradientBlurEffect] exists. Skia on iOS has no use for the reduced copies a gradient shares on Android, so each
 * level would draw the whole source again, blur it, and be cut and added in passes of its own.
 */
internal expect val blursGradientInOneEffect: Boolean

/** Blurs a picture of [size] by [strongest] times what [fade] asks for at each pixel. The picture is drawn once. */
internal expect fun gradientBlurEffect(strongest: Float, fade: BlurGradientType, size: IntSize): RenderEffect

/**
 * Whether [gradientBlurPasses] exists. Without it, and without [blursGradientInOneEffect], each level of a gradient is
 * a layer of its own, which is blurred, cut and added in passes of its own. On a phone's GPU those cost more than the
 * few pixels of a toolbar.
 */
internal expect val blursGradientInPasses: Boolean

/**
 * Two one-axis blur effects run in turn on a layer of size [small] for an area of [area]. [strongest] and [lightest]
 * are sigmas in pixels of [area]: the strength follows [fade] scaled by [strongest] and never falls below [lightest],
 * so the caller mixes the sharp picture back in where [fade] asks for less. Each runs in its own layer so HWUI
 * clipping or partial redraws never hide the input of the next pass.
 */
internal expect fun gradientBlurPasses(
    strongest: Float,
    lightest: Float,
    fade: BlurGradientType,
    area: IntSize,
    small: IntSize,
): Pair<RenderEffect, RenderEffect>

/** Compose turns a blur radius into the standard deviation of its Gaussian this way on every platform. */
internal fun blurSigma(radiusPx: Float): Float = SIGMA_PER_RADIUS * radiusPx + 0.5f

internal fun blurRadius(sigma: Float): Float = ((sigma - 0.5f) / SIGMA_PER_RADIUS).coerceAtLeast(0f)

/**
 * Draws [picture], [size] pixels large, blurred by [sigma]. The blur runs on a copy at about [scale], in this layer.
 * With [clip] the edges stay as solid as the middle; otherwise the blur fades out towards them.
 */
internal fun GraphicsLayer.recordBlurred(
    scope: DrawScope,
    size: IntSize,
    sigma: Float,
    scale: Float,
    clip: Boolean,
    picture: DrawScope.() -> Unit,
) {
    val radius = blurRadius(sigma * scale)
    renderEffect = BlurEffect(radius, radius, if (clip) TileMode.Clamp else TileMode.Decal)
    // Android clamps to the layer's edge only if the layer is cut off there.
    this.clip = clip
    val copy = size.scaledBy(scale)
    // On iOS a layer keeps the outline of its first size, zero, unless it is given one.
    if (clip) setRectOutline(size = copy.toSize())
    with(scope) { record(size = copy) { stretched(from = size, block = picture) } }
}

/**
 * The lightest blur worth asking the GPU for, in the pixels it runs on. Skia compiles one shader per kernel size below
 * it, each costing a frame the first time, and a single shared one from here on.
 */
internal const val MIN_BLUR_SIGMA = 4.25f

private const val SIGMA_PER_RADIUS = 0.57735f

internal fun IntSize.scaledBy(scale: Float) =
    IntSize(ceil(width * scale).toInt().coerceAtLeast(1), ceil(height * scale).toInt().coerceAtLeast(1))

/**
 * Stretches a picture of size [from] over all of this one. Copies have whole pixels, so both axes scale by their own
 * factor; one factor for both would leave the last row of a copy half covered.
 */
internal inline fun DrawScope.stretched(from: IntSize, to: Size = size, crossinline block: DrawScope.() -> Unit) =
    scale(to.width / from.width, to.height / from.height, Offset.Zero) { block() }

internal val DrawScope.hasNoArea: Boolean get() = size.width < 1f || size.height < 1f
