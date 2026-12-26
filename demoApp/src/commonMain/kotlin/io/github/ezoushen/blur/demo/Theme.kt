package io.github.ezoushen.blur.demo

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** The demo looks like the chart a lens is tested with: grey card, black ink, and measured colours. */
val Paper = Color(0xFFE4E7E9)
val Sheet = Color(0xFFF8F9F9)
val Ink = Color(0xFF15181B)
val InkSoft = Color(0xFF555C62)
val Hairline = Color(0xFFC3C9CD)

object Type {
    val display = TextStyle(fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Black, letterSpacing = (-0.02).em)
    val title = TextStyle(fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 21.sp)
    val label = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    val code = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace)
}

@Composable
fun Say(text: String, style: TextStyle = Type.body, color: Color = Ink, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) =
    BasicText(text, modifier, style.copy(color = color), overflow = TextOverflow.Ellipsis, maxLines = maxLines)

/** Ink or white, whichever reads better on this colour. */
val Color.onIt: Color get() = if (luminance() > 0.22f) Ink else Color.White
