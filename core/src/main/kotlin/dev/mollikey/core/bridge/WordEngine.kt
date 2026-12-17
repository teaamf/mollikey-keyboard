package dev.mollikey.core.bridge

/**
 * D49, D55: MolliKey's own word engine. Everything happens on the phone, inside MolliKey. Its words come from lists:
 * the person's own words and phrases, word lists from packs, and, only if the person turns it on, the words they type.
 *
 * - Completion: words starting with what is typed, most frequent first, keeping the typed letters' case.
 * - Correction: for a word it doesn't know, the most frequent known word one (or, for longer words, two) typing
 *   mistakes away: a letter missing, extra, wrong, or two letters swapped ("waitting" → "waiting").
 * - Next word: words that followed the previous word, most frequent first.
 */
class Lexicon(counts: Map<String, Long>, pairs: Map<String, Map<String, Long>> = emptyMap()) {
    /** Lower-cased word → how often; each word's usual spelling (case) is kept separately. */
    private val freq = HashMap<String, Long>()
    private val spelling = HashMap<String, String>()
    private val next = HashMap<String, Map<String, Long>>()
    private val sorted: Array<String>
    private val byLength: Map<Int, List<String>>
    private val symSpell: Map<String, IntArray>? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (freq.size <= SYMSPELL_THRESHOLD) return@lazy null
        val buckets = HashMap<String, MutableList<Int>>(freq.size * 4)
        fun addDelete(key: String, idx: Int) {
            val list = buckets.getOrPut(key) { ArrayList(2) }
            if (list.isEmpty() || list[list.size - 1] != idx) list.add(idx)
        }
        for (idx in sorted.indices) {
            val word = sorted[idx]
            if (word.length > SYMSPELL_MAX_INDEX_LEN) continue
            addDelete(word, idx)
            val maxDel = if (word.length <= 16) 2 else 1
            if (word.length >= 2) {
                for (i in word.indices) {
                    val d1 = word.removeRange(i, i + 1)
                    addDelete(d1, idx)
                    if (maxDel == 2 && d1.length >= 1) {
                        for (j in i until d1.length) {
                            addDelete(d1.removeRange(j, j + 1), idx)
                        }
                    }
                }
            }
        }
        HashMap<String, IntArray>(buckets.size).apply {
            for ((k, list) in buckets) put(k, list.toIntArray())
        }
    }

    init {
        // Each word once, whatever its case; the spelling seen most often is how it is written ("Paris", "I").
        val spellings = HashMap<String, HashMap<String, Long>>()
        for ((w, n) in counts) {
            val word = w.trim(); if (word.isEmpty() || n <= 0) continue
            val k = word.lowercase()
            freq.merge(k, n, Long::plus)
            spellings.getOrPut(k) { HashMap() }.merge(word, n, Long::plus)
        }
        for ((k, m) in spellings) spelling[k] = m.entries.maxWith(compareBy<Map.Entry<String, Long>> { it.value }.thenBy { if (it.key == k) 1 else 0 }).key
        for ((a, m) in pairs) next[a.lowercase()] = m.mapKeys { it.key.lowercase() }
        sorted = freq.keys.toTypedArray().also { it.sort() }
        byLength = sorted.groupBy { it.length }
    }

    val size get() = freq.size
    fun knows(word: String) = word.lowercase() in freq
    fun count(word: String) = freq[word.lowercase()] ?: 0L

    /** Words starting with [prefix] (longer than it), most frequent first. */
    fun complete(prefix: String, max: Int): List<String> {
        val p = prefix.lowercase(); if (p.isEmpty()) return emptyList()
        var lo = 0; var hi = sorted.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (sorted[mid] < p) lo = mid + 1 else hi = mid }
        val found = ArrayList<String>()
        var i = lo
        while (i < sorted.size && sorted[i].startsWith(p)) {
            if (Thread.currentThread().isInterrupted) return emptyList()
            if (sorted[i].length > p.length) found += sorted[i]; i++
        }
        return found.sortedByDescending { freq[it] }.take(max).map { asTyped(prefix, spelling[it] ?: it) }
    }

    /** The most likely intended word for [word] when it isn't known; null when it is known or nothing is close. */
    fun correct(word: String, max: Int = 1): List<String> {
        val w = word.lowercase()
        // Known, or still being typed into a known word ("wa" → "wait"): completions, not corrections.
        if (w.length < 2 || w in freq || complete(w, 1).isNotEmpty()) return emptyList()
        val limit = if (w.length in 5..14) 2 else 1
        val distance = WordDistance(w, limit)
        var best = limit + 1
        val found = ArrayList<String>()
        val index = symSpell
        if (index != null && w.length <= SYMSPELL_MAX_INDEX_LEN + limit) {
            val queryDeletes = HashSet<String>()
            queryDeletes.add(w)
            for (i in w.indices) {
                val d1 = w.removeRange(i, i + 1)
                queryDeletes.add(d1)
                if (limit == 2 && d1.length >= 1) {
                    for (j in i until d1.length) {
                        queryDeletes.add(d1.removeRange(j, j + 1))
                    }
                }
            }
            val seen = HashSet<Int>()
            for (del in queryDeletes) {
                val bucket = index[del] ?: continue
                for (idx in bucket) {
                    if (!seen.add(idx)) continue
                    if (Thread.currentThread().isInterrupted) return emptyList()
                    val candidate = sorted[idx]
                    val d = distance.to(candidate, minOf(limit, best))
                    if (d <= limit && d <= best) {
                        if (d < best) { found.clear(); best = d }
                        found += candidate
                    }
                }
            }
            if (w.length + limit > SYMSPELL_MAX_INDEX_LEN) {
                for (length in (SYMSPELL_MAX_INDEX_LEN + 1)..(w.length + limit)) {
                    for (candidate in byLength[length].orEmpty()) {
                        if (Thread.currentThread().isInterrupted) return emptyList()
                        val d = distance.to(candidate, minOf(limit, best))
                        if (d <= limit && d <= best) {
                            if (d < best) { found.clear(); best = d }
                            found += candidate
                        }
                    }
                }
            }
        } else {
            for (length in maxOf(1, w.length - limit)..w.length + limit) {
                for (candidate in byLength[length].orEmpty()) {
                    if (Thread.currentThread().isInterrupted) return emptyList()
                    val d = distance.to(candidate, minOf(limit, best))
                    if (d <= limit && d <= best) {
                        if (d < best) { found.clear(); best = d }
                        found += candidate
                    }
                }
            }
        }
        return found.sortedWith(compareByDescending<String> { freq[it] }.thenBy { it }).take(max).map { asTyped(word, spelling[it] ?: it) }
    }

    /** Words that followed [previous], most frequent first. */
    fun following(previous: String, max: Int): List<String> =
        next[previous.lowercase()].orEmpty().entries.sortedByDescending { it.value }.take(max).map { spelling[it.key] ?: it.key }

    companion object {
        private const val SYMSPELL_THRESHOLD = 1_000
        private const val SYMSPELL_MAX_INDEX_LEN = 24

        /** "Hel" + "hello" → "Hello"; "HEL" → "HELLO"; otherwise the word's usual spelling. */
        fun asTyped(typed: String, word: String): String = when {
            typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } -> word.uppercase()
            typed.firstOrNull()?.isUpperCase() == true -> word.replaceFirstChar { it.uppercaseChar() }
            else -> word
        }

        /**
         * A word list as text: one word per line, optionally followed by a tab (or spaces) and how often it is used.
         * Without counts, earlier lines count as more frequent. Lines with two words and a count are word pairs
         * (for next-word suggestions). "#" starts a comment line.
         */
        fun parse(text: String): Lexicon {
            val counts = LinkedHashMap<String, Long>(); val pairs = HashMap<String, HashMap<String, Long>>()
            val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
            lines.forEachIndexed { i, line ->
                val parts = line.split('\t', ' ').filter { it.isNotEmpty() }
                val n = parts.last().toLongOrNull()
                val words = if (n != null && parts.size > 1) parts.dropLast(1) else parts
                val count = n ?: (lines.size - i).toLong()
                when (words.size) {
                    1 -> counts[words[0]] = (counts[words[0]] ?: 0) + count
                    2 -> pairs.getOrPut(words[0]) { HashMap() }.merge(words[1], count, Long::plus)
                    else -> {}
                }
            }
            return Lexicon(counts, pairs)
        }

        /** Several lists as one; [weights] multiply each list's counts (your own words count more than a pack's). */
        fun merge(lists: List<Pair<Lexicon, Long>>): Lexicon {
            val counts = HashMap<String, Long>(); val pairs = HashMap<String, HashMap<String, Long>>()
            for ((l, weight) in lists) {
                // Each list on one scale (its most used word = 1,000,000), so a pack's raw counts can't drown a short list of your own.
                val top = (l.freq.values.maxOrNull() ?: 1L).toDouble()
                fun scaled(n: Long) = maxOf(1L, (n / top * 1_000_000).toLong()) * weight
                for ((k, n) in l.freq) counts.merge(l.spelling[k] ?: k, scaled(n), Long::plus)
                val topPair = (l.next.values.flatMap { it.values }.maxOrNull() ?: 1L).toDouble()
                for ((a, m) in l.next) for ((b, n) in m) pairs.getOrPut(a) { HashMap() }.merge(b, maxOf(1L, (n / topPair * 1_000_000).toLong()) * weight, Long::plus)
            }
            return Lexicon(counts, pairs)
        }
    }
}

