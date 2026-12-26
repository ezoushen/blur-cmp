package io.github.ezoushen.blur.view

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.SurfaceTexture
import android.os.Build
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import io.github.ezoushen.blur.BlurConfig
import io.github.ezoushen.blur.BlurGradient
import io.github.ezoushen.blur.VariableBlurController
import io.github.ezoushen.blur.capture.AndroidBlurFrameDispatcher
import io.github.ezoushen.blur.capture.BackdropCapturePrefix
import io.github.ezoushen.blur.capture.BackdropCaptureSource
import io.github.ezoushen.blur.capture.DecorViewCapture

/**
 * A View that provides variable blur effect where the blur radius varies
 * across the view based on a gradient.
 *
 * This enables effects like:
 * - Depth-of-field (sharp center, blurred edges)
 * - Directional blur (blur increasing from top to bottom)
 * - Spotlight effect (sharp focus point with surrounding blur)
 *
 * @see BlurGradient
 * @see BlurConfig
 */
internal class VariableBlurView(context: Context) : FrameLayout(context) {

    private var blurConfig: BlurConfig = BlurConfig.Default
    private var blurGradient: BlurGradient = BlurGradient.verticalGradient(0f, 16f)
    private var isBlurEnabled: Boolean = true
    private var isLive: Boolean = true
    private var blurredView: View? = null
    private var blurredSources: List<BackdropCaptureSource>? = null
    private var blurredPrefix: BackdropCapturePrefix? = null

    private var blurController: VariableBlurController? = null
    private var decorView: View? = null

    // For tracking rendering state to prevent infinite recursion
    private var isRendering = false
    private var hasFirstFrame = false
    private var hasRenderedToOutputSurface = false
    private var blurTextureView: TextureView? = null
    private var blurSurface: Surface? = null
    private var isAggregatedVisible = false
    private var blurUpdatePosted = false
    private var captureRequestVersion = 0L
    private var firstFrameListener: (() -> Unit)? = null
    private var frameLostListener: (() -> Unit)? = null

