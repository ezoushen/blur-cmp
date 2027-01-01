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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
    fun aBackdropBlurInADialogOverItsSourceShowsOnlyItsContent() {
        // The dialog fades in.
        val picture = render(frames = 60) {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize().backdropBlurSource(state).background(Color.Red))
            Dialog(onDismissRequest = {}, DialogProperties(usePlatformDefaultWidth = false, scrimColor = Color.Transparent)) {
                Box(Modifier.size(200.dp).backdropBlur(state, 20.dp, tint = Color.White)) {
                    Box(Modifier.size(100.dp, 200.dp).background(Color.Blue))
                }
            }
        }
        assertColor(Color.Blue, picture.at(50, 100))
        assertColor(Color.Red, picture.at(150, 100))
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
    fun theSourceIsDrawnOnceHoweverManyLevelsAGradientHas() {
        for (sigma in listOf(MIN_BLUR_SIGMA, 12f, 69f, 130f)) {
            var draws = 0
            render {
                val graphicsContext = LocalGraphicsContext.current
                val painter = remember { BackdropBlurPainter(graphicsContext) }
                Box(
                    Modifier.fillMaxSize().drawBehind {
                        draws = 0
                        painter.draw(this, sigma, BlurGradientType.verticalTopToBottom(), Color.Unspecified, Color.Unspecified) {
                            draws++
                            drawRect(Color.Red)
                        }
                    },
                )
            }
            assertEquals(1, draws, "at sigma $sigma")
        }
    }

    /** Not exactly the same: between two levels the layers mix a lighter and a stronger blur instead of one in between. */
    @Test
    fun aGradientLooksTheSameAsWithALayerForEachLevel() {
        val gradients = listOf(
            BlurGradientType.verticalTopToBottom(),
            BlurGradientType.verticalTopToBottom { it * it * (3 - 2 * it) },
            BlurGradientType.spotlight(),
        )
        for ((i, gradient) in gradients.withIndex()) for (radius in listOf(0, 1, 2, 3, 4, 12, 43)) for (alpha in listOf(1f, 0.5f)) {
            fun picture() = render {
                val state = rememberBackdropBlurState()
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    Box(
                        Modifier.fillMaxSize().backdropBlurSource(state).alpha(alpha).then(halves).drawBehind {
                            drawStripes()
                            // One pixel tall so half-size downsampling softens it noticeably at light radii, across
                            // the strong band of all three gradients.
                            drawRect(Color.Black, Offset(0f, 8f), Size(size.width, 1f))
                        },
                    )
                    Box(Modifier.size(200.dp, 72.dp).backdropBlur(state, radius.dp, gradient))
                }
            }
            val one = picture()
            usesOneEffect = false
            val layered = try { picture() } finally { usesOneEffect = true }
            val worst = (0 until 200).maxOf { x ->
                (0 until 72).maxOf { y ->
                    val (a, b) = one.at(x, y) to layered.at(x, y)
                    maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue), abs(a.alpha - b.alpha))
                }
            }
            val mean = (0 until 200).sumOf { x -> (0 until 72).sumOf { y -> abs(one.at(x, y).red - layered.at(x, y).red).toDouble() } } / (200 * 72)
            val limit = if (radius < 4) 5 / 255f else 15 / 255f
            assertTrue(worst <= limit && mean <= 3 / 255f, "gradient $i, radius $radius, alpha $alpha: off by ${worst * 255}, ${mean * 255} on average")
        }
    }

    /** Elements 1 to 3 px wide or high must stay solid instead of turning see-through. */
    @Test
    fun aTinyElementUnderAGradientStaysSolid() {
        val solid = Color(0xFF204080)
        for ((w, h) in listOf(1 to 40, 2 to 40, 3 to 40, 40 to 1, 40 to 2, 40 to 3)) {
            val picture = render {
                val graphicsContext = LocalGraphicsContext.current
                val painter = remember { BackdropBlurPainter(graphicsContext) }
                Box(
                    Modifier.size(w.dp, h.dp).drawBehind {
                        painter.draw(this, 69f, BlurGradientType.verticalTopToBottom(), Color.Unspecified, Color.Unspecified) {
                            drawRect(solid)
                        }
                    },
                )
            }
            val pixel = picture.at(w / 2, h / 2)
            val off = maxOf(
                abs(pixel.red - solid.red),
                abs(pixel.green - solid.green),
                abs(pixel.blue - solid.blue),
                abs(pixel.alpha - solid.alpha),
            )
            assertTrue(off <= 4 / 255f, "${w}x$h: off by ${off * 255} of 255 (alpha=${pixel.alpha})")
        }
    }

    /** At 3 px thick under a quarter-size copy, the middle pixel must still contribute instead of being skipped. */
    @Test
    fun aThreePixelElementUnderAGradientKeepsItsMiddlePixel() {
        fun check(width: Int, height: Int, linePos: Offset, lineSize: Size) {
            val picture = render {
                val graphicsContext = LocalGraphicsContext.current
                val painter = remember { BackdropBlurPainter(graphicsContext) }
                Box(
                    Modifier.size(width.dp, height.dp).drawBehind {
                        painter.draw(this, 69f, BlurGradientType.verticalTopToBottom(), Color.Unspecified, Color.Unspecified) {
                            drawRect(Color.White)
                            drawRect(Color.Black, linePos, lineSize)
                        }
                    },
                )
            }
            val pixel = picture.at(width / 2, height / 2)
            assertTrue(pixel.red < 0.9f, "${width}x$height middle pixel was skipped: $pixel")
        }
        check(3, 40, Offset(1f, 0f), Size(1f, 40f))
        check(40, 3, Offset(0f, 1f), Size(40f, 1f))
    }

    /** At radius 0, a gradient blur must still isolate blend modes inside its source from the background beneath it. */
    @Test
    fun aRadiusZeroGradientIsolatesBlendModesInItsSource() {
        val background = Color(0xFF406080)
        val picture = render {
            val graphicsContext = LocalGraphicsContext.current
            val painter = remember { BackdropBlurPainter(graphicsContext) }
            Box(
                Modifier.size(40.dp, 40.dp).drawBehind {
                    painter.draw(this, blurSigma(0f), BlurGradientType.verticalTopToBottom(), background, Color.Unspecified) {
                        drawRect(Color.Transparent, blendMode = BlendMode.Clear)
                    }
                },
            )
        }
        val pixel = picture.at(20, 20)
        assertColor(background, pixel, "radius 0 Clear punched through background")
        assertTrue(pixel.alpha > 0.99f, "radius 0 Clear lowered alpha: ${pixel.alpha}")
    }

    /** Colors that are mixed too late reach into the strong blur as streaks. */
    @Test
    fun strongColorsUnderAGradientLeaveNoStreaks() {
        val colors = listOf(Color(0xFF2020D0), Color(0xFFD02060), Color(0xFF20C040), Color(0xFFE07020))
        val picture = render {
            val state = rememberBackdropBlurState()
            Box(Modifier.size(200.dp, 100.dp)) {
                Box(
                    Modifier.fillMaxSize().backdropBlurSource(state).drawBehind {
                        drawRect(Color(0xFFE4F0EC))
                        for (i in 0 until 8) drawCircle(colors[i % colors.size], 10f, Offset(12f + i * 25, size.height * 3 / 4))
                    },
                )
                Box(Modifier.fillMaxSize().backdropBlur(state, 119.dp, BlurGradientType.verticalTopToBottom { it * it * (3 - 2 * it) }))
            }
        }
        val row = (30 until 170).map { picture.at(it, 6) }
        val streaks = listOf(Color::red, Color::green, Color::blue).maxOf { c -> row.maxOf(c) - row.minOf(c) }
        assertTrue(streaks <= 4 / 255f, "${streaks * 255} of 255")
    }

    /** Opting into [GradientBlurMode.Layered] avoids radial two-pass streaks and matches the layered path cleanly. */
    @Test
    fun layeredGradientModeAvoidsRadialStreaks() {
        val colors = listOf(Color(0xFF2020D0), Color(0xFFD02060), Color(0xFF20C040), Color(0xFFE07020))
        fun draw(mode: GradientBlurMode) = render {
            val state = rememberBackdropBlurState()
            Box(Modifier.size(200.dp, 100.dp)) {
                Box(
                    Modifier.fillMaxSize().backdropBlurSource(state).drawBehind {
                        drawRect(Color(0xFFE4F0EC))
                        for (i in 0 until 8) drawCircle(colors[i % colors.size], 10f, Offset(12f + i * 25, size.height / 2))
                    },
                )
                Box(Modifier.fillMaxSize().backdropBlur(state, 119.dp, BlurGradientType.spotlight(), gradientMode = mode))
            }
        }
        val twoPass = draw(GradientBlurMode.TwoPass)
        val layered = draw(GradientBlurMode.Layered)
        val reference = try {
            usesOneEffect = false
            draw(GradientBlurMode.TwoPass)
        } finally {
            usesOneEffect = true
        }
        // Layered mode must match the layered reference bit-for-bit.
        var maxRefDiff = 0f
        var maxModeDiff = 0f
        for (x in 0 until 200 step 2) for (y in 0 until 100 step 2) {
            val a = layered.at(x, y)
            val b = reference.at(x, y)
            val c = twoPass.at(x, y)
            maxRefDiff = maxOf(maxRefDiff, abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue), abs(a.alpha - b.alpha))
            maxModeDiff = maxOf(maxModeDiff, abs(a.red - c.red), abs(a.green - c.green), abs(a.blue - c.blue))
        }
        assertTrue(maxRefDiff <= 1 / 255f, "Layered mode differed from layered reference by ${maxRefDiff * 255} of 255")
        assertTrue(maxModeDiff >= 10 / 255f, "Expected TwoPass vs Layered radial difference, got only ${maxModeDiff * 255} of 255")

        // Check local streak variation across the strong top band: Layered stays smooth where TwoPass streaks.
        fun maxNeighborJump(img: Bitmap): Float {
            var worst = 0f
            for (x in 20 until 180 - 12) {
                val p = img.at(x, 6)
                val q = img.at(x + 12, 6)
                worst = maxOf(worst, abs(p.red - q.red), abs(p.green - q.green), abs(p.blue - q.blue))
            }
            return worst
        }
        val layeredJump = maxNeighborJump(layered)
        val twoPassJump = maxNeighborJump(twoPass)
        assertTrue(layeredJump <= 5 / 255f, "Layered spotlight streaked by ${layeredJump * 255} of 255")
        assertTrue(twoPassJump > layeredJump + 5 / 255f, "Expected TwoPass jump (${twoPassJump * 255}) > Layered (${layeredJump * 255})")
    }

    /** Switching [GradientBlurMode] on the same modifier must leave no stale layer state behind. */
    @Test
    fun switchingGradientModeOnOneModifierMatchesFresh() {
        val mode = mutableStateOf(GradientBlurMode.TwoPass)
        val scene = ImageComposeScene(120, 80) {
            val state = rememberBackdropBlurState()
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxSize().backdropBlurSource(state).drawBehind {
                        drawRect(Color(0xFFE4F0EC))
                        drawRect(Color(0xFF2020D0), Offset(10f, 10f), Size(40f, 60f))
                        drawRect(Color(0xFFD02060), Offset(70f, 10f), Size(40f, 60f))
                    },
                )
                Box(Modifier.fillMaxSize().backdropBlur(state, 40.dp, BlurGradientType.spotlight(), gradientMode = mode.value))
            }
        }
        try {
            scene.picture(0)
            scene.picture(1)
            mode.value = GradientBlurMode.Layered
            val switchedToLayered = scene.picture(2)
            mode.value = GradientBlurMode.TwoPass
            val switchedBackToTwoPass = scene.picture(3)

            fun fresh(m: GradientBlurMode): Bitmap {
                val s = ImageComposeScene(120, 80) {
                    val state = rememberBackdropBlurState()
                    Box(Modifier.fillMaxSize()) {
                        Box(
                            Modifier.fillMaxSize().backdropBlurSource(state).drawBehind {
                                drawRect(Color(0xFFE4F0EC))
                                drawRect(Color(0xFF2020D0), Offset(10f, 10f), Size(40f, 60f))
                                drawRect(Color(0xFFD02060), Offset(70f, 10f), Size(40f, 60f))
                            },
                        )
                        Box(Modifier.fillMaxSize().backdropBlur(state, 40.dp, BlurGradientType.spotlight(), gradientMode = m))
                    }
                }
                return try {
                    s.picture(0)
                    s.picture(1)
                } finally {
                    s.close()
                }
            }

            val freshLayered = fresh(GradientBlurMode.Layered)
            val freshTwoPass = fresh(GradientBlurMode.TwoPass)
            for (x in 0 until 120 step 2) for (y in 0 until 80 step 2) {
                assertColor(freshLayered.at(x, y), switchedToLayered.at(x, y), "switched Layered mismatch at ($x,$y)")
                assertColor(freshTwoPass.at(x, y), switchedBackToTwoPass.at(x, y), "switched TwoPass mismatch at ($x,$y)")
            }
        } finally {
            scene.close()
        }
    }

    /** A blur that skips pixels between its samples turns lines into faint stripes of its own. */
    @Test
    fun aStrongGradientBlurLeavesNoStripes() {
        for (radius in listOf(43, 129, 240)) for (period in 3..60 step 3) {
            val picture = render {
                val state = rememberBackdropBlurState()
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.fillMaxSize().backdropBlurSource(state).drawBehind {
                            drawRect(Color.White)
                            for (x in 0 until 200 step period) drawRect(Color.Black, Offset(x.toFloat(), 0f), Size(2f, size.height))
                        },
                    )
                    Box(Modifier.fillMaxSize().backdropBlur(state, radius.dp, BlurGradientType.verticalTopToBottom()))
                }
            }
            // What is left between neighbours once the blur's own slow change is taken off.
            val stripes = (20 until 180).maxOf { x -> abs(picture.at(x - 4, 4).red - 2 * picture.at(x, 4).red + picture.at(x + 4, 4).red) }
            assertTrue(stripes <= 4 / 255f, "radius $radius, a line every $period: ${stripes * 255} of 255")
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

    @Test
    fun backdropBlurTintsWithEachBlendMode() {
        for (mode in BlurBlendMode.entries) {
            val picture = render { Flat { state -> Modifier.fillMaxSize().backdropBlur(state, 40.dp, tint = TINT, tintBlendMode = mode) } }
            assertColor(BLENDED.getValue(mode), picture.at(100, 100), "backdropBlur in $mode")
        }
    }

    @Test
    fun aGradientBlurTintsWithEachBlendModeAndTheTintFadesWithTheBlur() {
        for (mode in BlurBlendMode.entries) {
            val picture = render {
                Flat { state -> Modifier.fillMaxSize().backdropBlur(state, 40.dp, BlurGradientType.verticalTopToBottom(), tint = TINT, tintBlendMode = mode) }
            }
            assertColor(BLENDED.getValue(mode), picture.at(100, 2), "top of a gradient in $mode")
            assertColor(PICTURE, picture.at(100, 198), "bottom of a gradient in $mode")
        }
    }

    @Test
    fun contentBlurTintsWithEachBlendMode() {
        for (mode in BlurBlendMode.entries) {
            val picture = render { Box(Modifier.fillMaxSize().contentBlur(40.dp, TINT, mode).background(PICTURE)) }
            assertColor(BLENDED.getValue(mode), picture.at(100, 100), "contentBlur in $mode")
        }
    }

    @Test
    fun theTintOfAContentBlurIsItsAlphaTimesProgress() {
        for (mode in listOf(BlurBlendMode.Normal, BlurBlendMode.Multiply, BlurBlendMode.Difference)) {
            // Up to 0.1 the blur is still being mixed in on Android, so the tint has to be right there too.
            // At 0.0001 the tint is too faint to show, and Skia has no colour filter for one like that.
            for (progress in listOf(0f, 0.0001f, 0.03f, 0.1f, 0.5f)) {
                val picture = render { Box(Modifier.fillMaxSize().contentBlur(40.dp, TINT, mode) { progress }.background(PICTURE)) }
                assertColor(expectedTint(mode, progress = progress), picture.at(100, 100), "$mode at progress $progress")
            }
        }
    }

    @Test
    fun aSeeThroughContentBlurShowsAsMuchOfWhatIsUnderItAsWithoutTheTint() {
        for (mode in BlurBlendMode.entries) {
            val picture = render {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    Box(Modifier.fillMaxSize().contentBlur(40.dp, TINT, mode).background(PICTURE.copy(alpha = 0.5f)))
                }
            }
            assertColor(expectedTint(mode, coverage = 0.5f), picture.at(100, 100), "half see-through content in $mode")
        }
    }

    @Test
    fun anUnclippedContentBlurTintsOnlyWhatItCovers() {
        fun picture(mode: BlurBlendMode?) = render {
            Box(Modifier.fillMaxSize().background(Color.White)) {
                val blur = if (mode == null) Modifier.contentBlur(20.dp, clip = false) else Modifier.contentBlur(20.dp, TINT, mode, clip = false)
                Box(Modifier.offset(80.dp, 80.dp).size(40.dp).then(blur).background(PICTURE))
            }
        }
        for (mode in BlurBlendMode.entries) {
            val plain = picture(null)
            val tinted = picture(mode)
            // Out from the middle of an edge the blur has spread and covers the white only in part.
            for (x in listOf(100, 112, 120, 126, 132, 140)) {
                // The blue channel has the most room between the picture and the white.
                val coverage = ((1f - plain.at(x, 100).blue) / (1f - PICTURE.blue)).coerceIn(0f, 1f)
                assertColor(expectedTint(mode, coverage), tinted.at(x, 100), "unclipped in $mode at x $x")
            }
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

    /** A flat picture and a half transparent tint over it: a blur leaves the picture as it is, so only the tint shows. */
    @Composable
    private fun Flat(effect: (BackdropBlurState) -> Modifier) {
        val state = rememberBackdropBlurState()
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().backdropBlurSource(state).background(PICTURE))
            Box(effect(state))
        }
    }

    /** The tint over [PICTURE] as W3C source-atop gives it: where the picture is see-through the tint is only partly blended. */
    private fun expectedTint(mode: BlurBlendMode, coverage: Float = 1f, progress: Float = 1f): Color {
        // [BLENDED] is half the tint over the picture, so twice it less the picture is the fully blended colour.
        val blended = BLENDED.getValue(mode)
        fun channel(picture: Float, half: Float, tint: Float): Float {
            val full = (2 * half - picture).coerceIn(0f, 1f)
            val under = (1 - coverage) * tint + coverage * full
            val strength = TINT.alpha * progress
            return (1 - coverage) + coverage * (strength * under + (1 - strength) * picture)
        }
        return Color(
            channel(PICTURE.red, blended.red, TINT.red),
            channel(PICTURE.green, blended.green, TINT.green),
            channel(PICTURE.blue, blended.blue, TINT.blue),
        )
    }

    private fun render(frames: Int = 2, content: @Composable () -> Unit): Bitmap {
        val scene = ImageComposeScene(200, 200, content = content)
        try {
            repeat(frames - 1) { scene.picture(it) }
            return scene.picture(frames - 1)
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

private val PICTURE = Color(204, 102, 51)
private val TINT = Color(0.4f, 0.6f, 0.9f, 0.5f)

/** What the blend formulas of the W3C compositing specification give for [TINT] over [PICTURE]. */
private val BLENDED = mapOf(
    BlurBlendMode.Normal to Color(153, 128, 140),
    BlurBlendMode.ColorDodge to Color(230, 178, 153),
    BlurBlendMode.ColorBurn to Color(166, 51, 40),
    BlurBlendMode.Multiply to Color(143, 82, 48),
    BlurBlendMode.Screen to Color(214, 148, 143),
    BlurBlendMode.Overlay to Color(199, 112, 71),
    BlurBlendMode.SoftLight to Color(200, 108, 76),
    BlurBlendMode.HardLight to Color(184, 117, 133),
    BlurBlendMode.Darken to Color(153, 102, 51),
    BlurBlendMode.Lighten to Color(204, 128, 140),
    BlurBlendMode.Difference to Color(153, 76, 115),
    BlurBlendMode.Exclusion to Color(173, 117, 120),
)

/** As fine as the strokes of small text. */
private fun DrawScope.drawStripes() {
    drawRect(Color.White)
    for (x in 0 until size.width.toInt() step 8) drawRect(Color.Black, Offset(x.toFloat(), 0f), Size(4f, size.height))
}

private fun Modifier.drawNothing() = drawWithContent { clipRect(0f, 0f, 0f, 0f) { this@drawWithContent.drawContent() } }
