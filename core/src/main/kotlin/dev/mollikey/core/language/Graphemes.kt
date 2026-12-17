package dev.mollikey.core.language

/**
 * Unicode 17 extended grapheme boundaries (UAX #29 revision 47) for the supplied text.
 * Metadata is pinned in [GraphemeData], so Android/JDK character tables cannot change the result.
 * The caller still owns its context limit: a prefix cut inside a cluster is not complete input.
 */
object Graphemes {
    /**
     * A last boundary independent of an omitted prefix, or null when more context is needed.
     * After a code point resets every contextual rule, any later break is independent of that prefix.
     */
    fun lastClusterLengthInWindow(text: String, complete: Boolean): Int? {
        if (complete) return lastClusterLength(text)
        if (text.isEmpty()) return null
        val length = lastClusterLength(text)
        val lastBoundary = text.length - length
        // A low surrogate at a truncated window's start is only part of an unknown code point.
        var index = if (Character.isLowSurrogate(text[0])) 1 else 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            val kind = GraphemeData.breakProperty(cp)
            val conjunct = GraphemeData.conjunctProperty(cp)
            if (kind != GraphemeData.EXTEND && kind != GraphemeData.ZWJ && kind != GraphemeData.RI &&
                conjunct != GraphemeData.INCB_EXTEND && conjunct != GraphemeData.INCB_LINKER) {
                return length.takeIf { lastBoundary > index }
            }
            index += Character.charCount(cp)
        }
        return null
    }

    /** UTF-16 length of the last cluster, or zero for empty input. Never reads outside [text]. */
    fun lastClusterLength(text: String): Int {
        if (text.isEmpty()) return 0
        return with(GraphemeData) {
            var index = 0
            var lastBoundary = 0
            var previous = OTHER
            var regionalRun = 0
            // Context before the next code point: EP Extend*, or EP Extend* ZWJ.
            var pictographicExtendRun = false
            var previousZwjAfterPictographic = false
            // 0: no consonant context; 1: consonant with extends; 2: also passed a linker.
            var conjunctState = 0
            while (index < text.length) {
                val cp = text.codePointAt(index)
                val current = breakProperty(cp)
                val incb = conjunctProperty(cp)
                val pictographic = isPictographic(cp)
                val breaks = when {
                    previous == CR && current == LF -> false // GB3 precedes control breaks.
                    previous == CR || previous == LF || previous == CONTROL -> true // GB4
                    current == CR || current == LF || current == CONTROL -> true // GB5
                    previous == L && (current == L || current == V || current == LV || current == LVT) -> false // GB6
                    (previous == LV || previous == V) && (current == V || current == T) -> false // GB7
                    (previous == LVT || previous == T) && current == T -> false // GB8
                    current == EXTEND || current == ZWJ -> false // GB9
                    current == SPACING_MARK -> false // GB9a
                    previous == PREPEND -> false // GB9b
                    incb == INCB_CONSONANT && conjunctState == 2 -> false // GB9c
                    previous == ZWJ && previousZwjAfterPictographic && pictographic -> false // GB11
                    previous == RI && current == RI && regionalRun % 2 == 1 -> false // GB12/13
                    else -> true // GB999; the start/end boundaries are implicit.
                }
                if (index > 0 && breaks) lastBoundary = index
                previousZwjAfterPictographic = current == ZWJ && pictographicExtendRun
                pictographicExtendRun = pictographic || (current == EXTEND && pictographicExtendRun)
                regionalRun = if (current == RI) regionalRun + 1 else 0
                conjunctState = when (incb) {
                    INCB_CONSONANT -> 1
                    INCB_EXTEND -> conjunctState
                    INCB_LINKER -> if (conjunctState != 0) 2 else 0
                    else -> 0
                }
                previous = current
                index += Character.charCount(cp)
            }
            text.length - lastBoundary
        }
    }
}
