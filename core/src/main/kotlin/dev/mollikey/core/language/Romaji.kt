package dev.mollikey.core.language

/**
 * Deterministic Romaji → kana (LANG-003). Hiragana by default; katakana when [katakana] is set.
 * Candidates: hiragana, katakana and the raw romaji. There is no Kanji conversion.
 */
class RomajiInput(private val katakana: Boolean = false) : InputMethodEngine {
    private val kana = StringBuilder()
    private var pending = StringBuilder()
    private val raw = StringBuilder()

    override val composing get() = display(kana.toString()) + pending
    override val candidates: List<String>
        get() {
            if (kana.isEmpty() && pending.isEmpty()) return emptyList()
            val flushed = kana.toString() + flushPending(pending.toString())
            return listOf(flushed, Kana.toKatakana(flushed), raw.toString()).distinct()
        }

    private fun display(s: String) = if (katakana) Kana.toKatakana(s) else s

    override fun token(t: String): String {
        for (ch in t.lowercase()) {
            raw.append(ch)
            if (ch == '\'' && pending.toString() == "n") { kana.append('ん'); pending.clear(); continue }
            if (!ch.isLetter() && ch != '-') { flushAll(); kana.append(ch); continue }
            pending.append(ch)
            convert()
        }
        return ""
    }

    private fun convert() {
        while (pending.isNotEmpty()) {
            val p = pending.toString()
            // Doubled consonant → small tsu
            if (p.length >= 2 && p[0] == p[1] && p[0] in CONSONANTS && p[0] != 'n') {
                kana.append('っ'); pending.deleteCharAt(0); continue
            }
            // n before a non-vowel, non-y → ん ; "nn" → ん
            if (p.length >= 2 && p[0] == 'n') {
                if (p[1] == 'n') { kana.append('ん'); pending.delete(0, 2); continue }
                if (p[1] !in VOWELS && p[1] != 'y') { kana.append('ん'); pending.deleteCharAt(0); continue }
            }
            val exact = Kana.TABLE[p]
            val longer = Kana.PREFIXES.contains(p)
            if (exact != null && !longer) { kana.append(exact); pending.clear(); return }
            if (exact != null && longer) return // wait for more input (e.g. "n")
            if (longer) return
            // Not a prefix of any syllable: emit first char as-is and retry the rest.
            kana.append(p[0]); pending.deleteCharAt(0)
        }
    }

    private fun flushPending(p: String): String = when {
        p.isEmpty() -> ""
        p == "n" -> "ん"
        else -> Kana.TABLE[p] ?: p
    }

    private fun flushAll() { kana.append(flushPending(pending.toString())); pending.clear() }

    override fun backspace(): Boolean {
        if (pending.isNotEmpty()) { pending.deleteCharAt(pending.length - 1); raw.deleteCharAt(raw.length - 1); return true }
        if (kana.isEmpty()) return false
        // Remove one kana by shortening the raw input until it converts to fewer kana with nothing pending,
        // so the raw-romaji candidate always matches what is composed (e.g. "kashi" then backspace gives "ka").
        val target = kana.length
        var r = raw.toString()
        do { r = r.dropLast(1); rebuild(r) } while (r.isNotEmpty() && (kana.length >= target || pending.isNotEmpty()))
        return true
    }

    private fun rebuild(input: String) { reset(); token(input) }

    override fun select(index: Int): String {
        val c = candidates.getOrNull(index) ?: return ""
        reset(); return c
    }

    override fun confirmOnSeparator(separator: String, preferred: Int): String? =
        if (separator == " " && (kana.isNotEmpty() || pending.isNotEmpty())) finish() else null

    override fun finish(): String {
        flushAll()
        val out = display(kana.toString())
        reset(); return out
    }

    override fun checkpoint(): () -> Unit {
        val savedKana = kana.toString()
        val savedPending = pending.toString()
        val savedRaw = raw.toString()
        return {
            kana.replace(0, kana.length, savedKana)
            pending.replace(0, pending.length, savedPending)
            raw.replace(0, raw.length, savedRaw)
        }
    }

    override fun reset() { kana.clear(); pending.clear(); raw.clear() }

    companion object {
        private const val VOWELS = "aiueo"
        private const val CONSONANTS = "bcdfghjklmnpqrstvwxyz"
    }
}

object Kana {
    val TABLE: Map<String, String>
    val PREFIXES: Set<String>

    init {
        val t = HashMap<String, String>()
        val v = "aiueo"
        fun row(c: String, kana: String) { kana.forEachIndexed { i, k -> if (k != '・') t[c + v[i]] = k.toString() } }
        row("", "あいうえお"); row("k", "かきくけこ"); row("s", "さしすせそ"); row("t", "たちつてと")
        row("n", "なにぬねの"); row("h", "はひふへほ"); row("m", "まみむめも"); row("y", "や・ゆ・よ")
        row("r", "らりるれろ"); row("w", "わ・・・を"); row("g", "がぎぐげご"); row("z", "ざじずぜぞ")
        row("d", "だぢづでど"); row("b", "ばびぶべぼ"); row("p", "ぱぴぷぺぽ"); row("x", "ぁぃぅぇぉ"); row("l", "ぁぃぅぇぉ")
        t["shi"] = "し"; t["chi"] = "ち"; t["tsu"] = "つ"; t["fu"] = "ふ"; t["ji"] = "じ"; t["wo"] = "を"
        t["xtsu"] = "っ"; t["ltsu"] = "っ"; t["xya"] = "ゃ"; t["xyu"] = "ゅ"; t["xyo"] = "ょ"; t["-"] = "ー"
        t["nn"] = "ん"; t["n'"] = "ん"
        val small = mapOf('a' to "ゃ", 'u' to "ゅ", 'o' to "ょ")
        val yRows = mapOf("k" to "き", "g" to "ぎ", "n" to "に", "h" to "ひ", "b" to "び", "p" to "ぴ", "m" to "み", "r" to "り")
        for ((c, i) in yRows) for ((vv, s) in small) t["${c}y$vv"] = i + s
        for ((vv, s) in small) { t["sh$vv"] = "し$s"; t["ch$vv"] = "ち$s"; t["j$vv"] = "じ$s"; t["jy$vv"] = "じ$s"; t["sy$vv"] = "し$s"; t["ty$vv"] = "ち$s"; t["cy$vv"] = "ち$s" }
        t["she"] = "しぇ"; t["che"] = "ちぇ"; t["je"] = "じぇ"
        t["fa"] = "ふぁ"; t["fi"] = "ふぃ"; t["fe"] = "ふぇ"; t["fo"] = "ふぉ"
        t["ti"] = "ち"; t["tu"] = "つ"; t["si"] = "し"; t["hu"] = "ふ"; t["zi"] = "じ"; t["di"] = "ぢ"; t["du"] = "づ"
        TABLE = t
        PREFIXES = t.keys.flatMap { k -> (1 until k.length).map { k.substring(0, it) } }.toSet()
    }

    fun toKatakana(s: String) = buildString {
        for (ch in s) append(if (ch in 'ぁ'..'ゖ') ch + 0x60 else ch)
    }
}
