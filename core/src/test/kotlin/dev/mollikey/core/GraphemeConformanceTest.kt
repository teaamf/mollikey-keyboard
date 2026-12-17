package dev.mollikey.core

import dev.mollikey.core.language.Graphemes
import org.junit.Assert.assertEquals
import org.junit.Test

class GraphemeConformanceTest {
    @Test fun pinnedUnicode17BoundariesSurviveRepeatedDeletion() {
        val stream = javaClass.getResourceAsStream("/unicode/17.0.0/GraphemeBreakTest.txt")
            ?: error("The pinned Unicode fixture is missing")
        var cases = 0
        var checks = 0
        stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEachIndexed { line, raw ->
                val body = raw.substringBefore('#').trim()
                if (body.isNotEmpty()) {
                    val text = StringBuilder()
                    val boundaries = mutableListOf<Int>()
                    for (token in body.split(Regex("\\s+"))) when (token) {
                        "÷" -> boundaries += text.length
                        "×" -> Unit
                        else -> text.appendCodePoint(token.toInt(16))
                    }
                    cases++
                    // Every preceding true boundary remains the end after deleting the following clusters.
                    for (i in boundaries.lastIndex downTo 1) {
                        val end = boundaries[i]
                        assertEquals("Unicode 17 line ${line + 1}, prefix length $end",
                            end - boundaries[i - 1], Graphemes.lastClusterLength(text.substring(0, end)))
                        checks++
                    }
                }
            }
        }
        assertEquals("All pinned external cases were read", 766, cases)
        assertEquals("Every supplied prefix boundary was exercised", 1391, checks)
    }

    @Test fun joinersDoNotDeleteAdjacentLettersOrSplitOffTheirBase() {
        assertEquals("A plain letter following a joiner is its own cluster", 1, Graphemes.lastClusterLength("a\u200Db"))
        assertEquals("A trailing joiner remains with its base", 2, Graphemes.lastClusterLength("a\u200D"))
        assertEquals("A trailing non-joiner remains with its base", 2, Graphemes.lastClusterLength("a\u200C"))
        assertEquals("A pictograph alone does not turn the preceding letter into emoji", "🐈".length,
            Graphemes.lastClusterLength("a\u200D🐈"))
        assertEquals("A letter after pictograph/joiner is still separate", 1, Graphemes.lastClusterLength("🐈\u200Db"))
    }
}
