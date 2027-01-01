package io.github.ezoushen.blur.cmp

import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import org.jetbrains.skia.Color4f
import org.jetbrains.skia.CubicResampler
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Gradient
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Shader

internal actual val hasBlurEffect: Boolean = true

internal actual val blursWithoutEffect: Boolean = false

internal actual val blursReducedCopies: Boolean = false

internal actual val blursGradientInOneEffect: Boolean get() = usesOneEffect

/** Tests turn this off to compare with a layer for each level, as on Android 10 to 12. */
internal var usesOneEffect: Boolean = true

internal actual val blursGradientInPasses: Boolean = false

internal actual fun gradientBlurPasses(
    strongest: Float,
    lightest: Float,
    fade: BlurGradientType,
    area: IntSize,
    small: IntSize,
): Pair<RenderEffect, RenderEffect> = error("iOS blurs a gradient in one effect")

/**
 * One blur whose strength follows [fade], run on a copy up to a quarter of the size. The copy, a pass down and a pass
 * across and the mix with the sharp picture are all the passes it takes, however strong it is. The GPU of a phone spends
 * far more on starting a pass than on the pixels of one this small.
 */
internal actual fun gradientBlurEffect(strongest: Float, fade: BlurGradientType, size: IntSize): RenderEffect {
    val lightest = minOf(MIN_BLUR_SIGMA, strongest)
    val shrink = when {
        strongest >= 4 * MIN_BLUR_SIGMA -> 4f
        strongest >= MIN_BLUR_SIGMA -> 2f
        else -> 1f
    }
    val small = size.scaledBy(1 / shrink)
    val strength = fade.strength(size)

    val copy = if (shrink > 1f) {
        RuntimeShaderBuilder(copier).run {
            uniform("shrink", shrink)
            uniform("size", size.width.toFloat(), size.height.toFloat())
            ImageFilter.makeRuntimeShader(this, "picture", null)
        }
    } else {
        null
    }
    fun blurred(input: ImageFilter?, x: Float, y: Float) = RuntimeShaderBuilder(blurrer).run {
        child("strength", strength)
        uniform("axis", x, y)
        uniform("shrink", shrink)
        uniform("size", small.width.toFloat(), small.height.toFloat())
        uniform("sigmas", strongest / shrink, lightest / shrink)
        ImageFilter.makeRuntimeShader(this, "picture", input)
    }
    val passes = if (fade.blursDownFirst(size)) blurred(blurred(copy, 0f, 1f), 1f, 0f) else blurred(blurred(copy, 1f, 0f), 0f, 1f)
    val stretched = if (shrink > 1f) {
        ImageFilter.makeMatrixTransform(
            Matrix33.makeScale(shrink),
            CubicResampler(1 / 3f, 1 / 3f),
            passes,
        )
    } else {
        passes
    }
    return RuntimeShaderBuilder(sharpener).run {
        child("strength", strength)
        uniform("sigmas", strongest, lightest)
        ImageFilter.makeRuntimeShader(this, arrayOf("blurred", "sharp"), arrayOf(stretched, null))
    }.asComposeRenderEffect()
}

/** Each pixel is the mean of the ones it stands for, so that nothing fine flickers as the picture moves. */
private val copier by lazy {
    RuntimeEffect.makeForShader(
        """
        uniform shader picture;
        uniform float shrink;
        uniform float2 size;
        half4 main(float2 at) {
            float2 pad = min(float2(shrink / 2), size / 2);
            float2 middle = clamp(at * shrink, pad, size - pad);
            float2 near = min(float2(shrink / 4), max(size / 2 - 0.5, float2(0)));
            return (picture.eval(clamp(middle + float2(-near.x, -near.y), float2(0.5), size - 0.5)) +
                picture.eval(clamp(middle + float2(near.x, -near.y), float2(0.5), size - 0.5)) +
                picture.eval(clamp(middle + float2(-near.x, near.y), float2(0.5), size - 0.5)) +
                picture.eval(clamp(middle + float2(near.x, near.y), float2(0.5), size - 0.5))) / 4;
        }
        """,
    )
}

/**
 * A Gaussian along one axis. A sample between two pixels reads both, in the shares their weights ask for, so none is
 * skipped: skipping leaves stripes in fine text. The loop ends where the blur does, so that one shader serves every
 * strength and an animated radius compiles nothing.
 */
private val blurrer by lazy {
    RuntimeEffect.makeForShader(
        """
        uniform shader picture;
        uniform shader strength;
        uniform float2 axis;
        uniform float shrink;
        uniform float2 size;
        uniform float2 sigmas;
        half4 main(float2 at) {
            float sigma = max(strength.eval(at * shrink).r * sigmas.x, sigmas.y);
            float4 sum = picture.eval(clamp(at, float2(0.5), size - 0.5));
            float weights = 1;
            for (float near = 1; near < $FARTHEST; near += 2) {
                if (near > $REACH_IN_SIGMAS * sigma) break;
                float2 pair = float2(near, near + 1) / sigma;
                pair = exp(-pair * pair / 2);
                float weight = pair.x + pair.y;
                float2 step = axis * (near + pair.y / weight);
                sum += weight * (picture.eval(clamp(at - step, float2(0.5), size - 0.5)) +
                    picture.eval(clamp(at + step, float2(0.5), size - 0.5)));
                weights += 2 * weight;
            }
            return half4(sum / weights);
        }
        """,
    )
}

/** Below the lightest blur the sharp picture shows through, as the small copy has none of its detail. */
private val sharpener by lazy {
    RuntimeEffect.makeForShader(
        """
        uniform shader blurred;
        uniform shader sharp;
        uniform shader strength;
        uniform float2 sigmas;
        half4 main(float2 at) {
            half share = half(saturate(strength.eval(at).r * sigmas.x / sigmas.y));
            return mix(sharp.eval(at), blurred.eval(at), share);
        }
        """,
    )
}

private const val REACH_IN_SIGMAS = 3f

/** In pixels of the small copy, as a loop in SkSL needs a limit. No blur worth drawing reaches farther. */
private const val FARTHEST = 512

/** The gradient's intensity as a grey, which every color space of a screen leaves as it is. */
private fun BlurGradientType.strength(area: IntSize): Shader {
    val size = area.toSize()
    val positions = FloatArray(GRADIENT_STOPS) { it / (GRADIENT_STOPS - 1f) }
    val colors = Array(GRADIENT_STOPS) { i -> intensityAt(positions[i]).let { Color4f(it, it, it, 1f) } }
    val gradient = Gradient(Gradient.Colors(colors, positions, FilterTileMode.CLAMP))
    return when (this) {
        is BlurGradientType.Linear -> Shader.makeLinearGradient(
            startX * size.width, startY * size.height, endX * size.width, endY * size.height, gradient,
        )
        is BlurGradientType.Radial -> Shader.makeRadialGradient(
            centerX * size.width, centerY * size.height, (radius * size.maxDimension).coerceAtLeast(1f), gradient,
        )
    }
}
