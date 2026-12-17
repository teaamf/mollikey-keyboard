package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/**
 * "Make a copy" (D46, D57): optional for built-ins, which are changed in place; how a pack's object is changed. A copy is the
 * object and the structure beneath it (its groups, their layouts, keys and the actions those keys perform), every
 * piece under a fresh id with every reference between them rewritten. Shared resources (states, themes, styles,
 * feedback, languages, pictures and sounds, phrases) are not copied: the copy uses the same ones.
 */
object Copying {
    private val structural = setOf(Kind.KEYBOARD, Kind.GROUP, Kind.LAYOUT, Kind.BUTTON, Kind.EFFECT)

    /** A keyboard with its own copies of all its groups (navigation and pop-up groups included) and their keys. */
    fun copyKeyboard(ws: Workspace, keyboardId: String, name: String): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("A keyboard needs a name")
        if (ws.keyboards.none { it.id == keyboardId }) throw Refusal("There is no keyboard '$keyboardId'")
        val (w, ids) = copy(ws, ObjectRef(Kind.KEYBOARD, keyboardId)) { from, to -> !(from is Effect.SetKeyboard && to.kind == Kind.KEYBOARD) }
        val id = ids.getValue(ObjectRef(Kind.KEYBOARD, keyboardId))
        return w.copy(keyboards = w.keyboards.map { if (it.id == id) it.copy(name = name.trim()) else it }) to id
    }

    /**
     * A group with its own keys and pop-ups. Keys that go to *other* groups still go to the originals: a group is a
     * part, and its neighbours are the keyboard's business.
     */
    fun copyGroup(ws: Workspace, groupId: String): Pair<Workspace, String> {
        if (ws.groups.none { it.id == groupId }) throw Refusal("There is no group '$groupId'")
        val (w, ids) = copy(ws, ObjectRef(Kind.GROUP, groupId)) { from, to -> !(from is Effect.Navigate && to.kind == Kind.GROUP) }
        return w to ids.getValue(ObjectRef(Kind.GROUP, groupId))
    }

    /** A key with its own actions; groups it goes to or pops up stay the originals. */
    fun copyKey(ws: Workspace, buttonId: String): Pair<Workspace, String> {
        if (ws.buttons.none { it.id == buttonId }) throw Refusal("There is no key '$buttonId'")
        val (w, ids) = copy(ws, ObjectRef(Kind.BUTTON, buttonId)) { _, to -> to.kind == Kind.BUTTON || to.kind == Kind.EFFECT }
        return w to ids.getValue(ObjectRef(Kind.BUTTON, buttonId))
    }

    /** Copy [root] and the structural objects reachable from it along edges [follow] allows. Returns old→new ids. */
    private fun copy(ws: Workspace, root: ObjectRef, follow: (from: Any, to: ObjectRef) -> Boolean): Pair<Workspace, Map<ObjectRef, String>> {
        val index = References.objects(ws).associate { it.first to it.second }
        val take = LinkedHashSet<ObjectRef>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val ref = queue.removeFirst()
            if (ref.kind !in structural || !take.add(ref)) continue
            val obj = index[ref] ?: continue
            References.referencesOf(obj).filter { it.kind in structural && follow(obj, it) }.forEach { queue += it }
        }
        val taken = HashMap<Kind, MutableSet<String>>()
        index.keys.forEach { taken.getOrPut(it.kind) { mutableSetOf() } += it.id }
        val renamed = take.associateWith { ref ->
            val used = taken.getOrPut(ref.kind) { mutableSetOf() }
            val base = "my-" + ref.id.removePrefix("my-").take(54)
            (sequenceOf(base) + generateSequence(2) { it + 1 }.map { "$base-$it" }).first { it !in used }.also { used += it }
        }
        val refs = References.Mapper { kind, id -> renamed[ObjectRef(kind, id)] ?: id }
        fun keep(kind: Kind, id: String) = ObjectRef(kind, id) in take
        val part = Workspace(
            keyboards = ws.keyboards.filter { keep(Kind.KEYBOARD, it.id) }, groups = ws.groups.filter { keep(Kind.GROUP, it.id) },
            groupVariants = ws.groupVariants.filter { keep(Kind.GROUP, it.id) }, layouts = ws.layouts.filter { keep(Kind.LAYOUT, it.id) },
            buttons = ws.buttons.filter { keep(Kind.BUTTON, it.id) }, effects = ws.effects.filter { keep(Kind.EFFECT, it.id) },
        )
        val copied = References.rewrite(part, refs, refs)
        return ws.copy(
            keyboards = ws.keyboards + copied.keyboards, groups = ws.groups + copied.groups, groupVariants = ws.groupVariants + copied.groupVariants,
            layouts = ws.layouts + copied.layouts, buttons = ws.buttons + copied.buttons, effects = ws.effects + copied.effects,
        ) to renamed
    }
}

