package io.github.ezoushen.blur.cmp

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.compose.runtime.snapshots.ObserverHandle
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toIntSize
import io.github.ezoushen.blur.engine.BackdropRenderers
import io.github.ezoushen.blur.engine.BlurredFrame
import io.github.ezoushen.blur.engine.CAPTURE_DOWNSCALE
import io.github.ezoushen.blur.engine.LayerBlurGlEngine
import io.github.ezoushen.blur.engine.LayerBlurSlot
import io.github.ezoushen.blur.util.traced
import kotlin.math.ceil

/** Test hook invoked on each UI-thread capture (null in production). */
internal var onAsyncLayerBlurCaptureForTest: (() -> Unit)? = null

/**
 * Base coordinator for an API 29–30 off-thread layer blur modifier ([Modifier.backdropBlur] or
 * [Modifier.contentBlur]). Manages the [LayerBlurSlot] lifecycle, frame retirement, post-draw
 * capture scheduling, and external-change observation via [ViewTreeObserver.OnDrawListener] +
 * [Snapshot.registerApplyObserver].
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal abstract class AsyncLayerBlurBase(
    private val node: DrawModifierNode,
    private val consumer: CompositionLocalConsumerModifierNode,
) {
    protected val main = Handler(Looper.getMainLooper())
    protected val gl = BackdropRenderers.handler
    protected val canvasDrawScope = CanvasDrawScope()

    private var hostView: View? = null
    private var snapshotHandle: ObserverHandle? = null
    private val onDrawListener = ViewTreeObserver.OnDrawListener { onHostDraw() }

    private var slot: LayerBlurSlot? = null
    private var slotAcquiring = false
    private var slotTargetWidth = 0
    private var slotTargetHeight = 0
    private var slotTargetDownscale = 0

    // GL-thread state
    private var awaitingUi = false
    private var staleRender = false
    private var hasNewCapture = false
    @Volatile private var closed = false
    @Volatile private var renderQueued = false
    @Volatile private var pendingSigma = 0f
    @Volatile private var pendingGradient: BlurGradientType? = null

    // UI-thread state
    protected var frame: BlurredFrame? = null
        private set
    protected var frameImage: ImageBitmap? = null
        private set
    protected var frameWasDrawn = false
    private var retired: BlurredFrame? = null
    private var captureInFlight = false
    private var captureScheduled = false
    private var dirtyWhileCapturing = false
    protected var showingOwnFrame = false
    protected var suppressDrawRecapture = false
    @Volatile private var externalChangeSinceCapture = false
    private var failures = 0

    protected var targetSize = IntSize.Zero
    protected var targetDownscale = CAPTURE_DOWNSCALE
    protected var lastDensity: Density = Density(1f)
    protected var lastLayoutDirection: LayoutDirection = LayoutDirection.Ltr

    private val captureTask = Runnable { runCapture() }
    private val clearSuppressTask = Runnable { suppressDrawRecapture = false }

    protected fun ensureObserversAttached() {
        if (hostView != null || closed) return
        val view = consumer.currentValueOf(LocalView)
        hostView = view
        view.viewTreeObserver.addOnDrawListener(onDrawListener)
        snapshotHandle = Snapshot.registerApplyObserver { _, _ ->
            externalChangeSinceCapture = true
        }
    }

    protected fun requestCapture() {
        if (closed) return
        if (captureInFlight) {
            dirtyWhileCapturing = true
            return
        }
        if (captureScheduled) return
        captureScheduled = true
        main.postAtFrontOfQueue(captureTask)
    }

    protected fun updateRenderParams(sigma: Float, gradient: BlurGradientType?, triggerRenderIfReady: Boolean) {
        val changed = sigma != pendingSigma || gradient != pendingGradient
        pendingSigma = sigma
        pendingGradient = gradient
        if (changed && triggerRenderIfReady && slot != null && !renderQueued) {
            renderQueued = true
            gl.post { renderOnGlThread() }
        }
    }

    private fun onHostDraw() {
        if (closed) return
        val external = externalChangeSinceCapture
        externalChangeSinceCapture = false
        if (showingOwnFrame && !external) {
            // This draw traversal was triggered solely by our own invalidateDraw() in showFrame().
            // Suppress recapture hooks fired synchronously during this traversal's dispatchDraw().
            showingOwnFrame = false
            suppressDrawRecapture = true
            main.removeCallbacks(clearSuppressTask)
            main.postAtFrontOfQueue(clearSuppressTask)
            return
        }
        showingOwnFrame = false
        suppressDrawRecapture = false
        if (canCaptureNow()) {
            requestCapture()
        }
    }

    protected abstract fun canCaptureNow(): Boolean

    protected abstract fun drawSourceInto(
        canvas: android.graphics.Canvas,
        captureWidth: Int,
        captureHeight: Int,
    ): Boolean

    private fun runCapture() {
        captureScheduled = false
        if (closed || !canCaptureNow()) return
        val width = targetSize.width
        val height = targetSize.height
        val downscale = targetDownscale
        if (width <= 0 || height <= 0) return

        val view = hostView ?: return
        val currentSlot = slot
        if (currentSlot == null || width != slotTargetWidth || height != slotTargetHeight || downscale != slotTargetDownscale) {
            if (slotAcquiring) {
                dirtyWhileCapturing = true
                return
            }
            captureInFlight = true
            slotAcquiring = true
            val context = view.context.applicationContext ?: view.context
            acquireOrResizeSlot(context, width, height, downscale)
            return
        }

        postToSlot(currentSlot)
    }

    private fun acquireOrResizeSlot(context: Context, width: Int, height: Int, downscale: Int) {
        gl.post {
            if (closed) return@post
            val existing = slot
            val target = existing ?: LayerBlurGlEngine.createSlot(context)?.also { created ->
                created.onInput = {
                    hasNewCapture = true
                    renderOnGlThread()
                }
                created.onFailure = {
                    main.postAtFrontOfQueue { onRenderFailed() }
                }
            }
            val resized = target != null && target.resize(width, height, downscale)
            main.postAtFrontOfQueue {
                slotAcquiring = false
                if (closed) {
                    if (target !== slot) target?.let { gl.post(it::release) }
                    return@postAtFrontOfQueue
                }
                if (!resized || target == null) {
                    if (target !== slot) target?.let { gl.post(it::release) }
                    captureInFlight = false
                    onRenderFailed()
                    return@postAtFrontOfQueue
                }
                slot = target
                slotTargetWidth = width
                slotTargetHeight = height
                slotTargetDownscale = downscale
                if (width != targetSize.width || height != targetSize.height || downscale != targetDownscale) {
                    captureInFlight = false
                    requestCapture()
                } else {
                    postToSlot(target)
                }
            }
        }
    }

    private fun postToSlot(targetSlot: LayerBlurSlot) {
        if (closed || !canCaptureNow()) {
            captureInFlight = false
            return
        }
        captureInFlight = true
        var drew = false
        val posted = traced("blur.layer.ui.capture") {
            targetSlot.post { canvas, cw, ch ->
                drew = drawSourceInto(canvas, cw, ch)
            }
        }
        if (posted && drew) {
            onAsyncLayerBlurCaptureForTest?.invoke()
        } else {
            captureInFlight = false
            if (dirtyWhileCapturing) {
                dirtyWhileCapturing = false
                requestCapture()
            }
        }
    }

    /** GL thread. */
    private fun renderOnGlThread() {
        renderQueued = false
        val current = slot ?: return
        if (closed || !current.hasInput) return
        if (awaitingUi) {
            staleRender = true
            return
        }
        val out = current.render(pendingSigma, pendingGradient) ?: run {
            main.postAtFrontOfQueue { onRenderFailed() }
            return
        }
        awaitingUi = true
        val isNewCapture = hasNewCapture
        hasNewCapture = false
        main.postAtFrontOfQueue {
            if (closed) {
                gl.post(out::close)
            } else {
                showFrame(out, isNewCapture)
            }
            gl.post {
                awaitingUi = false
                if (staleRender && !closed) {
                    staleRender = false
                    renderOnGlThread()
                }
            }
        }
    }

    private fun showFrame(next: BlurredFrame, isNewCapture: Boolean) {
        failures = 0
        val unused = if (frameWasDrawn) retired.also { retired = frame } else frame
        unused?.let { old -> gl.post(old::close) }
        frame = next
        frameImage = next.bitmap.asImageBitmap()
        frameWasDrawn = false
        showingOwnFrame = true
        node.invalidateDraw()
        if (isNewCapture) {
            captureInFlight = false
            if (dirtyWhileCapturing) {
                dirtyWhileCapturing = false
                requestCapture()
            }
        }
    }

    private fun onRenderFailed() {
        if (closed) return
        captureInFlight = false
        val dead = slot
        slot = null
        slotTargetWidth = 0
        slotTargetHeight = 0
        slotTargetDownscale = 0
        if (dead != null) gl.post(dead::release)
        if (failures++ == 0) {
            requestCapture()
        } else {
            LayerBlurGlEngine.available = false
        }
    }

    protected fun DrawScope.drawFrameImage(
        image: ImageBitmap,
        rawBitmap: Bitmap,
        dstSize: IntSize,
        alpha: Float = 1f,
        blendMode: BlendMode = DrawScope.DefaultBlendMode,
    ) {
        val drawable = if (drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
            image
        } else {
            rawBitmap.copy(Bitmap.Config.ARGB_8888, false).asImageBitmap()
        }
        drawImage(
            image = drawable,
            dstSize = dstSize,
            alpha = alpha,
            blendMode = blendMode,
            filterQuality = FilterQuality.Low,
        )
        frameWasDrawn = true
    }

    open fun release() {
        if (closed) return
        closed = true
        main.removeCallbacks(captureTask)
        main.removeCallbacks(clearSuppressTask)
        snapshotHandle?.dispose()
        snapshotHandle = null
        hostView?.let { view ->
            val vto = view.viewTreeObserver
            if (vto.isAlive) vto.removeOnDrawListener(onDrawListener)
        }
        hostView = null
        val deadSlot = slot
        slot = null
        val oldFrames = listOfNotNull(frame, retired)
        frame = null
        frameImage = null
        retired = null
        gl.post {
            oldFrames.forEach(BlurredFrame::close)
            deadSlot?.release()
        }
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
internal class AndroidAsyncBackdropBlurSession(
    node: DrawModifierNode,
    consumer: CompositionLocalConsumerModifierNode,
    private val sourceProvider: () -> GraphicsLayer?,
) : AsyncLayerBlurBase(node, consumer), PlatformBackdropBlurSession {
    private var lastSourceOffset = Offset.Zero

    override fun canCaptureNow(): Boolean {
        val layer = sourceProvider() ?: return false
        return !layer.isReleased && targetSize.width > 0 && targetSize.height > 0
    }

    override fun onSourceChanged() {
        if (suppressDrawRecapture) return
        if (canCaptureNow()) requestCapture()
    }

    override fun draw(
        scope: DrawScope,
        sourceLayer: GraphicsLayer,
        sourceOffset: Offset,
        sigma: Float,
        gradient: BlurGradientType?,
        background: Color,
        tint: Color,
    ) = with(scope) {
        ensureObserversAttached()
        val area = size.toIntSize()
        val nextDownscale = preferredSlotDownscale(area.width, area.height, sigma, progressive = gradient != null)
        val sizeChanged = area != targetSize || nextDownscale != targetDownscale
        val offsetChanged = sourceOffset != lastSourceOffset
        targetSize = area
        targetDownscale = nextDownscale
        lastSourceOffset = sourceOffset
        lastDensity = this
        lastLayoutDirection = layoutDirection

        val hadFrame = frame != null
        updateRenderParams(sigma, gradient, triggerRenderIfReady = hadFrame && !sizeChanged && !offsetChanged)

        val currentFrame = frame
        val currentImage = frameImage
        clipRect {
            if (background.isSpecified) drawRect(background)
            if (currentFrame != null && currentImage != null) {
                drawFrameImage(currentImage, currentFrame.bitmap, area)
            }
            if (tint.isSpecified) {
                if (gradient == null) {
                    drawRect(tint)
                } else {
                    drawRect(gradient.brush(size) { tint.copy(alpha = tint.alpha * it) })
                }
            }
        }

        if (!hadFrame || sizeChanged || offsetChanged) {
            requestCapture()
        }
    }

    override fun drawSourceInto(
        canvas: android.graphics.Canvas,
        captureWidth: Int,
        captureHeight: Int,
    ): Boolean {
        val layer = sourceProvider() ?: return false
        if (layer.isReleased) return false
        val w = targetSize.width
        val h = targetSize.height
        if (w <= 0 || h <= 0) return false
        val sx = captureWidth.toFloat() / w.toFloat()
        val sy = captureHeight.toFloat() / h.toFloat()
        val offset = lastSourceOffset
        canvasDrawScope.draw(
            density = lastDensity,
            layoutDirection = lastLayoutDirection,
            canvas = ComposeCanvas(canvas),
            size = Size(captureWidth.toFloat(), captureHeight.toFloat()),
        ) {
            scale(sx, sy, Offset.Zero) {
                translate(offset.x, offset.y) {
                    drawLayer(layer)
                }
            }
        }
        return true
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
internal class AndroidAsyncContentBlurSession(
    private val node: DrawModifierNode,
    consumer: CompositionLocalConsumerModifierNode,
) : AsyncLayerBlurBase(node, consumer), PlatformContentBlurSession {
    private val graphicsContext = node.requireGraphicsContext()
    private val contentLayer = graphicsContext.createGraphicsLayer()
    private val mixLayer = graphicsContext.createGraphicsLayer()
    private var lastClip = true
    private var contentRecorded = false

    override fun canCaptureNow(): Boolean =
        contentRecorded && !contentLayer.isReleased && targetSize.width > 0 && targetSize.height > 0

    override fun draw(
        scope: ContentDrawScope,
        heaviestSigma: Float,
        sigma: Float,
        clip: Boolean,
    ) {
        with(scope) {
            ensureObserversAttached()
            val margin = if (clip) 0f else ceil(heaviestSigma * CONTENT_SIGMAS_IN_KERNEL)
            val full = IntSize(ceil(size.width + 2 * margin).toInt(), ceil(size.height + 2 * margin).toInt())
            if (full.width <= 0 || full.height <= 0) {
                drawContent()
                return
            }

            val downscale = preferredSlotDownscale(full.width, full.height, heaviestSigma, progressive = false)
            val sizeChanged = full != targetSize || downscale != targetDownscale
            val clipChanged = clip != lastClip
            targetSize = full
            targetDownscale = downscale
            lastClip = clip
            lastDensity = this
            lastLayoutDirection = layoutDirection

            contentLayer.record(size = full) {
                translate(margin, margin) { scope.drawContent() }
            }
            contentRecorded = true

            val minKawaseSigma = MIN_CONTENT_KAWASE_SIGMA_CAP * downscale
            val renderSigma = sigma.coerceAtLeast(minKawaseSigma)
            val weight = (sigma / minKawaseSigma).coerceIn(0f, 1f)

            val hadFrame = frame != null
            updateRenderParams(renderSigma, gradient = null, triggerRenderIfReady = hadFrame && !sizeChanged && !clipChanged)

            val currentFrame = frame
            val currentImage = frameImage
            val drawPicture: DrawScope.() -> Unit = {
                if (currentFrame == null || currentImage == null) {
                    drawLayer(contentLayer)
                } else if (weight < 1f) {
                    mixLayer.compositingStrategy = CompositingStrategy.Offscreen
                    mixLayer.record(size = full) {
                        drawLayer(contentLayer)
                        drawRect(Color.Black, alpha = 1f - weight, blendMode = BlendMode.DstIn)
                        drawFrameImage(currentImage, currentFrame.bitmap, full, alpha = weight, blendMode = BlendMode.Plus)
                    }
                    drawLayer(mixLayer)
                } else {
                    drawFrameImage(currentImage, currentFrame.bitmap, full)
                }
            }
            if (clip) clipRect { drawPicture() } else translate(-margin, -margin) { drawPicture() }

            // Recapture whenever draw() ran for a reason other than displaying our own newly finished frame.
            if (!hadFrame || sizeChanged || clipChanged || !suppressDrawRecapture) {
                requestCapture()
            }
        }
    }

    override fun drawSourceInto(
        canvas: android.graphics.Canvas,
        captureWidth: Int,
        captureHeight: Int,
    ): Boolean {
        if (!contentRecorded || contentLayer.isReleased) return false
        val w = targetSize.width
        val h = targetSize.height
        if (w <= 0 || h <= 0) return false
        val sx = captureWidth.toFloat() / w.toFloat()
        val sy = captureHeight.toFloat() / h.toFloat()
        canvasDrawScope.draw(
            density = lastDensity,
            layoutDirection = lastLayoutDirection,
            canvas = ComposeCanvas(canvas),
            size = Size(captureWidth.toFloat(), captureHeight.toFloat()),
        ) {
            scale(sx, sy, Offset.Zero) {
                drawLayer(contentLayer)
            }
        }
        return true
    }

    override fun release() {
        super.release()
        graphicsContext.releaseGraphicsLayer(contentLayer)
        graphicsContext.releaseGraphicsLayer(mixLayer)
    }

    private companion object {
        const val CONTENT_SIGMAS_IN_KERNEL = 3f
        const val MIN_CONTENT_KAWASE_SIGMA_CAP = 1.0f
    }
}

/**
 * Capture/output downscale factor for an API 29–30 layer blur slot.
 *
 * Heavy uniform blurs (`sigma >= 16 px`, e.g. `>= 10 dp`) lose all detail above 4× downsampling, so capturing
 * and blurring at 4× cuts HWUI capture pixels, GL passes, and HardwareBuffer memory by 4× without visible
 * quality loss. Progressive gradients stay at 2× so their sharp end remains crisp.
 */
internal fun preferredSlotDownscale(
    width: Int,
    height: Int,
    sigmaScreenPx: Float,
    progressive: Boolean,
): Int = when {
    !progressive && sigmaScreenPx >= HEAVY_UNIFORM_SIGMA_PX && width >= 128 && height >= 128 ->
        HEAVY_UNIFORM_DOWNSCALE
    width >= 64 && height >= 64 ->
        CAPTURE_DOWNSCALE
    else -> 1
}

private const val HEAVY_UNIFORM_SIGMA_PX = 16f
private const val HEAVY_UNIFORM_DOWNSCALE = 4
