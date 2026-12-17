package dev.mollikey.core.language

/**
 * Toneless Pinyin with candidates (LANG-003). Limited by its lexicon; the seed lexicon is a starter set,
 * not a complete dictionary (D17). Selecting a candidate commits it and keeps unconsumed syllables composing.
 */
class PinyinInput(private val lexiconNow: () -> PinyinLexicon) : InputMethodEngine {
    /** A fixed lexicon (tests); the keyboard passes [PinyinLexicon.current], so a dictionary that loads later is used at once. */
    constructor(lexicon: PinyinLexicon) : this({ lexicon })

    private val buffer = StringBuilder()
    private var cached: List<Candidate> = emptyList()

    data class Candidate(val text: String, val consumed: Int)

    override val composing get() = buffer.toString()
    override val candidates get() = cached.map { it.text }

    override fun token(t: String): String {
        for (ch in t.lowercase()) {
            if (ch in 'a'..'z' || (ch == '\'' && buffer.isNotEmpty())) buffer.append(ch)
            else { val out = finish(); return out + ch }
        }
        refresh(); return ""
    }

    override fun backspace(): Boolean {
        if (buffer.isEmpty()) return false
        buffer.deleteCharAt(buffer.length - 1); refresh(); return true
    }

    override fun select(index: Int): String {
        val c = cached.getOrNull(index) ?: return ""
        buffer.delete(0, c.consumed)
        while (buffer.startsWith("'")) buffer.deleteCharAt(0)
        refresh(); return c.text
    }

    /** Space confirms the highlighted (by default the first) candidate, as Chinese keyboards commonly do; the space itself is not typed. */
    override fun confirmOnSeparator(separator: String, preferred: Int): String? {
        if (separator != " " || buffer.isEmpty()) return null
        val sb = StringBuilder()
        // Confirm candidates until the buffer is consumed (or only unconvertible text remains).
        var index = if (preferred in cached.indices) preferred else 0
        while (buffer.isNotEmpty()) {
            val chosen = cached.getOrNull(index) ?: break
            sb.append(select(index))
            if (chosen.consumed == 0) break
            index = 0
        }
        if (buffer.isNotEmpty()) sb.append(finish())
        return sb.toString()
    }

    override fun finish(): String { val out = buffer.toString().replace("'", ""); reset(); return out }

    override fun checkpoint(): () -> Unit {
        val savedInput = buffer.toString()
        val savedCandidates = cached
        return {
            buffer.replace(0, buffer.length, savedInput)
            cached = savedCandidates
        }
    }

    override fun reset() { buffer.clear(); cached = emptyList() }

    private fun refresh() {
        val key = buffer.toString()
        if (key.isEmpty()) { cached = emptyList(); return }
        val out = LinkedHashMap<String, Candidate>()
        val lexicon = lexiconNow()
        val plain = key.replace("'", "")
        // 1. Whole-buffer matches, then the longest matching prefixes (so "nihaoma" offers 你好 then 你).
        for (len in plain.length downTo 1) {
            val prefix = plain.substring(0, len)
            val consumed = consumedLength(key, len)
            lexicon.exact(prefix).forEach { out.putIfAbsent(it, Candidate(it, consumed)) }
            if (out.size >= MAX) break
        }
        // 2. Completions for an unfinished syllable ("zh" → 这, 中 …), whole buffer consumed.
        if (out.size < MAX) lexicon.completions(plain).forEach { if (out.size < MAX) out.putIfAbsent(it, Candidate(it, key.length)) }
        // 3. The raw letters, so input is never lost.
        out.putIfAbsent(plain, Candidate(plain, key.length))
        cached = out.values.take(MAX)
    }

    /** Buffer length (including apostrophes) that covers [letters] letters. */
    private fun consumedLength(key: String, letters: Int): Int {
        var n = 0; var i = 0
        while (i < key.length && n < letters) { if (key[i] != '\'') n++; i++ }
        return i
    }

    companion object { const val MAX = 30 }
}

/**
 * Toneless pinyin keys ("nihao", ü as "v") to words, most used first. The seed is a small starter set (D17); a pack can
 * bring a full dictionary (D60), merged with it ([plus]) and installed for the keyboard to use ([installed]).
 */
class PinyinLexicon(entries: List<Triple<String, String, Int>>) {
    /** For each key, its words with their weight, heaviest first. */
    private val byKey: Map<String, List<Pair<String, Int>>> = entries.groupBy { it.first }.mapValues { (_, v) ->
        v.groupBy { it.second }.map { (w, e) -> w to e.maxOf { it.third } }.sortedByDescending { it.second }
    }
    private val sortedKeys: Array<String> = byKey.keys.sorted().toTypedArray()

    fun exact(key: String): List<String> = byKey[key].orEmpty().map { it.first }

    /**
     * Words whose key continues [prefix] by at most one more syllable ("zh" → 这, 中 …; "zho" → 中, 种 …), shorter keys
     * first, then most used. Found by binary search in the sorted keys, so a full dictionary stays fast per keystroke.
     */
    fun completions(prefix: String): List<String> {
        if (prefix.isEmpty()) return emptyList()
        var i = sortedKeys.binarySearch(prefix).let { if (it < 0) -it - 1 else it }
        val found = ArrayList<Triple<Int, Int, String>>()
        while (i < sortedKeys.size && sortedKeys[i].startsWith(prefix)) {
            val k = sortedKeys[i++]
            if (k == prefix || k.length > prefix.length + MAX_SYLLABLE) continue
            byKey.getValue(k).forEach { (w, weight) -> found += Triple(k.length, -weight, w) }
        }
        return found.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }.distinct()
    }

    /** This lexicon with [other]'s entries; a word under the same key keeps the higher weight. */
    fun plus(other: PinyinLexicon): PinyinLexicon = PinyinLexicon(entries() + other.entries())

    private fun entries(): List<Triple<String, String, Int>> = byKey.flatMap { (k, ws) -> ws.map { (w, n) -> Triple(k, w, n) } }

    val size get() = byKey.values.sumOf { it.size }

    companion object {
        /** The longest pinyin syllable ("zhuang"): how far a completion may run past what was typed. */
        private const val MAX_SYLLABLE = 6

        fun parse(text: String) = PinyinLexicon(text.lineSequence()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .mapNotNull { line -> line.split('\t').takeIf { it.size >= 3 }?.let { Triple(it[0].trim(), it[1].trim(), it[2].trim().toIntOrNull() ?: 0) } }
            .filter { it.first.isNotEmpty() && it.second.isNotEmpty() && it.first.all { c -> c in 'a'..'z' } }
            .toList())

        val seed: PinyinLexicon by lazy {
            val text = PinyinLexicon::class.java.getResourceAsStream("/dev/mollikey/core/language/pinyin_seed.tsv")
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            parse(text)
        }

        /**
         * D60: the seed together with installed packs' dictionaries, set by the platform once it has read them (in the
         * background: a full dictionary takes a moment to load). Until then, and without any, the seed is used.
         */
        @Volatile var installed: PinyinLexicon? = null

        fun current(): PinyinLexicon = installed ?: seed
    }
}
