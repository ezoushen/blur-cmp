package io.github.ezoushen.blur.cmp

import android.app.Activity
import android.graphics.BlendModeColorFilter
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.Choreographer
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnPreDraw
import io.github.ezoushen.blur.BlurConfig
import io.github.ezoushen.blur.BlurPipelineStrategy
import io.github.ezoushen.blur.capture.BackdropCapturePrefix
import io.github.ezoushen.blur.capture.BackdropCaptureSource
import io.github.ezoushen.blur.capture.SurfaceCapture
import io.github.ezoushen.blur.engine.AsyncBackdropView
import io.github.ezoushen.blur.engine.BackdropRenderers
import io.github.ezoushen.blur.view.BlurView
import io.github.ezoushen.blur.view.VariableBlurView

/**
 * Android BlurOverlayHost using blur-core's native BlurView/VariableBlurView.
 *
 * Rendering pipeline: capture → tint (with blend mode) → blur → render.
 *
 * On API 29+ a uniform blur runs off the UI thread ([AsyncBackdropView]), over any number of windows. Gradients,
 * a tint applied before the blur and windows with a SurfaceView stay on BlurView.
 *
 * Alpha capture strategy:
 * - Fade-in (alpha increasing): live capture stays ON. The blur needs fresh
 *   content since there may be no prior captured frame. The dirty flag side
 *   effect of sourceView.draw() is acceptable because the blur is covering
 *   the background anyway.
 * - Fade-out (alpha decreasing): live capture stops. The blur holds its last
 *   captured frame while fading. This avoids sourceView.draw() clearing View
 *   dirty flags, which would freeze Compose animations visible behind the
 *   semi-transparent blur.
 * - Alpha == 1.0: normal live capture.
 * - Alpha == 0.0: capture off (invisible).
 */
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
    val backdropStack = LocalAndroidBackdropStack.current
    val currentView = LocalView.current
    val activity = LocalContext.current.findActivity()
    val platformContext = LocalBlurOverlayPlatformContext.current
    val platformCaptureSources = platformContext.captureSources
    val currentWindow = currentView.findDialogWindow() ?: platformContext.contentWindow
    val injectedCaptureSources = remember(platformCaptureSources) {
        platformCaptureSources.map { BackdropCaptureSource(it.view, it.window) }
    }
    val registeredCapture = registeredBackdropCapture(
        activity = activity,
        currentView = currentView,
        currentWindow = currentWindow,
    )
    val automaticCaptureSources = registeredCapture?.sources.orEmpty()
    val rememberedBackdropLayer = remember { AndroidBackdropLayer() }
    val backdropLayer = backdropStack?.currentLayer ?: rememberedBackdropLayer
    DisposableEffect(backdropLayer) {
        backdropLayer.claim()
        onDispose {
            backdropLayer.release()
        }
    }
    val stackedCapturePrefix = backdropStack?.capturePrefix
    val lowerReadiness = backdropStack?.lowerReadiness ?: registeredCapture?.lowerReadiness
    val lowerLayersReady = lowerReadiness?.isReady ?: true
    if (backdropStack == null && currentWindow != null && currentWindow !== activity?.window) {
        DisposableEffect(currentView.rootView, backdropLayer) {
            backdropLayer.contentReady = false
            val firstDraw = currentView.rootView.doOnPreDraw {
                backdropLayer.contentReady = true
            }
            onDispose {
                firstDraw.removeListener()
                backdropLayer.contentReady = false
            }
        }
        val readiness = remember(lowerReadiness, backdropLayer) {
            AndroidBackdropReadiness(lowerReadiness, backdropLayer)
        }
        RegisterBackdropCaptureSource(
            readiness = readiness,
            root = currentView.rootView,
            window = currentWindow,
        )
    }
    val explicitCaptureSources = injectedCaptureSources
        .ifEmpty {
            automaticCaptureSources.takeIf { stackedCapturePrefix == null }.orEmpty()
        }
        .takeIf { it.isNotEmpty() }
    val capturePrefix = stackedCapturePrefix.takeIf { explicitCaptureSources == null }

    Box(modifier = modifier) {
        background()

        // Mount the BlurView as soon as the overlay is enabled, even when
        // the radius is still zero or sub-pixel (the start of an enter
        // animation). This pays the EGL/shader/FBO cold-init cost on a
        // frame where the blur is invisible behind the dim scrim, so the
        // visible 0→target radius animation runs against a warm GL
        // context. Previously the BlurView only mounted once radius>0,
        // causing the *first visible* blur frame to also be the cold-init
        // frame — a 200–280 ms UI-thread stall that visually freezes the
        // dialog at "no blur" then snaps to "fully blurred".
        if (state.isEnabled) {
            // Tier 1: API 31+ uniform blur (any blend mode) — only when the caller
            // provides an explicit background composable. BlurOverlay passes
            // background = {} (empty) because it blurs the DecorView behind it,
            // which requires the Kawase capture pipeline. RenderEffect can only blur
            // the composable's OWN content, not what's behind it.
            //
            // We detect "has background" by checking if background is NOT the
            // empty lambda singleton that BlurOverlay passes. Since Kotlin lambda
            // identity is unreliable, we use a marker: BlurOverlay always passes
            // the same empty lambda reference stored in EmptyBackground.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                config.gradient == null &&
                background !== EmptyBackground
            ) {
                SideEffect {
                    backdropLayer.captureView = null
                    backdropLayer.isReady = true
                    state.isReady = true
                }
                RenderEffectBlurOverlay(state, background)
                ContentOverlay(
                    blurView = null,
                    backdropStack = backdropStack,
                    content = content,
                )
                return@Box
            }

            val gradient = config.gradient
            val isBackdropMode = background === EmptyBackground
            val pipelineStrategy = if (
                backdropStack != null ||
                (isBackdropMode && explicitCaptureSources != null)
            ) {
                BlurPipelineStrategy.LEGACY
            } else {
                BlurPipelineStrategy.AUTO
            }
            val backdropRoots = remember(activity, capturePrefix, explicitCaptureSources) {
                backdropRoots(activity, capturePrefix, explicitCaptureSources)
            }
            val androidBlurConfig = remember(config, pipelineStrategy) {
                AndroidGradientMapper.toBlurConfig(config).copy(
                    pipelineStrategy = pipelineStrategy,
                )
            }

            val context = LocalContext.current
            val contentContainer = remember { FrameLayout(context) }
            val backdropView: View = if (gradient != null) {
                val blurView = remember {
                    VariableBlurView(context).apply {
                        if (isBackdropMode) {
                            setBackdropCapture(capturePrefix, explicitCaptureSources)
                        }
                        setBlurEnabled(lowerReadiness == null)
                        setIsLive(false)
                    }
                }
                val androidBlurGradient = remember(gradient, config.radius) {
                    AndroidGradientMapper.toBlurGradient(gradient, config.radius)
                }
                var firstFrameReady by remember(blurView) {
                    mutableStateOf(blurView.hasFirstFrame())
                }
                val overlayReady = firstFrameReady || config.radius < 1f

                SideEffect {
                    val captureView = blurView.takeIf { config.radius >= 1f }
                    if (backdropLayer.captureView !== captureView) {
                        backdropLayer.captureView = captureView
                        backdropLayer.isReady = blurView.hasFirstFrame()
                    }
                    if (captureView == null) backdropLayer.isReady = true
                    state.isReady = overlayReady
                }
                DisposableEffect(blurView, backdropStack != null, state) {
                    blurView.setOnFirstFrameListener {
                        firstFrameReady = true
                        backdropLayer.isReady = true
                    }
                    blurView.setOnFrameLostListener {
                        firstFrameReady = false
                        backdropLayer.isReady = backdropLayer.captureView == null
                        state.isReady = state.config.radius < 1f
                    }
                    onDispose {
                        blurView.setOnFirstFrameListener(null)
                        blurView.setOnFrameLostListener(null)
                        blurView.setIsLive(false)
                        backdropLayer.captureView = null
                        backdropLayer.isReady = true
                    }
                }
                SideEffect {
                    if (isBackdropMode) {
                        blurView.setBackdropCapture(capturePrefix, explicitCaptureSources)
                    }
                }

                AndroidView(
                    factory = { blurView },
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = if (firstFrameReady) 1f else 0f },
                    update = { view ->
                        view.setBlurGradient(androidBlurGradient)
                        view.setBlurConfig(androidBlurConfig)
                        view.alpha = state.alpha
                    },
                )

                LaunchedEffect(state, config.isLive, blurView) {
                    var previousAlpha = state.alpha
                    snapshotFlow { state.alpha }.collect { alpha ->
                        val fadingOut = alpha < previousAlpha
                        blurView.setIsLive(config.isLive && alpha > 0f && !fadingOut)
                        previousAlpha = alpha
                    }
                }

                LaunchedEffect(lowerReadiness, lowerLayersReady) {
                    if (lowerReadiness == null) return@LaunchedEffect
                    withFrameNanos {}
                    val ready = lowerReadiness.isReady
                    blurView.setBlurEnabled(ready)
                    if (ready) blurView.requestSingleUpdate()
                }

                // Honor BlurOverlayState.requestUpdate() in non-live mode:
                // increment of updateTrigger forces a one-shot recapture.
                LaunchedEffect(state.updateTrigger) {
                    if (state.updateTrigger != 0L) blurView.requestSingleUpdate()
                }

                blurView
            } else if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && BackdropRenderers.available && isBackdropMode &&
                backdropRoots.isNotEmpty() && !config.tintsBeforeBlur &&
                !rememberHasSurfaceView(backdropRoots, above = contentContainer)
            ) {
                asyncBackdrop(state, androidBlurConfig, backdropRoots, backdropLayer, lowerReadiness)
            } else {
                val blurView = remember {
                    // Backdrop blur captures the DecorView every frame. The
                    // RenderNode path's syncAndDraw blocks the main thread for
                    // seconds on complex hierarchies — use Kawase instead.
                    (if (isBackdropMode) BlurView.kawase(context) else BlurView(context)).apply {
                        if (isBackdropMode) {
                            setBackdropCapture(capturePrefix, explicitCaptureSources)
                        }
                        setBlurEnabled(lowerReadiness == null)
                        setIsLive(false)
                    }
                }
                var firstFrameReady by remember(blurView) {
                    mutableStateOf(blurView.hasFirstFrame())
                }
                val overlayReady = firstFrameReady || config.radius < 1f

                SideEffect {
                    val captureView = blurView.takeIf { config.radius >= 1f }
                    if (backdropLayer.captureView !== captureView) {
                        backdropLayer.captureView = captureView
                        backdropLayer.isReady = blurView.hasFirstFrame()
                    }
                    if (captureView == null) backdropLayer.isReady = true
                    state.isReady = overlayReady
                }
                DisposableEffect(blurView, backdropStack != null, state) {
                    blurView.setOnFirstFrameListener {
                        firstFrameReady = true
                        backdropLayer.isReady = true
                    }
                    blurView.setOnFrameLostListener {
                        firstFrameReady = false
                        backdropLayer.isReady = backdropLayer.captureView == null
                        state.isReady = state.config.radius < 1f
                    }
                    onDispose {
                        blurView.setOnFirstFrameListener(null)
                        blurView.setOnFrameLostListener(null)
                        blurView.setIsLive(false)
                        backdropLayer.captureView = null
                        backdropLayer.isReady = true
                    }
                }
                SideEffect {
                    if (isBackdropMode) {
                        blurView.setBackdropCapture(capturePrefix, explicitCaptureSources)
                    }
                }

                AndroidView(
                    factory = { blurView },
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = if (firstFrameReady) 1f else 0f },
                    update = { view ->
                        view.setBlurConfig(androidBlurConfig)
                        view.alpha = state.alpha
                    },
                )

                LaunchedEffect(state, config.isLive, blurView) {
                    var previousAlpha = state.alpha
                    snapshotFlow { state.alpha }.collect { alpha ->
                        val fadingOut = alpha < previousAlpha
                        blurView.setIsLive(config.isLive && alpha > 0f && !fadingOut)
                        previousAlpha = alpha
                    }
                }

                LaunchedEffect(lowerReadiness, lowerLayersReady) {
                    if (lowerReadiness == null) return@LaunchedEffect
                    withFrameNanos {}
                    val ready = lowerReadiness.isReady
                    blurView.setBlurEnabled(ready)
                    if (ready) blurView.requestSingleUpdate()
                }

                LaunchedEffect(state.updateTrigger) {
                    if (state.updateTrigger != 0L) blurView.requestSingleUpdate()
                }

                blurView
            }
            if (isBackdropMode && !config.isLive) {
                RecaptureWhenATextureFirstDraws(state, backdropRoots, above = contentContainer, backdropView)
            }
            ContentOverlay(
                blurView = backdropView,
                backdropStack = backdropStack,
                content = content,
                container = contentContainer,
            )
        } else {
            SideEffect {
                backdropLayer.captureView = null
                backdropLayer.isReady = true
                state.isReady = true
            }
            ContentOverlay(
                blurView = null,
                backdropStack = backdropStack,
                content = content,
            )
        }
    }
}

