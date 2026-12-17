package dev.mollikey.core

import dev.mollikey.core.bridge.Lexicon
import dev.mollikey.core.bridge.WordDistance
import org.junit.Assert.*
import org.junit.Test

class WordDistanceTest {
    private fun edits(s: String): Set<String> = buildSet {
        for (i in 0..s.length) {
            if (i < s.length) add(s.removeRange(i, i + 1))
            if (i + 1 < s.length) add(s.substring(0, i) + s[i + 1] + s[i] + s.substring(i + 2))
            for (c in "abc") {
                add(s.substring(0, i) + c + s.substring(i))
                if (i < s.length) add(s.replaceRange(i, i + 1, c.toString()))
            }
        }
    }
    @Test fun exactDistanceAgreesWithIndependentTwoEditEnumerationIncludingOverlaps() {
        val words = (0..4).flatMap { length ->
            (0 until Math.pow(3.0, length.toDouble()).toInt()).map { value ->
                var n = value; buildString { repeat(length) { append("abc"[n % 3]); n /= 3 } }
            }
        }
        for (a in words) {
            val one = edits(a); val two = one.flatMap(::edits).toSet()
            val distance = WordDistance(a, 2)
            val short = WordDistance(a, 1)
            for (b in words) {
                val expected = when (b) { a -> 0; in one -> 1; in two -> 2; else -> 3 }
                assertEquals("two-edit result for authored alphabet", expected, minOf(3, distance.to(b)))
                assertEquals("single-edit result for authored alphabet", minOf(2, expected), minOf(2, short.to(b)))
            }
        }
    }
    @Test fun nearestDistanceWinsOverFrequencyAndLongNonsenseDoesNotExpandMutations() {
        val lex = Lexicon(mapOf("waiting" to 100L, "writing" to 10000L, "aaabc" to 20L, "abcaa" to 30L))
        assertEquals(listOf("waiting"), lex.correct("waitting"))
        assertTrue(lex.correct("z".repeat(64)).isEmpty())
        assertEquals(2, WordDistance("ca", 2).to("abc"))
    }

