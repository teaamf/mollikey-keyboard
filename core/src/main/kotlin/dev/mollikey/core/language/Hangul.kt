package dev.mollikey.core.language

/**
 * Korean 2-set (dubeolsik) composition (LANG-003). Tokens are compatibility jamo (ㄱ..ㅣ).
 * The current syllable is rebuilt from its jamo inputs, so backspace removes exactly the last jamo typed.
 */
class HangulInput : InputMethodEngine {
    private var inputs = mutableListOf<Char>()
    private var syllable = Syllable()

    override val composing get() = syllable.render()
    override val candidates = emptyList<String>()

    override fun token(t: String): String {
        val out = StringBuilder()
        for (ch in t) {
            if (!Jamo.isJamo(ch)) { out.append(finish()); out.append(ch); continue }
            val (next, committed) = syllable.add(ch)
            if (committed != null) {
                out.append(committed)
                // The new syllable was started by (part of) this input; rebuild its input history.
                inputs = next.inputs.toMutableList()
            } else inputs.add(ch)
            syllable = next
        }
        return out.toString()
    }

    override fun backspace(): Boolean {
        if (inputs.isEmpty()) return false
        inputs.removeAt(inputs.size - 1)
        var s = Syllable()
        for (c in inputs) s = s.add(c).first
        syllable = s
        return true
    }

    override fun select(index: Int) = ""
    override fun confirmOnSeparator(separator: String, preferred: Int): String? = null
    override fun finish(): String { val out = syllable.render(); reset(); return out }

    override fun checkpoint(): () -> Unit {
        val savedInput = inputs.toMutableList()
        val savedSyllable = syllable
        return {
            inputs = savedInput
            syllable = savedSyllable
        }
    }

    override fun reset() { inputs.clear(); syllable = Syllable() }

    /** l/v/t are jamo characters (null = empty). [inputs] records the jamo that built this syllable. */
    data class Syllable(val l: Char? = null, val v: Char? = null, val t: Char? = null, val inputs: List<Char> = emptyList()) {
        fun render(): String = when {
            l != null && v != null -> Jamo.compose(l, v, t).toString()
            l != null -> l.toString()
            v != null -> v.toString()
            else -> ""
        }

        /** Returns the new syllable and any syllable text committed by this input. */
        fun add(c: Char): Pair<Syllable, String?> {
            val ni = inputs + c
            if (Jamo.isConsonant(c)) {
                return when {
                    l == null && v == null -> Syllable(l = c, inputs = listOf(c)) to null
                    v == null -> Syllable(l = c, inputs = listOf(c)) to render()
                    l == null -> Syllable(l = c, inputs = listOf(c)) to render()
                    t == null && Jamo.canBeFinal(c) -> copy(t = c, inputs = ni) to null
                    t != null && Jamo.combineFinal(t, c) != null -> copy(t = Jamo.combineFinal(t, c), inputs = ni) to null
                    else -> Syllable(l = c, inputs = listOf(c)) to render()
                }
            }
            // vowel
            return when {
                l == null && v == null -> Syllable(v = c, inputs = listOf(c)) to null
                l != null && v == null -> copy(v = c, inputs = ni) to null
                t == null && v != null && Jamo.combineVowel(v, c) != null -> copy(v = Jamo.combineVowel(v, c), inputs = ni) to null
                t == null -> Syllable(v = c, inputs = listOf(c)) to render()
                else -> {
                    // Final consonant moves to the next syllable (split compound finals).
                    val split = Jamo.splitFinal(t)
                    val keep = split?.first
                    val move = split?.second ?: t
                    Syllable(l = move, v = c, inputs = listOf(move, c)) to Syllable(l, v, keep).render()
                }
            }
        }
    }
}

object Jamo {
    private const val CHO = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
    private const val JUNG = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ"
    private const val JONG = " ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ"
    private val VOWEL_PAIRS = mapOf("ㅗㅏ" to 'ㅘ', "ㅗㅐ" to 'ㅙ', "ㅗㅣ" to 'ㅚ', "ㅜㅓ" to 'ㅝ', "ㅜㅔ" to 'ㅞ', "ㅜㅣ" to 'ㅟ', "ㅡㅣ" to 'ㅢ')
    private val FINAL_PAIRS = mapOf("ㄱㅅ" to 'ㄳ', "ㄴㅈ" to 'ㄵ', "ㄴㅎ" to 'ㄶ', "ㄹㄱ" to 'ㄺ', "ㄹㅁ" to 'ㄻ', "ㄹㅂ" to 'ㄼ',
        "ㄹㅅ" to 'ㄽ', "ㄹㅌ" to 'ㄾ', "ㄹㅍ" to 'ㄿ', "ㄹㅎ" to 'ㅀ', "ㅂㅅ" to 'ㅄ')
    private val FINAL_SPLIT = FINAL_PAIRS.entries.associate { (k, v) -> v to (k[0] to k[1]) }

    fun isConsonant(c: Char) = c in CHO || c in JONG.substring(1)
    fun isVowel(c: Char) = c in JUNG
    fun isJamo(c: Char) = isConsonant(c) || isVowel(c)
    fun canBeFinal(c: Char) = JONG.indexOf(c) > 0
    fun combineVowel(a: Char, b: Char) = VOWEL_PAIRS["$a$b"]
    fun combineFinal(a: Char, b: Char) = FINAL_PAIRS["$a$b"]
    fun splitFinal(c: Char) = FINAL_SPLIT[c]

    fun compose(l: Char, v: Char, t: Char?): Char {
        val li = CHO.indexOf(l); val vi = JUNG.indexOf(v); val ti = if (t == null) 0 else JONG.indexOf(t)
        require(li >= 0 && vi >= 0 && ti >= 0) { "Not composable: $l $v $t" }
        return (0xAC00 + (li * 21 + vi) * 28 + ti).toChar()
    }
}
