package io.github.ezoushen.blur.util

import android.media.Image
import android.media.ImageReader

/**
 * Returns the newest image the reader holds and closes the older ones, like [ImageReader.acquireLatestImage], but
 * makes at most [ImageReader.getMaxImages] acquisitions. A conforming reader holds at most that many images, so the
 * result matches [ImageReader.acquireLatestImage]; a runtime whose reader always reports one (droidsim) would
 * otherwise keep the drain loop running forever.
 */
internal fun ImageReader.acquireLatestImageBounded(): Image? =
    acquireLatestBounded(maxImages, ::acquireNextImage, Image::close)

internal fun <T : Any> acquireLatestBounded(
    maxImages: Int,
    acquireNext: () -> T?,
    close: (T) -> Unit,
): T? {
    var held: T = acquireNext() ?: return null
    var returned = false
    try {
        var acquired = 1
        while (acquired < maxImages.coerceAtLeast(1)) {
            val next = try {
                acquireNext()
            } catch (_: IllegalStateException) {
                null
            } ?: break
            acquired++
            close(held)
            held = next
        }
        returned = true
        return held
    } finally {
        if (!returned) close(held)
    }
}