/**
 * Deleting your own keys, groups and keyboards (D46). Each refuses, with the reason in plain words, what would leave
 * the configuration unusable: a group with no keys, a keyboard with no groups, or keys that go to a deleted group.
 * Nothing else is removed silently: a deleted key leaves the groups it was in, a deleted group leaves its keyboards.
 */
object Deleting {
    fun deleteKey(ws: Workspace, buttonId: String): Workspace {
        if (ws.buttons.none { it.id == buttonId }) throw Refusal("There is no key '$buttonId'")
        ws.groups.firstOrNull { g -> g.placements.isNotEmpty() && g.placements.all { it.buttonId == buttonId } }?.let {
            throw Refusal("It is the only key in “${it.name ?: it.id}”. Add another key there first, or delete that group.")
        }
        val groups = ws.groups.map { g -> g.copy(placements = g.placements.filter { it.buttonId != buttonId }) }
        val variants = ws.groupVariants.map { v -> v.copy(overrides = v.overrides.filter { it.buttonId != buttonId && it.replaceWithButtonId != buttonId }) }
        return unusedEffectsRemoved(ws.copy(buttons = ws.buttons.filter { it.id != buttonId }, groups = groups, groupVariants = variants), ws)
    }

    fun deleteGroup(ws: Workspace, groupId: String): Workspace {
        val g = ws.groups.firstOrNull { it.id == groupId } ?: throw Refusal("There is no group '$groupId'")
        val variants = ws.groupVariants.filter { it.baseGroupId == groupId }.map { it.id }.toSet()
        val gone = variants + groupId
        val packObjects = Packs.owned(ws)
        ws.keyboards.firstOrNull { keyboard ->
            ObjectRef(Kind.KEYBOARD, keyboard.id) in packObjects &&
                (keyboard.groupIds.any { it in gone } || keyboard.toolbarGroupId in gone)
        }?.let { keyboard ->
            throw Refusal("“${g.name ?: groupId}” is used by “${keyboard.name ?: keyboard.id}”, which is installed from a pack. Remove the pack before deleting this group.")
        }
        if (gone.any { ObjectRef(Kind.GROUP, it) in packObjects })
            throw Refusal("This group or one of its variants comes from an installed pack. Remove the pack before deleting it.")
        ws.keyboards.firstOrNull { k -> k.groupIds.isNotEmpty() && k.groupIds.all { it in gone } }?.let {
            throw Refusal("It is the only group in “${it.name ?: it.id}”. Add another group there first, or delete that keyboard.")
        }
        val usedEffects = ws.buttons.flatMap { b -> b.bindings.map { it.effectId } + b.stateVariants.flatMap { v -> v.bindings.orEmpty().map { it.effectId } } }.toSet()
        ws.effects.filter { it.id in usedEffects }.firstOrNull { e -> (e is Effect.Navigate && e.groupId in gone) || (e is Effect.ShowPopup && e.groupId in gone) }?.let { e ->
            val key = ws.buttons.first { b -> b.bindings.any { it.effectId == e.id } || b.stateVariants.any { v -> v.bindings.orEmpty().any { it.effectId == e.id } } }
            throw Refusal("The key “${key.presentation.text ?: key.presentation.contentDescription ?: key.id}” goes to this group. Change or delete that key first.")
        }
        val keyboards = ws.keyboards.map { k ->
            k.copy(groupIds = k.groupIds.filter { it !in gone }, toolbarGroupId = k.toolbarGroupId.takeUnless { it in gone })
        }
        val keepLayout = ObjectRef(Kind.LAYOUT, g.layoutId) in packObjects ||
            ws.groups.any { it.id != groupId && it.layoutId == g.layoutId }
        return ws.copy(keyboards = keyboards, groups = ws.groups.filter { it.id != groupId }, groupVariants = ws.groupVariants.filter { it.id !in variants },
            layouts = if (keepLayout) ws.layouts else ws.layouts.filter { it.id != g.layoutId })
    }

