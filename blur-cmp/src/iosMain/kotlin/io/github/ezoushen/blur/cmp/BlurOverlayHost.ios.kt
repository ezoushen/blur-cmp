package io.github.ezoushen.blur.cmp

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFontFamilyResolver
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSNumber
import platform.Foundation.NSStringFromClass
import platform.Foundation.setValue
import platform.Foundation.valueForKey
import platform.QuartzCore.CALayer
import platform.QuartzCore.CATransaction
import platform.UIKit.UIApplication
import platform.UIKit.UIBlurEffect
import platform.UIKit.UIBlurEffectStyle
import platform.UIKit.UIColor
import platform.UIKit.UIView
import platform.UIKit.UIViewAutoresizingFlexibleHeight
import platform.UIKit.UIViewAutoresizingFlexibleWidth
import platform.UIKit.UIViewController
import platform.UIKit.UIVisualEffectView
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.objc.object_getClass

/**
 * iOS BlurOverlayHost using native CABackdropLayer.
 *
 * Two modes based on [LocalBlurOverlayPlatformContext]:
 *
 * **Default (no injected window) — fully integrated, single window:**
 *   CMP MetalView (renders background)
 *     -> one plain-native container UIViewController (child VC of rootVC,
 *        transparent view sibling above the MetalView), holding:
 *          [0] blur backdrop (real native CABackdropLayer view)
 *          [1] content ComposeUIViewController (opaque=false), above the backdrop
 *   No second UIWindow; a modal presented from the host VC covers the content.
 *
 * **Injected window (contentWindow provided):**
 *   The caller owns a UIWindow above the app window.
 *   blur-cmp adds the blur container to that window's rootVC view at index 0
 *   and renders content inline in the current composition.
 *   No additional UIWindow is created.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Deprecated("Put the background under a BlurOverlay in a Box, or blur it with Modifier.contentBlur, which needs Android 10. Will be removed in a later version.")
@Composable
actual fun BlurOverlayHost(
    state: BlurOverlayState,
    modifier: Modifier,
    background: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val config = state.config
    DisposableEffect(state) {
        onDispose {
            state.isReady = false
        }
    }

    if (!state.isEnabled) {
        SideEffect { state.isReady = true }
        Box(modifier = modifier) {
            background()
            content()
        }
        return
    }

    val platformContext = LocalBlurOverlayPlatformContext.current
    val injectedWindow = platformContext.contentWindow

    if (injectedWindow != null) {
        InjectedWindowBlurOverlay(state, modifier, background, content, injectedWindow)
    } else {
        IntegratedBlurOverlay(state, modifier, background, content)
    }
}

/**
 * Injected-window path: adds blur container to the provided window's root VC view.
 * Content renders inline in the caller's composition — same window, same context.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
@Composable
private fun InjectedWindowBlurOverlay(
    state: BlurOverlayState,
    modifier: Modifier,
    background: @Composable () -> Unit,
    content: @Composable () -> Unit,
    window: UIWindow,
) {
    val config = state.config
    val blurState = remember { IosBlurState() }

    DisposableEffect(Unit) {
        val rootView = window.rootViewController?.view
        if (rootView != null) {
            blurState.setupAsBackdrop(rootView, config)
        }
        onDispose {
            blurState.cleanupBackdrop()
        }
    }
    SideEffect {
        state.isReady = blurState.hasBackdrop
    }

    LaunchedEffect(config) {
        blurState.applyConfig(config)
    }

    LaunchedEffect(state.alpha) {
        blurState.applyAlpha(state.alpha)
    }

    Box(modifier = modifier) {
        background()
        content()
    }
}

/**
 * Default path: fully-integrated, single-window model.
 *
 * The backdrop and the content show together on one [OverlaySurface], a child of the host root VC. No second [UIWindow]
 * and no `keyWindow` mutation, so a modal presented from the host VC covers the content correctly.
 */
