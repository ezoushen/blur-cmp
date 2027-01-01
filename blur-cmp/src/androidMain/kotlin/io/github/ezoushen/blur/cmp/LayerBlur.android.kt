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
import android.graphics.RenderEffect as PlatformEffect

internal actual val hasBlurEffect: Boolean get() = usesBlurEffect

/** Tests turn this off to blur as Android 10 and 11 do. */
internal var usesBlurEffect: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

internal actual val blursWithoutEffect: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

internal actual val blursReducedCopies: Boolean = true

internal actual val blursGradientInOneEffect: Boolean = false

internal actual fun gradientBlurEffect(strongest: Float, fade: BlurGradientType, size: IntSize): RenderEffect =
    error("Android blurs a gradient in separate passes")

internal actual val blursGradientInPasses: Boolean
    get() = usesOneEffect && usesBlurEffect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/** Tests turn this off to blur as before Android 13. */
internal var usesOneEffect: Boolean = true

internal actual fun gradientBlurPasses(
    strongest: Float,
    lightest: Float,
    fade: BlurGradientType,
    area: IntSize,
    small: IntSize,
): Pair<RenderEffect, RenderEffect> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GradientBlur.passes(strongest, lightest, fade, area, small)
    } else {
        error("Android has shaders for effects from version 13 on")
    }

/**
 * Two one-axis blur effects run in turn on separate layers of size [small] for an area of `area`. `strongest` and
 * `lightest` are sigmas in pixels of `area`: the blur strength follows `fade` scaled by `strongest` and floors at
 * `lightest`, leaving the caller to mix in the sharp picture below `lightest`. Keeping each pass in a layer of its own
 * avoids chaining runtime shaders: HWUI clips chained runtime shaders to the visible or damaged rectangle, which would
 * hide pixels the next pass reads.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object GradientBlur {
    fun passes(
        strongest: Float,
        lightest: Float,
        fade: BlurGradientType,
        area: IntSize,
        small: IntSize,
    ): Pair<RenderEffect, RenderEffect> {
        val scaleX = area.width.toFloat() / small.width
        val scaleY = area.height.toFloat() / small.height
        val strength = (fade.brush(area.toSize()) { Color(it, it, it) } as ShaderBrush).createShader(area.toSize())

        // An effect keeps the values its shader had when it was made, so one shader serves them all.
        fun blur(x: Float, y: Float): RenderEffect {
            val axisScale = if (x != 0f) scaleX else scaleY
            blurrer.setInputShader("strength", strength)
            blurrer.setFloatUniform("axis", x, y)
            blurrer.setFloatUniform("scale", scaleX, scaleY)
            blurrer.setFloatUniform("size", small.width.toFloat(), small.height.toFloat())
            blurrer.setFloatUniform("sigmas", strongest / axisScale, lightest / axisScale)
            return PlatformEffect.createRuntimeShaderEffect(blurrer, "picture").asComposeRenderEffect()
        }
        return if (fade.blursDownFirst(area)) blur(0f, 1f) to blur(1f, 0f) else blur(1f, 0f) to blur(0f, 1f)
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
            uniform float2 scale;
            uniform float2 size;
            uniform float2 sigmas;
            half4 main(float2 at) {
                float sigma = max(strength.eval(at * scale).r * sigmas.x, sigmas.y);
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

    private const val REACH_IN_SIGMAS = 3f

    /** In pixels of the small copy, as a loop in a shader needs a limit. No blur worth drawing reaches farther. */
    private const val FARTHEST = 512
}
