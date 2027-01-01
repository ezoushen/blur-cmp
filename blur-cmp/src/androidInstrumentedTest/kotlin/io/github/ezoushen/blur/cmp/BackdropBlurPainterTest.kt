package io.github.ezoushen.blur.cmp

import android.content.Intent
import android.graphics.RenderNode
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ezoushen.blur.engine.BackdropTestActivity
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class BackdropBlurPainterTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val activity = instrumentation.startActivitySync(
        Intent(instrumentation.targetContext, BackdropTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    ) as BackdropTestActivity

    @AfterTest
    fun finish() {
        usesOneEffect = true
        instrumentation.runOnMainSync(activity::finish)
    }

    @Test
    fun theSourceIsDrawnOnceHoweverManyLevelsAGradientHas() = instrumentation.runOnMainSync {
        for (oneEffect in listOf(true, false)) {
            usesOneEffect = oneEffect
            for (sigma in listOf(0.5f, MIN_BLUR_SIGMA, 5f, 12f, 69f, 130f)) {
                // A new one each time: it would still have the layers a stronger blur needed.
                val painter = BackdropBlurPainter(GraphicsContext(activity.root))
                var draws = 0
                val canvas = Canvas(RenderNode("window").beginRecording(300, 200))
                CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(300f, 200f)) {
                    painter.draw(this, sigma, BlurGradientType.verticalTopToBottom(), Color.Unspecified, Color.Unspecified) {
                        draws++
                        drawRect(Color.Red)
                    }
                }
                assertEquals(1, draws, "at sigma $sigma (oneEffect=$oneEffect)")
                painter.release()
            }
        }
    }
}
