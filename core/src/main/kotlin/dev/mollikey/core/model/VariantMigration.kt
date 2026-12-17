package dev.mollikey.core.model

/**
 * Upgrade of configurations written before D35 (D42). Then, state variants were ordered: the first matching variant
 * supplied each field. Since D35 they are order-free, and co-applicable variants may not disagree (VAL-025), so an
 * older draft or activated configuration with such an overlap stopped validating after an update. One was the
 * built-in Shift key itself, so a draft saved by an older version locked users out of the editor.
 *
 * This rewrites exactly the conflicting pairs into order-free variants with the same meaning they had under the old
 * rule (the earlier variant wins a field both set), and leaves everything else alone. It is decided from content,
 * not from a version number (the schema version was never raised), and is idempotent: valid configurations are unchanged.
 */
object VariantMigration {
    internal fun hasConflicts(ws: Workspace): Boolean = ws.buttons.any { firstConflict(it.stateVariants) != null }

    /** The migrated workspace and a note per changed key, for the author. */
    fun migrate(ws: Workspace): Pair<Workspace, List<String>> {
        val notes = mutableListOf<String>()
        val states = ws.states.associateBy { it.id }
        val buttons = ws.buttons.map { b ->
            val fixed = resolve(b.stateVariants, states)
            if (fixed == b.stateVariants) b
            else b.also { notes += "Key '${it.presentation.spokenLabel ?: it.id}': state variants from an older version were made order-free (same behaviour)" }
                .copy(stateVariants = fixed)
        }
        return ws.copy(buttons = buttons) to notes
    }

    private fun resolve(input: List<StateVariant>, states: Map<String, StateDef>): List<StateVariant> {
        var vs = input
        repeat(64) {                                  // splitting only narrows variants, so this settles quickly
            val pair = firstConflict(vs) ?: return vs
            val (i, j) = pair
            val a = vs[i]; val b = vs[j]
            // The states the earlier variant requires and the later one doesn't constrain: b applies without a exactly
            // when one of them differs. Split b disjointly: for each such condition in turn, "the earlier ones hold, this
            // one has another value" keeps all of b; "all of them hold" keeps b minus the fields a won.
            val missing = a.conditions.filter { c -> b.conditions.none { it.stateId == c.stateId } && states[c.stateId] != null }
            val replacement = mutableListOf<StateVariant>()
            for ((k, c) in missing.withIndex()) {
                val held = missing.subList(0, k)
                states.getValue(c.stateId).values.filter { it != c.value }.forEach { v ->
                    replacement += b.copy(andWhen = b.andWhen + held + StateCondition(c.stateId, v))
                }
            }
            without(b, a)?.let { replacement += it.copy(andWhen = it.andWhen + missing) }
            vs = vs.subList(0, j) + replacement + vs.subList(j + 1, vs.size)
        }
        return vs
    }

    /** The first pair (earlier, later) that can apply together and sets a field differently. */
    private fun firstConflict(vs: List<StateVariant>): Pair<Int, Int>? {
        for (i in vs.indices) for (j in i + 1 until vs.size) if (vs[i].overlaps(vs[j]) && conflicts(vs[i], vs[j])) return i to j
        return null
    }

    private fun conflicts(a: StateVariant, b: StateVariant): Boolean {
        val pa = a.presentation; val pb = b.presentation
        if (pa != null && pb != null) {
            fun differ(x: String?, y: String?) = x != null && y != null && x != y
            if (differ(pa.text, pb.text) || differ(pa.iconAssetId, pb.iconAssetId) || differ(pa.imageAssetId, pb.imageAssetId) ||
                differ(pa.contentDescription, pb.contentDescription)) return true
        }
        val ba = a.bindings.orEmpty().associate { it.trigger to it.effectId }
        if (b.bindings.orEmpty().any { bb -> ba[bb.trigger]?.let { it != bb.effectId } == true }) return true
        return a.styleOverride != null && b.styleOverride != null && a.styleOverride != b.styleOverride
    }

    /** [b] without the fields [a] also sets (a won those); null when nothing is left. */
    private fun without(b: StateVariant, a: StateVariant): StateVariant? {
        val pa = a.presentation
        val p = b.presentation?.let { pb ->
            Presentation(
                text = pb.text.takeIf { pa?.text == null }, iconAssetId = pb.iconAssetId.takeIf { pa?.iconAssetId == null },
                imageAssetId = pb.imageAssetId.takeIf { pa?.imageAssetId == null }, contentDescription = pb.contentDescription.takeIf { pa?.contentDescription == null },
            ).takeIf { it != Presentation() }
        }
        val taken = a.bindings.orEmpty().map { it.trigger }.toSet()
        val bindings = b.bindings?.filter { it.trigger !in taken }?.takeIf { it.isNotEmpty() }
        val style = b.styleOverride.takeIf { a.styleOverride == null }
        return if (p == null && bindings == null && style == null) null else b.copy(presentation = p, bindings = bindings, styleOverride = style)
    }
}
