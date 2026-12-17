package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/**
 * States and state variants (visual editor slice 5), kept strictly apart:
 * - a State definition says which values exist and how long one lives (STICKY, or ONE_SHOT with a reset value);
 * - a state variant says what differs on a key while its conditions hold, overriding only what it sets (D35);
 * - the current value is runtime state, never configuration.
 * Nothing here is specific to Shift or Caps lock. Variants on a shared key never declare states on other keyboards:
 * if a keyboard that reaches the key doesn't declare the state, the edit is refused, naming the keyboards.
 */
object StateEditing {
    // --- State definitions -----------------------------------------------------------------------------------------

    fun createState(ws: Workspace, id: String, values: List<String>, initial: String, lifetime: StateLifetime, resetValue: String?): Pair<Workspace, String> {
        if (!Regex("[a-z0-9][a-z0-9._-]{0,63}").matches(id)) throw Refusal("A state id uses lowercase letters, digits, '.', '_' or '-'")
        if (ws.states.any { it.id == id }) throw Refusal("There is already a state '$id'")
        return ws.copy(states = ws.states + checked(StateDef(id, values, initial, lifetime, resetValue))) to id
    }

    fun setInitial(ws: Workspace, stateId: String, value: String): Workspace = update(ws, stateId) { checked(it.copy(initial = value)) }

    /** STICKY keeps a value until an Effect changes it; ONE_SHOT returns to [resetValue] (default: initial) after content. */
    fun setLifetime(ws: Workspace, stateId: String, lifetime: StateLifetime, resetValue: String?): Workspace =
        update(ws, stateId) { checked(it.copy(lifetime = lifetime, resetValue = if (lifetime == StateLifetime.STICKY) null else resetValue)) }

    fun addValue(ws: Workspace, stateId: String, value: String): Workspace = update(ws, stateId) { s ->
        if (value in s.values) throw Refusal("'$value' is already a value of '$stateId'")
        checked(s.copy(values = s.values + value))
    }

    // --- Variants ----------------------------------------------------------------------------------------------------

    /** Append a new sparse row. Normal compile-before-save validation refuses conflicting simultaneous payloads. */
    fun addVariant(ws: Workspace, buttonId: String, variant: StateVariant): Workspace {
        val b = checkedConditions(ws, buttonId, variant.conditions)
        if ((variant.presentation == null || variant.presentation == Presentation()) && variant.bindings.isNullOrEmpty() &&
            (variant.styleOverride == null || variant.styleOverride == StyleProperties()))
            throw Refusal("A variant needs something to show or do differently")
        return ws.copy(buttons = ws.buttons.map { if (it.id == buttonId) it.copy(stateVariants = b.stateVariants + variant) else it })
    }

    /** Move an existing variant to a new conjunction, keeping its payload and position in the author's list. */
    fun setVariantConditions(ws: Workspace, buttonId: String, conditions: List<StateCondition>, newConditions: List<StateCondition>,
                             variantIndex: Int? = null, expectedVariant: StateVariant? = null): Workspace {
        val b = checkedConditions(ws, buttonId, newConditions)
        val index = selectedIndex(b, conditions, variantIndex, expectedVariant)!!
        val existing = b.stateVariants[index]
        if (same(existing.conditions, newConditions)) return ws
        if (b.stateVariants.withIndex().any { (i, v) -> i != index && same(v.conditions, newConditions) })
            throw Refusal("This key already has a variant for ${describe(newConditions)}")
        val changed = existing.copy(condition = newConditions.first(), andWhen = newConditions.drop(1))
        return ws.copy(buttons = ws.buttons.map { button ->
            if (button.id != buttonId) button else button.copy(stateVariants = button.stateVariants.mapIndexed { i, v -> if (i == index) changed else v })
        })
    }