@Composable
private fun IntegratedBlurOverlay(
    state: BlurOverlayState,
    modifier: Modifier,
    background: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val config = state.config
    var surface by remember { mutableStateOf<OverlaySurface?>(null) }
    var contentDrawn by remember { mutableStateOf(false) }
    val currentContent by rememberUpdatedState(content)
    // The content is in a scene of its own, which would load every font the app already has once more.
    val fonts by rememberUpdatedState(LocalFontFamilyResolver.current)

    DisposableEffect(Unit) {
        val host = findRootViewController()
        val shown = host?.let(OverlaySurfaces::acquire)
        shown?.show(config, state.alpha)
        surface = shown

        onDispose {
            if (shown != null) OverlaySurfaces.release(shown, host)
        }
    }
    LaunchedEffect(surface) {
        val shown = surface ?: return@LaunchedEffect
        // The frame that opens the overlay is the caller's; adding the content's first layout to it would miss one.
        withFrameNanos { }
        shown.showContent(onDrawn = { contentDrawn = true }) {
            CompositionLocalProvider(LocalFontFamilyResolver provides fonts) { currentContent() }
        }
    }
    val ready = contentDrawn && surface?.backdrop?.hasBackdrop == true
    SideEffect {
        state.isReady = ready
    }

    LaunchedEffect(config) {
        surface?.backdrop?.applyConfig(config)
    }

    LaunchedEffect(state.alpha) {
        surface?.backdrop?.applyAlpha(state.alpha)
    }

    // Touch pass-through: the surface is the UIKit hit-test target for the whole window while
    // mounted; see BlurOverlayState.isInteractionEnabled.
    LaunchedEffect(state.isInteractionEnabled) {
        surface?.setInteractionEnabled(state.isInteractionEnabled)
    }

    Box(modifier = modifier) {
        background()
    }
}

internal fun findRootViewController(): UIViewController? = findActiveWindowScene()?.keyWindow?.rootViewController

private fun findActiveWindowScene(): UIWindowScene? {
    val scenes = UIApplication.sharedApplication.connectedScenes
    for (scene in scenes) {
        val windowScene = scene as? UIWindowScene ?: continue
        if (windowScene.keyWindow != null) return windowScene
    }
    return null
}

