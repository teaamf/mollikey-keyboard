package dev.mollikey.core.edit

import dev.mollikey.core.model.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Where a button is used (REL-007): shown to authors before they change a shared object. */
data class Usage(val placements: List<PlacementRef>, val groups: Set<String>, val keyboards: Set<String>)

/** One placement of a button: group id and index in that group's placements. */
data class PlacementRef(val groupId: String, val index: Int)

/**
 * Pure editing operations on the editable workspace. Each returns a new Workspace; nothing is mutated.
 * They implement the notes' "edit shared object" vs "create variant / detach copy" distinction explicitly.
 */
object Editing {
    fun usage(ws: Workspace, buttonId: String): Usage {
        val placements = ws.groups.flatMap { g -> g.placements.mapIndexedNotNull { i, p -> if (p.buttonId == buttonId) PlacementRef(g.id, i) else null } }
        val viaVariants = ws.groupVariants.filter { v -> v.overrides.any { it.replaceWithButtonId == buttonId } }.map { it.id }
        val groups = placements.map { it.groupId }.toSet() + viaVariants
        val keyboards = ws.keyboards.filter { k ->
            val reach = dev.mollikey.core.validation.Reachability.forKeyboard(WorkspaceIndex(ws), k)
            reach.buttons.contains(buttonId)
        }.map { it.id }.toSet()
        return Usage(placements, groups, keyboards)
    }

    /** Placement at a grid cell of a group (the cell a selected key occupies). */
    fun placementAt(ws: Workspace, groupId: String, row: Int, column: Int): PlacementRef? {
        val g = ws.groups.firstOrNull { it.id == groupId } ?: return null
        val i = g.placements.indexOfFirst { it.row == row && it.column == column }
        return if (i >= 0) PlacementRef(groupId, i) else null
    }

    /** Edit the shared button: every placement that references it changes. */
    fun updateButton(ws: Workspace, buttonId: String, change: (Button) -> Button): Workspace =
        ws.copy(buttons = ws.buttons.map { if (it.id == buttonId) change(it) else it })

    fun setLabel(ws: Workspace, buttonId: String, text: String?, description: String?): Workspace =
        updateButton(ws, buttonId) { b ->
            b.copy(presentation = b.presentation.copy(text = text?.ifEmpty { null }, contentDescription = description?.ifEmpty { null }))
        }

    /** Sparse override: only the named properties are set; null removes that override so the value is inherited again. */
    fun setStyle(ws: Workspace, buttonId: String, background: String?, foreground: String?): Workspace =
        updateButton(ws, buttonId) { b ->
            val o = (b.styleOverride ?: StyleProperties()).copy(background = background, foreground = foreground)
            b.copy(styleOverride = o.takeIf { it != StyleProperties() })
        }

    /**
     * Hold-to-repeat for a key: on → REPEAT repeats the key's TAP action; off → no REPEAT binding.
     * Validation still applies (e.g. VAL-022 rejects repeat on a key that uses long-press).
     */
    fun setRepeat(ws: Workspace, buttonId: String, enabled: Boolean): Workspace =
        updateButton(ws, buttonId) { b ->
            val without = b.bindings.filter { it.trigger != Trigger.REPEAT }
            val tap = b.bindings.firstOrNull { it.trigger == Trigger.TAP }
            b.copy(bindings = if (enabled && tap != null) without + Binding(Trigger.REPEAT, tap.effectId) else without)
        }

    /**
     * Bind [trigger] to [effect], or unbind it when null. An existing Effect with the same meaning is reused;
     * otherwise [effect] is added under a fresh readable id. Hold-to-repeat keeps repeating the tap action.
     */
    /** The id of an existing Effect with the same meaning as [wanted], or a new readable one added to the workspace. */
    fun effectIdFor(ws: Workspace, wanted: Effect): Pair<Workspace, String> {
        ws.effects.firstOrNull { it.withId("") == wanted.withId("") }?.let { return ws to it.id }
        val taken = ws.effects.map { it.id }.toSet()
        val base = slug(wanted).take(58)
        val id = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
        return ws.copy(effects = ws.effects + wanted.withId(id)) to id
    }

