package dev.pointbridge.remote.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R

/** Inter for the interface and JetBrains Mono for code, the desktop's two faces. */
val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)

val Mono = FontFamily(Font(R.font.jetbrains_mono, FontWeight.Normal))

/** Phone sizes for the desktop's scale: titles, rows, secondary lines and small print. */
object Size {
    val title = 17.sp
    val name = 15.5.sp
    val body = 15.sp
    val secondary = 13.5.sp
    val small = 12.sp
    val tiny = 11.sp
    val code = 12.5.sp
}

fun style(size: TextUnit, weight: FontWeight = FontWeight.Normal, family: FontFamily = Inter): TextStyle =
    TextStyle(fontFamily = family, fontWeight = weight, fontSize = size, letterSpacing = 0.sp)