private val BlurOverlayConfig.tintsBeforeBlur: Boolean
    get() = tintColorValue != 0L && tintOrder == TintOrder.PRE_BLUR

/** Root views of the windows this overlay blurs, back to front. */
private fun backdropRoots(
    activity: Activity?,
    prefix: BackdropCapturePrefix?,
    sources: List<BackdropCaptureSource>?,
): List<View> = (sources ?: generateSequence(prefix) { it.parent }.map { it.source }.toList().asReversed())
    .map { it.window?.decorView ?: it.view }
    .ifEmpty { listOfNotNull(activity?.window?.decorView) }
    .distinct()

/** Every SurfaceView and TextureView in [roots], except those in [excluded]. */
private fun surfacesIn(roots: List<View>, vararg excluded: View): List<View> = roots.flatMap(SurfaceCapture::findSurfaceViews)
    .filter { view -> generateSequence(view.parent) { it.parent }.none { it is View && it in excluded } }

/** A static overlay captures once, which leaves out a TextureView below whose producer has not drawn yet. */
@Composable
private fun RecaptureWhenATextureFirstDraws(state: BlurOverlayState, roots: List<View>, above: View, backdrop: View) {
    DisposableEffect(state, roots, backdrop) {
        val choreographer = Choreographer.getInstance()
        var waiting = emptyList<TextureView>()
        var checksLeft = 0

        fun check() {
            val (drawn, blank) = waiting.partition { it.hasDrawn }
            waiting = blank
            if (drawn.isNotEmpty()) backdrop.requestCapture()
        }

        fun search() {
            check()
            waiting = surfacesIn(roots, above, backdrop).filterIsInstance<TextureView>().filterNot { it.hasDrawn }
        }

        // The render thread takes the new frame some time after the window starts to draw.
        val checkLater = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                check()
                if (waiting.isNotEmpty() && --checksLeft > 0) choreographer.postFrameCallback(this)
            }
        }
        // What appears once the overlay has its picture is not in it, and may be above it. At radius 0 a BlurView is
        // ready without a picture.
        val onLayout = ViewTreeObserver.OnGlobalLayoutListener {
            if (!state.isReady || (backdrop as? BlurView)?.hasFirstFrame() == false) search()
        }
        val onPreDraw = ViewTreeObserver.OnPreDrawListener {
            if (waiting.isNotEmpty()) {
                checksLeft = FRAMES_TO_WAIT_FOR_A_TEXTURE
                choreographer.removeFrameCallback(checkLater)
                choreographer.postFrameCallback(checkLater)
            }
            true
        }
        search()
        roots.forEach {
            it.viewTreeObserver.addOnGlobalLayoutListener(onLayout)
            it.viewTreeObserver.addOnPreDrawListener(onPreDraw)
        }
        onDispose {
            choreographer.removeFrameCallback(checkLater)
            roots.forEach {
                it.viewTreeObserver.removeOnGlobalLayoutListener(onLayout)
                it.viewTreeObserver.removeOnPreDrawListener(onPreDraw)
            }
        }
    }
}

