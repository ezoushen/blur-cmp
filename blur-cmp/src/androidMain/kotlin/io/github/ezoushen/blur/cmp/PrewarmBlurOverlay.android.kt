package io.github.ezoushen.blur.cmp

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.ezoushen.blur.engine.BackdropRenderers
import io.github.ezoushen.blur.engine.LayerBlurGlEngine
import kotlinx.coroutines.delay

@Composable
actual fun PrewarmBlurOverlay() {
    val context = LocalContext.current
    val graphicsContext = LocalGraphicsContext.current
    val view = LocalView.current
    val textMeasurer = rememberTextMeasurer()
    LaunchedEffect(Unit) {
        BlurOverlayPrewarm.prewarm(context)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@LaunchedEffect
        delay(LAUNCH_MS)
        if (blursRehearsed) return@LaunchedEffect
        blursRehearsed = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            rehearseLayerBlurs(view, graphicsContext, textMeasurer.measure("Aa"))
        } else {
            val app = context.applicationContext ?: context
            BackdropRenderers.handler.post { LayerBlurGlEngine.ensureReady(app) }
        }
    }
}

private var blursRehearsed = false

/** While an app launches, its own frames need the render thread, which the rehearsal would keep busy. */
private const val LAUNCH_MS = 3_000L