    /**
     * Delete a keyboard. With [alsoUnused], the structure it leaves unreferenced goes too ([unusedAfterDeleting]):
     * a deleted copy leaves no orphans behind, and nothing anything else still refers to is touched.
     */
    fun deleteKeyboard(ws: Workspace, keyboardId: String, alsoUnused: Boolean = false, builtIn: Set<ObjectRef> = emptySet()): Workspace {
        if (ws.keyboards.none { it.id == keyboardId }) throw Refusal("There is no keyboard '$keyboardId'")
        if (ws.keyboards.size == 1) throw Refusal("It is the only keyboard. Make another one first.")
        val gone = if (alsoUnused) unusedAfterDeleting(ws, keyboardId, builtIn) else emptySet()
        fun keep(kind: Kind, id: String) = ObjectRef(kind, id) !in gone
        val remainingButtons = ws.buttons.filter { keep(Kind.BUTTON, it.id) }
        val remainingGroupVariants = ws.groupVariants.filter { keep(Kind.GROUP, it.id) }
        val usedEffects = (remainingButtons.flatMap { b ->
            b.bindings.map { it.effectId } + b.stateVariants.flatMap { v -> v.bindings.orEmpty().map { it.effectId } }
        } + remainingGroupVariants.flatMap { v -> v.overrides.mapNotNull { it.effectId } }).toSet()
        ws.effects.firstOrNull { keep(Kind.EFFECT, it.id) && it.id in usedEffects && it is Effect.SetKeyboard && it.keyboardId == keyboardId }?.let { e ->
            val key = remainingButtons.firstOrNull { b ->
                b.bindings.any { it.effectId == e.id } || b.stateVariants.any { v -> v.bindings.orEmpty().any { it.effectId == e.id } }
            }
            val name = key?.let { it.presentation.text ?: it.presentation.contentDescription ?: it.id } ?: e.id
            throw Refusal("The key “$name” switches to this keyboard. Change or delete that key first.")
        }
        return ws.copy(keyboards = ws.keyboards.filter { it.id != keyboardId },
            groups = ws.groups.filter { keep(Kind.GROUP, it.id) }, groupVariants = ws.groupVariants.filter { keep(Kind.GROUP, it.id) },
            layouts = ws.layouts.filter { keep(Kind.LAYOUT, it.id) }, buttons = ws.buttons.filter { keep(Kind.BUTTON, it.id) },
            effects = ws.effects.filter { keep(Kind.EFFECT, it.id) })
    }

    /**
     * What deleting [keyboardId] would leave unused: garbage collection by reference, not by origin (D46). The
     * candidates are the structure the keyboard reaches (groups, grids, keys and their actions, through every
     * reference [References] knows, so a new reference kind is covered without changing this); a candidate goes only
     * when no object that stays refers to it, repeated until nothing changes. A group made for this keyboard that
     * another keyboard, or a key elsewhere, now uses therefore stays. Library things (pictures and sounds, phrases,
     * styles, feedback, languages, states) and [builtIn] objects are never candidates.
     */
    fun unusedAfterDeleting(ws: Workspace, keyboardId: String, builtIn: Set<ObjectRef> = emptySet()): Set<ObjectRef> {
        val self = ObjectRef(Kind.KEYBOARD, keyboardId)
        val objects = References.objects(ws)
        val refs = objects.groupBy({ it.first }, { References.referencesOf(it.second) }).mapValues { (_, l) -> l.flatten() }
        val reached = LinkedHashSet<ObjectRef>()
        val queue = ArrayDeque(refs[self].orEmpty())
        while (queue.isNotEmpty()) {
            val r = queue.removeFirst()
            if (r.kind !in removable || r in builtIn || !reached.add(r)) continue
            queue += refs[r].orEmpty()
        }
        var gone: Set<ObjectRef> = reached
        while (true) {
            val stillReferenced = refs.filterKeys { it != self && it !in gone }.values.flatten().toSet()
            val next = gone - stillReferenced
            if (next == gone) return gone
            gone = next
        }
    }