    @Test fun symSpellOnLargeLexiconMatchesBruteForceWordDistanceOracle() {
        val counts = LinkedHashMap<String, Long>()
        // Real test targets covering 1-edit, 2-edit, swaps, overlaps, ties, case, and >24-char words
        val anchors = listOf(
            "ab" to 50L,
            "ba" to 40L,
            "a" to 30L,
            "waiting" to 500L,
            "writing" to 500L, // same frequency tie with "waiting" -> alphabetical "waiting" < "writing"
            "wonderful" to 300L,
            "alphabet" to 400L,
            "computer" to 250L,
            "keyboard" to 600L,
            "accessibility" to 350L,
            "synchronization" to 200L, // 15 chars (limit 1 boundary)
            "internationalism" to 180L, // 16 chars (SymSpell maxDel=2 boundary)
            "electroencephalogram" to 120L, // 20 chars
            "counterrevolutionaries" to 110L, // 22 chars
            "antidisestablishmentar" to 90L, // 22 chars
            "supercalifragilisticexpi" to 85L, // 24 chars (SYMSPELL_MAX_INDEX_LEN)
            "supercalifragilisticexpia" to 95L, // 25 chars (> SYMSPELL_MAX_INDEX_LEN)
            "supercalifragilisticexpial" to 75L, // 26 chars (> SYMSPELL_MAX_INDEX_LEN)
            "Paris" to 150L,
            "apple" to 210L,
            "apply" to 210L, // tie at same distance
            "ca" to 60L,
            "abc" to 70L,
            "abcdef" to 130L,
        )
        for ((w, f) in anchors) counts[w] = f
        // Pad lexicon past SYMSPELL_THRESHOLD (1_000) with >1_200 distinct deterministic words
        for (i in 0 until 1_250) {
            val a = ('a' + (i % 26))
            val b = ('a' + ((i / 26) % 26))
            val c = ('a' + ((i / 676) % 26))
            counts["zx$a$b$c${(i % 9) + 1}".replace(Regex("[0-9]"), ('k' + (i % 10)).toString())] = (10 + (i % 100)).toLong()
        }
        assertTrue("lexicon must exceed 1000-word SymSpell threshold", counts.size > 1_200)

        val lex = Lexicon(counts)
        val normalized = HashMap<String, Long>()
        val spellings = HashMap<String, String>()
        for ((w, n) in counts) {
            val k = w.lowercase()
            normalized[k] = (normalized[k] ?: 0L) + n
            spellings.putIfAbsent(k, w)
        }
        val byLength = normalized.keys.groupBy { it.length }

        fun bruteForceCorrect(word: String, max: Int): List<String> {
            val w = word.lowercase()
            if (w.length < 2 || w in normalized || lex.complete(w, 1).isNotEmpty()) return emptyList()
            val limit = if (w.length in 5..14) 2 else 1
            val dist = WordDistance(w, limit)
            var best = limit + 1
            val found = ArrayList<String>()
            for (len in maxOf(1, w.length - limit)..w.length + limit) {
                for (cand in byLength[len].orEmpty()) {
                    val d = dist.to(cand, minOf(limit, best))
                    if (d <= limit && d <= best) {
                        if (d < best) { found.clear(); best = d }
                        found += cand
                    }
                }
            }
            return found.sortedWith(compareByDescending<String> { normalized[it] }.thenBy { it })
                .take(max)
                .map { Lexicon.asTyped(word, spellings[it] ?: it) }
        }

        val queries = listOf(
            "ax",                                // 1-edit from 1-char "a" and 2-char "ab"
            "ba",                                // known -> empty
            "wiating",                           // 1 swap ("waiting")
            "waitting",                          // 1 insertion ("waiting")
            "waitign",                           // 2 edits / swap+edit ("waiting")
            "wriitng",                           // tie/swap ("writing")
            "wondreful",                         // swap ("wonderful")
            "wondrfl",                           // 2 deletions ("wonderful")
            "alhpabet",                          // swap ("alphabet")
            "alhpaebt",                          // 2 disjoint swaps ("alphabet")
            "kyeboard",                          // 1 swap ("keyboard")
            "keyboadr",                          // 1 swap at end ("keyboard")
            "keybaordx",                         // swap + insert = 2 edits ("keyboard")
            "accesibility",                      // 1 deletion ("accessibility")
            "acessibilty",                       // 2 deletions ("accessibility")
            "synchronizatoin",                   // 15 chars, limit 1 swap ("synchronization")
            "internatoinalism",                  // 16 chars, limit 1 swap ("internationalism")
            "supercalifragilisticexpx",          // 24 chars -> 1-sub to 24-char word
            "supercalifragilisticexpiq",         // 25 chars -> 1-del to 24-char & 1-sub to 25-char
            "supercalifragilisticexpiaq",        // 26 chars -> 1-del to 25-char & 1-sub to 26-char
            "supercalifragilisticexpialq",       // 27 chars -> 1-del to 26-char (>24 fallback)
            "Pris",                              // capitalized 1-del -> "Paris"
            "applx",                             // tie between "apple" (210) and "apply" (210)
            "bacdfe",                            // 2 swaps ("abcdef")
            "nonexistentxyzword",                // no match
        )

        for (q in queries) {
            for (max in listOf(1, 3)) {
                assertEquals("SymSpell must match brute-force oracle for '$q' (max=$max)", bruteForceCorrect(q, max), lex.correct(q, max))
            }
        }
        // Sanity check that key test cases actually produced non-empty expected corrections
        assertEquals(listOf("waiting"), lex.correct("waitign"))
        assertEquals(listOf("alphabet"), lex.correct("alhpaebt"))
        assertEquals(listOf("apple", "apply"), lex.correct("applx", max = 3))
        assertEquals(listOf("supercalifragilisticexpial"), lex.correct("supercalifragilisticexpialq"))
    }
}
