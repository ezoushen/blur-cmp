package io.github.ezoushen.blur.cmp

import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.objcPtr
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Surface
import platform.Metal.MTLCreateSystemDefaultDevice
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.posix.QOS_CLASS_UTILITY

/** Records the [LayerBlurRehearsal], which is quick, and draws it to nowhere on a background queue. */
@OptIn(ExperimentalForeignApi::class)
internal fun rehearseLayerBlurs(graphicsContext: GraphicsContext, text: TextLayoutResult) {
    val pictures = recordEveryBlur(graphicsContext, text)
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)) {
        val device = MTLCreateSystemDefaultDevice() ?: return@dispatch_async
        val queue = device.newCommandQueue() ?: return@dispatch_async
        val context = DirectContext.makeMetal(device.objcPtr(), queue.objcPtr())
        val target = ImageInfo.makeN32Premul(LayerBlurRehearsal.SIZE.width, LayerBlurRehearsal.SIZE.height)
        val surface = Surface.makeRenderTarget(context, budgeted = false, imageInfo = target)
        for (picture in pictures) {
            surface.canvas.drawPicture(picture)
            surface.flushAndSubmit()
            picture.close()
        }
        surface.close()
        context.close()
    }
}

internal fun recordEveryBlur(graphicsContext: GraphicsContext, text: TextLayoutResult): List<Picture> {
    val rehearsal = LayerBlurRehearsal(graphicsContext, text)
    val size = LayerBlurRehearsal.SIZE.toSize()
    val pictures = rehearsal.scenes.map { scene ->
        val recorder = PictureRecorder()
        val canvas = recorder.beginRecording(0f, 0f, size.width, size.height).asComposeCanvas()
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, size) { scene() }
        recorder.finishRecordingAsPicture()
    }
    rehearsal.release()
    return pictures
}