/**
 * The word engine as a Bridges provider (D49): completion, corrections and next words, from [lexiconFor] (the
 * person's words, packs and, if turned on, what was learned) and their phrases. Keeps nothing itself.
 */
class WordEngine(private val lexiconFor: (String?) -> Lexicon?, phrases: Collection<String> = emptyList()) : SuggestionProvider {
    override val info = ProviderInfo(ID, "MolliKey: words", setOf(Capability.COMPLETION, Capability.SPELLING, Capability.NEXT_WORD),
        ImplementationKind.MOLLIKEY,
        DataUse("MolliKey on this phone", setOf(ContextNeed.CURRENT_WORD, ContextNeed.PREVIOUS_WORD), leavesMolliKey = false, network = Disclosure.NO, keeps = Disclosure.NO))

    private val phrases = WordListSuggestions(phrases)

    override fun availability(): Availability = Availability.Available

    override fun suggest(request: SuggestionRequest, reply: (List<Suggestion>) -> Unit) {
        val lex = lexiconFor(request.languageTag)
        val typed = request.currentWord
        val out = ArrayList<Suggestion>()
        if (Capability.SPELLING in request.wanted && lex != null && typed.isNotEmpty())
            lex.correct(typed).forEach { out += Suggestion.correction(request, it) }
        if (Capability.COMPLETION in request.wanted && typed.isNotEmpty()) {
            phrases.suggest(request) { out += it }
            lex?.complete(typed, request.maxResults)?.forEach { out += Suggestion.completion(request, it) }
        }
        if (Capability.NEXT_WORD in request.wanted && typed.isEmpty() && lex != null)
            request.previousWord?.let { p -> lex.following(p, request.maxResults).forEach { out += Suggestion.nextWord(it) } }
        reply(out.distinctBy { it.text })
    }

    companion object { const val ID = WordListSuggestions.ID }
}
