package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/**
 * D54: adding and removing tools from the keyboard itself (the bar's tools panel). The bar is still an ordinary group
 * of ordinary keys (D50); these are the panel's few steps on it, so that changing the bar takes one tap.
 *
 * Built-ins are edited in place (D57). Only a pack's keyboard or bar, which is read-only, is first made the person's
 * own: a keyboard of theirs using the same groups, with a bar of its own. Nothing is copied that doesn't need to be.
 */
object BarEditing {
    data class Own(val workspace: Workspace, val keyboardId: String, val groupId: String, val madeKeyboard: Boolean)

    /**
     * [keyboardId]'s bar as something this person may change. Built-ins are theirs to change (D57), so usually the bar
     * itself; only a read-only keyboard or bar ([readOnly]: a pack's) is first made the person's own.
     */
    fun ownBar(ws: Workspace, keyboardId: String, readOnly: Set<ObjectRef>): Own {
        val kb = ws.keyboards.firstOrNull { it.id == keyboardId } ?: throw Refusal("There is no keyboard '$keyboardId'")
        var w = ws; var kbId = keyboardId; var made = false
        if (ObjectRef(Kind.KEYBOARD, keyboardId) in readOnly) {
            val name = "My ${kb.name ?: kb.id}"
            kbId = freeId(slug(name), ws.keyboards.map { it.id })
            w = w.copy(keyboards = w.keyboards + kb.copy(id = kbId, name = name))
            made = true
        }
        val current = w.keyboards.first { it.id == kbId }.toolbarGroupId
        if (current == null) {
            val (w2, g) = CreationFlows.newToolbar(w, kbId)
            return Own(w2, kbId, g, made)
        }
        // A bar shared by several keyboards is changed for all of them (a shared part changes everywhere it is used).
        if (ObjectRef(Kind.GROUP, current) !in readOnly) return Own(w, kbId, current, made)
        val (w2, copy) = Copying.copyGroup(w, current)
        val named = w2.groups.map { if (it.id == copy) it.copy(name = "Bar tools") else it }
        return Own(w2.copy(groups = named, keyboards = w2.keyboards.map { if (it.id == kbId) it.copy(toolbarGroupId = copy) else it }), kbId, copy, made)
    }

    /** The bar's keys in order, each with the catalog tool it is (null for a key of one's own). */
    fun tools(ws: Workspace, groupId: String): List<Pair<String, BarTools.Tool?>> {
        val g = ws.groups.firstOrNull { it.id == groupId } ?: return emptyList()
        return g.placements.sortedWith(compareBy({ it.row }, { it.column })).map { p ->
            val b = ws.buttons.first { it.id == p.buttonId }
            val tap = b.bindings.firstOrNull { it.trigger == Trigger.TAP }?.let { t -> ws.effects.firstOrNull { it.id == t.effectId } }
            p.buttonId to BarTools.matching(tap)
        }
    }

    /** Add [toolKey] at the end of the bar, reserving a full ordinary-key width. */
    fun addTool(ws: Workspace, groupId: String, toolKey: String): Pair<Workspace, String> {
        val t = BarTools.tool(toolKey)
        var w = ws
        var g = w.groups.first { it.id == groupId }
        if (GroupEditing.groupsUsingLayout(w, g.layoutId).size > 1) { w = GroupEditing.copyLayoutForGroup(w, groupId).first; g = w.groups.first { it.id == groupId } }
        val l = w.layouts.first { it.id == g.layoutId }
        val col = (g.placements.maxOfOrNull { it.column + it.columnSpan } ?: 0)
        val needed = col + KeyWidthEditing.unit(l)
        if (needed > l.columns) w = GroupEditing.resizeLayout(w, l.id, maxOf(1, l.rows), needed)
        val (w2, id) = CreationFlows.newKeyAt(w, t.said, KeyAction.Other(t.effect("")), groupId, 0, col)
        val named = ButtonEditing.update(w2, id) { it.copy(name = t.said, presentation = Presentation(text = t.said, symbol = t.symbol, contentDescription = t.said)) }
        // ownBar may have just copied a pack's group. Apply its geometry edit against that local pre-edit copy.
        return RowAlignmentEditing.afterEdit(ws, named).workspace to id
    }

    /** Remove the chosen occurrence in tools order; later keys shift left. A key used nowhere else goes too. */
    fun removeTool(ws: Workspace, groupId: String, position: Int): Workspace {
        val g = ws.groups.first { it.id == groupId }
        val p = g.placements.sortedWith(compareBy({ it.row }, { it.column })).getOrNull(position) ?: throw Refusal("There is no tool there")
        val buttonId = p.buttonId
        if (g.placements.size == 1) throw Refusal("The bar needs at least one tool; to have none, remove the bar from the keyboard")
        val moved = g.placements.filter { it !== p }.map { if (it.row == p.row && it.column > p.column) it.copy(column = it.column - p.columnSpan) else it }
        var w = ws.copy(groups = ws.groups.map { if (it.id == groupId) it.copy(placements = moved) else it })
        val layout = w.layouts.first { it.id == g.layoutId }
        val needed = maxOf(moved.maxOf { it.column + it.columnSpan }, KeyWidthEditing.unit(layout))
        if (GroupEditing.groupsUsingLayout(w, layout.id).size == 1 && needed < layout.columns)
            w = w.copy(layouts = w.layouts.map { if (it.id == layout.id) it.copy(columns = needed) else it })
        // The key goes if nothing else places it; so do its actions, if no other key performs them.
        fun referenced(w: Workspace) = References.objects(w).flatMap { (_, o) -> References.referencesOf(o) }.toSet()
        val key = ObjectRef(Kind.BUTTON, buttonId)
        if (key !in referenced(w)) {
            val effectIds = w.buttons.first { it.id == buttonId }.let { b -> b.bindings.map { it.effectId } + b.stateVariants.flatMap { v -> v.bindings.orEmpty().map { it.effectId } } }.toSet()
            w = w.copy(buttons = w.buttons.filter { it.id != buttonId })
            val still = referenced(w)
            w = w.copy(effects = w.effects.filter { it.id !in effectIds || ObjectRef(Kind.EFFECT, it.id) in still })
        }
        return RowAlignmentEditing.afterEdit(ws, w).workspace
    }

    private fun slug(s: String) = s.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }.joinToString("").replace(Regex("-+"), "-").trim('-').ifEmpty { "keyboard" }.take(40)
    private fun freeId(base: String, taken: List<String>) = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
}
