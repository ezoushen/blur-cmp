package io.github.ezoushen.blur.cmp

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import platform.CoreFoundation.CFRunLoopRunInMode
import platform.CoreFoundation.kCFRunLoopDefaultMode
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNumber
import platform.Foundation.valueForKey
import platform.UIKit.UINavigationController
import platform.UIKit.UIView
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.beginAppearanceTransition
import platform.UIKit.endAppearanceTransition

@OptIn(
    ExperimentalForeignApi::class,
    BetaInteropApi::class,
    ExperimentalComposeUiApi::class,
    ExperimentalNativeApi::class,
    NativeRuntimeApi::class,
)
class IosBlurStateTest {
    @Test
    fun lightBlurCapturesFinerThanTheSystemScale() {
        assertEquals(1.0, backdropCaptureScale(radius = 0f, factor = 1f, system = 0.125))
        assertEquals(0.5, backdropCaptureScale(radius = 2f, factor = 1f, system = 0.125))
        assertEquals(0.25, backdropCaptureScale(radius = 4f, factor = 1f, system = 0.125))
    }

    @Test
    fun captureIsNeverFinerThanTheDownsampleFactor() {
        assertEquals(0.5, backdropCaptureScale(radius = 0f, factor = 2f, system = 0.125))
        assertEquals(0.25, backdropCaptureScale(radius = 0f, factor = 4f, system = 0.125))
        assertEquals(0.125, backdropCaptureScale(radius = 0f, factor = 8f, system = 0.125))
    }

    @Test
    fun heavyBlurKeepsTheSystemScale() {
        assertEquals(0.125, backdropCaptureScale(radius = 8f, factor = 1f, system = 0.125))
        assertEquals(0.125, backdropCaptureScale(radius = 20f, factor = 4f, system = 0.125))
    }

    @Test
    fun captureIsNeverCoarserThanTheSystemScale() {
        assertEquals(0.5, backdropCaptureScale(radius = 4f, factor = 1f, system = 0.5))
        assertEquals(0.125, backdropCaptureScale(radius = 0f, factor = 16f, system = 0.125))
    }

    @Test
    fun backdropLayerFollowsTheDownsampleFactor() {
        val target = UIView()
        val state = IosBlurState()
        state.setupAsBackdrop(target, BlurOverlayConfig(radius = 1f, downsampleFactor = 1f))
        val layer = ((target.subviews.single() as UIView).subviews.first() as UIView).layer
        fun scale() = (layer.valueForKey("scale") as NSNumber).doubleValue

        assertEquals(1.0, scale())
        state.applyConfig(BlurOverlayConfig(radius = 1f, downsampleFactor = 2f))
        assertEquals(0.5, scale())
    }

    @Test
    fun readinessTracksBackdropLifecycle() {
        val state = IosBlurState()

        assertFalse(state.hasBackdrop)
        state.setupAsBackdrop(UIView(), BlurOverlayConfig.Default)
        assertTrue(state.hasBackdrop)

        state.cleanupBackdrop()
        assertFalse(state.hasBackdrop)
    }

    @Test
    fun backdropIsHiddenWhileItWouldBlurNothing() {
        val target = UIView()
        val state = IosBlurState()

        state.setupAsBackdrop(target, BlurOverlayConfig(radius = 0f))
        val backdrop = (target.subviews.single() as UIView).subviews.first() as UIView
        assertTrue(backdrop.layer.hidden)

        state.applyConfig(BlurOverlayConfig(radius = 1f))
        assertFalse(backdrop.layer.hidden)
    }

    /** Compose needs Metal, which a test process does not have, so an empty controller stands in for the content. */
    private val pool = OverlaySurfacePool { host -> OverlaySurface(host) { UIViewController() } }

    @Test
    fun closedSurfaceIsHiddenAndReusedInTheSameWindowOnly() {
        val host = windowWithRoot().rootViewController!!
        val otherHost = windowWithRoot().rootViewController!!

        val surface = pool.acquire(host)
        surface.show(BlurOverlayConfig.Default, alpha = 1f)
        surface.showContent(onDrawn = {}) {}
        val container = host.view.subviews.single() as UIView
        assertFalse(container.hidden)

        pool.release(surface, host)
        assertTrue(container.hidden)

        val reopened = pool.acquire(host)
        assertSame(surface, reopened)
        pool.release(reopened, host)

        assertNotSame(surface, pool.acquire(otherHost))
        assertTrue(host.view.subviews.isEmpty())
    }

    @Test
    fun aClosedSurfaceDoesNotKeepItsHostAlive() {
        val host = autoreleasepool { closeASurfaceIn(windowWithRoot()) }
        repeat(3) {
            GC.collect()
            // Once the main run loop has run in this process, collected UIKit objects are released on it.
            CFRunLoopRunInMode(kCFRunLoopDefaultMode, 0.01, false)
        }

        assertNull(host.value)
    }

