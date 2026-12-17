package dev.mollikey.core.bridge

/** Exact Damerau distance, including overlapping swaps; reuse a small matrix across vocabulary candidates. */
internal class WordDistance(private val word: String, private val limit: Int) {
    private val width = word.length + limit + 2
    private val matrix = IntArray((word.length + 2) * width)
    private val letters = word.toSet().withIndex().associate { it.value to it.index }
    private val last = IntArray(letters.size)
    private val counts = IntArray(letters.size).also { a -> word.forEach { a[letters.getValue(it)]++ } }
    fun to(other: String, cutoff: Int = limit): Int {
        val n = word.length; val m = other.length
        if (cutoff == 0) return if (word == other) 0 else 1
        if (kotlin.math.abs(n - m) > cutoff) return cutoff + 1
        if (cutoff == 1) {
            var i = 0
            while (i < minOf(n, m) && word[i] == other[i]) i++
            if (i == minOf(n, m)) return kotlin.math.abs(n - m)
            fun suffix(a: Int, b: Int) = word.regionMatches(a, other, b, n - a)
            val close = when {
                n == m -> suffix(i + 1, i + 1) || (i + 1 < n && word[i] == other[i + 1] && word[i + 1] == other[i] && suffix(i + 2, i + 2))
                n > m -> suffix(i + 1, i)
                else -> suffix(i, i + 1)
            }
            return if (close) 1 else 2
        }
        // A swap changes no counts; each insertion/deletion/substitution can repair at most one unmatched letter.
        last.fill(0)
        var common = 0
        for (c in other) letters[c]?.let { if (last[it] < counts[it]) { last[it]++; common++ } }
        if (maxOf(n - common, m - common) > cutoff) return cutoff + 1
        last.fill(0)
        val infinity = n + m
        fun at(i: Int, j: Int) = matrix[i * width + j]
        fun put(i: Int, j: Int, value: Int) { matrix[i * width + j] = value }
        put(0, 0, infinity)
        for (i in 0..n) { put(i + 1, 0, infinity); put(i + 1, 1, i) }
        for (j in 0..m) { put(0, j + 1, infinity); put(1, j + 1, j) }
        for (i in 1..n) {
            var matched = 0
            for (j in 1..m) {
                val previous = letters[other[j - 1]]?.let { last[it] } ?: 0
                val column = matched
                val cost = if (word[i - 1] == other[j - 1]) { matched = j; 0 } else 1
                put(i + 1, j + 1, minOf(at(i, j) + cost, at(i + 1, j) + 1, at(i, j + 1) + 1,
                    at(previous, column) + (i - previous - 1) + 1 + (j - column - 1)))
            }
            last[letters.getValue(word[i - 1])] = i
        }
        return at(n + 1, m + 1)
    }
}
