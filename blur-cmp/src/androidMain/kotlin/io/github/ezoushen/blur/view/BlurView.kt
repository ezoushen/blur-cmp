package io.github.ezoushen.blur.view

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import io.github.ezoushen.blur.BlurConfig
import io.github.ezoushen.blur.BlurController
import io.github.ezoushen.blur.capture.AndroidBlurFrameDispatcher
import io.github.ezoushen.blur.capture.BackdropCapturePrefix
import io.github.ezoushen.blur.capture.BackdropCaptureSource
import io.github.ezoushen.blur.capture.DecorViewCapture

/**
 * A View that provides real-time blur effect on the content behind it,
 * similar to iOS's UIVisualEffectView.
 *
 * This view captures the content behind it and applies a blur effect in real-time.
 * It's designed to work with any View hierarchy and supports both static and
 * dynamic content.
 *
 * @see BlurConfig
 */
internal class BlurView(context: Context) : FrameLayout(context) {

    private var blurConfig: BlurConfig = BlurConfig.Default
    private var isBlurEnabled: Boolean = true
    private var isLive: Boolean = true
    private var blurredView: View? = null
    private var blurredSources: List<BackdropCaptureSource>? = null
    private var blurredPrefix: BackdropCapturePrefix? = null

    private var blurController: BlurController? = null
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

        val updated = blurController?.update() == true
        if (updated) {
            if (blurController?.hasOutputSurface() == true) {
                hasRenderedToOutputSurface = true
            } else {
                onFirstFrameAvailable()
            }
        }
        if (updated) invalidate()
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
        // ViewGroup sets setWillNotDraw(true) by default, so onDraw() is never called
        // We need onDraw() to draw the blurred content
        setWillNotDraw(false)

        // Initialize blur controller
        blurController = BlurController(context, blurConfig)
        // TextureView output eliminates glReadPixels (~8ms on PowerVR/Mediatek GPUs).
        // Produces harmless FrameEvents log warnings (non-HWUI EGL consumer).
        blurTextureView = TextureView(context).also { tv ->
            tv.isOpaque = false
            tv.surfaceTextureListener = surfaceTextureListener
            // Hide the TextureView's first paint until the GL pipeline
            // has rendered a frame to its `SurfaceTexture`. Before that
            // first frame lands the underlying surface is opaque on
            // some devices (Adreno / Mali), which reads as a black
            // flash on cold mount of a backdrop blur. Keep the view
            // visible with alpha zero so Android consumes the first
            // surface frame and calls `onSurfaceTextureUpdated`.
            tv.alpha = 0f
            addView(tv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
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
     * Listener notified the first time a blur frame has been rendered to
     * the GL output surface (TextureView path). Hosts
     * use this to gate the visibility of any compose layer wrapping the
     * BlurView until the cold-mount path has populated the GL surface —
     * before that point a backdrop-blur view paints opaque on some
     * devices, which reads as a black flash on a fresh menu/dialog.
     */
    fun interface OnFirstFrameListener {
        fun onFirstFrame()
    }

    private var firstFrameListener: OnFirstFrameListener? = null
    private var frameLostListener: (() -> Unit)? = null

    fun setOnFirstFrameListener(listener: OnFirstFrameListener?) {
        firstFrameListener = listener
        if (hasFirstFrame) listener?.onFirstFrame()
    }

    fun setOnFrameLostListener(listener: (() -> Unit)?) {
        frameLostListener = listener
    }

    fun hasFirstFrame(): Boolean = hasFirstFrame

    private fun onFirstFrameAvailable() {
        if (!hasFirstFrame) {
            hasFirstFrame = true
            // Reveal the GL output surface now that Android has consumed its
            // first frame (see the zero-alpha initialiser on [blurTextureView]).
            blurTextureView?.alpha = 1f
            firstFrameListener?.onFirstFrame()
        }
        invalidate()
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
     *
     * @return True if real-time updates are enabled, false otherwise.
     */
    fun isLive(): Boolean = isLive

    /**
     * Request a single recapture+blur on the next frame regardless of the
     * isLive flag. Used by non-live (one-shot) consumers — e.g. dialog
     * overlays that capture once on enter and then composite the cached
     * blur for the lifetime of the dialog.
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

    // Pending excluded views (stored until controller is ready)
    private val pendingExcludedViews = mutableListOf<View>()

    /**
     * Register a view to exclude from blur capture.
     * The view is hidden during capture to prevent its content from appearing
     * in the blurred bitmap (which causes glow artifacts when the view is also
     * drawn sharp on top of the blur).
     */
    fun addExcludedView(view: View) {
        val controller = blurController
        if (controller != null) {
            controller.addExcludedView(view)
        } else {
            pendingExcludedViews.add(view)
        }
    }

    /**
     * Unregister a previously excluded view.
     */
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
            blurController?.init(this, source)
            if (blurredPrefix != null) {
                blurController?.setCapturePrefix(blurredPrefix)
            } else {
                blurController?.setCaptureSources(blurredSources)
                if (blurredSources == null) blurController?.setSourceWindow(null)
            }
            flushPendingExcludedViews()

            // Capture after this window has drawn so Compose and View display
            // lists contain the current frame. Capturing from pre-draw can
            // consume stale dirty state before Compose records its updates.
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
        hasFirstFrame = false
        hasRenderedToOutputSurface = false
        blurTextureView?.alpha = 0f
        frameLostListener?.invoke()

        blurController?.setOutputSurface(null)
        blurSurface?.release()
        blurSurface = null

        blurController?.release()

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
        if (blurController?.isCapturing() == true) return

        if (isRendering) {
            // Skip draw if we're already rendering (shouldn't happen)
            return
        }

        super.draw(canvas)
    }

    override fun onDraw(canvas: Canvas) {
        if (isBlurEnabled && !isInEditMode) {
            isRendering = true
            try {
                if (blurController?.hasOutputSurface() != true) {
                    // Only draw via canvas when TextureView output is not active.
                    // When TextureView is connected, the blur result is displayed
                    // via eglSwapBuffers directly to the TextureView surface.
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

        // Unwrap ContextWrapper to find Activity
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