    fun setInteractionBinding(ws: Workspace, buttonId: String, trigger: Trigger, effect: Effect?, stepDistanceDp: Float? = null): Workspace {
        var withEffect = ws
        val effectId = effect?.let { e -> effectIdFor(ws, e).let { (w, id) -> withEffect = w; id } }
        val updated = updateButton(withEffect, buttonId) { b ->
            val oldTap = b.bindings.firstOrNull { it.trigger == Trigger.TAP }?.effectId
            val repeatsTap = trigger == Trigger.TAP && b.bindings.any { it.trigger == Trigger.REPEAT && it.effectId == oldTap }
            val kept = b.bindings.filter { it.trigger != trigger && !(repeatsTap && it.trigger == Trigger.REPEAT) }
            val added = listOfNotNull(effectId?.let { Binding(trigger, it, stepDistanceDp) },
                if (repeatsTap && effectId != null) Binding(Trigger.REPEAT, effectId) else null)
            b.copy(bindings = kept + added)
        }
        return updated
    }

    /** The same Effect under another id; generic over every Effect type (via its serialized form). */
    private fun Effect.withId(id: String): Effect {
        val json = Codec.canonical.encodeToJsonElement(Effect.serializer(), this).jsonObject
        return Codec.canonical.decodeFromJsonElement(Effect.serializer(), JsonObject(json + ("id" to JsonPrimitive(id))))
    }

    /** A readable id from an Effect's type and parameters, such as "extend-selection-left". */
    private fun slug(e: Effect): String {
        val type = e::class.simpleName!!.replace(Regex("([a-z])([A-Z])"), "$1-$2").lowercase()
        val param = when (e) {
            is Effect.MoveCursor -> e.direction.name; is Effect.ExtendSelection -> e.direction.name
            is Effect.EditorAction -> e.action.name; else -> null
        }
        return listOfNotNull(type, param?.lowercase()).joinToString("-")
    }

    /** Sparse per-key repeat timing; null for both removes the key's own values, so they are inherited again. */
    fun setRepeatTiming(ws: Workspace, buttonId: String, initialDelayMs: Long?, intervalMs: Long?): Workspace =
        updateButton(ws, buttonId) { b ->
            val t = (b.interaction ?: InteractionTiming()).copy(repeatInitialDelayMs = initialDelayMs, repeatIntervalMs = intervalMs)
            b.copy(interaction = t.takeIf { it != InteractionTiming() })
        }

    /**
     * Detach a copy for one placement only: the copy gets a fresh id and replaces the button at that placement.
     * The original stays shared by every other placement. Returns the workspace and the new id.
     */
    fun detachCopy(ws: Workspace, at: PlacementRef): Pair<Workspace, String> {
        val g = ws.groups.first { it.id == at.groupId }
        val original = ws.buttons.first { it.id == g.placements[at.index].buttonId }
        val taken = ws.buttons.map { it.id }.toSet()
        val base = "${original.id}-copy".take(58)
        val newId = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
        val copy = original.copy(id = newId, name = null)
        val groups = ws.groups.map { gr ->
            if (gr.id != at.groupId) gr
            else gr.copy(placements = gr.placements.mapIndexed { i, p -> if (i == at.index) p.copy(buttonId = newId) else p })
        }
        val originalRemains = groups.first { it.id == at.groupId }.placements.any { it.buttonId == original.id }
        val variants = ws.groupVariants.map { v ->
            if (v.baseGroupId != at.groupId) v else v.copy(overrides = v.overrides.flatMap { o ->
                if (o.buttonId != original.id) listOf(o)
                else listOfNotNull(o.takeIf { originalRemains }, o.copy(buttonId = newId))
            })
        }
        return ws.copy(buttons = ws.buttons + copy, groups = groups, groupVariants = variants) to newId
    }
}
