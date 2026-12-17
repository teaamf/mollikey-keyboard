package dev.mollikey.core.language

import dev.mollikey.core.model.InputMethodKind

/**
 * LANG-003: a pure state machine. The runtime and renderer know nothing language-specific;
 * they only show [composing] and [candidates] and forward tokens, backspace and selections.
 */
interface InputMethodEngine {
    val composing: String
    val candidates: List<String>

    /** Feed one token; returns text to commit now (possibly empty). */
    fun token(t: String): String

    /** Returns true if the backspace was consumed by the composition. */
    fun backspace(): Boolean

    /** Commit candidate [index]; returns the committed text. Remaining input keeps composing. */
    fun select(index: Int): String

    /**
     * Called before a direct CommitText while composing. Returning non-null means the method consumed the
     * separator (e.g. space confirms a candidate) and the caller commits the returned text instead.
     * [preferred] is the highlighted candidate; methods with candidates confirm it first.
     */
    fun confirmOnSeparator(separator: String, preferred: Int): String?

    /** Finish the composition as-is; returns text to commit. */
    fun finish(): String

    /** Capture transient input and return a function that restores it once if the editor refuses the commit. */
    fun checkpoint(): () -> Unit

    fun reset()

    companion object {
        /**
         * Whether [kind]'s engine interprets [token] (D39). Anything else is passed through and typed as-is: harmless
         * for a digit, but a keyboard whose tokens a composing engine understands *none* of can't compose (VAL-027).
         */
        fun understands(kind: InputMethodKind, token: String): Boolean = token.isNotEmpty() && when (kind) {
            InputMethodKind.DIRECT -> true
            InputMethodKind.PINYIN -> token.lowercase().all { it in 'a'..'z' || it == '\'' }
            InputMethodKind.ROMAJI_KANA -> token.lowercase().all { it in 'a'..'z' || it == '-' || it == '\'' }
            InputMethodKind.HANGUL_2SET -> token.all { Jamo.isJamo(it) }
            // The rules decide; a letter no rule mentions is typed as it is, which is never a dead end.
            InputMethodKind.RULES -> true
        }

        /** The engine's name for people (editor and validation messages). */
        fun displayName(kind: InputMethodKind): String = when (kind) {
            InputMethodKind.DIRECT -> "Direct"
            InputMethodKind.PINYIN -> "Pinyin"
            InputMethodKind.ROMAJI_KANA -> "Romaji → kana"
            InputMethodKind.HANGUL_2SET -> "Hangul 2-set"
            InputMethodKind.RULES -> "Your rules"
        }

        /** What the engine does, for the editor. None of the engines has settings of its own. */
        fun describe(kind: InputMethodKind): String = when (kind) {
            InputMethodKind.DIRECT -> "Types each token as it is."
            InputMethodKind.PINYIN -> "Latin letters compose Pinyin and offer Chinese candidates (a starter set; a dictionary pack adds many more)."
            InputMethodKind.ROMAJI_KANA -> "Latin letters compose Romaji and convert to kana; no Kanji conversion."
            InputMethodKind.HANGUL_2SET -> "Hangul jamo compose syllables (2-set)."
            InputMethodKind.RULES -> "Each rule says what typing some letters writes, for example \"sh = ʃ\". Works for any script, an invented one too."
        }

        fun create(kind: InputMethodKind, katakana: Boolean = false, rules: List<dev.mollikey.core.model.TextRule> = emptyList()): InputMethodEngine = when (kind) {
            InputMethodKind.DIRECT -> DirectInput()
            InputMethodKind.PINYIN -> PinyinInput { PinyinLexicon.current() }
            InputMethodKind.ROMAJI_KANA -> RomajiInput(katakana)
            InputMethodKind.HANGUL_2SET -> HangulInput()
            InputMethodKind.RULES -> RuleInput(rules)
        }
    }
}

class DirectInput : InputMethodEngine {
    override val composing = ""
    override val candidates = emptyList<String>()
    override fun token(t: String) = t
    override fun backspace() = false
    override fun select(index: Int) = ""
    override fun confirmOnSeparator(separator: String, preferred: Int): String? = null
    override fun finish() = ""
    override fun checkpoint(): () -> Unit = {}
    override fun reset() {}
}
