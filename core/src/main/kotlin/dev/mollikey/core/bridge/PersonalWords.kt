package dev.mollikey.core.bridge

import java.util.Locale

/** Shared vocabulary, not a shared prediction model. Never interpret a shortcut as an automatic replacement. */
object PersonalWords {
    const val MAX_ROWS = 50_000
    data class Row(val word: String, val frequency: Int, val locale: String?)
    private fun locale(value: String): Locale = try {
        val base = value.substringBefore("_#")
        val parsed = Locale.forLanguageTag(base.replace('_', '-'))
        val script = value.substringAfter("_#", "").substringBefore('_').substringBefore('-')
        if (script.length == 4 && script.all { it.isLetter() }) Locale.Builder().setLocale(parsed).setScript(script).build() else parsed
    } catch (_: java.util.IllformedLocaleException) { Locale.ROOT }

    /** The SQL lookup must include every supported parent form that [localeMatches] can accept. */
    fun queryLocales(requested: String?): List<String> {
        if (requested.isNullOrBlank()) return emptyList()
        val want = locale(requested)
        val values = linkedSetOf<String>()
        fun add(value: Locale) {
            value.toLanguageTag().takeIf { it != "und" }?.let { values += it; values += it.replace('-', '_') }
            value.toString().takeIf { it.isNotEmpty() }?.let { values += it }
        }
        add(want)
        if (want.language.isNotEmpty()) for (country in setOf("", want.country)) for (script in setOf("", want.script))
            add(Locale.Builder().setLanguage(want.language).setRegion(country).setScript(script).build())
        return values.toList()
    }
    fun localeMatches(stored: String?, requested: String?): Boolean {
        if (stored == null) return true
        if (requested.isNullOrBlank()) return false
        val have = locale(stored); val want = locale(requested)
        if (have.language.isEmpty()) return have.toLanguageTag() != "und" && have == want
        return have.language.isNotEmpty() && have.language == want.language &&
            (have.country.isEmpty() || have.country == want.country) && (have.script.isEmpty() || have.script == want.script)
    }
    fun lexicon(rows: Sequence<Row>, languageTag: String?): Lexicon {
        val words = LinkedHashMap<String, Long>()
        rows.take(MAX_ROWS).filter { localeMatches(it.locale, languageTag) }.forEach { r ->
            val w = r.word.trim()
            if (w.isNotEmpty() && w.length <= 64 && w.none { it.isWhitespace() || it.isISOControl() })
                words[w] = maxOf(words[w] ?: 0L, r.frequency.coerceIn(1, 255).toLong())
        }
        return Lexicon(words)
    }
}
