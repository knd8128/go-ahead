package com.liveratti.digausted.ui

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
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
 * The look of design proposal A in two grounds: warm paper with white cards, and the same
 * layout on near-black with raised cards. One aubergine accent in both, lightened on the dark
 * ground so text and outlines keep their contrast (`ThemeTest` checks every pair).
 *
 * The call sites read [Palette], which is the set of the ground in force, so a screen never
 * decides the ground itself.
 */
class Shades(
    val Paper: Color,
    val Card: Color,
    val Ink: Color,
    val Meta: Color,
    val Muted: Color,
    val Accent: Color,
    /** The accent as an icon, an outline or a progress bar on [Paper] or [Card]. */
    val AccentLine: Color,
    /** Ink on [AccentSoft], and the accent as a label on [Paper]. */
    val AccentDark: Color,
    val AccentSoft: Color,
    /** Meta text on an [Accent] fill. */
    val OnAccentMeta: Color,
    val Track: Color,
    val NavBar: Color,
    val Error: Color,
    /**
     * The upload mark of a conversation. Since 0.8.0 (asked for by a colour-blind user) the four
     * hues come from the Okabe–Ito set — blue in Drive, orange pending, magenta failed, violet
     * recording — and every mark also carries a word, so no state rests on hue alone.
     */
    val Ok: Color,
    val Pending: Color,
    val Failed: Color,
    val Recording: Color,
    val dark: Boolean,
)

val LightShades = Shades(
    Paper = Color(0xFFF6F5F2),
    Card = Color(0xFFFFFFFF),
    Ink = Color(0xFF17181A),
    Meta = Color(0xFF5F6368),
    Muted = Color(0xFF3C4043),
    Accent = Color(0xFF5B2B66),
    AccentLine = Color(0xFF5B2B66),
    AccentDark = Color(0xFF42204A),
    AccentSoft = Color(0xFFEADCEE),
    OnAccentMeta = Color(0xFFE3D3E8),
    Track = Color(0xFFE2E0DA),
    NavBar = Color(0xFFEDEBE6),
    Error = Color(0xFFB3261E),
    Ok = Color(0xFF0072B2),
    Pending = Color(0xFFD55E00),
    Failed = Color(0xFFC2185B),
    Recording = Color(0xFF6A3FB5),
    dark = false,
)

/**
 * The dark ground (2026-12-02). Not an inversion: the paper's warmth becomes a near-black with
 * a hint of the accent's violet, the cards are raised one step, and the accent is lightened
 * (`#7A4287` as a fill that still carries white text, `#B183BE` for outlines and icons,
 * `#E6CDEC` as a label on the ground).
 */
val DarkShades = Shades(
    Paper = Color(0xFF131215),
    Card = Color(0xFF1D1B20),
    Ink = Color(0xFFF1EEEA),
    Meta = Color(0xFFA9A3AC),
    Muted = Color(0xFFCCC6CF),
    Accent = Color(0xFF7A4287),
    AccentLine = Color(0xFFB183BE),
    AccentDark = Color(0xFFE6CDEC),
    AccentSoft = Color(0xFF3A2240),
    OnAccentMeta = Color(0xFFE2CBE8),
    Track = Color(0xFF3A363D),
    NavBar = Color(0xFF1A181D),
    Error = Color(0xFFF2B8B5),
    Ok = Color(0xFF56B4E9),
    Pending = Color(0xFFE69F00),
    Failed = Color(0xFFF06292),
    Recording = Color(0xFFB39DDB),
    dark = true,
)

private val LocalShades = staticCompositionLocalOf { LightShades }

/** The ground in force. */
val Palette: Shades
    @Composable @ReadOnlyComposable get() = LocalShades.current

/** What the user chose in Settings; [SYSTEM] follows the phone. */
enum class ThemeChoice { SYSTEM, LIGHT, DARK }

object Appearance {
    private const val PREFS = "appearance"
    private const val KEY = "theme"

    fun choice(context: Context): ThemeChoice =
        runCatching { ThemeChoice.valueOf(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: "") }
            .getOrDefault(ThemeChoice.SYSTEM)

    fun setChoice(context: Context, choice: ThemeChoice) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, choice.name).apply()
    }
}

@OptIn(ExperimentalTextApi::class)
private fun inter(weight: Int) =
    Font(R.font.inter, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

@OptIn(ExperimentalTextApi::class)
private fun grotesk(weight: Int) =
    Font(R.font.space_grotesk, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

val Inter = FontFamily(inter(400), inter(500), inter(600))
val SpaceGrotesk = FontFamily(grotesk(500), grotesk(600))

private fun typography(s: Shades) = Typography(
    headlineLarge = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 36.sp, color = s.Ink),
    titleMedium = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.06.em),
)

private fun scheme(s: Shades) = if (s.dark) {
    darkColorScheme(
        primary = s.Accent,
        onPrimary = Color.White,
        primaryContainer = s.AccentSoft,
        onPrimaryContainer = s.AccentDark,
        secondaryContainer = s.AccentSoft,
        onSecondaryContainer = s.AccentDark,
        background = s.Paper,
        onBackground = s.Ink,
        surface = s.Paper,
        onSurface = s.Ink,
        surfaceVariant = s.Track,
        onSurfaceVariant = s.Meta,
        surfaceContainer = s.NavBar,
        outline = s.Track,
        error = s.Error,
    )
} else {
    lightColorScheme(
        primary = s.Accent,
        onPrimary = Color.White,
        primaryContainer = s.AccentSoft,
        onPrimaryContainer = s.AccentDark,
        secondaryContainer = s.AccentSoft,
        onSecondaryContainer = s.AccentDark,
        background = s.Paper,
        onBackground = s.Ink,
        surface = s.Paper,
        onSurface = s.Ink,
        surfaceVariant = s.Track,
        onSurfaceVariant = s.Meta,
        surfaceContainer = s.NavBar,
        outline = s.Track,
        error = s.Error,
    )
}

/** True when [choice] asks for the dark ground, or follows a phone that is in dark mode. */
@Composable
fun isDark(choice: ThemeChoice): Boolean = when (choice) {
    ThemeChoice.SYSTEM -> isSystemInDarkTheme()
    ThemeChoice.LIGHT -> false
    ThemeChoice.DARK -> true
}

@Composable
fun GoAheadTheme(dark: Boolean = false, content: @Composable () -> Unit) {
    val shades = if (dark) DarkShades else LightShades
    CompositionLocalProvider(LocalShades provides shades) {
        MaterialTheme(colorScheme = scheme(shades), typography = typography(shades), content = content)
    }
}
