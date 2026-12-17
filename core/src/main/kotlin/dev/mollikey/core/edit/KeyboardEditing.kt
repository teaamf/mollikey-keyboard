package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/** An edit that can't be made, with a reason an author understands (not a validation code). */
class Refusal(message: String) : Exception(message)

/**
 * Keyboard-level editing (visual editor slice 2). Each function changes only the keyboard's own fields: references to
 * groups, states, language, feedback and theme are chosen, never the referenced objects themselves. Removing a group or
 * state from a keyboard never deletes it from the workspace. Ids are not editable here; the name is.
 */
object KeyboardEditing {
    /** A new keyboard starting at [startGroupId]. With [declareNeededStates], it also declares the states that group uses. */
    fun create(ws: Workspace, name: String, startGroupId: String, declareNeededStates: Boolean = false): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("A keyboard needs a name")
        if (!groupExists(ws, startGroupId)) throw Refusal("There is no group '$startGroupId'")
        val base = name.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }.joinToString("").trim('-')
            .replace(Regex("-+"), "-").ifEmpty { "keyboard" }.take(58)
        val taken = ws.keyboards.map { it.id }.toSet()
        val id = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
        val draft = ws.copy(keyboards = ws.keyboards + Keyboard(id, name.trim(), listOf(startGroupId)))
        return withNeededStates(draft, id, startGroupId, declareNeededStates) to id
    }

    fun rename(ws: Workspace, keyboardId: String, name: String): Workspace {
        if (name.isBlank()) throw Refusal("A keyboard needs a name")
        return update(ws, keyboardId) { it.copy(name = name.trim()) }
    }

    fun addGroup(ws: Workspace, keyboardId: String, groupId: String, declareNeededStates: Boolean = false): Workspace {
        if (ObjectRef(Kind.KEYBOARD, keyboardId) in Packs.owned(ws))
            throw Refusal("This keyboard comes from an installed pack. Make a copy before adding a group.")
        if (!groupExists(ws, groupId)) throw Refusal("There is no group '$groupId'")
        val added = update(ws, keyboardId) { k ->
            if (groupId in k.groupIds) throw Refusal("'${groupName(ws, groupId)}' is already in this keyboard")
            k.copy(groupIds = k.groupIds + groupId)
        }
        return withNeededStates(added, keyboardId, groupId, declareNeededStates)
    }

    /**
     * Remove [groupId] from the keyboard's groups; the group itself stays in the workspace for other keyboards. If it is
     * the starting group, [newStartGroupId] must name another of the keyboard's groups; nothing is chosen silently.
     */
    fun removeGroup(ws: Workspace, keyboardId: String, groupId: String, newStartGroupId: String? = null): Workspace = update(ws, keyboardId) { k ->
        if (groupId !in k.groupIds) throw Refusal("'${groupName(ws, groupId)}' is not in this keyboard")
        if (k.groupIds.size == 1) throw Refusal("A keyboard needs at least one group")
        var remaining = k.groupIds - groupId
        if (k.groupIds.first() == groupId) {
            if (newStartGroupId == null || newStartGroupId !in remaining)
                throw Refusal("'${groupName(ws, groupId)}' is where this keyboard starts; choose another starting group first")
            remaining = listOf(newStartGroupId) + (remaining - newStartGroupId)
        }
        k.copy(groupIds = remaining)
    }

    /** The starting group is the first of the keyboard's groups; it must already be one of them. */
    fun setInitialGroup(ws: Workspace, keyboardId: String, groupId: String): Workspace = update(ws, keyboardId) { k ->
        if (groupId !in k.groupIds) throw Refusal("Add '${groupName(ws, groupId)}' to this keyboard before starting with it")
        k.copy(groupIds = listOf(groupId) + (k.groupIds - groupId))
    }

    fun addState(ws: Workspace, keyboardId: String, stateId: String): Workspace {
        if (ws.states.none { it.id == stateId }) throw Refusal("There is no state '$stateId'")
        return update(ws, keyboardId) { k ->
            if (stateId in k.stateIds) throw Refusal("'$stateId' is already declared") else k.copy(stateIds = k.stateIds + stateId)
        }
    }

    /** Only a state nothing in the keyboard uses can be removed; the refusal says what uses it. */
    fun removeState(ws: Workspace, keyboardId: String, stateId: String): Workspace {
        val k = keyboard(ws, keyboardId)
        if (stateId !in k.stateIds) throw Refusal("'$stateId' is not declared by this keyboard")
        val users = stateUsers(ws, keyboardId, stateId)
        if (users.isNotEmpty()) throw Refusal("Can't remove '$stateId': " + users.entries.joinToString("; ") { (group, keys) ->
            "${keys} key${if (keys == 1) "" else "s"} in ${groupName(ws, group)} use${if (keys == 1) "s" else ""} it" })
        return update(ws, keyboardId) { it.copy(stateIds = it.stateIds - stateId) }
    }

    fun setLanguageProfile(ws: Workspace, keyboardId: String, id: String?): Workspace {
        if (id != null && ws.languageProfiles.none { it.id == id }) throw Refusal("There is no language '$id'")
        return update(ws, keyboardId) { it.copy(languageProfileId = id) }
    }

    fun setFeedbackProfile(ws: Workspace, keyboardId: String, id: String?): Workspace {
        if (id != null && ws.feedbackProfiles.none { it.id == id }) throw Refusal("There is no feedback profile '$id'")
        return update(ws, keyboardId) { it.copy(feedbackProfileId = id) }
    }

    fun setTheme(ws: Workspace, keyboardId: String, id: String?): Workspace {
        if (id != null && ws.themes.none { it.id == id }) throw Refusal("There is no theme '$id'")
        return update(ws, keyboardId) { it.copy(themeId = id) }
    }

    fun setBarSteady(ws: Workspace, keyboardId: String, steady: Boolean): Workspace {
        if (ObjectRef(Kind.KEYBOARD, keyboardId) in Packs.owned(ws))
            throw Refusal("This keyboard comes from an installed pack. Make a copy before changing its toolbar.")
        return update(ws, keyboardId) { it.copy(barSteady = steady) }
    }

    /** Keyboards whose dependency closure (the same one export uses, D34) includes [ref]: "Used by N keyboards". */
    fun keyboardsUsing(ws: Workspace, ref: ObjectRef): List<String> = usage(ws)[ref].orEmpty()

    /** For every object, the keyboards that use it: each keyboard's closure computed once, for a whole screen of labels. */
    fun usage(ws: Workspace): Map<ObjectRef, List<String>> {
        val out = LinkedHashMap<ObjectRef, MutableList<String>>()
        for (k in ws.keyboards) {
            val closure = KeyboardPackages.export(ws, k.id)?.workspace ?: continue
            References.objects(closure).forEach { (ref, _) -> out.getOrPut(ref) { mutableListOf() } += k.id }
        }
        return out
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    private fun keyboard(ws: Workspace, id: String) = ws.keyboards.firstOrNull { it.id == id } ?: throw Refusal("There is no keyboard '$id'")

    private fun update(ws: Workspace, id: String, change: (Keyboard) -> Keyboard): Workspace {
        keyboard(ws, id)
        return ws.copy(keyboards = ws.keyboards.map { if (it.id == id) change(it) else it })
    }

    private fun groupExists(ws: Workspace, id: String) = ws.groups.any { it.id == id } || ws.groupVariants.any { it.id == id }

    private fun groupName(ws: Workspace, id: String) = ws.groups.firstOrNull { it.id == id }?.name ?: ws.groupVariants.firstOrNull { it.id == id }?.name ?: id

    /** States that the objects reachable from [groupId] use and the keyboard doesn't declare: refused unless [declare]. */
    private fun withNeededStates(ws: Workspace, keyboardId: String, groupId: String, declare: Boolean): Workspace {
        val k = keyboard(ws, keyboardId)
        val probe = ws.copy(keyboards = ws.keyboards + Keyboard("probe-${k.id}".take(64), groupIds = listOf(groupId)))
        val needed = KeyboardPackages.export(probe, "probe-${k.id}".take(64))!!.workspace.states.map { it.id }.filter { it !in k.stateIds }
        if (needed.isEmpty()) return ws
        if (!declare) throw Refusal("'${groupName(ws, groupId)}' uses the state${if (needed.size == 1) "" else "s"} ${needed.joinToString(", ")}, " +
            "which this keyboard doesn't declare. Declare ${if (needed.size == 1) "it" else "them"} too?")
        return update(ws, keyboardId) { it.copy(stateIds = it.stateIds + needed) }
    }

    /** For each group of the keyboard, how many of its keys use [stateId] (in a variant condition or an action). */
    private fun stateUsers(ws: Workspace, keyboardId: String, stateId: String): Map<String, Int> {
        val closure = KeyboardPackages.export(ws, keyboardId)!!.workspace
        val stateRef = ObjectRef(Kind.STATE, stateId)
        val effects = closure.effects.associateBy { it.id }
        fun usesState(b: Button): Boolean = stateRef in References.referencesOf(b) ||
            References.referencesOf(b).any { it.kind == Kind.EFFECT && effects[it.id]?.let { e -> stateRef in References.referencesOf(e) } == true }
        val buttons = closure.buttons.associateBy { it.id }
        return closure.groups.associate { g -> g.id to g.placements.mapNotNull { buttons[it.buttonId] }.distinct().count(::usesState) }
            .filterValues { it > 0 }
    }
}
