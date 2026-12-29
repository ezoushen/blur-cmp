package io.github.ezoushen.blur.util

import android.media.Image
import android.media.ImageReader

/**
 * Like [ImageReader.acquireLatestImage], but stops after [ImageReader.getMaxImages] acquisitions. AOSP's host-side
 * HostBufferQueue never reports an empty queue, so the platform method would not return there. A real queue can briefly
 * hold more than [ImageReader.getMaxImages] frames; callers here do not need a deeper drain. Any
 * [IllegalStateException] after the first image ends the drain.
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
