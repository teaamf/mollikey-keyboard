package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/** One local occurrence, including its shared popup path, without copying a whole keyboard (D78). */
object KeyIsolation {
    data class Result(val workspace: Workspace, val buttonId: String, val groupId: String, val contextGroupId: String)

    fun forKeyboard(ws: Workspace, keyboardId: String, groupId: String, row: Int, column: Int): Result {
        val ix = WorkspaceIndex(ws)
        val keyboard = ix.keyboards[keyboardId] ?: throw Refusal("That keyboard no longer exists")
        if (ObjectRef(Kind.KEYBOARD, keyboardId) in Packs.owned(ws)) throw Refusal("Copy this pack's keyboard first")

        // Follow actual group instances, not a variant's base as an extra navigation destination.
        val groups = linkedMapOf<String, ResolvedGroup>()
        val edges = linkedMapOf<String, Set<String>>()
        val queue = ArrayDeque(keyboard.groupIds + listOfNotNull(keyboard.toolbarGroupId))
        fun destination(effect: Effect?) = when (effect) {
            is Effect.Navigate -> effect.groupId
            is Effect.ShowPopup -> effect.groupId
            else -> null
        }
        fun bindings(b: Button) = b.bindings + b.stateVariants.flatMap { it.bindings.orEmpty() }
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (id in groups) continue
            val resolved = ix.resolveGroup(id) ?: throw Refusal("A group can no longer be read")
            groups[id] = resolved
            val targets = resolved.group.placements.flatMap { p ->
                val b = ix.button(p.buttonId, resolved.derivedButtons) ?: throw Refusal("A key no longer exists")
                bindings(b).mapNotNull { destination(ix.effects[it.effectId]) }
            }.toSet()
            edges[id] = targets; queue.addAll(targets)
        }
        val target = groups[groupId] ?: throw Refusal("That group is not in this keyboard")
        val selectedIndex = target.group.placements.indexOfFirst { it.row == row && it.column == column }
        if (selectedIndex < 0) throw Refusal("That key no longer exists here")
        val selected = target.group.placements[selectedIndex]
        val source = ix.button(selected.buttonId, target.derivedButtons) ?: throw Refusal("That key no longer exists")

        val ancestors = linkedSetOf(groupId)
        do {
            val size = ancestors.size
            edges.forEach { (id, children) -> if (children.any { it in ancestors }) ancestors += id }
        } while (ancestors.size != size)

        val taken = References.objects(ws).groupBy({ it.first.kind }, { it.first.id }).mapValues { it.value.toMutableSet() }.toMutableMap()
        // Groups and variants share an id namespace.
        val groupNames = (ws.groups.map { it.id } + ws.groupVariants.map { it.id }).toMutableSet()
        fun fresh(kind: Kind, id: String): String {
            val used = if (kind == Kind.GROUP) groupNames else taken.getOrPut(kind) { mutableSetOf() }
            val base = ("local-" + id.substringBefore('@').removePrefix("local-")).take(54)
            return (sequenceOf(base) + generateSequence(2) { it + 1 }.map { "$base-$it" }).first { used.add(it) }
        }
        val localGroups = ancestors.associateWith { fresh(Kind.GROUP, it) }
        val newEffects = mutableListOf<Effect>()
        val newButtons = mutableListOf<Button>()
        val redirected = mutableMapOf<String, String>()
        val groupRefs = References.Mapper { kind, id -> if (kind == Kind.GROUP) localGroups[id] ?: id else id }
        fun copyEffect(id: String): String {
            val e = ix.effects[id] ?: throw Refusal("An action no longer exists")
            val newId = fresh(Kind.EFFECT, id)
            val ids = References.Mapper { kind, old -> if (kind == Kind.EFFECT && old == id) newId else old }
            newEffects += References.rewriteObject(e, ids, groupRefs) as Effect
            return newId
        }
        fun redirectedEffect(id: String) = redirected.getOrPut(id) { copyEffect(id) }
        fun copyButton(b: Button): Button {
            val id = fresh(Kind.BUTTON, b.id)
            val effects = bindings(b).map { it.effectId }.distinct().associateWith { copyEffect(it) }
            val refs = References.Mapper { kind, old -> if (kind == Kind.EFFECT) effects[old] ?: old else old }
            return (References.rewriteObject(b, References.Mapper { kind, old -> if (kind == Kind.BUTTON) id else old }, refs) as Button)
                .copy(name = null).also { newButtons += it }
        }
        val ownKey = copyButton(source)
        val sourceVariant = ix.groupVariants[groupId]
        val sourceBase = ix.groups[sourceVariant?.baseGroupId ?: groupId] ?: throw Refusal("The base group no longer exists")
        val baseId = fresh(Kind.GROUP, sourceBase.id)
        val localBase = sourceBase.copy(id = baseId, placements = sourceBase.placements.mapIndexed { index, p ->
            if (index == selectedIndex) p.copy(buttonId = ownKey.id) else p
        })

        val variants = ancestors.map { id ->
            val resolved = groups.getValue(id)
            val original = ix.groupVariants[id]
            val base = if (id == groupId) localBase else ix.groups[original?.baseGroupId ?: id]!!
            val present = base.placements.map { it.buttonId }.toSet()
            val overrides = original?.overrides.orEmpty().filter { it.buttonId in present }.toMutableList()
            base.placements.map { it.buttonId }.distinct().forEach { baseButtonId ->
                if (baseButtonId == ownKey.id) return@forEach
                val index = base.placements.indexOfFirst { it.buttonId == baseButtonId }
                val b = ix.button(resolved.group.placements[index].buttonId, resolved.derivedButtons)!!
                fun changes(binding: Binding) = destination(ix.effects[binding.effectId])?.let { it in localGroups } == true
                if (b.stateVariants.any { it.bindings.orEmpty().any(::changes) }) {
                    // A conditional link needs its own complete binding set. Ordinary navigation buttons stay shared.
                    val copy = copyButton(b)
                    overrides.removeAll { it.buttonId == baseButtonId }
                    overrides += VariantOverride(baseButtonId, replaceWithButtonId = copy.id)
                } else b.bindings.filter(::changes).forEach { binding ->
                    val explicitDistance = overrides.lastOrNull {
                        it.buttonId == baseButtonId && it.trigger == binding.trigger && it.stepDistanceDp != null
                    }?.stepDistanceDp
                    overrides.removeAll { it.buttonId == baseButtonId && it.trigger == binding.trigger }
                    overrides += VariantOverride(baseButtonId, trigger = binding.trigger, effectId = redirectedEffect(binding.effectId),
                        stepDistanceDp = explicitDistance)
                }
            }
            GroupVariant(localGroups.getValue(id), resolved.group.name, base.id, overrides)
        }
        val next = ws.copy(
            groups = ws.groups + localBase, groupVariants = ws.groupVariants + variants,
            buttons = ws.buttons + newButtons, effects = ws.effects + newEffects,
            keyboards = ws.keyboards.map { k -> if (k.id != keyboardId) k else k.copy(
                groupIds = k.groupIds.map { localGroups[it] ?: it },
                toolbarGroupId = k.toolbarGroupId?.let { localGroups[it] ?: it },
            ) },
        )
        return Result(next, ownKey.id, baseId, localGroups.getValue(groupId))
    }
}
