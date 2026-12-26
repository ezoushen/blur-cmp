package io.github.ezoushen.blur.demo

import android.content.Intent
import android.graphics.BlendMode
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.BlurConfig
import io.github.ezoushen.blur.BlurGradient
import io.github.ezoushen.blur.cmp.BlurBlendMode
import io.github.ezoushen.blur.cmp.BlurGradientType
import io.github.ezoushen.blur.cmp.BlurOverlay
import io.github.ezoushen.blur.cmp.BlurOverlayConfig
import io.github.ezoushen.blur.cmp.BlurOverlayHost
import io.github.ezoushen.blur.cmp.BlurOverlayState
import io.github.ezoushen.blur.cmp.TintOrder
import io.github.ezoushen.blur.cmp.rememberBlurOverlayState
import io.github.ezoushen.blur.cmp.withTint
import io.github.ezoushen.blur.view.BlurView
import io.github.ezoushen.blur.view.VariableBlurView
import java.util.concurrent.atomic.AtomicReference
import org.junit.Test
import org.junit.runner.RunWith

/** A flat picture is the same after any blur, so a wrong colour on the screen can only come from the tint. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class TintBlendModeTest {
    @Test fun evenOverlayBlendsAPreBlurTintInEveryMode() = showsEveryMode(TintOrder.PRE_BLUR, ::overlay)
    @Test fun gradientOverlayBlendsAPreBlurTintInEveryMode() = showsEveryMode(TintOrder.PRE_BLUR, ::gradientOverlay)
    @Test fun evenOverlayHostBlendsAPreBlurTintInEveryMode() = showsEveryMode(TintOrder.PRE_BLUR, ::overlayHost)
    @Test fun gradientOverlayHostBlendsAPreBlurTintInEveryMode() = showsEveryMode(TintOrder.PRE_BLUR, ::gradientOverlayHost)
    @Test fun blurViewBlendsAPreBlurTintInEveryMode() = showsEveryMode(TintOrder.PRE_BLUR, ::blurView)
    @Test fun kawaseBlurViewBlendsAPreBlurTintInEveryMode() = showsEveryMode(TintOrder.PRE_BLUR, ::kawaseBlurView)
    @Test fun variableBlurViewBlendsAPreBlurTintInEveryMode() = showsEveryMode(TintOrder.PRE_BLUR, ::variableBlurView)

    @Test fun evenOverlayBlendsAPostBlurTintInEveryMode() = showsEveryMode(TintOrder.POST_BLUR, ::overlay)
    @Test fun gradientOverlayBlendsAPostBlurTintInEveryMode() = showsEveryMode(TintOrder.POST_BLUR, ::gradientOverlay)
    @Test fun evenOverlayHostBlendsAPostBlurTintInEveryMode() = showsEveryMode(TintOrder.POST_BLUR, ::overlayHost)
    @Test fun gradientOverlayHostBlendsAPostBlurTintInEveryMode() = showsEveryMode(TintOrder.POST_BLUR, ::gradientOverlayHost)
    @Test fun blurViewBlendsAPostBlurTintInEveryMode() = showsEveryMode(TintOrder.POST_BLUR, ::blurView)
    @Test fun kawaseBlurViewBlendsAPostBlurTintInEveryMode() = showsEveryMode(TintOrder.POST_BLUR, ::kawaseBlurView)
    @Test fun variableBlurViewBlendsAPostBlurTintInEveryMode() = showsEveryMode(TintOrder.POST_BLUR, ::variableBlurView)

    @Test fun evenOverlayShowsTheLatestPreBlurTint() = showsTheLatestTint(::overlay)
    @Test fun gradientOverlayShowsTheLatestPreBlurTint() = showsTheLatestTint(::gradientOverlay)
    @Test fun evenOverlayHostShowsTheLatestPreBlurTint() = showsTheLatestTint(::overlayHost)
    @Test fun gradientOverlayHostShowsTheLatestPreBlurTint() = showsTheLatestTint(::gradientOverlayHost)
    @Test fun blurViewShowsTheLatestPreBlurTint() = showsTheLatestTint(::blurView)
    @Test fun kawaseBlurViewShowsTheLatestPreBlurTint() = showsTheLatestTint(::kawaseBlurView)
    @Test fun variableBlurViewShowsTheLatestPreBlurTint() = showsTheLatestTint(::variableBlurView)

    /** Every mode in turn on one static blur, so each change must reach the screen without an update request. */
    private fun showsEveryMode(order: TintOrder, mount: (MainActivity, TintOrder) -> Tinted) = withBlur(order, mount) { blur ->
        for (mode in BlurBlendMode.entries) {
            blur.set(TINT, mode)
            assertScreenShows(BLENDED.getValue(mode), "$order $mode")
        }
    }

    /** A static blur gets no update request, and changes made right after one another must not leave an earlier one behind. */
    private fun showsTheLatestTint(mount: (MainActivity, TintOrder) -> Tinted) = withBlur(TintOrder.PRE_BLUR, mount) { blur ->
        blur.set(TINT, BlurBlendMode.Normal)
        assertScreenShows(BLENDED.getValue(BlurBlendMode.Normal), "the first tint")
        // Each change lands at another point of the time a frame takes to arrive.
        for (step in 0 until 12) {
            blur.set(if (step % 2 == 0) Color.Green else Color.Blue, BlurBlendMode.Normal)
            Thread.sleep(step % 4 * 5L)
        }
        blur.set(Color.Red, BlurBlendMode.Normal)
        assertScreenShows(Color.Red, "red after other tints")
        Thread.sleep(SETTLE_MS)
        assertScreenShows(Color.Red, "red once things have settled")
    }

    private fun withBlur(order: TintOrder, mount: (MainActivity, TintOrder) -> Tinted, block: (Tinted) -> Unit) {
        val intent = Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_EMPTY_CONTENT, true)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var blur: Tinted
            scenario.onActivity {
                activity = it
                blur = mount(it, order)
            }
            try {
                block(blur)
            } finally {
                // Closing the scenario waits for an idle main thread, which a blur on the screen never leaves.
                onMainThread { activity.setContentView(View(activity)) }
            }
        }
    }

    private fun overlay(activity: MainActivity, order: TintOrder) = composeOverlay(activity, order, null, host = false)
    private fun gradientOverlay(activity: MainActivity, order: TintOrder) = composeOverlay(activity, order, GRADIENT, host = false)
    private fun overlayHost(activity: MainActivity, order: TintOrder) = composeOverlay(activity, order, null, host = true)
    private fun gradientOverlayHost(activity: MainActivity, order: TintOrder) = composeOverlay(activity, order, GRADIENT, host = true)

    @Suppress("DEPRECATION")
    private fun composeOverlay(activity: MainActivity, order: TintOrder, gradient: BlurGradientType?, host: Boolean): Tinted {
        val state = AtomicReference<BlurOverlayState>()
        activity.setContent {
            val remembered = rememberBlurOverlayState(
                BlurOverlayConfig(radius = RADIUS, gradient = gradient, isLive = false, tintOrder = order).withTint(TINT),
            )
            state.set(remembered)
            val picture = Modifier.fillMaxSize().background(PICTURE)
            if (host) {
                BlurOverlayHost(remembered, background = { Box(picture) }, content = {})
            } else {
                Box(picture)
                BlurOverlay(remembered, Modifier.fillMaxSize()) {}
            }
        }
        return Tinted { color, mode ->
            onMainThread { state.get().config = state.get().config.withTint(color).copy(tintBlendMode = mode) }
        }
    }

    /** Blurs with a RenderNode on Android 12+, and as [kawaseBlurView] does before that. */
    private fun blurView(activity: MainActivity, order: TintOrder) = blurView(activity, order, BlurView(activity))
    private fun kawaseBlurView(activity: MainActivity, order: TintOrder) = blurView(activity, order, BlurView.kawase(activity))

    private fun blurView(activity: MainActivity, order: TintOrder, view: BlurView): Tinted {
        view.setIsLive(false)
        return showOnPicture(activity, view) { color, mode ->
            view.setBlurConfig(config(order, color, mode))
        }
    }

    private fun variableBlurView(activity: MainActivity, order: TintOrder): Tinted {
        val view = VariableBlurView(activity).apply {
            setIsLive(false)
            setBlurGradient(BlurGradient.verticalGradient(8f, RADIUS))
        }
        return showOnPicture(activity, view) { color, mode ->
            view.setBlurConfig(config(order, color, mode))
        }
    }

    private fun showOnPicture(activity: MainActivity, view: View, change: (Color, BlurBlendMode) -> Unit): Tinted {
        val picture = FrameLayout(activity).apply {
            setBackgroundColor(PICTURE.toArgb())
            addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        activity.setContentView(picture)
        return Tinted { color, mode -> onMainThread { change(color, mode) } }
    }

    private fun config(order: TintOrder, color: Color, mode: BlurBlendMode) = BlurConfig(
        radius = RADIUS,
        tintColor = color.toArgb(),
        tintBlendModeOrdinal = mode.takeIf { it != BlurBlendMode.Normal }?.let { androidBlendMode(it).ordinal },
        tintOrder = order,
    )

    /** Spelled out, not looked up in the library, so that a wrong mapping there shows. */
    private fun androidBlendMode(mode: BlurBlendMode): BlendMode = when (mode) {
        BlurBlendMode.Normal -> BlendMode.SRC_OVER
        BlurBlendMode.ColorDodge -> BlendMode.COLOR_DODGE
        BlurBlendMode.ColorBurn -> BlendMode.COLOR_BURN
        BlurBlendMode.Multiply -> BlendMode.MULTIPLY
        BlurBlendMode.Screen -> BlendMode.SCREEN
        BlurBlendMode.Overlay -> BlendMode.OVERLAY
        BlurBlendMode.SoftLight -> BlendMode.SOFT_LIGHT
        BlurBlendMode.HardLight -> BlendMode.HARD_LIGHT
        BlurBlendMode.Darken -> BlendMode.DARKEN
        BlurBlendMode.Lighten -> BlendMode.LIGHTEN
        BlurBlendMode.Difference -> BlendMode.DIFFERENCE
        BlurBlendMode.Exclusion -> BlendMode.EXCLUSION
    }

    /** Unlike [ActivityScenario.onActivity] this does not wait for an idle main thread. */
    private fun onMainThread(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun interface Tinted {
        fun set(color: Color, mode: BlurBlendMode)
    }

    private companion object {
        const val RADIUS = 20f
        const val SETTLE_MS = 700L

        /** Blurs everywhere, so no row of the screen shows the picture untouched. */
        val GRADIENT = BlurGradientType.verticalTopToBottom(startIntensity = 1f, endIntensity = 0.5f)
    }
}
