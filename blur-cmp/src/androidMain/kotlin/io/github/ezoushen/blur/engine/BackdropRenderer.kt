package io.github.ezoushen.blur.engine

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RenderNode
import android.graphics.SurfaceTexture
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.media.Image
import android.media.ImageReader
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Surface
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.ezoushen.blur.algorithm.OpenGLBlur
import io.github.ezoushen.blur.util.acquireLatestImageBounded
import io.github.ezoushen.blur.util.traced
import java.util.concurrent.atomic.AtomicInteger

/** A blurred frame the UI can draw without a copy. [close] returns its buffer to the renderer. */
@RequiresApi(Build.VERSION_CODES.Q)
internal class BlurredFrame(
    val bitmap: Bitmap,
    private val image: Image,
) : AutoCloseable {
    override fun close() = image.close()
}

/**
 * The GL half of one backdrop: captured window in, blurred buffer out. Everything except [post] is confined to
 * [BackdropRenderers.handler]'s thread.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class BackdropRenderer(context: Context) {
    internal val blur = OpenGLBlur(context)
    private var contextGeneration = 0
    internal var input: SurfaceTexture? = null
        private set
    private var output: ImageReader? = null
    private var width = 0
    private var height = 0
    var hasInput = false
        private set

    @Volatile
    private var inputSurface: Surface? = null

    /** Pictures posted to [inputSurface] that have not arrived yet. */
    private val awaited = AtomicInteger()

    /** Hands over the next picture to blur, which [draw] makes on an empty canvas. [onInput] reports its arrival. */
    fun post(draw: (Canvas) -> Unit) {
        val surface = inputSurface ?: return
        val canvas = surface.lockHardwareCanvas()
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        draw(canvas)
        surface.unlockCanvasAndPost(canvas)
        awaited.incrementAndGet()
    }

    var onInput: (() -> Unit)? = null

    /** Called when a capture could not be read. The renderer is of no more use then. */
    var onFailure: (() -> Unit)? = null

    fun resize(w: Int, h: Int): Boolean {
        val inputWidth = (w / CAPTURE_DOWNSCALE).coerceAtLeast(1)
        val inputHeight = (h / CAPTURE_DOWNSCALE).coerceAtLeast(1)
        if (!blur.prepare((w / 4).coerceAtLeast(1), (h / 4).coerceAtLeast(1))) return false
        if (!blur.supportsExternalInput()) return false
        if (input == null) contextGeneration = blur.contextGeneration
        if (hasLostContext) return false
        if (awaited.getAndSet(0) > 0) {
            // The last presentation closed during a capture. That picture must not arrive in this one.
            input?.release()
            input = null
            width = 0
        }
        if (w == width && h == height) return true
        val texture = input ?: SurfaceTexture(blur.getExternalInputTextureId()).also {
            input = it
            it.setOnFrameAvailableListener({ from -> if (from === input) onFrameAvailable() }, BackdropRenderers.handler)
        }
        texture.setDefaultBufferSize(inputWidth, inputHeight)
        // A Surface keeps drawing at the size it first saw, and the picture then stretches to the new one.
        inputSurface?.release()
        inputSurface = Surface(texture)
        output?.close()
        val reader = ImageReader.newInstance(
            inputWidth, inputHeight, PixelFormat.RGBA_8888, OUTPUT_BUFFERS,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        output = reader
        blur.setSurface(reader.surface, inputWidth, inputHeight)
        width = w
        height = h
        return true
    }

    /** The blur starts over in a new context when it loses one, but [input] is attached to a texture of the old one. */
    private val hasLostContext get() = blur.contextGeneration != contextGeneration

    private fun onFrameAvailable() {
        val texture = input ?: return
        awaited.decrementAndGet()
        val latched = nullOnFailure {
            val ready = blur.prepare((width / 4).coerceAtLeast(1), (height / 4).coerceAtLeast(1))
            if (ready && !hasLostContext) traced("blur.gl.latch") { texture.updateTexImage() } else null
        }
        if (latched == null) {
            onFailure?.invoke()
            return
        }
        // A picture that arrives between two presentations belongs to neither.
        hasInput = onInput != null
        onInput?.invoke()
    }

    /**
     * Runs the same passes as the UI-thread pipeline, but waits for the GPU here instead of on the UI thread. Null when
     * the GPU failed; the renderer is of no more use then.
     */
    fun render(processWidth: Int, processHeight: Int, radius: Float): BlurredFrame? =
        nullOnFailure { renderOrThrow(processWidth, processHeight, radius) }

    private fun renderOrThrow(processWidth: Int, processHeight: Int, radius: Float): BlurredFrame? {
        if (!blur.prepare(processWidth, processHeight) || hasLostContext) return null
        blur.setExternalInputEnabled(true)
        val reader = output ?: return null
        traced("blur.gl.passes") {
            blur.blurToSurface(radius, reader.width, reader.height) { GLES20.glFinish() }
        }
        val image = reader.acquireLatestImageBounded() ?: return null
        val bitmap = image.hardwareBuffer?.use { Bitmap.wrapHardwareBuffer(it, ColorSpace.get(ColorSpace.Named.SRGB)) }
        if (bitmap == null) {
            image.close()
            return null
        }
        return BlurredFrame(bitmap, image)
    }

    /**
     * Runs every step of a presentation once: drivers compile a program on its first draw, and HWUI does the same
     * for the first hardware bitmap it draws. False when a render failed; the renderer is of no more use then.
     */
    fun rehearse(): Boolean {
        post { }
        val w = (width / 4).coerceAtLeast(1)
        val h = (height / 4).coerceAtLeast(1)
        for (radius in REHEARSED_RADII) (render(w, h, radius) ?: return false).use(::drawOnce)
        return true
    }

    private fun drawOnce(frame: BlurredFrame) {
        ImageReader.newInstance(
            64, 64, PixelFormat.RGBA_8888, 2,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        ).use { target ->
            val node = RenderNode("blur.rehearsal").apply { setPosition(0, 0, 64, 64) }
            val canvas = node.beginRecording()
            canvas.drawBitmap(frame.bitmap, null, Rect(0, 0, 64, 64), Paint(Paint.FILTER_BITMAP_FLAG))
            node.endRecording()
            val renderer = HardwareRenderer()
            renderer.setSurface(target.surface)
            renderer.setContentRoot(node)
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            renderer.destroy()
        }
    }

    fun recycle() {
        onInput = null
        onFailure = null
        hasInput = false
    }

    fun release() {
        recycle()
        inputSurface?.release()
        inputSurface = null
        input?.release()
        input = null
        blur.release()
        output?.close()
        output = null
    }

    private companion object {
        /** One on screen, one replaced but still read by the GPU, one waiting for the next draw, one being rendered. */
        const val OUTPUT_BUFFERS = 4

        /** One per iteration count that radii up to the default overlay's reach. */
        val REHEARSED_RADII = floatArrayOf(2f, 5f, 10f, 20f)
    }
}