private const val FRAMES_TO_WAIT_FOR_A_TEXTURE = 5

private val TextureView.hasDrawn: Boolean get() = (surfaceTexture?.timestamp ?: 0L) != 0L

private fun View.requestCapture() = when (this) {
    is BlurView -> requestSingleUpdate()
    is VariableBlurView -> requestSingleUpdate()
    else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && this is AsyncBackdropView) requestCapture() else Unit
}

/**
 * Drawing a window leaves a hole where a SurfaceView is, so those windows need the PixelCopy pipeline. Views in
 * [above] cover the blur and do not count. Once found, the answer stays: each change of pipeline shows the screen sharp
 * until the new one has a frame.
 */
@Composable
private fun rememberHasSurfaceView(roots: List<View>, above: View): Boolean {
    fun search() = surfacesIn(roots, above).any { it is SurfaceView }

    var found by remember(roots) { mutableStateOf(search()) }
    DisposableEffect(roots) {
        val listener = ViewTreeObserver.OnGlobalLayoutListener { if (!found) found = search() }
        roots.forEach { it.viewTreeObserver.addOnGlobalLayoutListener(listener) }
        onDispose { roots.forEach { it.viewTreeObserver.removeOnGlobalLayoutListener(listener) } }
    }
    return found
}

@RequiresApi(Build.VERSION_CODES.Q)
@Composable
private fun BoxScope.asyncBackdrop(
    state: BlurOverlayState,
    blurConfig: BlurConfig,
    sources: List<View>,
    layer: AndroidBackdropLayer,
    lowerReadiness: AndroidBackdropReadiness?,
): View {
    val context = LocalContext.current
    val view = remember { AsyncBackdropView(context, sources).apply { canCapture = lowerReadiness == null } }
    var firstFrameReady by remember(sources) { mutableStateOf(false) }
    // Read here, not in the effect: only a read while composing makes the first frame run the effect again.
    val ready = firstFrameReady
    SideEffect {
        view.onFirstFrame = {
            firstFrameReady = true
            layer.isReady = true
        }
        layer.captureView = view
        layer.isReady = ready
        state.isReady = ready
    }
    DisposableEffect(view) {
        onDispose {
            view.onFirstFrame = null
            view.live = false
            layer.captureView = null
            layer.isReady = true
        }
    }

    AndroidView(
        factory = { view },
        modifier = Modifier.matchParentSize(),
        update = {
            it.sources = sources
            it.setConfig(blurConfig)
            it.alpha = state.alpha
        },
    )

    LaunchedEffect(lowerReadiness, lowerReadiness?.isReady) {
        if (lowerReadiness?.isReady == true) {
            // A layer turns ready just before it draws.
            withFrameNanos {}
            view.canCapture = true
            view.requestCapture()
        }
    }

    LaunchedEffect(state, state.config.isLive, view) {
        val isLive = state.config.isLive
        var previousAlpha = state.alpha
        snapshotFlow { state.alpha }.collect { alpha ->
            val fadingOut = alpha < previousAlpha
            view.live = isLive && alpha > 0f && !fadingOut
            previousAlpha = alpha
        }
    }
    LaunchedEffect(state.updateTrigger) {
        if (state.updateTrigger != 0L) view.requestCapture()
    }

    return view
}

