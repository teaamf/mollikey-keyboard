package dev.mollikey.core.bridge

import dev.mollikey.core.model.TextSanitizer

/**
 * D56: how another app offers suggestions to MolliKey (a plugin). MolliKey itself never uses the internet; a plugin
 * may, and the Phone services page says so before anyone chooses it. A plugin is never chosen by default.
 *
 * A plugin app declares a service:
 * ```
 * <service android:name=".MySuggestions" android:exported="true">
 *   <intent-filter><action android:name="dev.mollikey.action.SUGGESTIONS" /></intent-filter>
 *   <meta-data android:name="dev.mollikey.capabilities" android:value="COMPLETION,SPELLING,NEXT_WORD" />
 *   <meta-data android:name="dev.mollikey.network" android:value="yes" />   <!-- "no" if it never uses the network -->
 * </service>
 * ```
 * MolliKey binds to it while the keyboard is on screen (and lets go when it hides, D51) and talks through a
 * android.os.Messenger: a [MSG_SUGGEST] message whose data holds [KEY_WORD], [KEY_PREVIOUS] (only if it declared
 * NEXT_WORD), [KEY_LANGUAGE], [KEY_MAX] and [KEY_WANTED] (capability names), with arg1 the request number and replyTo
 * where to answer. The plugin answers once with [MSG_SUGGESTIONS], the same arg1, and data holding [KEY_TEXTS] and
 * [KEY_KINDS] (COMPLETION, CORRECTION or NEXT_WORD for each text). MolliKey checks every answer; it makes the edit.
 */
object PluginProtocol {
    const val ACTION = "dev.mollikey.action.SUGGESTIONS"
    const val META_CAPABILITIES = "dev.mollikey.capabilities"
    const val META_NETWORK = "dev.mollikey.network"
    const val MSG_SUGGEST = 1
    const val MSG_SUGGESTIONS = 2
    const val KEY_WORD = "word"
    const val KEY_PREVIOUS = "previous"
    const val KEY_LANGUAGE = "language"
    const val KEY_MAX = "max"
    const val KEY_WANTED = "wanted"
    const val KEY_TEXTS = "texts"
    const val KEY_KINDS = "kinds"
    const val MAX_RAW_ANSWERS = 64
    const val MAX_SUGGESTION_CHARS = 128
    private const val MAX_RAW_SUGGESTION_CHARS = 512

    /** The capabilities a plugin declares, ignoring names this version doesn't know. */
    fun capabilities(declared: String?): Set<Capability> =
        declared.orEmpty().split(',').mapNotNull { n -> Capability.entries.firstOrNull { it.name == n.trim().uppercase() } }.toSet()

    /** A plugin's answer as suggestions for [request]: only kinds it was asked for, at most maxResults, no blanks. */
    fun answer(request: SuggestionRequest, texts: List<String>?, kinds: List<String>?): List<Suggestion> {
        if (request.maxResults <= 0 || texts == null || kinds == null || texts.size != kinds.size) return emptyList()
        val wantedKinds = request.wanted.map { it.proposes }.toSet()
        if (wantedKinds.isEmpty()) return emptyList()
        val rawLimit = minOf(texts.size, MAX_RAW_ANSWERS)
        val out = ArrayList<Suggestion>(minOf(request.maxResults, rawLimit))
        for (i in 0 until rawLimit) {
            if (out.size >= request.maxResults) break
            val rawText = texts[i]
            if (rawText.length > MAX_RAW_SUGGESTION_CHARS) continue
            val kindName = kinds[i]
            val kind = Suggestion.Kind.entries.firstOrNull { it.name == kindName } ?: continue
            if (kind !in wantedKinds) continue
            val cleaned = TextSanitizer.stripControlAndBidi(rawText)
            if (cleaned.isBlank() || cleaned.length > MAX_SUGGESTION_CHARS) continue
            out += when (kind) {
                Suggestion.Kind.COMPLETION -> Suggestion.completion(request, cleaned)
                Suggestion.Kind.CORRECTION -> Suggestion.correction(request, cleaned)
                Suggestion.Kind.NEXT_WORD -> Suggestion.nextWord(cleaned)
            }
        }
        return out
    }
}
