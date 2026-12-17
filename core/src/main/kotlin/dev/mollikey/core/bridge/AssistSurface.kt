package dev.mollikey.core.bridge

/**
 * What the strip above the keys shows (D48): typed items, never bare strings, so each keeps its own meaning when shown
 * together. Later kinds (inline autofill, tool actions, status) are added as their own types, not as text.
 */
sealed class AssistItem {
    abstract val text: String

    /** A candidate of the keyboard's own input method (Pinyin, Romaji…): part of producing the text, not a suggestion. */
    data class Composition(val index: Int, override val text: String) : AssistItem()

    /** A Bridge proposal: accepting it is [Bridges.accept] with [proposals] and [index]; the strip only shows it. */
    data class Proposal(val proposals: Proposals, val index: Int) : AssistItem() {
        val suggestion: Suggestion get() = proposals.items[index]
        override val text: String get() = suggestion.text
    }
}

object AssistSurface {
    /**
     * The strip's items. While a composition is in progress it owns the strip: its candidates are needed to produce
     * the intended text, and correcting or completing an unfinished syllable would be nonsense, so proposals are not
     * shown (even when the composition has no candidates yet). Otherwise: the field's latest proposals, if any.
     */
    fun items(composing: Boolean, candidates: List<String>, proposals: Proposals?): List<AssistItem> =
        if (composing) candidates.mapIndexed { i, c -> AssistItem.Composition(i, c) }
        else proposals?.items?.indices?.map { AssistItem.Proposal(proposals, it) }.orEmpty()
}
