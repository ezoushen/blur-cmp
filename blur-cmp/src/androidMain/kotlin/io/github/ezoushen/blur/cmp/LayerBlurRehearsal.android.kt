package io.github.ezoushen.blur.cmp

import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import io.github.ezoushen.blur.util.traced
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Draws the [LayerBlurRehearsal] into a buffer nobody sees. All windows share one render thread, so each scene waits
 * for a moment without other work.
 */
@RequiresApi(Build.VERSION_CODES.S)
internal suspend fun rehearseLayerBlurs(graphicsContext: GraphicsContext, text: TextLayoutResult) {
    val (width, height) = LayerBlurRehearsal.SIZE
    val usage = HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
    val target = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2, usage)
    val root = RenderNode("blur rehearsal").apply { setPosition(0, 0, width, height) }
    val renderer = HardwareRenderer().apply {
        setContentRoot(root)
        setSurface(target.surface)
    }
    val rehearsal = LayerBlurRehearsal(graphicsContext, text)
    try {
        for (scene in rehearsal.scenes) {
            // Endless animations can leave no idle moment at all.
            withTimeoutOrNull(LONGEST_WAIT_MS) { awaitIdle() }
            // Without a free buffer the render thread would wait, and every window with it.
            target.acquireLatestImage()?.close()
            traced("blur.rehearse") {
                CanvasDrawScope().draw(
                    Density(1f), LayoutDirection.Ltr, Canvas(root.beginRecording()), LayerBlurRehearsal.SIZE.toSize(),
                ) { scene() }
                root.endRecording()
            }
            // The next scene would hold up the main thread for as long as this one still compiles.
            withTimeoutOrNull(LONGEST_WAIT_MS) { renderer.awaitDraw() }
        }
    } finally {
        renderer.destroy()
        target.close()
        rehearsal.release()
    }
}

private const val LONGEST_WAIT_MS = 500L

@RequiresApi(Build.VERSION_CODES.S)
private suspend fun HardwareRenderer.awaitDraw() = suspendCancellableCoroutine { continuation ->
    createRenderRequest()
        .setFrameCommitCallback(Runnable::run) { continuation.resume(Unit) }
        .syncAndDraw()
}

/** Resumes when the main thread has nothing left to do. */
private suspend fun awaitIdle() = suspendCancellableCoroutine { continuation ->
    val queue = Looper.myQueue()
    val handler = android.os.MessageQueue.IdleHandler {
        continuation.resume(Unit)
        false
    }
    queue.addIdleHandler(handler)
    continuation.invokeOnCancellation { queue.removeIdleHandler(handler) }
}
