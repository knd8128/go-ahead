package com.liveratti.digausted

import androidx.compose.ui.graphics.Color
import com.liveratti.digausted.ui.DarkShades
import com.liveratti.digausted.ui.LightShades
import com.liveratti.digausted.ui.Shades
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * Proposal A on paper and on the dark ground (0.5.0, the user asked for dark mode). Every pair
 * the screens actually put together is checked here, because a palette is where a colour choice
 * stops being a choice: text 4.5:1, an icon or an outline 3:1 (WCAG 2.1 AA).
 */
class ThemeTest {
    private fun channel(v: Float): Double {
        val c = v.toDouble()
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(color: Color): Double =
        0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)

    private fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun check(ground: String, shades: Shades) {
        val white = Color.White
        val text = listOf(
            "ink on paper" to (shades.Ink to shades.Paper),
            "ink on a card" to (shades.Ink to shades.Card),
            "meta on paper" to (shades.Meta to shades.Paper),
            "meta on a card" to (shades.Meta to shades.Card),
            "muted on the nav bar" to (shades.Muted to shades.NavBar),
            "white on the accent" to (white to shades.Accent),
            "the accent's meta on the accent" to (shades.OnAccentMeta to shades.Accent),
            "a label on the soft accent" to (shades.AccentDark to shades.AccentSoft),
            "a label on paper" to (shades.AccentDark to shades.Paper),
            "a label on a card" to (shades.AccentDark to shades.Card),
            "ink on the soft accent" to (shades.Ink to shades.AccentSoft),
            "an error on paper" to (shades.Error to shades.Paper),
            "an error on a card" to (shades.Error to shades.Card),
        )
        for ((what, pair) in text) {
            val r = ratio(pair.first, pair.second)
            assertTrue("$ground: $what is $r, under 4.5", r >= 4.5)
        }
        val graphics = listOf(
            "the accent line on paper" to (shades.AccentLine to shades.Paper),
            "the accent line on a card" to (shades.AccentLine to shades.Card),
            "the in-Drive bar on a card" to (shades.Ok to shades.Card),
            "the not-uploaded bar on a card" to (shades.Pending to shades.Card),
            "the failed bar on a card" to (shades.Error to shades.Card),
            "the in-Drive bar on paper" to (shades.Ok to shades.Paper),
            "the not-uploaded bar on paper" to (shades.Pending to shades.Paper),
            "the accent line on the nav bar" to (shades.AccentLine to shades.NavBar),
            "a progress bar on its track" to (shades.AccentLine to shades.AccentSoft),
        )
        for ((what, pair) in graphics) {
            val r = ratio(pair.first, pair.second)
            assertTrue("$ground: $what is $r, under 3", r >= 3.0)
        }
    }

    @Test
    fun `the paper ground reads`() = check("paper", LightShades)

    @Test
    fun `the dark ground reads`() = check("dark", DarkShades)

    @Test
    fun `the accent stays aubergine on both grounds`() {
        // 0.4.1 chose #5B2B66; the dark ground lightens it rather than picking another hue.
        assertTrue(LightShades.Accent == Color(0xFF5B2B66))
        for (shades in listOf(LightShades, DarkShades)) {
            val c = shades.Accent
            assertTrue("the accent is reddish violet", c.red > c.green && c.blue > c.red)
        }
    }

    @Test
    fun `a card is told apart from its ground`() {
        for (shades in listOf(LightShades, DarkShades)) {
            assertTrue(ratio(shades.Card, shades.Paper) > 1.03)
        }
    }
}