private fun BlurView.setBackdropCapture(
    prefix: BackdropCapturePrefix?,
    sources: List<BackdropCaptureSource>?,
) {
    if (prefix != null) setBlurredPrefix(prefix) else setBlurredWindows(sources)
}

private fun VariableBlurView.setBackdropCapture(
    prefix: BackdropCapturePrefix?,
    sources: List<BackdropCaptureSource>?,
) {
    if (prefix != null) setBlurredPrefix(prefix) else setBlurredWindows(sources)
}

/**
 * API 31+ blur overlay using RenderEffect on graphicsLayer.
 *
 * Eliminates all CPU-GPU roundtrips: no software capture, no OpenGL, no readback.
 * The background composable is rendered inside a graphicsLayer with a
 * RenderEffect that preserves the Kawase pipeline order:
 *
 * - POST_BLUR tint: applied AFTER blur via createChainEffect(tint, blur)
 * - PRE_BLUR tint: the color filter of a layer inside, so it is part of what is
 *   blurred. Chained to the blur it would tint the empty outside too, which the
 *   blur draws in at the edges.
 * - No tint: blur only.
 *
 * background() is invoked here AND as an unblurred sibling at the Box root.
 * When alpha=1, only the blurred version is visible. When alpha=0, the blurred
 * layer is invisible and the sharp background shows through.
 */
