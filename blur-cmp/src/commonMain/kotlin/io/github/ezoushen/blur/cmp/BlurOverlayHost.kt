package io.github.ezoushen.blur.cmp

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * A composable that blurs whatever is behind it and renders [content] sharply on top.
 *
 * Architecture per platform:
 * - **Android**: the custom Kawase pipeline captures everything drawn below the
 *   overlay in its source hierarchy. Each simultaneous sibling or nested
 *   modal overlay composites every lower window from the Activity upward.
 * - **iOS**: CABackdropLayer captures live window content below it at the GPU compositor level.
 *
 * Usage:
 * ```kotlin
 * Box(Modifier.fillMaxSize()) {
 *     MyScene()  // this gets blurred
 *
 *     BlurOverlay(state = blurState) {
 *         Controls()  // this stays sharp on top
 *     }
 * }
 * ```
 *
 * When [onDismissRequest] is `null` the overlay renders inline in the
 * current Compose tree — the caller is responsible for hosting it in a
 * surface that gives the backdrop a stable region to blur (typically the
 * activity / view-controller's root). When [onDismissRequest] is non-null
 * the overlay is hosted in a [BackdropBlurDialog] automatically: on
 * Android every overlay creates a transparent edge-to-edge `Dialog` and
 * composites the Activity and all lower overlay windows. On iOS the wrapper
 * is a passthrough because the native modal presentation chain already
 * supplies an equivalent surface.
 *
 * Pass [onDismissRequest] whenever the overlay represents a stand-alone
 * presentation (menu, sheet, fullscreen blur backdrop); omit it when the
 * overlay is composed inline as one element of a larger compose tree.
 *
 * @param state Controls blur configuration at runtime. Create via [rememberBlurOverlayState].
 * @param modifier Places the overlay on Android. On iOS the blur always fills the window, above everything else in it, and
 * so does [content], unless a [BlurOverlayPlatformContext] names the window. To blur a part of a screen, use [backdropBlur].
 * @param content Composable drawn sharp on top of the blur effect.
 */
@Composable
fun BlurOverlay(
    state: BlurOverlayState,
    modifier: Modifier = Modifier,
    onDismissRequest: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (onDismissRequest != null) {
        BackdropBlurDialog(onDismissRequest = onDismissRequest) {
            PlatformBlurOverlay(state, modifier, content)
        }
    } else {
        PlatformBlurOverlay(state, modifier, content)
    }
}

@Composable
internal expect fun PlatformBlurOverlay(
    state: BlurOverlayState,
    modifier: Modifier,
    content: @Composable () -> Unit,
)
