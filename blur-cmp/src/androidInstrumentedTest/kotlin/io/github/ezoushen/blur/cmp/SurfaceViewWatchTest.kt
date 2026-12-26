package io.github.ezoushen.blur.cmp

import android.view.SurfaceView
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.TestActivity
import kotlin.test.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29, maxSdkVersion = 33)
class SurfaceViewWatchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val hasSurfaceView = mutableStateOf(false)
    private var watch: SurfaceViewWatch? = null

    /** A view can be out of its window by the time its composition ends, as a row that a list keeps for later. */
    @Test
    fun endsInTheWindowThatItsViewHasLeft() {
        ActivityScenario.launch(TestActivity::class.java).use { scenario ->
            lateinit var view: ComposeView
            lateinit var dialog: ComponentDialog
            scenario.onActivity {
                view = ComposeView(it).apply {
                    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(it))
                    setContent {
                        Box(Watched { watch = it }.size(90.dp)) {
                            if (hasSurfaceView.value) AndroidView(::SurfaceView, Modifier.size(50.dp))
                        }
                    }
                }
                it.setContentView(view)
            }
            assertFinds(true)
            assertFinds(false)
            val first = watch

            scenario.onActivity {
                (view.parent as ViewGroup).removeView(view)
                dialog = ComponentDialog(it).apply {
                    setContentView(view)
                    show()
                }
            }
            assertFinds(true)

            scenario.onActivity { it.window.decorView.invalidate() }
            Thread.sleep(500)
            assertEquals(false, first?.found, "found by a watch that was stopped")
            scenario.onActivity { dialog.dismiss() }
        }
    }

    private fun assertFinds(there: Boolean) {
        instrumentation.runOnMainSync { hasSurfaceView.value = there }
        Thread.sleep(500)
        assertEquals(there, watch?.found)
    }

    private data class Watched(val onWatch: (SurfaceViewWatch?) -> Unit) : ModifierNodeElement<WatchedNode>() {
        override fun create() = WatchedNode(onWatch)
        override fun update(node: WatchedNode) = Unit
        override fun InspectorInfo.inspectableProperties() = Unit
    }

    private class WatchedNode(val onWatch: (SurfaceViewWatch?) -> Unit) : Modifier.Node() {
        private var watch: SurfaceViewWatch? = null

        override fun onAttach() {
            watch = watchSurfaceViews {}
            onWatch(watch)
        }

        override fun onDetach() {
            watch?.stop()
        }
    }
}