@RequiresApi(Build.VERSION_CODES.S)
@Composable
private fun RenderEffectBlurOverlay(
    state: BlurOverlayState,
    background: @Composable () -> Unit,
) {
    val config = state.config
    val blurRenderEffect = remember(config) {
        val radius = config.radius
        if (radius > 0f) {
            buildBlurRenderEffect(
                radius * config.downsampleFactor,
                config,
            )?.asComposeRenderEffect()
        } else {
            null
        }
    }
    val preBlurTint = config.tintColor
        ?.takeIf { blurRenderEffect != null && config.tintOrder == TintOrder.PRE_BLUR }
        ?.let { ColorFilter.tint(it, config.tintBlendMode.toComposeBlendMode()) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                renderEffect = blurRenderEffect
                alpha = state.alpha
            }
            .then(if (preBlurTint == null) Modifier else Modifier.graphicsLayer { colorFilter = preBlurTint })
    ) {
        background()
    }
}

/**
 * - POST_BLUR: blur first, then tint on top → result = tint(blur(source))
 * - No tint, or PRE_BLUR, whose tint is in the source already: blur only
 */
@RequiresApi(Build.VERSION_CODES.S)
private fun buildBlurRenderEffect(radius: Float, config: BlurOverlayConfig): RenderEffect? {
    val blurEffect = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)

    val hasTint = config.tintColorValue != 0L
    if (!hasTint || config.tintOrder == TintOrder.PRE_BLUR) return blurEffect

    val tintArgb = config.tintColorValue.toInt()
    val blendMode = AndroidBlendModeMapper.toAndroidBlendMode(config.tintBlendMode)
        ?: return blurEffect // fallback: no tint if blend mode unavailable

    val tintEffect = RenderEffect.createColorFilterEffect(
        BlendModeColorFilter(tintArgb, blendMode)
    )

    return RenderEffect.createChainEffect(tintEffect, blurEffect)
}

