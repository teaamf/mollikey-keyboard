package dev.mollikey.core.language

import dev.mollikey.core.model.TextRule

/**
 * D53: an input method made of data. A language's rules say "typing [TextRule.from] writes [TextRule.to]"; this one
 * engine runs any set of them, so a new script (an invented one included) needs rules, not code.
 *
 * Matching is longest-first and waits while the typed letters could still become a longer rule ("s" waits, because
 * "sh" exists). The typed letters are kept and the text is rebuilt from them, so backspace undoes one typed letter
 * whatever it had turned into. Candidates: the converted text, then the letters as typed.
 */
class RuleInput(rules: List<TextRule>) : InputMethodEngine {
    private val table: Map<String, String> = rules.filter { it.from.isNotEmpty() }.associate { it.from to it.to }
    private val prefixes: Set<String> = table.keys.flatMap { k -> (1 until k.length).map { k.substring(0, it) } }.toSet()
    private val longest = table.keys.maxOfOrNull { it.length } ?: 0
    private val typed = StringBuilder()

    override val composing: String get() = convert(typed.toString(), final = false)
    override val candidates: List<String>
        get() = if (typed.isEmpty()) emptyList() else listOf(convert(typed.toString(), final = true), typed.toString()).distinct()

    override fun token(t: String): String { typed.append(t); return "" }

    override fun backspace(): Boolean {
        if (typed.isEmpty()) return false
        typed.setLength(typed.length - Character.charCount(typed.codePointBefore(typed.length)))
        return true
    }

    override fun select(index: Int): String { val c = candidates.getOrNull(index) ?: return ""; typed.clear(); return c }

    override fun confirmOnSeparator(separator: String, preferred: Int): String? = null

    override fun finish(): String { val out = convert(typed.toString(), final = true); typed.clear(); return out }

    override fun checkpoint(): () -> Unit {
        val savedInput = typed.toString()
        return { typed.replace(0, typed.length, savedInput) }
    }

    override fun reset() { typed.clear() }

    /** [final]: the typing is over, so letters still waiting for a longer rule are converted as they stand. */
    fun convert(input: String, final: Boolean): String {
        val out = StringBuilder()
        var i = 0
        while (i < input.length) {
            val rest = input.length - i
            // While more typing could still make a longer rule, show the waiting letters as typed.
            if (!final && rest < longest && input.substring(i) in prefixes) { out.append(input, i, input.length); break }
            var matched = false
            for (n in minOf(longest, rest) downTo 1) {
                val to = table[input.substring(i, i + n)] ?: continue
                out.append(to); i += n; matched = true; break
            }
            if (!matched) { val n = Character.charCount(input.codePointAt(i)); out.append(input, i, i + n); i += n }
        }
        return out.toString()
    }

    companion object {
        /**
         * Rules written one per line as "from = to" (the editor's text form). Blank lines and lines starting with
         * "#" are ignored; "=" inside [TextRule.to] is kept. Returns the rules and the 1-based numbers of lines
         * that could not be read.
         */
        fun parse(text: String): Pair<List<TextRule>, List<Int>> {
            val rules = mutableListOf<TextRule>(); val bad = mutableListOf<Int>()
            text.lines().forEachIndexed { n, raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                val at = line.indexOf('=')
                val from = if (at > 0) line.substring(0, at).trim() else ""
                if (from.isEmpty()) bad += n + 1 else rules += TextRule(from, line.substring(at + 1).trim())
            }
            return rules to bad
        }

        fun format(rules: List<TextRule>): String = rules.joinToString("\n") { "${it.from} = ${it.to}" }
    }
}
