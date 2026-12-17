package dev.mollikey.core.bridge

/**
 * Suggestions from a list of words and phrases the person already has in MolliKey (their phrases, for a start):
 * completes the word being typed. Inside MolliKey, keeps nothing, never learns: on by default (D48).
 */
class WordListSuggestions(words: Collection<String>) : SuggestionProvider {
    override val info = ProviderInfo(ID, "MolliKey: your own words", setOf(Capability.COMPLETION), ImplementationKind.MOLLIKEY,
        DataUse("MolliKey on this phone", setOf(ContextNeed.CURRENT_WORD), leavesMolliKey = false, network = Disclosure.NO, keeps = Disclosure.NO))

    private val words = words.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    override fun availability(): Availability = if (words.isEmpty()) Availability.NeedsSetup("Add phrases to suggest them") else Availability.Available

    override fun suggest(request: SuggestionRequest, reply: (List<Suggestion>) -> Unit) {
        val typed = request.currentWord
        if (typed.isEmpty()) return reply(emptyList())
        reply(words.filter { it.length > typed.length && it.startsWith(typed, ignoreCase = true) }
            .sortedBy { it.length }.take(request.maxResults)
            // Keep what was typed as typed ("Hel" + "lo there"), the rest as written.
            .map { Suggestion.completion(request, typed + it.substring(typed.length)) })
    }

    companion object { const val ID = "mollikey.words" }
}