    private val removable = setOf(Kind.GROUP, Kind.LAYOUT, Kind.BUTTON, Kind.EFFECT)

    /** Actions no key performs any more after a deletion (only those the deletion orphaned). */
    private fun unusedEffectsRemoved(after: Workspace, before: Workspace): Workspace {
        fun used(w: Workspace) = (w.buttons.flatMap { b -> b.bindings.map { it.effectId } + b.stateVariants.flatMap { v -> v.bindings.orEmpty().map { it.effectId } } } +
            w.groupVariants.flatMap { v -> v.overrides.mapNotNull { it.effectId } }).toSet()
        val orphaned = used(before) - used(after)
        return after.copy(effects = after.effects.filter { it.id !in orphaned })
    }
}

/** Ways between groups (D46): a keyboard's group that no key reaches is a dead end, and offering the keys fixes it. */
object Wayfinding {
    /** Groups of [keyboardId] that no key in the keyboard opens (its first group is always reachable). */
    fun unreachableGroups(ws: Workspace, keyboardId: String): List<String> {
        val k = ws.keyboards.firstOrNull { it.id == keyboardId } ?: return emptyList()
        val effects = ws.effects.associateBy { it.id }
        val buttons = ws.buttons.associateBy { it.id }
        fun placementsOf(g: String) = ws.groups.firstOrNull { it.id == g }?.placements
            ?: ws.groupVariants.firstOrNull { it.id == g }?.let { v -> ws.groups.firstOrNull { it.id == v.baseGroupId }?.placements }.orEmpty()
        val seen = mutableSetOf(k.groupIds.first())
        val queue = ArrayDeque(listOf(k.groupIds.first()))
        while (queue.isNotEmpty()) {
            val g = queue.removeFirst()
            placementsOf(g).mapNotNull { buttons[it.buttonId] }.flatMap { b -> b.bindings.map { it.effectId } + b.stateVariants.flatMap { v -> v.bindings.orEmpty().map { it.effectId } } }
                .mapNotNull { effects[it] }.forEach { e ->
                    val to = when (e) { is Effect.Navigate -> e.groupId; is Effect.ShowPopup -> e.groupId; else -> null }
                    if (to != null && seen.add(to)) queue += to
                }
        }
        return k.groupIds.filter { it !in seen }
    }

    /**
     * A key in the keyboard's first group that opens [groupId], and a “‹ Back” key in [groupId] that returns, each in
     * the first free cell. A full first group with its own grid gets one more row; a full shared grid is refused.
     */
    fun addWayThereAndBack(ws: Workspace, keyboardId: String, groupId: String): Workspace {
        val k = ws.keyboards.firstOrNull { it.id == keyboardId } ?: throw Refusal("There is no keyboard '$keyboardId'")
        val start = k.groupIds.first()
        if (start == groupId) throw Refusal("This is where the keyboard opens already")
        val name = ws.groups.firstOrNull { it.id == groupId }?.name ?: groupId
        // A full first group whose grid is its own gets one more row for the key (a good default); a shared grid isn't
        // grown behind the author's back, since that would change the other groups using it.
        var w0 = ws
        val there = GroupEditing.firstFreeCell(ws, start) ?: run {
            val g = ws.groups.firstOrNull { it.id == start } ?: throw Refusal("“$start” can't take keys")
            val layout = ws.layouts.first { it.id == g.layoutId }
            if (ws.groups.count { it.layoutId == layout.id } > 1) throw Refusal("“${g.name ?: start}” is full and its grid is shared. Make it bigger first.")
            w0 = GroupEditing.resizeLayout(ws, layout.id, layout.rows + 1, layout.columns)
            layout.rows to 0
        }
        var (w, _) = CreationFlows.newKeyAt(w0, name, KeyAction.GoTo(groupId), start, there.first, there.second)
        GroupEditing.firstFreeCell(w, groupId)?.let { back ->
            val (w2, backId) = ButtonEditing.createButton(w, "‹ Back")
            w = GroupEditing.addPlacement(Editing.setInteractionBinding(w2, backId, Trigger.TAP, Effect.NavigateHome("")), groupId, backId, back.first, back.second)
        }
        return w
    }
}
