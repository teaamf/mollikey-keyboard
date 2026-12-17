package dev.mollikey.app.ime

import dev.mollikey.core.runtime.OfflineVoices
import java.util.Locale

/** Owns one engine and one pending utterance. [post] queues callbacks onto its owning thread. */
internal class OfflineSpeech(
    private val create: ((Boolean) -> Unit) -> Engine,
    private val post: (() -> Unit) -> Unit,
    private val notice: (String) -> Unit,
    private val deviceLocale: () -> Locale = Locale::getDefault,
) {
    interface Engine {
        fun voices(): List<OfflineVoices.Voice>
        fun speak(text: String, voiceId: String, failed: () -> Unit): Boolean
        fun close()
    }
    private var engine: Engine? = null
    private var ready: Boolean? = null
    private var pending: Pair<String, String?>? = null
    private var initEpoch = 0L
    private var utteranceEpoch = 0L
    val isOpen get() = engine != null

    fun speak(text: String, language: String?): Boolean {
        if (ready == false) return false
        if (ready == true) return deliver(text, language)
        pending = text to language
        if (engine == null) {
            val mine = ++initEpoch
            try { engine = create { ok -> post {
                if (mine != initEpoch) return@post
                ready = ok
                val queued = pending; pending = null
                if (queued != null) {
                    if (!ok) notice("Could not deliver: speech (no text-to-speech engine)")
                    else if (!deliver(queued.first, queued.second)) notice("Could not deliver: no installed offline voice for this language")
                }
            } } } catch (_: Exception) { pending = null; ready = false; return false }
        }
        return true // queued, never a claim of audible output
    }

    private fun deliver(text: String, language: String?): Boolean = runCatching {
        val e = engine ?: return false
        val choice = OfflineVoices.choose(e.voices(), language?.let(Locale::forLanguageTag), deviceLocale()) ?: return false
        val mine = ++utteranceEpoch
        val accepted = e.speak(text, choice.voice.id) { post { if (mine == utteranceEpoch) notice("Could not deliver: speech engine failed") } }
        if (accepted && choice.fallback) notice("Requested voice unavailable; using the phone language's offline voice")
        accepted
    }.getOrDefault(false)

    fun cancelPending() { ++utteranceEpoch; pending = null }

    fun close() { ++initEpoch; ++utteranceEpoch; pending = null; ready = null; engine?.close(); engine = null }
}
