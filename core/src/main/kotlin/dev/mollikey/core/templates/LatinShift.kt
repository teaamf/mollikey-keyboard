package dev.mollikey.core.templates

import dev.mollikey.core.model.*
import dev.mollikey.core.edit.Refusal

/** Stock declarations and the exact preceding stock key used to recognize a published upgrade. */
internal object LatinShift {
    private val toggle = Effect.ToggleState("toggle-case", "case")
    private val legacyLock = Effect.SetState("caps-on", "caps-lock", "on")
    private val legacyUnlock = Effect.SetState("caps-off", "caps-lock", "off")
    private val lock = Effect.SetStateAndReset("latin-shift-lock-reset", "caps-lock", "on", "case")
    private val unlock = Effect.SetStateAndReset("latin-shift-unlock-reset", "caps-lock", "off", "case")
    private val newActions = listOf(lock, unlock)
    val effects = listOf(toggle) + newActions

    val button = button(Trigger.LONG_PRESS, lock.id, unlock.id, withForeground = true)
    private val legacy = button(Trigger.DOUBLE_TAP, legacyLock.id, legacyUnlock.id, withForeground = false)

    private fun button(lockTrigger: Trigger, lockId: String, unlockId: String, withForeground: Boolean = true): Button {
        val activeForeground = if (withForeground) "#FFFFFFFF" else null
        return Button(
            "shift", presentation = Presentation(text = "⇧", contentDescription = "Shift"), styleProfileId = "command-key",
            bindings = listOf(Binding(Trigger.TAP, toggle.id), Binding(lockTrigger, lockId)),
            stateVariants = listOf(
                StateVariant(StateCondition("caps-lock", "on"),
                    presentation = Presentation(text = "⇪", contentDescription = "Caps lock, on"),
                    bindings = listOf(Binding(Trigger.TAP, unlockId)),
                    styleOverride = StyleProperties(background = "#FF2B5CC2", foreground = activeForeground)),
                StateVariant(StateCondition("case", "upper"), andWhen = listOf(StateCondition("caps-lock", "off")),
                    presentation = Presentation(contentDescription = "Shift, on"),
                    styleOverride = StyleProperties(background = "#FF2B5CC2", foreground = activeForeground)),
            ),
        )
    }

    /** Upgrade only the verified stock declaration in an old publication, independent of any pending draft. */
    fun upgradePublished(ws: Workspace): Workspace {
        if (ws.builtInVersion !in 0..5 || "BUTTON:${legacy.id}" in ws.editedBuiltIns ||
            ws.packs.any { "BUTTON:${legacy.id}" in it.objects } || legacy !in ws.buttons) return ws
        val existing = ws.effects.associateBy { it.id }
        if (existing[legacyLock.id] != legacyLock || existing[legacyUnlock.id] != legacyUnlock) return ws
        if (newActions.any { action -> existing[action.id]?.let { it != action } == true }) return ws
        return discardUnusedLegacyActions(ws.copy(buttons = ws.buttons.map { if (it == legacy) button else it },
            effects = ws.effects + newActions.filter { it.id !in existing }))
    }

    /** Older releases could author an effect under an ID that the newer stock key needs. */
    fun keepOnDraftUpgrade(ws: Workspace): Set<String> {
        if (ws.builtInVersion !in 0..5) return emptySet()
        val existing = ws.effects.associateBy { it.id }
        val collisions = newActions.any { action -> existing[action.id]?.let { it != action } == true }
        val customized = "BUTTON:${legacy.id}" in ws.editedBuiltIns ||
            listOf(legacyLock, legacyUnlock).any { action -> existing[action.id]?.let { it != action } == true }
        if (!collisions && !customized) return emptySet()
        return setOf("BUTTON:${legacy.id}") + newActions.map { "EFFECT:${it.id}" }
    }

    fun checkRestore(ws: Workspace, builtIn: Workspace, restored: Set<ObjectRef>? = null) {
        if (button !in builtIn.buttons) return
        val restoresShift = restored == null || ObjectRef(Kind.BUTTON, button.id) in restored
        val conflict = newActions.firstOrNull { action ->
            (restoresShift || ObjectRef(Kind.EFFECT, action.id) in restored.orEmpty()) &&
                ws.effects.any { it.id == action.id && it != action }
        } ?: return
        throw Refusal("An authored action uses the ID '${conflict.id}'. In Advanced JSON, rename it and update its bindings before restoring Shift.")
    }

    /** Existing authored bindings retain their source actions, including unused keys in the editor. */
    fun discardUnusedLegacyActions(ws: Workspace): Workspace {
        val legacyActions = listOf(legacyLock, legacyUnlock)
        val referenced = References.objects(ws).flatMap { (_, obj) -> References.referencesOf(obj) }.toSet()
        return ws.copy(effects = ws.effects.filterNot { action ->
            action in legacyActions && ObjectRef(Kind.EFFECT, action.id) !in referenced &&
                "EFFECT:${action.id}" !in ws.editedBuiltIns && ws.packs.none { "EFFECT:${action.id}" in it.objects }
        })
    }
}
