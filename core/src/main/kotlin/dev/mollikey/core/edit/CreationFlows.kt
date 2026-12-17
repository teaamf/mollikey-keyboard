package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/**
 * The editor's "New …" flows (D43), each one validated edit composed from the existing commands: no new model concept.
 * The draft must stay activatable after every edit, so a group is born with its first key and a keyboard with its first
 * group; these flows let a person start from the top ("New keyboard") or from the bottom ("New key") and still never
 * pass through an invalid draft.
 */
object CreationFlows {
    /** A key chosen for a new group: one that exists, or a new one made in the same step. */
    sealed class KeyChoice {
        data class Existing(val buttonId: String) : KeyChoice()
        data class New(val label: String, val tap: KeyAction) : KeyChoice()
    }

    /** A group chosen for a new keyboard: one that exists, or a new one made in the same step. */
    sealed class GroupChoice {
        data class Existing(val groupId: String) : GroupChoice()
        data class New(val name: String, val rows: Int, val columns: Int, val firstKey: KeyChoice) : GroupChoice()
    }

    /** A key showing [label] that does [tap]. */
    fun newKey(ws: Workspace, label: String, tap: KeyAction): Pair<Workspace, String> {
        val (w, id) = ButtonEditing.createButton(ws, label)
        return (if (tap == KeyAction.Nothing) w else KeyAction.setTap(w, id, tap)) to id
    }

    /** A new key, placed at a cell of a group. */
    fun newKeyAt(ws: Workspace, label: String, tap: KeyAction, groupId: String, row: Int, column: Int): Pair<Workspace, String> {
        val (w, id) = newKey(ws, label, tap)
        val layoutId = w.groups.firstOrNull { it.id == groupId }?.layoutId ?: throw Refusal("That group no longer exists")
        val span = w.layouts.firstOrNull { it.id == layoutId }?.let(KeyWidthEditing::unit) ?: throw Refusal("That grid no longer exists")
        return GroupEditing.addPlacement(w, groupId, id, row, column, columnSpan = span) to id
    }

    /**
     * A toolbar of the keyboard's own (D50): a one-row group of ordinary keys (undo, redo, paste, select all, voice
     * typing, open MolliKey), each with a short face and a spoken name, set as [keyboardId]'s toolbar. Returns its group.
     */
    fun newToolbar(ws: Workspace, keyboardId: String): Pair<Workspace, String> {
        if (ws.keyboards.none { it.id == keyboardId }) throw Refusal("There is no keyboard '$keyboardId'")
        val tools = BarTools.defaults.map { BarTools.tool(it) }
        val first = tools.first()
        var (w, groupId) = newGroup(ws, "Bar tools", 1, tools.size, KeyChoice.New(first.said, KeyAction.Other(first.effect(""))))
        // Each tool shows its symbol and is spoken by name (D54); its label stays as the words, for the editor.
        fun face(w: Workspace, id: String, t: BarTools.Tool) =
            ButtonEditing.update(w, id) { it.copy(name = t.said, presentation = Presentation(text = t.said, symbol = t.symbol, contentDescription = t.said)) }
        w = face(w, w.groups.first { it.id == groupId }.placements.single().buttonId, first)
        tools.drop(1).forEachIndexed { i, t ->
            val (w2, id) = newKeyAt(w, t.said, KeyAction.Other(t.effect("")), groupId, 0, i + 1)
            w = face(w2, id, t)
        }
        return w.copy(keyboards = w.keyboards.map { if (it.id == keyboardId) it.copy(toolbarGroupId = groupId) else it }) to groupId
    }