    private fun closeASurfaceIn(window: UIWindow): WeakReference<UIViewController> {
        val host = window.rootViewController!!
        val surface = pool.acquire(host)
        surface.show(BlurOverlayConfig.Default, alpha = 1f)
        surface.showContent(onDrawn = {}) {}
        pool.release(surface, host)
        window.rootViewController = UIViewController()
        return WeakReference(host)
    }

    @Test
    fun preparingASurfaceReplacesOneOfAnotherWindow() {
        val old = windowWithRoot().rootViewController!!
        val new = windowWithRoot().rootViewController!!
        pool.prewarm(old)

        pool.prewarm(new)

        assertTrue(old.view.subviews.isEmpty())
        assertEquals(1, new.view.subviews.size)
    }

    @Test
    fun onlyOneClosedSurfaceStaysInTheWindow() {
        val host = windowWithRoot().rootViewController!!
        val lower = pool.acquire(host)
        val upper = pool.acquire(host)
        assertEquals(2, host.view.subviews.size)

        pool.release(upper, host)
        pool.release(lower, host)
        assertEquals(1, host.view.subviews.size)
        assertSame(upper, pool.acquire(host))
    }

    @Test
    fun reopenedSurfaceComesUpInFrontAndTakesTouches() {
        val host = windowWithRoot().rootViewController!!
        val surface = pool.acquire(host)
        surface.show(BlurOverlayConfig.Default, alpha = 1f)
        surface.showContent(onDrawn = {}) {}
        surface.setInteractionEnabled(false)
        val container = host.view.subviews.single() as UIView
        pool.release(surface, host)
        host.view.addSubview(UIView())

        pool.acquire(host).show(BlurOverlayConfig.Default, alpha = 1f)

        assertEquals<Any?>(container, host.view.subviews.last())
        assertTrue(container.userInteractionEnabled)
    }

    @Test
    fun screenLearnsThatItIsCovered() = assertTrue(isToldWhenCovered { })

    @Test
    fun screenLearnsThatItIsCoveredOverAPreparedSurface() = assertTrue(isToldWhenCovered { host -> pool.prewarm(host) })

    @Test
    fun screenLearnsThatItIsCoveredOverAClosedSurface() = assertTrue(
        isToldWhenCovered { host ->
            val surface = pool.acquire(host)
            surface.show(BlurOverlayConfig.Default, alpha = 1f)
            surface.showContent(onDrawn = {}) {}
            pool.release(surface, host)
        },
    )

    private fun isToldWhenCovered(prepare: (host: UIViewController) -> Unit): Boolean {
        val screen = CoveredScreen()
        val host = windowWithRoot(UINavigationController(rootViewController = screen)).rootViewController!!
        prepare(host)
        host.beginAppearanceTransition(false, animated = false)
        host.endAppearanceTransition()
        return screen.covered
    }

    private class CoveredScreen : UIViewController(nibName = null, bundle = null) {
        var covered = false

        override fun viewDidDisappear(animated: Boolean) {
            super.viewDidDisappear(animated)
            covered = true
        }
    }

    private val windows = mutableListOf<UIWindow>()

    private fun windowWithRoot(root: UIViewController = UIViewController()) =
        UIWindow(frame = CGRectMake(0.0, 0.0, 100.0, 200.0)).apply {
            rootViewController = root
            setHidden(false)
            windows += this
        }

    @Test
    fun replacingStateTransfersReadinessWithoutRecreatingBackdrop() {
        val rootViewController = UIViewController()
        val window = UIWindow(frame = CGRectMake(0.0, 0.0, 1.0, 1.0)).apply {
            this.rootViewController = rootViewController
        }
        val firstState = BlurOverlayState(BlurOverlayConfig.Default)
        val replacementState = BlurOverlayState(BlurOverlayConfig.Default)
        val currentState = mutableStateOf(firstState)
        val scene = ImageComposeScene(width = 1, height = 1) {
            CompositionLocalProvider(
                LocalBlurOverlayPlatformContext provides
                    BlurOverlayPlatformContext(contentWindow = window),
            ) {
                BlurOverlay(state = currentState.value) {}
            }
        }

        try {
            scene.render()
            assertTrue(firstState.isReady)
            val originalBackdrop = rootViewController.view.subviews.single()

            currentState.value = replacementState
            scene.render(1L)

            assertTrue(originalBackdrop == rootViewController.view.subviews.single())
            assertFalse(firstState.isReady)
            assertTrue(replacementState.isReady)
        } finally {
            scene.close()
        }

        assertFalse(replacementState.isReady)
        assertTrue(rootViewController.view.subviews.isEmpty())
    }
}
