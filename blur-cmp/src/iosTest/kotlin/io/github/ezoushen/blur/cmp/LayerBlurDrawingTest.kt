package io.github.ezoushen.blur.cmp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Picture
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class LayerBlurDrawingTest {
    private val halves = Modifier.drawBehind {
        drawRect(Color.Red, size = Size(size.width / 2, size.height))
        drawRect(Color.Blue, topLeft = Offset(size.width / 2, 0f), size = Size(size.width / 2, size.height))
    }

    @Test
    fun contentIsSharpWithoutProgressAndBlurredWithIt() {
        val sharp = render { Box(Modifier.fillMaxSize().contentBlur(40.dp) { 0f }.then(halves)) }
        val blurred = render { Box(Modifier.fillMaxSize().contentBlur(40.dp) { 1f }.then(halves)) }

        assertColor(Color.Red, sharp.at(98, 100))
        assertMixed(blurred.at(98, 100))
        assertColor(Color.Red, blurred.at(4, 100))
        assertColor(Color.Red, blurred.at(4, 2), "the clipped edge stays solid")
    }

    @Test
    fun translucentContentKeepsItsOpacityWhileTheBlurFadesIn() {
        for (progress in listOf(0f, 0.05f, 0.1f, 0.2f, 0.5f, 1f)) {
            val picture = render {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    Box(Modifier.fillMaxSize().contentBlur(40.dp) { progress }.background(Color.Black.copy(alpha = 0.5f)))
                }
            }
            assertColor(Color(0xFF808080), picture.at(100, 100), "at progress $progress")
        }
    }

    @Test
    fun unclippedContentSpreadsPastItsBounds() {
        val picture = render {
            Box(Modifier.fillMaxSize().background(Color.White)) {
                Box(Modifier.offset(80.dp, 80.dp).size(40.dp).contentBlur(20.dp, clip = false).background(Color.Black))
            }
        }
        assertTrue(picture.at(100, 76).red < 0.95f, "nothing spread out: ${picture.at(100, 76)}")
        assertColor(Color.White, picture.at(100, 10))
    }

    @Test
    fun backdropIsBlurredWhereTheElementIsAndSharpElsewhere() {
        val picture = render { Backdrop(Modifier.size(200.dp, 100.dp).offset(0.dp, 50.dp)) { backdropBlur(it, 40.dp) } }

        assertColor(Color.Red, picture.at(98, 20))
        assertMixed(picture.at(98, 100))
        assertColor(Color.Red, picture.at(4, 100))
        assertColor(Color.Red, picture.at(98, 180))
    }

    @Test
    fun progressiveBackdropFadesFromBlurredToSharp() {
        val picture = render {
            Backdrop(Modifier.fillMaxSize()) { backdropBlur(it, 40.dp, BlurGradientType.verticalTopToBottom()) }
        }
        fun edgeWidth(y: Int) = (0 until 200).count { x -> picture.at(x, y).run { red in 0.05f..0.95f } }

        val widths = listOf(5, 60, 120, 170, 199).map(::edgeWidth)
        assertEquals(widths.sortedDescending(), widths)
        assertTrue(widths.first() > 60 && widths.last() <= 4, "edge widths $widths")
        assertTrue(picture.at(100, 100).alpha > 0.99f)
    }

    /** A sharp picture mixed into a strong blur is only fainter, so text under it can still be read. */
    @Test
    fun fineDetailIsGoneWhereverAGradientBlurs() {
        val picture = render {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().backdropBlurSource(state).drawBehind { drawStripes() })
                Box(Modifier.fillMaxSize().backdropBlur(state, 40.dp, BlurGradientType.verticalTopToBottom()))
            }
        }
        fun contrast(y: Int) = (60..140).map { x -> picture.at(x, y).red }.let { it.max() - it.min() }

        for (y in 60..150 step 10) assertTrue(contrast(y) < 0.05f, "contrast ${contrast(y)} at y $y")
        assertTrue(contrast(199) > 0.8f, "contrast ${contrast(199)} at the sharp end")
    }

    @Test
    fun aGradientBlurThatChangesLooksLikeANewOne() {
        for ((name, next) in mapOf(
            "height" to Look(height = 120),
            "radius" to Look(radius = 12),
            "gradient" to Look(gradient = BlurGradientType.spotlight()),
            "tint" to Look(tint = Color.Black),
        )) {
            val look = mutableStateOf(Look())
            val scene = ImageComposeScene(200, 200) { Backdrop(look.value) }
            try {
                scene.picture(0)
                val before = scene.picture(1)
                look.value = next
                scene.picture(2)
                val changed = scene.picture(3)
                val new = render { Backdrop(next) }
                val points = (2 until 200 step 14).flatMap { x -> (2 until 200 step 14).map { y -> x to y } }
                assertTrue(points.any { (x, y) -> before.at(x, y) != new.at(x, y) }, "$name changes nothing")
                points.forEach { (x, y) -> assertColor(new.at(x, y), changed.at(x, y), "$name at $x, $y") }
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun anEvenBlurThatTurnsIntoAGradientEndsSharp() {
        val gradient = mutableStateOf<BlurGradientType?>(null)
        val scene = ImageComposeScene(200, 200) { Backdrop(Modifier.fillMaxSize()) { backdropBlur(it, 40.dp, gradient.value) } }
        try {
            scene.picture(0)
            assertMixed(scene.picture(1).at(98, 198))
            gradient.value = BlurGradientType.verticalTopToBottom()
            scene.picture(2)
            val picture = scene.picture(3)
            assertMixed(picture.at(98, 4))
            assertColor(Color.Red, picture.at(96, 198))
        } finally {
            scene.close()
        }
    }

    @Test
    fun aTranslucentPictureKeepsItsOpacityAlongTheGradient() {
        val picture = render {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize().background(Color.White)) {
                // The source is recorded but clipped away, so the effect is the only one to show it.
                Box(Modifier.fillMaxSize().drawNothing().backdropBlurSource(state).background(Color.Black.copy(alpha = 0.5f)))
                Box(Modifier.fillMaxSize().backdropBlur(state, 40.dp, BlurGradientType.verticalTopToBottom()))
            }
        }
        for (y in listOf(4, 50, 100, 150, 180, 196)) assertColor(Color(0xFF808080), picture.at(100, y), "at y $y")
    }

    @Test
    fun backgroundIsSolidAndTintFadesWithTheBlur() {
        val picture = render {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize().background(Color.White)) {
                Box(Modifier.fillMaxSize().backdropBlurSource(state))
                Box(
                    Modifier.fillMaxSize().backdropBlur(
                        state, 40.dp, BlurGradientType.verticalTopToBottom(), background = Color.Green, tint = Color.Black,
                    ),
                )
            }
        }
        assertColor(Color.Black, picture.at(100, 1), "tint at the top")
        assertColor(Color.Green, picture.at(100, 199), "background at the bottom")
    }

    @Test
    fun backdropFollowsAnElementThatMoves() {
        val top = mutableStateOf(0.dp)
        val scene = ImageComposeScene(200, 200) { Backdrop(Modifier.offset(0.dp, top.value).size(200.dp, 40.dp)) { backdropBlur(it, 20.dp) } }
        try {
            assertMixed(scene.picture(0).at(99, 20))
            top.value = 120.dp
            scene.picture(1)
            val moved = scene.picture(2)
            assertColor(Color.Red, moved.at(96, 20))
            assertMixed(moved.at(99, 140))
        } finally {
            scene.close()
        }
    }

    @Test
    fun backdropOutlivesEitherOfTwoSourcesThatOverlap() {
        for (leaving in 0..1) {
            val shown = mutableStateOf(setOf(leaving))
            val scene = ImageComposeScene(200, 200) {
                val state = rememberBackdropBlurState()
                Box(Modifier.fillMaxSize()) {
                    for (i in shown.value.sorted()) key(i) { Box(Modifier.fillMaxSize().backdropBlurSource(state).then(halves)) }
                    Box(Modifier.size(200.dp, 40.dp).backdropBlur(state, 20.dp))
                }
            }
            try {
                scene.picture(0)
                shown.value = setOf(0, 1)
                scene.picture(1)
                assertMixed(scene.picture(2).at(99, 20))
                shown.value = setOf(1 - leaving)
                scene.picture(3)
                assertMixed(scene.picture(4).at(99, 20))
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun everyBlurIsRehearsed() {
        lateinit var recorded: List<Picture>
        val scene = ImageComposeScene(200, 200) {
            val graphicsContext = LocalGraphicsContext.current
            val text = rememberTextMeasurer()
            remember { recordEveryBlur(graphicsContext, text.measure("Aa")).also { recorded = it } }
        }
        try {
            scene.picture(0)
            // Four strong ones, and six light ones with and without clipped edges.
            assertEquals(4 + 6 * 2, recorded.size)
            recorded.forEachIndexed { i, picture ->
                val drawn = Bitmap().apply { allocN32Pixels(256, 256) }
                Canvas(drawn).drawPicture(picture)
                assertTrue(drawn.at(128, 128).alpha > 0.4f, "blur $i drew nothing")
            }
        } finally {
            scene.close()
        }
    }

    private class Look(
        val height: Int = 200,
        val radius: Int = 40,
        val gradient: BlurGradientType = BlurGradientType.verticalTopToBottom(),
        val tint: Color = Color.Green,
    )

    @Composable
    private fun Backdrop(look: Look) = Backdrop(Modifier.size(200.dp, look.height.dp)) {
        backdropBlur(it, look.radius.dp, look.gradient, tint = look.tint.copy(alpha = 0.5f))
    }

    @Composable
    private fun Backdrop(element: Modifier, effect: Modifier.(BackdropBlurState) -> Modifier) {
        val state = rememberBackdropBlurState()
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().backdropBlurSource(state).then(halves))
            Box(element.effect(state))
        }
    }

    private fun render(content: @Composable () -> Unit): Bitmap {
        val scene = ImageComposeScene(200, 200, content = content)
        try {
            scene.picture(0)
            return scene.picture(1)
        } finally {
            scene.close()
        }
    }

    private fun ImageComposeScene.picture(frame: Int): Bitmap = Bitmap.makeFromImage(render(frame * 16_000_000L))

    private fun Bitmap.at(x: Int, y: Int) = Color(getColor(x, y))

    private fun assertColor(expected: Color, actual: Color, message: String = "") = assertTrue(
        abs(expected.red - actual.red) < 0.03f && abs(expected.green - actual.green) < 0.03f && abs(expected.blue - actual.blue) < 0.03f,
        "$message expected $expected, got $actual",
    )

    private fun assertMixed(actual: Color) = assertTrue(actual.red in 0.2f..0.8f && actual.blue in 0.2f..0.8f, "not blurred: $actual")
}

/** As fine as the strokes of small text. */
private fun DrawScope.drawStripes() {
    drawRect(Color.White)
    for (x in 0 until size.width.toInt() step 8) drawRect(Color.Black, Offset(x.toFloat(), 0f), Size(4f, size.height))
}

private fun Modifier.drawNothing() = drawWithContent { clipRect(0f, 0f, 0f, 0f) { this@drawWithContent.drawContent() } }
