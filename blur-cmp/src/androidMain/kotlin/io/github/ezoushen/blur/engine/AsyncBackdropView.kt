package io.github.ezoushen.blur.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.View
import androidx.annotation.RequiresApi
import androidx.core.graphics.withTranslation
import io.github.ezoushen.blur.BLEND_MODE_VALUES
import io.github.ezoushen.blur.BlurConfig
import io.github.ezoushen.blur.util.traced

/**
 * Draws a blurred copy of [sources], the root views of the windows below it from back to front. The UI thread only
 * records them once per capture and draws the finished buffer; GL work and GPU waits happen on
 * [BackdropRenderers.handler].
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class AsyncBackdropView(context: Context, sources: List<View>) : View(context) {
    private val main = Handler(Looper.getMainLooper())
    private val gl = BackdropRenderers.handler
    /** Hidden while capturing, this view first: the capture replays its display list, so skipping [onDraw] is not enough. */
    private val excluded = mutableListOf<View>(this)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val tintPaint = Paint()
    private val bounds = Rect()
    private val here = IntArray(2)
    private val there = IntArray(2)

    private var config = BlurConfig.Default
    private var frame: BlurredFrame? = null
    private var frameWasDrawn = false
    private var retired: BlurredFrame? = null
    private var session: Session? = null
    private var captureInFlight = false
    private val captureTask = Runnable(::capture)
    private var recapture = false
    private var failures = 0
    /** When a new capture last showed. Blurring the same capture again does not count. */
    private var shownAt = 0L
    /** The frame is from before the blur was last invisible, when nothing was captured. */
    private var outdated = false

    /** Called when a frame of the current [sources] first shows. */
    var onFirstFrame: (() -> Unit)? = null
    /** What the latest capture of this session recorded; null before the first. */
    private var capturedSources: List<View>? = null
    private var reportedSources: List<View>? = null
    var live = false
        set(value) {
            field = value
            if (value) invalidate()
        }

    var sources: List<View> = sources
        set(value) {
            if (value == field) return
            field = value
            requestCapture()
        }

    /** False while a window below has not drawn yet, so the first capture is not missing a layer. */
    var canCapture = true
        set(value) {
            if (value == field) return
            field = value
            if (value) invalidate()
        }

    fun exclude(view: View) { excluded += view }
    fun include(view: View) { excluded -= view }

    fun setConfig(value: BlurConfig) {
        if (value == config) return
        val appearing = config.radius < MIN_VISIBLE_RADIUS && value.radius >= MIN_VISIBLE_RADIUS
        if (appearing && live && SystemClock.uptimeMillis() - shownAt > OUTDATED_AFTER_MS) outdated = true
        config = value
        // Blurring the outdated capture again would show it. The capture that replaces it uses the new radius.
        if (outdated) session?.radius = value.radius else session?.render(value.radius)
        invalidate()
    }

    /** A first capture that is still to be recorded already satisfies the request. */
    fun requestCapture() {
        if (frame == null && capturedSources == null) return
        recapture = true
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (session == null) return
        // The last frame stays up, stretched, until one of the new size replaces it.
        endSession()
        recapture = true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        endSession()
        val shown = listOfNotNull(frame, retired)
        frame = null
        retired = null
        gl.post { shown.forEach(BlurredFrame::close) }
    }

    private fun endSession(broken: Boolean = false) {
        session?.close(broken)
        session = null
        main.removeCallbacks(captureTask)
        captureInFlight = false
        capturedSources = null
    }

    private fun onRenderFailed() {
        endSession(broken = true)
        if (failures++ == 0) {
            recapture = true
            invalidate()
        } else {
            BackdropRenderers.available = false
        }
    }

    override fun onDraw(canvas: Canvas) {
        val visible = config.radius >= MIN_VISIBLE_RADIUS
        frame?.takeIf { visible && !outdated }?.let {
            bounds.set(0, 0, width, height)
            canvas.drawBitmap(it.bitmap.drawableOn(canvas), null, bounds, paint)
            frameWasDrawn = true
            config.tintColor?.let { color ->
                tintPaint.color = color
                tintPaint.blendMode = config.tintBlendModeOrdinal?.let(BLEND_MODE_VALUES::get) ?: BlendMode.SRC_OVER
                canvas.drawRect(bounds, tintPaint)
            }
        }
        if (canCapture && (frame == null || recapture || (live && visible)) && !captureInFlight && width > 0 && height > 0) {
            // Right after this draw every display list is current, so capturing re-records nothing.
            captureInFlight = true
            recapture = false
            main.postAtFrontOfQueue(captureTask)
        }
    }

    /** An overlay above this one may capture the window into a software bitmap, which cannot draw a hardware one. */
    private fun Bitmap.drawableOn(canvas: Canvas): Bitmap =
        if (canvas.isHardwareAccelerated) this else copy(Bitmap.Config.ARGB_8888, false)

    private fun capture() {
        if (!isAttachedToWindow || width == 0 || height == 0) {
            captureInFlight = false
            return
        }
        val current = session ?: Session(width, height).also { session = it }
        current.whenReady { surface ->
            captureInto(surface)
            current.onPosted()
        }
    }

    private fun captureInto(surface: Surface) {
        val alphas = excluded.map { it.alpha }
        excluded.forEach { it.alpha = 0f }
        try {
            traced("blur.ui.capture") {
                capturedSources = sources
                getLocationOnScreen(here)
                val canvas = surface.lockHardwareCanvas()
                canvas.drawColor(0, PorterDuff.Mode.CLEAR)
                canvas.scale(1f / CAPTURE_DOWNSCALE, 1f / CAPTURE_DOWNSCALE)
                for (source in sources) {
                    if (!source.isAttachedToWindow) continue
                    source.getLocationOnScreen(there)
                    canvas.withTranslation((there[0] - here[0]).toFloat(), (there[1] - here[1]).toFloat()) {
                        source.draw(this)
                    }
                }
                surface.unlockCanvasAndPost(canvas)
            }
        } finally {
            excluded.forEachIndexed { i, view -> view.alpha = alphas[i] }
        }
    }

    /** [isNewCapture] is false for a capture that was shown before and is only blurred with another radius. */
    private fun show(next: BlurredFrame, isNewCapture: Boolean) {
        failures = 0
        // The GPU may still read the buffer drawn last, so that one is returned only when a later one was drawn too.
        val unused = if (frameWasDrawn) retired.also { retired = frame } else frame
        unused?.let { old -> gl.post(old::close) }
        frame = next
        frameWasDrawn = false
        invalidate()
        if (!isNewCapture) return
        captureInFlight = false
        shownAt = SystemClock.uptimeMillis()
        outdated = false
        if (capturedSources == sources && reportedSources != sources) {
            reportedSources = sources
            traced("blur.FIRST_FRAME") { }
            onFirstFrame?.invoke()
        }
    }

    /** One presentation's use of a renderer, at one size. */
    private inner class Session(private val w: Int, private val h: Int) {
        @Volatile private var renderer: BackdropRenderer? = null
        @Volatile private var closed = false

        /** GL thread: a finished frame is waiting for the UI, which bounds the buffers in use. */
        private var awaitingUi = false
        private var stale = false

        /** GL thread: no frame of the latest capture has been rendered yet. */
        private var hasNewCapture = false
        @Volatile var radius = config.radius
        @Volatile private var renderQueued = false

        fun whenReady(block: (Surface) -> Unit) {
            val ready = renderer?.inputSurface
            if (ready != null) return block(ready)
            gl.post {
                val acquired = BackdropRenderers.acquire(context, w, h)
                acquired?.onInput = {
                    hasNewCapture = true
                    draw()
                }
                acquired?.onFailure = ::fail
                main.postAtFrontOfQueue {
                    when {
                        acquired == null -> BackdropRenderers.available = false
                        closed -> gl.post { BackdropRenderers.release(acquired) }
                        else -> {
                            renderer = acquired
                            acquired.inputSurface?.let(block)
                        }
                    }
                }
            }
        }

        fun onPosted() { renderer?.onPosted() }

        fun render(value: Float) {
            radius = value
            if (renderQueued) return
            renderQueued = true
            gl.post(::draw)
        }

        private fun draw() {
            renderQueued = false
            val current = renderer ?: return
            if (closed || !current.hasInput) return
            if (awaitingUi) {
                stale = true
                return
            }
            val radius = radius
            val downsample = workingDownsample(radius, config.downsampleFactor)
            val out = current.render(
                (w / downsample).toInt().coerceAtLeast(1),
                (h / downsample).toInt().coerceAtLeast(1),
                radius * (BASELINE_DOWNSAMPLE / downsample),
            ) ?: return fail()
            awaitingUi = true
            val isNewCapture = hasNewCapture
            hasNewCapture = false
            main.postAtFrontOfQueue {
                if (closed) gl.post(out::close) else show(out, isNewCapture)
                gl.post {
                    awaitingUi = false
                    if (stale) {
                        stale = false
                        draw()
                    }
                }
            }
        }

        private fun fail() {
            main.postAtFrontOfQueue { if (!closed) onRenderFailed() }
        }

        fun close(broken: Boolean) {
            closed = true
            renderer?.let { current -> gl.post { if (broken) current.release() else BackdropRenderers.release(current) } }
        }
    }

    private companion object {
        /** A smaller radius means "no blur yet": the overlay is warm, but the screen shows through. */
        const val MIN_VISIBLE_RADIUS = 1f
        const val BASELINE_DOWNSAMPLE = 4f
        const val OUTDATED_AFTER_MS = 250L
    }
}

/**
 * Window pixels per blurred pixel. It grows with the radius exactly as in BlurController.update, so both pipelines
 * blur equally, but never drops below the capture's own scale.
 */
internal fun workingDownsample(radius: Float, factor: Float): Float {
    val t = (radius / FULL_DOWNSAMPLE_RADIUS).coerceIn(0f, 1f)
    return (1f + (factor - 1f) * t).coerceAtLeast(CAPTURE_DOWNSCALE.toFloat())
}

private const val FULL_DOWNSAMPLE_RADIUS = 16f
