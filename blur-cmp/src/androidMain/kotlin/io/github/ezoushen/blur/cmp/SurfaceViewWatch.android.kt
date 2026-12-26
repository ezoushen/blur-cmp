package io.github.ezoushen.blur.cmp

import android.os.Build
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.requireView

/**
 * A SurfaceView moves its surface with the picture it is drawn in: the system tells it where that is, once for every
 * place that is not the same as the last. Up to Android 13 it does so on two threads, and a SurfaceView has no lock.
 */
internal actual fun Modifier.Node.watchSurfaceViews(onChange: () -> Unit): SurfaceViewWatch? =
    if (Build.VERSION.SDK_INT in Build.VERSION_CODES.Q..Build.VERSION_CODES.TIRAMISU) {
        ViewTreeWatch(requireView(), onChange)
    } else {
        null
    }

/**
 * Looks for a SurfaceView anywhere in [root], as a view does not say which part of a composition it is in. It looks before
 * every frame: a view can come to a layer that the blur only draws, without drawing the blur again.
 */
private class ViewTreeWatch(private val root: View, private val onChange: () -> Unit) :
    SurfaceViewWatch,
    ViewTreeObserver.OnPreDrawListener,
    View.OnAttachStateChangeListener {
    override var found = root.holdsSurfaceView()
        private set

    init {
        root.addOnAttachStateChangeListener(this)
        if (root.isAttachedToWindow) onViewAttachedToWindow(root)
    }

    override fun stop() {
        root.removeOnAttachStateChangeListener(this)
        onViewDetachedFromWindow(root)
    }

    /** A view out of its window no longer knows that window's observer. One just being attached calls this twice. */
    override fun onViewAttachedToWindow(view: View) {
        view.viewTreeObserver.removeOnPreDrawListener(this)
        view.viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onViewDetachedFromWindow(view: View) = view.viewTreeObserver.removeOnPreDrawListener(this)

    override fun onPreDraw(): Boolean {
        val now = root.holdsSurfaceView()
        if (now != found) {
            found = now
            onChange()
        }
        return true
    }
}

private fun View.holdsSurfaceView(): Boolean =
    this is SurfaceView || this is ViewGroup && (0 until childCount).any { getChildAt(it).holdsSurfaceView() }