@Composable
private fun BoxScope.ContentOverlay(
    blurView: View?,
    backdropStack: AndroidBackdropStack?,
    content: @Composable () -> Unit,
    container: FrameLayout = LocalContext.current.let { remember { FrameLayout(it) } },
) {
    val contentHolder = remember { AndroidContentHolder() }
    contentHolder.content = content
    contentHolder.stack = backdropStack

    AndroidView(
        factory = { ctx ->
            val composeView = ComposeView(ctx).apply {
                setContent {
                    CompositionLocalProvider(
                        LocalAndroidBackdropStack provides contentHolder.stack,
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            contentHolder.content()
                        }
                    }
                }
            }
            container.addView(
                composeView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            )
            container
        },
        modifier = Modifier.matchParentSize(),
    )
    DisposableEffect(blurView) {
        when (blurView) {
            is BlurView -> blurView.addExcludedView(container)
            is VariableBlurView -> blurView.addExcludedView(container)
            is AsyncBackdropView -> blurView.exclude(container)
        }
        onDispose {
            when (blurView) {
                is BlurView -> blurView.removeExcludedView(container)
                is VariableBlurView -> blurView.removeExcludedView(container)
                is AsyncBackdropView -> blurView.include(container)
            }
        }
    }
}

private class AndroidContentHolder {
    var content: @Composable () -> Unit by mutableStateOf({})
    var stack: AndroidBackdropStack? by mutableStateOf(null)
}
