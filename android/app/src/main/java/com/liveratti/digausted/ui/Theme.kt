package com.liveratti.digausted.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.liveratti.digausted.R

/**
 * The look of design proposal A: warm paper, white cards, one deep green accent, Inter for text
 * and Space Grotesk for screen titles. Light only: the proposal was drawn and approved on paper,
 * and a dark variant is a design decision of its own, not a colour inversion.
 */
object Palette {
    val Paper = Color(0xFFF6F5F2)
    val Card = Color(0xFFFFFFFF)
    val Ink = Color(0xFF17181A)
    val Meta = Color(0xFF5F6368)
    val Muted = Color(0xFF3C4043)
    val Accent = Color(0xFF0F6B5E)
    val AccentDark = Color(0xFF0A4D44)
    val AccentSoft = Color(0xFFCDE8E2)
    val OnAccentMeta = Color(0xFFD4EDE8)
    val Track = Color(0xFFE2E0DA)
    val NavBar = Color(0xFFEDEBE6)
    val Error = Color(0xFFB3261E)
}

@OptIn(ExperimentalTextApi::class)
private fun inter(weight: Int) =
    Font(R.font.inter, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

@OptIn(ExperimentalTextApi::class)
private fun grotesk(weight: Int) =
    Font(R.font.space_grotesk, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

val Inter = FontFamily(inter(400), inter(500), inter(600))
val SpaceGrotesk = FontFamily(grotesk(500), grotesk(600))

private val type = Typography(
    headlineLarge = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 36.sp, color = Palette.Ink),
    titleMedium = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.06.em),
)

private val colors = lightColorScheme(
    primary = Palette.Accent,
    onPrimary = Color.White,
    primaryContainer = Palette.AccentSoft,
    onPrimaryContainer = Palette.AccentDark,
    secondaryContainer = Palette.AccentSoft,
    onSecondaryContainer = Palette.AccentDark,
    background = Palette.Paper,
    onBackground = Palette.Ink,
    surface = Palette.Paper,
    onSurface = Palette.Ink,
    surfaceVariant = Palette.Track,
    onSurfaceVariant = Palette.Meta,
    surfaceContainer = Palette.NavBar,
    outline = Palette.Track,
    error = Palette.Error,
)

@Composable
fun GoAheadTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = type, content = content)
}
