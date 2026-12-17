package dev.mollikey.core.model

/**
 * Strips ASCII/Unicode control characters (`\p{Cc}`) and explicit bidirectional controls
 * (`U+061C`, `U+200E..U+200F`, `U+202A..U+202E`, `U+2066..U+2069`) while preserving
 * `U+200C` (ZWNJ) and `U+200D` (ZWJ) needed by scripts and emoji sequences.
 */
object TextSanitizer {
    fun isControlOrBidi(c: Char): Boolean {
        val code = c.code
        if (code <= 0x1F || code in 0x7F..0x9F) return true
        return code == 0x061C ||
            code in 0x200E..0x200F ||
            code in 0x202A..0x202E ||
            code in 0x2066..0x2069
    }

    fun stripControlAndBidi(text: String): String {
        var firstBad = -1
        for (i in text.indices) {
            if (isControlOrBidi(text[i])) {
                firstBad = i
                break
            }
        }
        if (firstBad < 0) return text
        val out = StringBuilder(text.length)
        out.append(text, 0, firstBad)
        for (i in firstBad until text.length) {
            val c = text[i]
            if (!isControlOrBidi(c)) out.append(c)
        }
        return out.toString()
    }
}