    /** Sparse presentation for a variant: null fields are inherited from the key's base presentation. */
    fun setVariantPresentation(ws: Workspace, buttonId: String, conditions: List<StateCondition>, text: String?, icon: String?, image: String?, description: String?,
                               variantIndex: Int? = null, expectedVariant: StateVariant? = null): Workspace {
        fun clean(s: String?) = s?.takeIf { it.isNotEmpty() }
        return updateVariant(ws, buttonId, conditions, variantIndex, expectedVariant) { variant ->
            // Like the base presentation command, changing words/media keeps the separately authored symbol.
            val p = Presentation(clean(text), clean(icon), clean(image), clean(description), variant.presentation?.symbol)
                .takeIf { it != Presentation() }
            variant.copy(presentation = p)
        }
    }

    /** Symbol shown in this variant instead of its words, or null to show its words again. */
    fun setVariantSymbol(ws: Workspace, buttonId: String, conditions: List<StateCondition>, symbol: String?,
                         variantIndex: Int? = null, expectedVariant: StateVariant? = null): Workspace {
        if (symbol != null && !KeySymbols.isKnown(symbol)) throw Refusal("There is no symbol '$symbol'")
        return updateVariant(ws, buttonId, conditions, variantIndex, expectedVariant) { variant ->
            val p = (variant.presentation ?: Presentation()).copy(symbol = symbol).takeIf { it != Presentation() }
            variant.copy(presentation = p)
        }
    }

    /** What [trigger] does in the variant; null inherits the key's base action for that trigger again. */
    fun setVariantBinding(ws: Workspace, buttonId: String, conditions: List<StateCondition>, trigger: Trigger, effect: Effect?,
                          variantIndex: Int? = null, expectedVariant: StateVariant? = null, stepDistanceDp: Float? = null): Workspace {
        var next = ws
        val effectId = effect?.let { e -> Editing.effectIdFor(ws, e).also { (w, _) -> next = w }.second }
        return updateVariant(next, buttonId, conditions, variantIndex, expectedVariant) { v ->
            val kept = v.bindings.orEmpty().filter { it.trigger != trigger }
            v.copy(bindings = (kept + listOfNotNull(effectId?.let { Binding(trigger, it, stepDistanceDp) })).takeIf { it.isNotEmpty() })
        }
    }

    /** Sparse style for the variant's normal look; null removes it. */
    fun setVariantStyleOverride(ws: Workspace, buttonId: String, conditions: List<StateCondition>, override: StyleProperties?,
                                variantIndex: Int? = null, expectedVariant: StateVariant? = null): Workspace =
        updateVariant(ws, buttonId, conditions, variantIndex, expectedVariant) { it.copy(styleOverride = override?.takeIf { o -> o != StyleProperties() }) }

    fun removeVariant(ws: Workspace, buttonId: String, conditions: List<StateCondition>,
                      variantIndex: Int? = null, expectedVariant: StateVariant? = null): Workspace {
        val b = button(ws, buttonId)
        val index = selectedIndex(b, conditions, variantIndex, expectedVariant)!!
        return ws.copy(buttons = ws.buttons.map { if (it.id == buttonId) it.copy(stateVariants = it.stateVariants.filterIndexed { i, _ -> i != index }) else it })
    }

    // --- helpers -----------------------------------------------------------------------------------------------------

    private fun checked(s: StateDef): StateDef {
        if (s.values.size < 2) throw Refusal("A state needs at least two values")
        if (s.values.any { it.isBlank() } || s.values.toSet().size != s.values.size) throw Refusal("State values must be distinct and not empty")
        if (s.initial !in s.values) throw Refusal("The initial value must be one of ${s.values.joinToString(", ")}")
        if (s.resetValue != null && s.resetValue !in s.values) throw Refusal("The reset value must be one of ${s.values.joinToString(", ")}")
        return s
    }

    private fun update(ws: Workspace, stateId: String, change: (StateDef) -> StateDef): Workspace {
        if (ws.states.none { it.id == stateId }) throw Refusal("There is no state '$stateId'")
        return ws.copy(states = ws.states.map { if (it.id == stateId) change(it) else it })
    }