/** Window pixels per captured pixel. Even the lightest blur removes the detail this drops. */
internal const val CAPTURE_DOWNSCALE = 2

/** Nothing else on the GL thread catches what the graphics stack throws, so it would end the process. */
private inline fun <T> nullOnFailure(block: () -> T?): T? = try {
    block()
} catch (e: Exception) {
    Log.w("BackdropRenderer", "GL work failed", e)
    null
}

/** Keeps one warm renderer between presentations, so opening an overlay creates no GL state. */
internal object BackdropRenderers {
    val handler: Handler by lazy {
        Handler(HandlerThread("blur-cmp-gl", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper)
    }

    /** False once GL has failed here; overlays then use the UI-thread pipeline. Written on the main thread. */
    var available by mutableStateOf(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)

    private var idle: BackdropRenderer? = null
    private var watchesMemory = false

    @RequiresApi(Build.VERSION_CODES.Q)
    fun prewarm(context: Context, onFinished: (Boolean) -> Unit) {
        // resources.displayMetrics leaves out the system bars, which an edge-to-edge window covers.
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics)
        handler.post {
            if (idle == null) {
                val created = create(context, metrics.widthPixels, metrics.heightPixels)
                if (created != null && nullOnFailure(created::rehearse) == true) idle = created else created?.release()
            }
            onFinished(idle != null)
        }
    }

    /** GL thread. */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun acquire(context: Context, width: Int, height: Int): BackdropRenderer? {
        val warm = idle ?: return create(context, width, height)
        idle = null
        if (nullOnFailure { traced("blur.gl.resize") { warm.resize(width, height) } } == true) return warm
        warm.release()
        return create(context, width, height)
    }

    /** GL thread. */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun release(renderer: BackdropRenderer) {
        if (idle == null) {
            renderer.recycle()
            idle = renderer
        } else {
            renderer.release()
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun create(context: Context, width: Int, height: Int): BackdropRenderer? = traced("blur.gl.create") {
        var renderer: BackdropRenderer? = null
        val ready = nullOnFailure {
            val app = context.applicationContext ?: context
            if (!watchesMemory) {
                watchesMemory = true
                app.registerComponentCallbacks(DropIdleInBackground)
            }
            BackdropRenderer(app).also { renderer = it }.resize(width, height)
        }
        if (ready == true) {
            renderer
        } else {
            renderer?.release()
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object DropIdleInBackground : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) drop()
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = drop()

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        private fun drop() {
            handler.post {
                idle?.release()
                idle = null
            }
        }
    }
}
