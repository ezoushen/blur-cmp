package io.github.ezoushen.blur.cmp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIColor
import platform.UIKit.UIView
import platform.UIKit.UIViewAutoresizingFlexibleHeight
import platform.UIKit.UIViewAutoresizingFlexibleWidth
import platform.UIKit.UIViewAutoresizingNone
import platform.UIKit.UIViewController
import platform.UIKit.addChildViewController
import platform.UIKit.beginAppearanceTransition
import platform.UIKit.didMoveToParentViewController
import platform.UIKit.endAppearanceTransition
import platform.UIKit.removeFromParentViewController
import platform.UIKit.willMoveToParentViewController
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference

/**
 * The native views one overlay shows on, a single child view controller of [host] while it shows:
 *
 * ```
 * container (plain, transparent UIViewController)
 *   ├─ backdrop (CABackdropLayer view)
 *   └─ content  (ComposeUIViewController, opaque = false)
 * ```
 *
 * The container must be a plain [UIViewController]: a Compose view is itself a Metal surface, and a backdrop nested in
 * one stops capturing.
 *
 * A surface can be parked and shown again. Parked, it stays in the window, because Compose destroys the scene of a view
 * that leaves it, but it is hidden, has no content and holds no full-screen drawable. It is no child of [host] then: a
 * navigation controller takes its last child for the screen on top, and would tell the surface, not that screen, when a
 * presentation covers it. The screen would go on running underneath, with all its graphics memory.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
internal class OverlaySurface(
    host: UIViewController,
    createContent: (@Composable () -> Unit) -> UIViewController = ::transparentComposeViewController,
) {
    private class Showing(val onContentDrawn: () -> Unit, val content: @Composable () -> Unit)

    /** Weak, as a parked surface may outlive the screens it was made for. */
    private val host = WeakReference(host)
    val backdrop = IosBlurState()
    private var showing by mutableStateOf<Showing?>(null)
    private val container = UIViewController(nibName = null, bundle = null)
    private val content = createContent { Content() }

    init {
        container.view.makeTransparent()
        container.view.setHidden(true)
        container.view.setFrame(host.view.bounds)
        container.view.setAutoresizingMask(FILL)
        host.view.addSubview(container.view)

        backdrop.setupInView(container.view)

        content.view.makeTransparent()
        content.view.setFrame(PARKED_FRAME)
        container.addChildViewController(content)
        container.view.addSubview(content.view)
        // UIKit sends no appearance callbacks for a child of a visible parent. Compose creates its scene on the first
        // one, and its bookkeeping drifts unless every begin has its end.
        appear(true)
        appear(false)
        content.didMoveToParentViewController(container)
    }

    fun isUsableIn(host: UIViewController): Boolean =
        this.host.value == host && container.view.window != null && container.view.superview == host.view

    fun show(config: BlurOverlayConfig, alpha: Float) {
        val host = host.value ?: return
        backdrop.applyConfig(config)
        backdrop.applyAlpha(alpha)
        setInteractionEnabled(true)
        host.addChildViewController(container)
        container.didMoveToParentViewController(host)
        host.view.bringSubviewToFront(container.view)
        container.view.setHidden(false)
    }

    /** Composes and draws [content] in the current frame, which it can fill: call it in one of its own. */
    fun showContent(onDrawn: () -> Unit, content: @Composable () -> Unit) {
        showing = Showing(onDrawn, content)
        this.content.view.setFrame(container.view.bounds)
        this.content.view.setAutoresizingMask(FILL)
        appear(true)
    }

    fun park() {
        hideContent()
        container.willMoveToParentViewController(null)
        container.removeFromParentViewController()
        container.view.setHidden(true)
        content.view.setAutoresizingMask(UIViewAutoresizingNone)
        content.view.setFrame(PARKED_FRAME)
    }

    private fun hideContent() {
        if (showing == null) return
        showing = null
        appear(false)
    }

    fun dispose() {
        hideContent()
        content.willMoveToParentViewController(null)
        content.view.removeFromSuperview()
        content.removeFromParentViewController()
        backdrop.cleanupBackdrop()
        container.willMoveToParentViewController(null)
        container.view.removeFromSuperview()
        container.removeFromParentViewController()
    }

    fun setInteractionEnabled(enabled: Boolean) = container.view.setUserInteractionEnabled(enabled)

    private fun appear(appearing: Boolean) {
        content.beginAppearanceTransition(appearing, animated = false)
        content.endAppearanceTransition()
    }

    @Composable
    private fun Content() {
        val showing = showing ?: return
        // Nothing one overlay remembered may reach the next one shown here.
        key(showing) {
            ProvideOwnViewModels {
                Box(Modifier.fillMaxSize()) { showing.content() }
            }
            LaunchedEffect(Unit) {
                // Resumes on the frame after the one that first drew the content.
                withFrameNanos { }
                showing.onContentDrawn()
            }
        }
    }

    private companion object {
        val FILL = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
        val PARKED_FRAME = CGRectMake(0.0, 0.0, 1.0, 1.0)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun transparentComposeViewController(content: @Composable () -> Unit) = ComposeUIViewController(
    configure = {
        opaque = false
        // Whether to check is the app's choice, made where it creates its own Compose view controller.
        enforceStrictPlistSanityCheck = false
    },
    content = content,
)

/** Keeps one closed surface for the next overlay: building one takes longer than a frame. */
internal class OverlaySurfacePool(private val create: (host: UIViewController) -> OverlaySurface) {
    private var spare: OverlaySurface? = null

    fun acquire(host: UIViewController): OverlaySurface {
        val kept = spare
        spare = null
        if (kept?.isUsableIn(host) == true) return kept
        kept?.dispose()
        return create(host)
    }

    fun release(surface: OverlaySurface, host: UIViewController) {
        if (spare == null && surface.isUsableIn(host)) {
            surface.park()
            spare = surface
        } else {
            surface.dispose()
        }
    }

    fun prewarm(host: UIViewController) {
        if (spare?.isUsableIn(host) == true) return
        spare?.dispose()
        spare = create(host)
    }
}

internal val OverlaySurfaces = OverlaySurfacePool { host -> OverlaySurface(host) }

/** View models of an overlay's content live as long as that content, not as long as the surface it is shown on. */
@Composable
private fun ProvideOwnViewModels(content: @Composable () -> Unit) {
    val scene = LocalViewModelStoreOwner.current
    val own = remember {
        if (scene is HasDefaultViewModelProviderFactory) OwnViewModelsWithDefaults(scene) else OwnViewModels()
    }
    DisposableEffect(Unit) { onDispose { own.viewModelStore.clear() } }
    CompositionLocalProvider(LocalViewModelStoreOwner provides own, content = content)
}

private open class OwnViewModels : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

private class OwnViewModelsWithDefaults(scene: HasDefaultViewModelProviderFactory) :
    OwnViewModels(),
    HasDefaultViewModelProviderFactory by scene

@OptIn(ExperimentalForeignApi::class)
private fun UIView.makeTransparent() {
    backgroundColor = UIColor.clearColor
    setOpaque(false)
}