    private val surfaceTextureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
            blurSurface?.release()
            blurSurface = Surface(st)
            hasFirstFrame = false
            hasRenderedToOutputSurface = false
            blurTextureView?.alpha = 0f
            frameLostListener?.invoke()
            blurController?.setOutputSurface(blurSurface, w, h)
        }
        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
            blurSurface?.release()
            blurSurface = Surface(st)
            hasFirstFrame = false
            hasRenderedToOutputSurface = false
            blurTextureView?.alpha = 0f
            frameLostListener?.invoke()
            blurController?.setOutputSurface(blurSurface, w, h)
        }
        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            blurController?.setOutputSurface(null, 0, 0)
            blurSurface?.release()
            blurSurface = null
            hasFirstFrame = false
            hasRenderedToOutputSurface = false
            blurTextureView?.alpha = 0f
            frameLostListener?.invoke()
            return true
        }
        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
            if (hasRenderedToOutputSurface) onFirstFrameAvailable()
        }
    }

    private val drawListener = ViewTreeObserver.OnDrawListener {
        if (
            isBlurEnabled &&
            blurController?.hasPendingWindowCopy() != true &&
            (!hasFirstFrame || blurController?.hasPendingDirty() == true)
        ) {
            scheduleBlurUpdate()
        }
    }

    private val blurUpdate = Runnable {
        blurUpdatePosted = false
        if (!isAttachedToWindow || !isBlurEnabled) return@Runnable

        if (blurController?.update() == true) {
            if (blurController?.hasOutputSurface() == true) {
                hasRenderedToOutputSurface = true
            } else {
                onFirstFrameAvailable()
            }
            invalidate()
        }
    }

    private fun scheduleBlurUpdate() {
        if (!blurUpdatePosted) {
            blurUpdatePosted = true
            post(blurUpdate)
        }
    }

    private val liveFrameClient: () -> Boolean = {
        if (!shouldUpdateLive()) {
            false
        } else if (blurController?.hasPendingWindowCopy() == true) {
            true
        } else {
            blurController?.markContentDirty()
            invalidate()
            true
        }
    }

    private fun shouldUpdateLive(): Boolean =
        isAttachedToWindow && isLive && isBlurEnabled && isAggregatedVisible

    private fun updateLiveFrameRegistration() {
        if (shouldUpdateLive()) {
            AndroidBlurFrameDispatcher.register(liveFrameClient)
        } else {
            AndroidBlurFrameDispatcher.unregister(liveFrameClient)
        }
    }

    init {
        // CRITICAL: Enable onDraw() for ViewGroup
        setWillNotDraw(false)

        // Initialize blur controller
        blurController = VariableBlurController(context, blurConfig).apply {
            setGradient(blurGradient)
        }

        blurTextureView = TextureView(context).also { tv ->
            tv.isOpaque = false
            tv.alpha = 0f
            tv.surfaceTextureListener = surfaceTextureListener
            addView(tv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    /**
     * Sets the blur gradient for variable blur effect.
     *
     * @param gradient The gradient that defines how blur radius varies
     */
    fun setBlurGradient(gradient: BlurGradient) {
        if (blurGradient == gradient) return
        blurGradient = gradient
        blurController?.setGradient(gradient)
        invalidate()
    }

    /**
     * Sets the blur configuration.
     *
     * @param config The blur configuration to apply.
     */
    fun setBlurConfig(config: BlurConfig) {
        if (blurConfig == config) return
        blurConfig = config
        blurController?.setConfig(config)
        invalidate()
    }

    /**
     * Enables or disables the blur effect.
     *
     * @param enabled True to enable blur, false to disable.
     */
    fun setBlurEnabled(enabled: Boolean) {
        if (isBlurEnabled != enabled) {
            isBlurEnabled = enabled
            updateLiveFrameRegistration()
            invalidate()
        }
    }

    /**
     * Sets whether the blur updates in real-time.
     *
     * When `live` is true (default), the blur updates every frame to reflect
     * changes in the background content. Set to false to save energy when
     * the background is static.
     *
     * @param live True to enable real-time updates, false to disable.
     */
    fun setIsLive(live: Boolean) {
        if (isLive != live) {
            isLive = live
            if (live) {
                blurController?.markContentDirty()
                invalidate()
            }
            updateLiveFrameRegistration()
        }
    }

    internal fun disableDirectSurfaceOutput() {
        val textureView = blurTextureView ?: return
        textureView.surfaceTextureListener = null
        removeView(textureView)
        blurTextureView = null
    }

    /**
     * Checks if the blur is updating in real-time.
     */
    fun isLive(): Boolean = isLive

    fun setOnFirstFrameListener(listener: (() -> Unit)?) {
        firstFrameListener = listener
        if (hasFirstFrame) listener?.invoke()
    }

    fun setOnFrameLostListener(listener: (() -> Unit)?) {
        frameLostListener = listener
    }

    fun hasFirstFrame(): Boolean = hasFirstFrame

    private fun onFirstFrameAvailable() {
        if (!hasFirstFrame) {
            hasFirstFrame = true
            blurTextureView?.alpha = 1f
            firstFrameListener?.invoke()
        }
    }

    /**
     * Request a single recapture+blur on the next frame regardless of the
     * isLive flag.
     */
    fun requestSingleUpdate() {
        captureRequestVersion++
        requestCaptureDelivery()
    }

    internal fun captureRequestVersion(): Long = captureRequestVersion

    internal fun requestCaptureDelivery() {
        blurController?.markContentDirty()
        invalidate()
    }

    /**
     * Register a view to exclude from blur capture.
     */
    private val pendingExcludedViews = mutableListOf<View>()

    fun addExcludedView(view: View) {
        val controller = blurController
        if (controller != null) {
            controller.addExcludedView(view)
        } else {
            pendingExcludedViews.add(view)
        }
    }

    fun removeExcludedView(view: View) {
        pendingExcludedViews.remove(view)
        blurController?.removeExcludedView(view)
    }

    private fun flushPendingExcludedViews() {
        val controller = blurController ?: return
        for (view in pendingExcludedViews) {
            controller.addExcludedView(view)
        }
        pendingExcludedViews.clear()
    }

    internal fun setBlurredWindows(sources: List<BackdropCaptureSource>?) {
        val updatedSources = sources?.takeIf { it.isNotEmpty() }
        if (blurredPrefix == null && blurredSources == updatedSources) return
        hasFirstFrame = false
        hasRenderedToOutputSurface = false
        blurTextureView?.alpha = 0f
        frameLostListener?.invoke()
        blurredPrefix = null
        blurredSources = updatedSources
        val source = updatedSources?.last()?.view ?: decorView ?: getActivityDecorView()
        blurredView = source
        if (source != null) blurController?.init(this, source)
        blurController?.setSourceWindow(null)
        blurController?.setCaptureSources(updatedSources)
        invalidate()
    }

    internal fun setBlurredPrefix(prefix: BackdropCapturePrefix?) {
        if (blurredPrefix === prefix) return
        hasFirstFrame = false
        hasRenderedToOutputSurface = false
        blurTextureView?.alpha = 0f
        frameLostListener?.invoke()
        blurredPrefix = prefix
        blurredSources = null
        val source = prefix?.source?.view ?: decorView ?: getActivityDecorView()
        blurredView = source
        if (source != null) blurController?.init(this, source)
        blurController?.setCapturePrefix(prefix)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()

        // Find the DecorView
        decorView = getActivityDecorView()

        // Initialize blur controller with source view
        val source = blurredView ?: decorView
        if (source != null) {
            blurController?.setConfig(blurConfig)
            blurController?.setGradient(blurGradient)
            blurController?.init(this, source)
            if (blurredPrefix != null) {
                blurController?.setCapturePrefix(blurredPrefix)
            } else {
                blurController?.setCaptureSources(blurredSources)
                if (blurredSources == null) blurController?.setSourceWindow(null)
            }

            // Forward any pending excluded views to the controller
            flushPendingExcludedViews()

            viewTreeObserver?.addOnDrawListener(drawListener)
            updateLiveFrameRegistration()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        isAggregatedVisible = isVisible
        updateLiveFrameRegistration()
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver?.removeOnDrawListener(drawListener)
        isAggregatedVisible = false
        AndroidBlurFrameDispatcher.unregister(liveFrameClient)
        removeCallbacks(blurUpdate)
        blurUpdatePosted = false

        blurController?.setOutputSurface(null)
        blurSurface?.release()
        blurSurface = null

        blurController?.release()
        hasFirstFrame = false
        hasRenderedToOutputSurface = false
        blurTextureView?.alpha = 0f
        frameLostListener?.invoke()

        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        blurController?.markContentDirty()
    }

    override fun draw(canvas: Canvas) {
        // Skip drawing during capture to prevent recursion.
        // Using return instead of throw to avoid corrupting Compose's RenderNode
        // recording state when BlurView is hosted inside a Compose render tree.
        if (blurController?.isCapturing() == true) {
            return
        }

        if (isRendering) {
            return
        }

        super.draw(canvas)
    }

    override fun onDraw(canvas: Canvas) {
        if (isBlurEnabled && !isInEditMode) {
            isRendering = true
            try {
                if (blurController?.hasOutputSurface() != true) {
                    blurController?.draw(canvas)
                }
            } finally {
                isRendering = false
            }
        }
        super.onDraw(canvas)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (blurController?.hasOutputSurface() == true) {
            drawPostBlurTint(canvas)
        }
    }

    internal fun drawPostBlurTint(canvas: Canvas) {
        blurController?.drawPostBlurTint(canvas)
    }

    /**
     * Finds the DecorView of the Activity this view is attached to.
     */
    private fun getActivityDecorView(): View? {
        var ctx: Context? = context

        repeat(4) {
            when (ctx) {
                is Activity -> return ctx.window.decorView
                is ContextWrapper -> ctx = ctx.baseContext
                else -> return null
            }
        }

        return null
    }
}
