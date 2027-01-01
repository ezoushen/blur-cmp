package io.github.ezoushen.blur.cmp

import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toIntSize
import androidx.compose.ui.unit.toSize
import io.github.ezoushen.blur.util.traced
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Draws the [LayerBlurRehearsal] into a buffer nobody sees. All windows share one render thread, so each scene waits
 * for a pause in which it holds up no frame.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal suspend fun rehearseLayerBlurs(view: View, graphicsContext: GraphicsContext, text: TextLayoutResult) {
    val (width, height) = LayerBlurRehearsal.SIZE
    val usage = HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
    val target = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2, usage)
    val root = RenderNode("blur rehearsal").apply { setPosition(0, 0, width, height) }
    val renderer = HardwareRenderer().apply {
        setContentRoot(root)
        setSurface(target.surface)
    }
    val rehearsal = LayerBlurRehearsal(graphicsContext, text)
    val parts = LayerBlurParts(graphicsContext, rehearsal.shapeByShape())
    try {
        for (scene in parts.scenes + rehearsal.scenes) {
            // An endless animation can leave no such moment at all.
            withTimeoutOrNull(LONGEST_WAIT_MS) { view.awaitPause() }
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
        parts.release()
        rehearsal.release()
    }
}

private const val LONGEST_WAIT_MS = 1_000L

@RequiresApi(Build.VERSION_CODES.Q)
private suspend fun HardwareRenderer.awaitDraw() = suspendCancellableCoroutine { continuation ->
    createRenderRequest()
        .setFrameCommitCallback(Runnable::run) { continuation.resume(Unit) }
        .syncAndDraw()
}

/**
 * Resumes at the start of a pause between the window's frames that is long enough to compile a program or two: either
 * nothing moves, or a slow animation has just drawn a frame and took its time for the one before.
 */
internal suspend fun View.awaitPause() {
    val draws = Channel<Long>(Channel.CONFLATED)
    val listener = ViewTreeObserver.OnDrawListener { draws.trySend(SystemClock.uptimeMillis()) }
    viewTreeObserver.addOnDrawListener(listener)
    try {
        var last = SystemClock.uptimeMillis()
        while (true) {
            val drawn = withTimeoutOrNull(STILL_MS) { draws.receive() } ?: return
            if (drawn - last >= PAUSE_MS) return
            last = drawn
        }
    } finally {
        viewTreeObserver.removeOnDrawListener(listener)
    }
}

/** Without a frame for this long, nothing moves. */
private const val STILL_MS = 100L

/** About what the largest scene takes to compile on a mid-range phone from 2020. */
private const val PAUSE_MS = 50L

/**
 * The steps [LayerBlurRehearsal]'s scenes are made of, simplest first. A scene compiles all its programs in one go, which
 * takes longer than a pause between two frames. Each of these needs only one to three that those before it did not.
 */
private class LayerBlurParts(private val graphicsContext: GraphicsContext, shapeByShape: List<DrawScope.() -> Unit>) {
    private val layers = mutableListOf<GraphicsLayer>()
    private val shifts = ShiftBlur(graphicsContext)

    val scenes: List<DrawScope.() -> Unit> = listOf(layer(picture = plain)) + blurs() + shapeByShape + listOf(
        layer { drawRect(fade()) },
        layer(blendMode = BlendMode.Plus, picture = plain),
        layer(scale = 0.5f, picture = layer(scale = 0.5f, picture = plain)),
        layer(blendMode = BlendMode.Plus, scale = 1f) {
            plain()
            drawRect(fade(), blendMode = BlendMode.DstIn)
        },
    )

    fun release() {
        layers.forEach(graphicsContext::releaseGraphicsLayer)
        shifts.release()
    }

    private fun blurs(): List<DrawScope.() -> Unit> = if (hasBlurEffect) {
        val gradient = if (blursGradientInPasses) {
            listOf(gradientPass())
        } else {
            listOf(
                blurred(LIGHTEST, 0f, TileMode.Clamp),
                blurred(0f, LIGHTEST, TileMode.Clamp),
            )
        }
        listOf(
            blurred(LIGHT, 0f, TileMode.Clamp),
            blurred(0f, LIGHT, TileMode.Clamp),
            blurred(LIGHT, LIGHT, TileMode.Clamp),
            blurred(HEAVY, 0f, TileMode.Clamp),
        ) + gradient + listOf(
            blurred(LIGHT, 0f, TileMode.Decal),
            blurred(0f, LIGHT, TileMode.Decal),
        )
    } else {
        listOf {
            val blurred = shifts.record(this, size.toIntSize(), MIN_BLUR_SIGMA, clip = true, plain)
            stretched(from = blurred.size) { drawLayer(blurred) }
        }
    }

    private fun gradientPass(): DrawScope.() -> Unit {
        val layer = graphicsContext.createGraphicsLayer().also(layers::add)
        layer.compositingStrategy = CompositingStrategy.Offscreen
        layer.clip = true
        return {
            val area = size.toIntSize()
            val small = area.scaledBy(0.25f)
            layer.renderEffect = gradientBlurPasses(
                MIN_BLUR_SIGMA,
                MIN_BLUR_SIGMA,
                BlurGradientType.verticalTopToBottom(),
                area,
                small,
            ).first
            layer.record(size = small) { plain() }
            stretched(from = layer.size) { drawLayer(layer) }
        }
    }

    private fun blurred(radiusX: Float, radiusY: Float, edge: TileMode) = layer(picture = plain).also {
        layers.last().renderEffect = BlurEffect(radiusX, radiusY, edge)
        layers.last().clip = edge == TileMode.Clamp
    }

    private fun layer(
        blendMode: BlendMode = BlendMode.SrcOver,
        scale: Float = 0.25f,
        picture: DrawScope.() -> Unit,
    ): DrawScope.() -> Unit {
        val layer = graphicsContext.createGraphicsLayer().also(layers::add)
        layer.compositingStrategy = CompositingStrategy.Offscreen
        layer.blendMode = blendMode
        return {
            layer.record(size = size.toIntSize().scaledBy(scale)) { picture() }
            stretched(from = layer.size) { drawLayer(layer) }
        }
    }

    private companion object {
        val plain: DrawScope.() -> Unit = { drawRect(Color.White) }
        fun DrawScope.fade() = BlurGradientType.verticalTopToBottom().brush(size) { Color.Black.copy(alpha = it) }

        /** Skia shrinks the picture before a heavy blur, which takes another program. */
        val LIGHT = blurRadius(MIN_BLUR_SIGMA)
        val HEAVY = 2 * LIGHT

        /** The lightest level of a gradient, which takes programs for a smaller kernel. */
        val LIGHTEST = blurRadius(MIN_BLUR_SIGMA * LIGHTEST_SCALE)
    }
}
