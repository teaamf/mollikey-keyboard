package dev.mollikey.core.model

/**
 * D54: the symbols a key can show instead of words ([Presentation.symbol]). One plain, single-colour set, drawn in the
 * key's text colour, so a bar of tools reads as one family (no emoji next to icons, no words next to symbols).
 * A key names a symbol; the app draws it. A name the app doesn't know is drawn as the key's text, never as nothing.
 */
object KeySymbols {
    /** Name → spoken name, in the order the editor offers them. */
    val all: Map<String, String> = linkedMapOf(
        "tools" to "More", "undo" to "Undo", "redo" to "Redo", "paste" to "Paste", "copy" to "Copy", "cut" to "Cut",
        "select-all" to "Select all", "mic" to "Voice typing", "settings" to "Settings", "keyboard" to "Keyboard",
        "next-keyboard" to "Next keyboard", "backspace" to "Delete", "return" to "Enter", "caps" to "Shift", "space-bar" to "Space",
        "globe" to "Language", "smiley" to "Emoji", "clipboard" to "Clipboard", "search" to "Search", "send" to "Send",
        "left" to "Left", "right" to "Right", "up" to "Up", "down" to "Down", "house" to "Home", "close" to "Close", "add" to "Add", "edit" to "Edit",
    )

    fun isKnown(name: String) = name in all
    fun spoken(name: String): String? = all[name]
}

/**
 * D54: the tools the dynamic bar can hold. One list, used for the built-in bar, for a new bar of one's own, and for the
 * panel that adds tools from the keyboard itself. Each tool is an ordinary key with an ordinary action.
 */
object BarTools {
    /** [barWhen]: when the tool shows in a contextual bar (D72); null pinned, empty only under More. */
    data class Tool(val key: String, val symbol: String, val said: String, val barWhen: List<BarMoment>? = emptyList(), val effect: (String) -> Effect)

    val catalog: List<Tool> = listOf(
        Tool("tools", "tools", "More", barWhen = null) { Effect.ShowTools(it) },
        Tool("undo", "undo", "Undo", listOf(BarMoment.AFTER_CHANGE)) { Effect.EditorAction(it, EditorActionKind.UNDO) },
        Tool("redo", "redo", "Redo", listOf(BarMoment.AFTER_UNDO)) { Effect.EditorAction(it, EditorActionKind.REDO) },
        Tool("paste", "paste", "Paste", listOf(BarMoment.JUST_COPIED, BarMoment.EMPTY_FIELD)) { Effect.EditorAction(it, EditorActionKind.PASTE) },
        Tool("copy", "copy", "Copy", listOf(BarMoment.TEXT_SELECTED)) { Effect.EditorAction(it, EditorActionKind.COPY) },
        Tool("cut", "cut", "Cut", listOf(BarMoment.TEXT_SELECTED)) { Effect.EditorAction(it, EditorActionKind.CUT) },
        Tool("select-all", "select-all", "Select all") { Effect.SelectAll(it) },
        Tool("voice", "mic", "Voice typing", listOf(BarMoment.EMPTY_FIELD)) { Effect.VoiceInput(it) },
        Tool("next-keyboard", "next-keyboard", "Next keyboard") { Effect.SwitchInputMethod(it) },
        Tool("settings", "settings", "Open MolliKey") { Effect.OpenMolliKey(it) },
    )

    /**
     * What a new bar holds (D72): More first, then the tools that show when they fit the moment. Select all, the next
     * keyboard and MolliKey's settings are under More.
     */
    val defaults = listOf("tools", "undo", "redo", "copy", "cut", "paste", "voice")

    fun tool(key: String): Tool = catalog.first { it.key == key }

    /** Which catalog tool [effect] is (same kind of action), if any: how the panel knows what a bar already has. */
    fun matching(effect: Effect?): Tool? = effect?.let { e -> catalog.firstOrNull { it.effect(e.id) == e } }
}
