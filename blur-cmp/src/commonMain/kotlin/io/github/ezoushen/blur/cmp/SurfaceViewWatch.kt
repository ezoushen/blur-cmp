package io.github.ezoushen.blur.cmp

import androidx.compose.ui.Modifier

/**
 * Tells a blur when a SurfaceView may be in its picture. Up to Android 13 the app crashes if a blur draws one in places
 * that differ by even a pixel. A blur with an effect can avoid that. One without cannot, and does not blur then.
 */
internal interface SurfaceViewWatch {
    val found: Boolean
    fun stop()
}

/** Calls [onChange] whenever [SurfaceViewWatch.found] changes. Null where a SurfaceView does no harm. */
internal expect fun Modifier.Node.watchSurfaceViews(onChange: () -> Unit): SurfaceViewWatch?
