package io.github.ezoushen.blur.cmp

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import android.graphics.BlendMode as PlatformBlendMode
import android.graphics.RenderEffect as PlatformEffect

internal actual val hasBlurEffect: Boolean get() = usesBlurEffect

/** Tests turn this off to blur as Android 10 and 11 do. */
internal var usesBlurEffect: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

internal actual val blursWithoutEffect: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

internal actual val blursReducedCopies: Boolean = true

internal actual val blursGradientInOneEffect: Boolean
    get() = usesOneEffect && usesBlurEffect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/** Tests turn this off to blur as before Android 13. */
internal var usesOneEffect: Boolean = true

internal actual fun gradientBlurEffect(strongest: Float, fade: BlurGradientType, size: IntSize): RenderEffect =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GradientBlur.effect(strongest, fade, size).asComposeRenderEffect()
    } else {
        error("Android has shaders for effects from version 13 on")
    }

/**
 * One blur whose strength follows the gradient, run on a copy a quarter of the size. An effect here is as large as its
 * layer, so the copy takes up one corner of it. The blur and the sharp picture, each faded to its share, add up to the result.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object GradientBlur {
    fun effect(strongest: Float, fade: BlurGradientType, size: IntSize): PlatformEffect {
        val lightest = minOf(MIN_BLUR_SIGMA, strongest)
        val shrink = if (strongest >= 4 * MIN_BLUR_SIGMA) 4f else 2f
        val small = size.scaledBy(1 / shrink)
        val strength = (fade.brush(size.toSize()) { Color(it, it, it) } as ShaderBrush).createShader(size.toSize())

        // An effect keeps the values its shader had when it was made, so one shader serves them all.
        fun RuntimeShader.effect(values: RuntimeShader.() -> Unit): PlatformEffect {
            values()
            return PlatformEffect.createRuntimeShaderEffect(this, "picture")
        }
        fun blur(x: Float, y: Float) = blurrer.effect {
            setInputShader("strength", strength)
            setFloatUniform("axis", x, y)
            setFloatUniform("shrink", shrink)
            setFloatUniform("size", small.width.toFloat(), small.height.toFloat())
            setFloatUniform("sigmas", strongest / shrink, lightest / shrink)
        }
        val copy = copier.effect {
            setFloatUniform("shrink", shrink)
            setFloatUniform("size", size.width.toFloat(), size.height.toFloat())
        }
        val (first, last) = if (fade.blursDownFirst(size)) blur(0f, 1f) to blur(1f, 0f) else blur(1f, 0f) to blur(0f, 1f)
        val stretched = stretcher.effect {
            setInputShader("strength", strength)
            setFloatUniform("shrink", shrink)
            setFloatUniform("size", small.width.toFloat(), small.height.toFloat())
            setFloatUniform("sigmas", strongest, lightest)
        }
        val sharp = sharpFader.effect {
            setInputShader("strength", strength)
            setFloatUniform("sigmas", strongest, lightest)
        }
        val blurred = listOf(first, last, stretched).fold(copy) { inner, outer -> PlatformEffect.createChainEffect(outer, inner) }
        return PlatformEffect.createBlendModeEffect(sharp, blurred, PlatformBlendMode.PLUS)
    }

    /** Each pixel is the mean of the ones it stands for, so that nothing fine flickers as the picture moves. */
    private val copier by lazy {
        RuntimeShader(
            """
            uniform shader picture;
            uniform float shrink;
            uniform float2 size;
            half4 main(float2 at) {
                float2 from = at * shrink;
                if (from.x > size.x + shrink || from.y > size.y + shrink) return half4(0);
                float2 middle = clamp(from, float2(shrink / 2), size - shrink / 2);
                float near = shrink / 4;
                return (picture.eval(middle + float2(-near, -near)) + picture.eval(middle + float2(near, -near)) +
                    picture.eval(middle + float2(-near, near)) + picture.eval(middle + float2(near, near))) / 4;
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
        RuntimeShader(
            """
            uniform shader picture;
            uniform shader strength;
            uniform float2 axis;
            uniform float shrink;
            uniform float2 size;
            uniform float2 sigmas;
            half4 main(float2 at) {
                if (at.x > size.x || at.y > size.y) return half4(0);
                float sigma = max(strength.eval(at * shrink).r * sigmas.x, sigmas.y);
                float4 sum = picture.eval(at);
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
    private val stretcher by lazy {
        RuntimeShader(
            """
            uniform shader picture;
            uniform shader strength;
            uniform float shrink;
            uniform float2 size;
            uniform float2 sigmas;
            half4 main(float2 at) {
                half share = half(saturate(strength.eval(at).r * sigmas.x / sigmas.y));
                return picture.eval(clamp(at / shrink, float2(0.5), size - 0.5)) * share;
            }
            """,
        )
    }

    private val sharpFader by lazy {
        RuntimeShader(
            """
            uniform shader picture;
            uniform shader strength;
            uniform float2 sigmas;
            half4 main(float2 at) {
                return picture.eval(at) * (1 - half(saturate(strength.eval(at).r * sigmas.x / sigmas.y)));
            }
            """,
        )
    }

    private const val REACH_IN_SIGMAS = 3f

    /** In pixels of the small copy, as a loop in a shader needs a limit. No blur worth drawing reaches farther. */
    private const val FARTHEST = 512
}