    private fun button(ws: Workspace, id: String) = ws.buttons.firstOrNull { it.id == id } ?: throw Refusal("There is no key '$id'")

    private fun same(a: List<StateCondition>, b: List<StateCondition>) = a.toSet() == b.toSet()

    private fun describe(c: List<StateCondition>) = c.joinToString(" and ") { "${it.stateId} = ${it.value}" }

    /** An index is meaningful only with the snapshot displayed to the author. Legacy calls must be unambiguous. */
    private fun selectedIndex(button: Button, conditions: List<StateCondition>, index: Int?, expected: StateVariant?, create: Boolean = false): Int? {
        if (index != null || expected != null) {
            if (index == null || expected == null) throw Refusal("Select the variant again before changing it")
            val current = button.stateVariants.getOrNull(index)
            if (current == null || current != expected || !same(current.conditions, conditions))
                throw Refusal("This variant has changed. Select it again before changing it")
            return index
        }
        val matches = button.stateVariants.indices.filter { same(button.stateVariants[it].conditions, conditions) }
        if (matches.size > 1) throw Refusal("Several variants have these conditions. Select the variant to change")
        if (matches.isEmpty() && !create) throw Refusal("This key has no variant for ${describe(conditions)}")
        return matches.singleOrNull()
    }

    /**
     * Create or change the variant with exactly [conditions]. A variant left overriding nothing is removed. Refused if a
     * condition names an unknown state or value, or if a keyboard that reaches this key doesn't declare a state used.
     */
    private fun updateVariant(ws: Workspace, buttonId: String, conditions: List<StateCondition>, variantIndex: Int?, expectedVariant: StateVariant?,
                              change: (StateVariant) -> StateVariant): Workspace {
        val b = checkedConditions(ws, buttonId, conditions)
        val index = selectedIndex(b, conditions, variantIndex, expectedVariant, create = true)
        val existing = index?.let { b.stateVariants[it] }
        val base = existing ?: StateVariant(conditions.first(), conditions.drop(1))
        val changed = change(base)
        val empty = changed.presentation == null && changed.bindings.isNullOrEmpty() && changed.styleOverride == null
        // Keep the author's order for existing variants; a new one goes last.
        val ordered = if (index == null) b.stateVariants + listOfNotNull(changed.takeUnless { empty })
            else b.stateVariants.mapIndexedNotNull { i, variant -> if (i == index) changed.takeUnless { empty } else variant }
        return ws.copy(buttons = ws.buttons.map { if (it.id == buttonId) it.copy(stateVariants = ordered) else it })
    }

    private fun checkedConditions(ws: Workspace, buttonId: String, conditions: List<StateCondition>): Button {
        if (conditions.isEmpty()) throw Refusal("A variant needs a state condition")
        if (conditions.groupBy { it.stateId }.any { it.value.size > 1 }) throw Refusal("A variant can name each state once")
        for (c in conditions) {
            val s = ws.states.firstOrNull { it.id == c.stateId } ?: throw Refusal("There is no state '${c.stateId}'")
            if (c.value !in s.values) throw Refusal("'${c.value}' is not a value of '${s.id}' (${s.values.joinToString(", ")})")
        }
        val b = button(ws, buttonId)
        val missing = KeyboardEditing.usage(ws).let { usage -> usage[ObjectRef(Kind.BUTTON, buttonId)].orEmpty() }
            .mapNotNull { kid -> ws.keyboards.firstOrNull { it.id == kid } }
            .filter { k -> conditions.any { it.stateId !in k.stateIds } }
        if (missing.isNotEmpty()) throw Refusal("This key is used by ${missing.joinToString(", ") { it.name ?: it.id }}, which " +
            "${if (missing.size == 1) "doesn't" else "don't"} declare ${conditions.map { it.stateId }.distinct().joinToString(", ")}. " +
            "Declare it there first, or make an independent copy of the key for this keyboard.")
        return b
    }
}
