package dev.mollikey.core.model

/** Id lookups and variant resolution (REL-005). Duplicate ids keep the first occurrence; the validator reports the rest. */
class WorkspaceIndex(val ws: Workspace) {
    val keyboards = ws.keyboards.associateByFirst { it.id }
    val groups = ws.groups.associateByFirst { it.id }
    val groupVariants = ws.groupVariants.associateByFirst { it.id }
    val layouts = ws.layouts.associateByFirst { it.id }
    val buttons = ws.buttons.associateByFirst { it.id }
    val effects = ws.effects.associateByFirst { it.id }
    val states = ws.states.associateByFirst { it.id }
    val assets = ws.assets.associateByFirst { it.id }
    val feedbackProfiles = ws.feedbackProfiles.associateByFirst { it.id }
    val styleProfiles = ws.styleProfiles.associateByFirst { it.id }
    val themes = ws.themes.associateByFirst { it.id }
    val payloads = ws.payloads.associateByFirst { it.id }
    val deliveryPolicies = ws.deliveryPolicies.associateByFirst { it.id }
    val languageProfiles = ws.languageProfiles.associateByFirst { it.id }
    val writingSystems = ws.writingSystems.associateByFirst { it.id }

    /** A group id may name a Group or a GroupVariant. */
    fun isGroupLike(id: String) = id in groups || id in groupVariants

    /**
     * Resolve a Group or GroupVariant to a concrete group plus any derived buttons.
     * Returns null when the id or the variant base is unresolved; validation reports why.
     */
    fun resolveGroup(id: String): ResolvedGroup? {
        groups[id]?.let { return ResolvedGroup(it, emptyMap()) }
        val v = groupVariants[id] ?: return null
        val base = groups[v.baseGroupId] ?: return null
        val derived = LinkedHashMap<String, Button>()
        // Replacements first, so a binding override on the same button derives from the replacement, in any order.
        val replace = HashMap<String, String>()
        for (o in v.overrides) if (o.replaceWithButtonId != null) replace[o.buttonId] = o.replaceWithButtonId
        for (o in v.overrides) {
            if (o.trigger != null && o.effectId != null) {
                val derivedId = "${o.buttonId}@${v.id}"
                val src = derived[derivedId] ?: buttons[replace[o.buttonId] ?: o.buttonId] ?: continue
                val distance = o.stepDistanceDp ?: src.bindings.firstOrNull { it.trigger == o.trigger }?.stepDistanceDp
                val newBindings = src.bindings.filter { it.trigger != o.trigger } + Binding(o.trigger, o.effectId, distance)
                derived[derivedId] = src.copy(id = derivedId, bindings = newBindings)
                replace[o.buttonId] = derivedId
            }
        }
        val placements = base.placements.map { p -> replace[p.buttonId]?.let { p.copy(buttonId = it) } ?: p }
        return ResolvedGroup(base.copy(id = v.id, name = v.name ?: base.name, placements = placements), derived)
    }

    fun button(id: String, derived: Map<String, Button>): Button? = derived[id] ?: buttons[id]
}

data class ResolvedGroup(val group: Group, val derivedButtons: Map<String, Button>)

private inline fun <T> List<T>.associateByFirst(key: (T) -> String): Map<String, T> {
    val m = LinkedHashMap<String, T>()
    for (e in this) m.putIfAbsent(key(e), e)
    return m
}