    /** A group with a new [rows]×[columns] grid of its own, its first key in the top-left cell. */
    fun newGroup(ws: Workspace, name: String, rows: Int, columns: Int, firstKey: KeyChoice): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("A new group needs a name")
        val (w1, keyId) = when (firstKey) {
            is KeyChoice.Existing -> ws to firstKey.buttonId
            is KeyChoice.New -> newKey(ws, firstKey.label, firstKey.tap)
        }
        val (w2, layoutId) = GroupEditing.createLayout(w1, rows, columns)
        return GroupEditing.createGroup(w2, name, layoutId, keyId)
    }

    /** A keyboard starting in an existing group or a new one. */
    fun newKeyboard(ws: Workspace, name: String, start: GroupChoice, declareNeededStates: Boolean = false): Pair<Workspace, String> {
        val (w, groupId) = when (start) {
            is GroupChoice.Existing -> ws to start.groupId
            is GroupChoice.New -> newGroup(ws, start.name, start.rows, start.columns, start.firstKey)
        }
        return KeyboardEditing.create(w, name, groupId, declareNeededStates)
    }

    /** Ready-made starting points (D46). Each builds only new objects, so the result is entirely the author's own. */
    enum class Template(val title: String, val about: String) {
        NUMBER_PAD("Number pad", "Digits 0–9, delete and enter"),
        QUICK_REPLIES("Quick replies", "Yes, No, OK, Thank you, Please, Hello, with space and delete"),
        DVORAK_ENGLISH("Dvorak (English)", "26 letters in Dvorak layout, space and delete"),
    }

    /** A keyboard from [template]: one group named after it, laid out and ready to change. */
    fun newKeyboardFromTemplate(ws: Workspace, name: String, template: Template): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("A keyboard needs a name")
        data class Cell(val label: String, val action: KeyAction, val row: Int, val col: Int, val wide: Int = 1)
        val (rows, cols, cells) = when (template) {
            Template.NUMBER_PAD -> Triple(4, 3, listOf("1", "2", "3", "4", "5", "6", "7", "8", "9").mapIndexed { i, d -> Cell(d, KeyAction.TypeText(d), i / 3, i % 3) } +
                listOf(Cell("⌫", KeyAction.Delete, 3, 0), Cell("0", KeyAction.TypeText("0"), 3, 1), Cell("↵", KeyAction.Enter, 3, 2)))
            Template.QUICK_REPLIES -> Triple(3, 3, listOf("Yes", "No", "OK", "Thank you", "Please", "Hello").mapIndexed { i, w -> Cell(w, KeyAction.TypeText(w), i / 3, i % 3) } +
                listOf(Cell("Space", KeyAction.Space, 2, 0, wide = 2), Cell("⌫", KeyAction.Delete, 2, 2)))
            Template.DVORAK_ENGLISH -> Triple(4, 10,
                listOf('p', 'y', 'f', 'g', 'c', 'r', 'l').mapIndexed { i, ch -> Cell(ch.toString(), KeyAction.TypeText(ch.toString()), 0, i + 2) } +
                listOf('a', 'o', 'e', 'u', 'i', 'd', 'h', 't', 'n', 's').mapIndexed { i, ch -> Cell(ch.toString(), KeyAction.TypeText(ch.toString()), 1, i) } +
                listOf('q', 'j', 'k', 'x', 'b', 'm', 'w', 'v', 'z').mapIndexed { i, ch -> Cell(ch.toString(), KeyAction.TypeText(ch.toString()), 2, i + 1) } +
                listOf(Cell("Space", KeyAction.Space, 3, 2, wide = 5), Cell("⌫", KeyAction.Delete, 3, 8, wide = 2)))
        }
        val first = cells.first()
        var (w, groupId) = newGroup(ws, template.title, rows, cols, KeyChoice.New(first.label, first.action))
        val made = mutableSetOf(w.groups.single { it.id == groupId }.placements.single().buttonId)
        for (c in cells.drop(1)) {
            val (w2, keyId) = newKey(w, c.label, c.action)
            made += keyId
            w = GroupEditing.addPlacement(w2, groupId, keyId, c.row, c.col, 1, c.wide)
        }
        // Symbol-only labels of the keys made here are read aloud by name.
        val spoken = mapOf("⌫" to "Delete", "↵" to "Enter")
        w = w.copy(buttons = w.buttons.map { b ->
            spoken[b.presentation.text]?.takeIf { b.id in made }?.let { d -> b.copy(presentation = b.presentation.copy(contentDescription = d)) } ?: b
        })
        return KeyboardEditing.create(w, name, groupId)
    }
}
