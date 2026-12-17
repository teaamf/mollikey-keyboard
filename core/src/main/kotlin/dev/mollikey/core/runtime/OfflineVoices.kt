package dev.mollikey.core.runtime

import java.util.Locale

object OfflineVoices {
    data class Voice(val id: String, val locale: Locale, val network: Boolean, val installed: Boolean)
    data class Choice(val voice: Voice, val fallback: Boolean)
    fun choose(voices: Collection<Voice>, requested: Locale?, device: Locale): Choice? {
        val eligible = voices.filter { !it.network && it.installed }.sortedBy { it.id }
        fun forLocale(locale: Locale): Voice? = eligible.filter { it.locale.language == locale.language }
            .minByOrNull { if (it.locale == locale) 0 else if (it.locale.country == locale.country) 1 else 2 }
        requested?.takeIf { it.language.isNotEmpty() }?.let { forLocale(it)?.let { v -> return Choice(v, false) } }
        return forLocale(device)?.let { Choice(it, requested != null && requested.language != device.language) }
    }
}
