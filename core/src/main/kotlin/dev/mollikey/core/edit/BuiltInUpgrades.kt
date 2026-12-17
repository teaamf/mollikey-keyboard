package dev.mollikey.core.edit

import dev.mollikey.core.model.Workspace

/**
 * What newer built-in keyboards add, brought into a draft saved by an older version, once (D50). The configuration
 * service applies it to drafts saved before schema 2 and saves the result as schema 2, so a later choice (removing the
 * toolbar) is never undone. It only adds: nothing of the author's is changed, and if anything it would add already exists
 * in a different form, it adds nothing at all.
 */
object BuiltInUpgrades {
    /** The built-in keyboards' toolbar (group, grid, keys and their actions), for the built-in keyboards that have none. */
    fun addToolbar(ws: Workspace, builtIn: Workspace): Pair<Workspace, List<String>> {
        val newer = builtIn.keyboards.associateBy { it.id }
        val targets = ws.keyboards.filter { it.toolbarGroupId == null && newer[it.id]?.toolbarGroupId != null }.map { it.id }.toSet()
        if (targets.isEmpty()) return ws to emptyList()
        val gid = newer.getValue(targets.first()).toolbarGroupId!!
        val group = builtIn.groups.firstOrNull { it.id == gid } ?: return ws to emptyList()
        val layout = builtIn.layouts.first { it.id == group.layoutId }
        val buttons = builtIn.buttons.filter { b -> group.placements.any { it.buttonId == b.id } }
        val effectIds = buttons.flatMap { b -> b.bindings.map { it.effectId } }.toSet()
        val effects = builtIn.effects.filter { it.id in effectIds }
        // Same id, different content: the author made something of their own there. Add nothing rather than guess.
        fun <T> clashes(mine: List<T>, adding: List<T>, id: (T) -> String) = adding.any { a -> mine.any { id(it) == id(a) && it != a } }
        if (clashes(ws.groups, listOf(group)) { it.id } || clashes(ws.layouts, listOf(layout)) { it.id } ||
            clashes(ws.buttons, buttons) { it.id } || clashes(ws.effects, effects) { it.id }) return ws to emptyList()
        fun <T> plus(mine: List<T>, adding: List<T>, id: (T) -> String) = mine + adding.filter { a -> mine.none { id(it) == id(a) } }
        val upgraded = ws.copy(
            groups = plus(ws.groups, listOf(group)) { it.id }, layouts = plus(ws.layouts, listOf(layout)) { it.id },
            buttons = plus(ws.buttons, buttons) { it.id }, effects = plus(ws.effects, effects) { it.id },
            keyboards = ws.keyboards.map { k -> if (k.id in targets) k.copy(toolbarGroupId = gid) else k },
        )
        return upgraded to listOf("The built-in keyboards now have a dynamic bar above the keys: suggestions, what you copied, and tools (undo, paste, voice typing…). You can change the tools or remove them.")
    }
}