/**
 * Manages the native iOS blur layer hierarchy.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class IosBlurState {
    private var container: UIView? = null
    private var backdropLayer: CALayer? = null
    private var tintLayer: CALayer? = null
    private var preBlendBackdropView: UIView? = null
    private var preBlendTintLayer: CALayer? = null
    private val maskCache = IosGradientMaskCache()
    private var isBeforeBlurActive = false

    internal val hasBackdrop: Boolean
        get() = backdropLayer != null

    fun applyAlpha(alpha: Float) {
        container?.setAlpha(alpha.toDouble())
    }

    /**
     * Injected-window mode: adds blur container at index 0 of the target view
     * (beneath the ComposeVC's Metal view).
     */
    fun setupAsBackdrop(targetView: UIView, initialConfig: BlurOverlayConfig) {
        targetView.insertSubview(createContainer(targetView), atIndex = 0)
        applyConfig(initialConfig)
    }

    /** Default mode: adds blur container as a top-level subview of the parent. */
    fun setupInView(parentView: UIView) {
        parentView.addSubview(createContainer(parentView))
    }

    private fun createContainer(parentView: UIView): UIView {
        val cont = UIView(frame = parentView.bounds)
        cont.backgroundColor = UIColor.clearColor
        cont.setOpaque(false)
        cont.setUserInteractionEnabled(false)
        cont.setAutoresizingMask(FILL)

        val backdropView = extractBackdropView()
        if (backdropView != null) {
            backdropView.setFrame(cont.bounds)
            backdropView.setAutoresizingMask(FILL)
            cont.addSubview(backdropView)
            backdropLayer = backdropView.layer

            // A view, so that it follows the container when the window changes size.
            val tint = UIView(frame = cont.bounds)
            tint.setAutoresizingMask(FILL)
            cont.addSubview(tint)
            tintLayer = tint.layer
        }

        container = cont
        return cont
    }

    fun cleanupBackdrop() {
        maskCache.release()
        captureScale = 0.0
        teardownPreBlend()
        container?.removeFromSuperview()
        container = null
        backdropLayer = null
        tintLayer = null
    }

    private fun extractBackdropView(): UIView? {
        val effectView = UIVisualEffectView(
            effect = UIBlurEffect.effectWithStyle(UIBlurEffectStyle.UIBlurEffectStyleLight)
        )
        for (i in 0 until effectView.subviews.count()) {
            @Suppress("UNCHECKED_CAST")
            val sv = effectView.subviews[i] as? UIView ?: continue
            val cls = NSStringFromClass(object_getClass(sv)!!)
            if (cls.contains("BackdropView")) {
                sv.removeFromSuperview()
                return sv
            }
        }
        return null
    }

    fun applyConfig(config: BlurOverlayConfig) {
        val backdrop = backdropLayer ?: return

        CATransaction.begin()
        CATransaction.setDisableActions(true)

        // An unblurred backdrop looks like the screen beneath it, but still costs a full-screen capture per frame.
        backdrop.setHidden(config.radius <= 0f)

        val gradient = config.gradient
        if (gradient != null && IosBackdropLayerProvider.isValidForVariableBlur) {
            val mask = maskCache.getOrCreate(gradient)
            if (mask != null) {
                val filter = IosBackdropLayerProvider.createVariableBlurFilter(
                    radius = config.radius.toDouble(), maskImage = mask
                )
                if (filter != null) {
                    applyCaptureScale(backdrop, FULL_CAPTURE_SCALE_RADIUS)
                    setFilterOnLayer(backdrop, filter)
                }
            }
        } else {
            applyCaptureScale(backdrop, config.radius)
            val filter = IosBackdropLayerProvider.createGaussianBlurFilter(
                radius = config.radius.toDouble()
            )
            if (filter != null) {
                setFilterOnLayer(backdrop, filter)
            }
        }

        applyTint(config)
        CATransaction.commit()
    }

    private var systemCaptureScale: Double? = null
    private var captureScale = 0.0

    /**
     * The system captures at an eighth of the screen, which is right for a heavy blur but shows as pixels under a
     * light one. A light blur captures finer, and the scale steps down once the radius hides the difference.
     */
    private fun applyCaptureScale(layer: CALayer, radius: Float) {
        val system = systemCaptureScale
            ?: ((layer.valueForKey("scale") as? NSNumber)?.doubleValue ?: return).also { systemCaptureScale = it }
        val scale = backdropCaptureScale(radius, system)
        if (scale == captureScale) return
        captureScale = scale
        layer.setValue(scale, forKey = "scale")
    }

    private fun setFilterOnLayer(layer: CALayer, filter: platform.darwin.NSObject) {
        val arr = platform.Foundation.NSMutableArray()
        arr.addObject(filter)
        layer.setValue(arr, forKey = "filters")
    }

    private fun applyTint(config: BlurOverlayConfig) {
        val hasTint = config.tintColorValue != 0L

        if (hasTint && config.tintOrder == TintOrder.PRE_BLUR) {
            if (!isBeforeBlurActive) setupPreBlend()
            val color = argbToUIColor(config.tintColorValue)
            val filterName = IosBlendModeMapper.toCompositingFilterName(config.tintBlendMode)
            preBlendTintLayer?.backgroundColor = color?.CGColor
            preBlendTintLayer?.compositingFilter = filterName
            tintLayer?.backgroundColor = null
            tintLayer?.compositingFilter = null
        } else if (hasTint && config.tintOrder == TintOrder.POST_BLUR) {
            teardownPreBlend()
            val color = argbToUIColor(config.tintColorValue)
            val filterName = IosBlendModeMapper.toCompositingFilterName(config.tintBlendMode)
            tintLayer?.backgroundColor = color?.CGColor
            tintLayer?.compositingFilter = filterName
        } else {
            teardownPreBlend()
            tintLayer?.backgroundColor = null
            tintLayer?.compositingFilter = null
        }
    }

    private fun setupPreBlend() {
        val cont = container ?: return
        val preBlendView = extractBackdropView() ?: return
        preBlendView.setFrame(cont.bounds)
        preBlendView.setAutoresizingMask(FILL)
        val zeroFilter = IosBackdropLayerProvider.createGaussianBlurFilter(radius = 0.0)
        if (zeroFilter != null) {
            val arr = platform.Foundation.NSMutableArray(capacity = 1u)
            arr.addObject(zeroFilter)
            preBlendView.layer.setValue(arr, forKey = "filters")
        }
        val tint = CALayer()
        tint.setFrame(cont.layer.bounds)
        preBlendView.layer.addSublayer(tint)
        cont.insertSubview(preBlendView, atIndex = 0)
        preBlendBackdropView = preBlendView
        preBlendTintLayer = tint
        isBeforeBlurActive = true
    }

    private fun teardownPreBlend() {
        preBlendBackdropView?.removeFromSuperview()
        preBlendBackdropView = null
        preBlendTintLayer = null
        isBeforeBlurActive = false
    }

    private fun argbToUIColor(argb: Long): UIColor? {
        if (argb == 0L) return null
        val v = argb.toInt()
        return UIColor(
            red = ((v ushr 16) and 0xFF) / 255.0,
            green = ((v ushr 8) and 0xFF) / 255.0,
            blue = (v and 0xFF) / 255.0,
            alpha = ((v ushr 24) and 0xFF) / 255.0,
        )
    }
}

/** Backdrop pixels captured per screen point at [radius]; never coarser than the [system] scale. */
internal fun backdropCaptureScale(radius: Float, system: Double): Double = when {
    radius < 2f -> 1.0
    radius < 4f -> 0.5
    radius < FULL_CAPTURE_SCALE_RADIUS -> 0.25
    else -> system
}.coerceAtLeast(system)

/** From this radius up, the system's own capture scale is indistinguishable from a finer one. */
private const val FULL_CAPTURE_SCALE_RADIUS = 8f

private val FILL = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
