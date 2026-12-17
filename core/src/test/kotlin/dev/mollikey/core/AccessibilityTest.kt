package dev.mollikey.core

import dev.mollikey.core.resolve.Style
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** A11Y-003: built-in themes meet WCAG 2.x 4.5:1 contrast for key labels, in every state and variant. */
class AccessibilityTest {
    private fun channel(c: Int): Double { val s = c / 255.0; return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }

    private fun rgb(hex: String, over: Triple<Int, Int, Int>? = null): Triple<Int, Int, Int> {
        val v = hex.removePrefix("#").toLong(16)
        val (a, r, g, b) = if (hex.length == 9) listOf((v shr 24) and 0xff, (v shr 16) and 0xff, (v shr 8) and 0xff, v and 0xff).map { it.toInt() }
        else listOf(255, ((v shr 16) and 0xff).toInt(), ((v shr 8) and 0xff).toInt(), (v and 0xff).toInt())
        if (a == 255 || over == null) return Triple(r, g, b)
        fun mix(c: Int, o: Int) = (c * a + o * (255 - a)) / 255
        return Triple(mix(r, over.first), mix(g, over.second), mix(b, over.third))
    }

    private fun luminance(c: Triple<Int, Int, Int>) = 0.2126 * channel(c.first) + 0.7152 * channel(c.second) + 0.0722 * channel(c.third)

    fun contrast(fg: String, bg: String, surface: String): Double {
        val s = rgb(surface); val b = rgb(bg, s); val f = rgb(fg, b)
        val (l1, l2) = listOf(luminance(f), luminance(b)).sortedDescending()
        return (l1 + 0.05) / (l2 + 0.05)
    }

    @Test fun contrastFormulaSanity() {
        assertTrue(contrast("#FF000000", "#FFFFFFFF", "#FFFFFFFF") > 20.9)
        assertTrue(contrast("#FF777777", "#FFFFFFFF", "#FFFFFFFF") < 4.5)
    }

    @Test fun everyBuiltInKeyLabelMeetsFourPointFive() {
        val failures = mutableListOf<String>()
        for (k in Fixtures.bundle.keyboards) for (g in k.groups.values) for (key in g.keys) {
            val faces = listOf("base" to key.base.style, "pressed" to key.base.pressedStyle, "selected" to key.base.selectedStyle) +
                key.variants.flatMap { v -> listOfNotNull(v.style?.let { "variant" to it }, v.pressedStyle?.let { "variant pressed" to it },
                    v.selectedStyle?.let { "variant selected" to it }) }
            for ((name, st: Style) in faces) {
                if (key.base.presentation.text.isNullOrEmpty()) continue
                val c = contrast(st.foreground, st.background, g.surface.background)
                if (c < 4.5) failures += "${k.id}/${g.id}/${key.buttonId} $name %.2f:1 (${st.foreground} on ${st.background})".format(c)
            }
        }
        assertTrue("Contrast failures:\n" + failures.distinct().joinToString("\n"), failures.isEmpty())
    }
}
