package io.github.ezoushen.blur.cmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRunLoopAddObserver
import platform.CoreFoundation.CFRunLoopGetMain
import platform.CoreFoundation.CFRunLoopObserverCreateWithHandler
import platform.CoreFoundation.CFRunLoopObserverInvalidate
import platform.CoreFoundation.CFRunLoopObserverRef
import platform.CoreFoundation.kCFRunLoopBeforeWaiting
import platform.CoreFoundation.kCFRunLoopDefaultMode
import platform.darwin.NSIntegerMax
import kotlin.coroutines.resume

@Composable
actual fun PrewarmBlurOverlay() {
    val graphicsContext = LocalGraphicsContext.current
    val textMeasurer = rememberTextMeasurer()
    LaunchedEffect(Unit) {
        // Each step fits between two frames; two in one would not.
        awaitIdle()
        IosBackdropLayerProvider.prepareOnce()
        awaitIdle()
        findRootViewController()?.let(OverlaySurfaces::prewarm)
        if (blursRehearsed) return@LaunchedEffect
        awaitIdle()
        blursRehearsed = true
        rehearseLayerBlurs(graphicsContext, textMeasurer.measure("Aa"))
    }
}

private var blursRehearsed = false

/** Resumes when the main run loop has nothing left to do. It is in another mode while the user scrolls. */
@OptIn(ExperimentalForeignApi::class)
internal suspend fun awaitIdle() {
    var observer: CFRunLoopObserverRef? = null
    try {
        suspendCancellableCoroutine { continuation ->
            observer = CFRunLoopObserverCreateWithHandler(
                allocator = null,
                activities = kCFRunLoopBeforeWaiting,
                repeats = false,
                order = NSIntegerMax,
            ) { _, _ -> continuation.resume(Unit) }
            CFRunLoopAddObserver(CFRunLoopGetMain(), observer, kCFRunLoopDefaultMode)
        }
    } finally {
        // The run loop drops its own reference as soon as the observer fires.
        CFRunLoopObserverInvalidate(observer)
        CFRelease(observer)
    }
}
