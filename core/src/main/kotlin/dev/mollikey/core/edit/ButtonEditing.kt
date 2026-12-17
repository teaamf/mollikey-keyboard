package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/**
 * Button presentation, style and feedback (visual editor slice 4). Four separate concerns, never inferred from one
 * another: what a key shows (Presentation), how it looks (Style), how it responds (Feedback) and what it does
 * (Interactions, edited elsewhere). A shift-arrow icon does not imply Shift behaviour; the image a key shows need not be
 * the asset it delivers.
 * - Presentation is one compositional object (text, icon, image, description); validation refuses combinations the
 *   renderer can't show (VAL-024) and keys without visible text that have no spoken description (VAL-015).
 * - Style: a reusable StyleProfile reference plus a sparse per-key override; an override never clones a profile.
 * - Feedback: inherited Keyboard → Group → Button profile; a per-key override is sparse and never edits a profile.
 * Every command edits the shared Button: all its placements change. "Only this key" detaches a copy first (service).
 */
object ButtonEditing {
    /** A new key showing [text]; it does nothing until an interaction is added. */
    fun createButton(ws: Workspace, text: String): Pair<Workspace, String> {
        if (text.isBlank()) throw Refusal("A new key needs a label")
        val base = "key-" + text.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }.joinToString("").trim('-')
            .replace(Regex("-+"), "-").ifEmpty { "custom" }.take(54)
        val taken = ws.buttons.map { it.id }.toSet()
        val id = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
        return ws.copy(buttons = ws.buttons + Button(id, presentation = Presentation(text = text))) to id
    }

    /** Replace what the key shows. Empty strings mean "none"; validation decides which combinations are allowed. */
    fun setPresentation(ws: Workspace, buttonId: String, text: String?, iconAssetId: String?, imageAssetId: String?, description: String?): Workspace {
        fun clean(s: String?) = s?.takeIf { it.isNotEmpty() }
        // The symbol is set on its own (setSymbol): changing the words keeps it.
        return update(ws, buttonId) { it.copy(presentation = Presentation(clean(text), clean(iconAssetId), clean(imageAssetId), clean(description), it.presentation.symbol)) }
    }

    /** D54: show a symbol from MolliKey's set instead of the words, or none (null) to show the words again. */
    fun setSymbol(ws: Workspace, buttonId: String, symbol: String?): Workspace {
        if (symbol != null && !KeySymbols.isKnown(symbol)) throw Refusal("There is no symbol '$symbol'")
        return update(ws, buttonId) { it.copy(presentation = it.presentation.copy(symbol = symbol)) }
    }

    fun setStyleProfile(ws: Workspace, buttonId: String, profileId: String?): Workspace {
        if (profileId != null && ws.styleProfiles.none { it.id == profileId }) throw Refusal("There is no style profile '$profileId'")
        return update(ws, buttonId) { it.copy(styleProfileId = profileId) }
    }

    /** A sparse override on this key: only the fields given are set; the rest keep coming from the cascade. */
    fun setStyleOverride(ws: Workspace, buttonId: String, override: StyleProperties): Workspace =
        update(ws, buttonId) { it.copy(styleOverride = override.takeIf { o -> o != StyleProperties() }) }

    fun removeStyleOverride(ws: Workspace, buttonId: String): Workspace = update(ws, buttonId) { it.copy(styleOverride = null) }

    /** A sparse feedback override on this key; the keyboard's and group's profiles are never edited. */
    fun setFeedbackOverride(ws: Workspace, buttonId: String, override: FeedbackProfile): Workspace =
        update(ws, buttonId) { it.copy(feedbackOverride = override.copy(id = "", name = null, systemClick = override.systemClick?.takeIf { c -> c }).takeIf { o -> o != FeedbackProfile() }) }

    fun removeFeedbackOverride(ws: Workspace, buttonId: String): Workspace = update(ws, buttonId) { it.copy(feedbackOverride = null) }

    internal fun update(ws: Workspace, buttonId: String, change: (Button) -> Button): Workspace {
        if (ws.buttons.none { it.id == buttonId }) throw Refusal("There is no key '$buttonId'")
        return ws.copy(buttons = ws.buttons.map { if (it.id == buttonId) change(it) else it })
    }
}
