package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/**
 * Authoring commands for [GroupVariant]s (D41): sparse per-key button replacements and trigger-binding overrides
 * layered on top of a depth-1 base [Group].
 *
 * Kept separate from [Editing] so `ConfigurationService` remains the sole bridge from `app.ui` to `:core`.
 */
object GroupVariantEditing {
    fun create(ws: Workspace, name: String, baseGroupId: String): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("A group variant needs a name")
        if (ws.groupVariants.any { it.id == baseGroupId }) {
            throw Refusal("A variant's base must be a group, not another variant")
        }
        if (ws.groups.none { it.id == baseGroupId }) throw Refusal("There is no group '$baseGroupId'")
        val taken = (ws.groups.map { it.id } + ws.groupVariants.map { it.id }).toSet()
        val id = uniqueId(slug(name, "variant"), taken)
        val created = GroupVariant(id = id, name = name.trim(), baseGroupId = baseGroupId, overrides = emptyList())
        return ws.copy(groupVariants = ws.groupVariants + created) to id
    }

    fun rename(ws: Workspace, variantId: String, name: String): Workspace {
        variant(ws, variantId)
        if (ObjectRef(Kind.GROUP, variantId) in Packs.owned(ws)) {
            throw Refusal("Make an editable copy of this pack's group first")
        }
        if (name.isBlank()) throw Refusal("A group variant needs a name")
        return update(ws, variantId) { it.copy(name = name.trim()) }
    }

    fun setButtonReplacement(
        ws: Workspace,
        variantId: String,
        buttonId: String,
        replaceWithButtonId: String?,
    ): Workspace {
        val v = variant(ws, variantId)
        if (ObjectRef(Kind.GROUP, variantId) in Packs.owned(ws)) {
            throw Refusal("Make an editable copy of this pack's group first")
        }
        val base = ws.groups.firstOrNull { it.id == v.baseGroupId }
            ?: throw Refusal("There is no group '${v.baseGroupId}'")
        if (base.placements.none { it.buttonId == buttonId }) {
            throw Refusal("Key '$buttonId' is not in '${base.name ?: base.id}'")
        }
        val target = replaceWithButtonId?.takeIf { it != buttonId }
        if (target != null && ws.buttons.none { it.id == target }) {
            throw Refusal("There is no key '$target'")
        }
        val cleaned = v.overrides.mapNotNull { o ->
            if (o.buttonId == buttonId && o.replaceWithButtonId != null) {
                if (o.trigger != null) o.copy(replaceWithButtonId = null) else null
            } else {
                o
            }
        }
        val nextOverrides = if (target != null) {
            listOf(VariantOverride(buttonId = buttonId, replaceWithButtonId = target)) + cleaned
        } else {
            cleaned
        }
        return update(ws, variantId) { it.copy(overrides = nextOverrides) }
    }

    fun setBindingOverride(
        ws: Workspace,
        variantId: String,
        buttonId: String,
        trigger: Trigger,
        effect: Effect?,
        stepDistanceDp: Float? = null,
    ): Workspace {
        val v = variant(ws, variantId)
        if (ObjectRef(Kind.GROUP, variantId) in Packs.owned(ws)) {
            throw Refusal("Make an editable copy of this pack's group first")
        }
        val base = ws.groups.firstOrNull { it.id == v.baseGroupId }
            ?: throw Refusal("There is no group '${v.baseGroupId}'")
        if (base.placements.none { it.buttonId == buttonId }) {
            throw Refusal("Key '$buttonId' is not in '${base.name ?: base.id}'")
        }
        var withEffect = ws
        val effectId = effect?.let { e -> Editing.effectIdFor(ws, e).let { (w, id) -> withEffect = w; id } }
        val cleaned = v.overrides.mapNotNull { o ->
            if (o.buttonId == buttonId && o.trigger == trigger) {
                if (o.replaceWithButtonId != null) o.copy(trigger = null, effectId = null, stepDistanceDp = null) else null
            } else {
                o
            }
        }
        val nextOverrides = if (effectId != null) {
            cleaned + VariantOverride(
                buttonId = buttonId,
                trigger = trigger,
                effectId = effectId,
                stepDistanceDp = stepDistanceDp,
            )
        } else {
            cleaned
        }
        return update(withEffect, variantId) { it.copy(overrides = nextOverrides) }
    }

    fun delete(ws: Workspace, variantId: String): Workspace {
        val v = variant(ws, variantId)
        val packObjects = Packs.owned(ws)
        if (ObjectRef(Kind.GROUP, variantId) in packObjects) {
            throw Refusal("This variant comes from an installed pack. Remove the pack before deleting it.")
        }
        ws.keyboards.firstOrNull { keyboard ->
            ObjectRef(Kind.KEYBOARD, keyboard.id) in packObjects &&
                (variantId in keyboard.groupIds || keyboard.toolbarGroupId == variantId)
        }?.let { keyboard ->
            throw Refusal("“${v.name ?: variantId}” is used by “${keyboard.name ?: keyboard.id}”, which is installed from a pack. Remove the pack before deleting this variant.")
        }
        ws.keyboards.firstOrNull { k -> k.groupIds.isNotEmpty() && k.groupIds.all { it == variantId } }?.let {
            throw Refusal("It is the only group in “${it.name ?: it.id}”. Add another group there first, or delete that keyboard.")
        }
        val buttonUsedEffects = ws.buttons.flatMap { b ->
            b.bindings.map { it.effectId } + b.stateVariants.flatMap { sv -> sv.bindings.orEmpty().map { it.effectId } }
        }.toSet()
        val otherVariantUsedEffects = ws.groupVariants.filter { it.id != variantId }
            .flatMap { gv -> gv.overrides.mapNotNull { it.effectId } }.toSet()
        val activeEffects = buttonUsedEffects + otherVariantUsedEffects
        ws.effects.filter { it.id in activeEffects }.firstOrNull { e ->
            (e is Effect.Navigate && e.groupId == variantId) || (e is Effect.ShowPopup && e.groupId == variantId)
        }?.let { e ->
            val key = ws.buttons.firstOrNull { b ->
                b.bindings.any { it.effectId == e.id } || b.stateVariants.any { sv -> sv.bindings.orEmpty().any { it.effectId == e.id } }
            }
            if (key != null) {
                throw Refusal("The key “${key.presentation.text ?: key.presentation.contentDescription ?: key.id}” goes to this variant. Change or delete that key first.")
            }
            val other = ws.groupVariants.first { gv -> gv.id != variantId && gv.overrides.any { it.effectId == e.id } }
            throw Refusal("The variant “${other.name ?: other.id}” goes to this variant. Change or delete that override first.")
        }
        val keyboards = ws.keyboards.map { k ->
            k.copy(
                groupIds = k.groupIds.filter { it != variantId },
                toolbarGroupId = k.toolbarGroupId.takeUnless { it == variantId },
            )
        }
        val after = ws.copy(
            keyboards = keyboards,
            groupVariants = ws.groupVariants.filter { it.id != variantId },
        )
        val cleaned = unusedEffectsRemoved(after, ws)
        return cleaned.copy(effects = cleaned.effects.filterNot { e ->
            (e is Effect.Navigate && e.groupId == variantId) || (e is Effect.ShowPopup && e.groupId == variantId)
        })
    }

    private fun unusedEffectsRemoved(after: Workspace, before: Workspace): Workspace {
        fun used(w: Workspace) = (
            w.buttons.flatMap { b -> b.bindings.map { it.effectId } + b.stateVariants.flatMap { sv -> sv.bindings.orEmpty().map { it.effectId } } } +
                w.groupVariants.flatMap { gv -> gv.overrides.mapNotNull { it.effectId } }
            ).toSet()
        val orphaned = used(before) - used(after)
        return after.copy(effects = after.effects.filter { it.id !in orphaned })
    }

    private fun variant(ws: Workspace, id: String): GroupVariant =
        ws.groupVariants.firstOrNull { it.id == id } ?: throw Refusal("There is no group variant '$id'")

    private fun update(ws: Workspace, id: String, change: (GroupVariant) -> GroupVariant): Workspace =
        ws.copy(groupVariants = ws.groupVariants.map { if (it.id == id) change(it) else it })

    private fun slug(name: String, fallback: String) = name.lowercase()
        .map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }
        .joinToString("")
        .trim('-')
        .replace(Regex("-+"), "-")
        .ifEmpty { fallback }
        .take(58)

    private fun uniqueId(base: String, taken: Set<String>) =
        generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
}
