package dev.mollikey.core.edit

import dev.mollikey.core.model.Effect
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.semantics.EffectSemantics

/** Plain-language descriptions for authors (no ids, no jargon). Pure presentation; no configuration access. */
object Describe {
    fun trigger(t: Trigger): String = when (t) {
        Trigger.TAP -> "Tap"
        Trigger.LONG_PRESS -> "Long-press"
        Trigger.DOUBLE_TAP -> "Double-tap"
        Trigger.REPEAT -> "Hold (repeats)"
        Trigger.SWIPE_UP -> "Swipe up"
        Trigger.SWIPE_DOWN -> "Swipe down"
        Trigger.SWIPE_LEFT -> "Swipe left"
        Trigger.SWIPE_RIGHT -> "Swipe right"
        Trigger.DRAG_STEP_UP -> "Drag up in steps"
        Trigger.DRAG_STEP_DOWN -> "Drag down in steps"
        Trigger.DRAG_STEP_LEFT -> "Drag left in steps"
        Trigger.DRAG_STEP_RIGHT -> "Drag right in steps"
    }

    /** [groupName] turns a group id into the author-facing name, when known. The wording lives in [EffectSemantics]. */
    fun effect(e: Effect?, groupName: (String) -> String = { it }): String =
        e?.let { EffectSemantics.describe(it, groupName) } ?: "Nothing (missing action)"

    fun effect(e: Effect?, groupName: (String) -> String, keyboardName: (String) -> String): String =
        e?.let { EffectSemantics.describe(it, groupName, keyboardName) } ?: "Nothing (missing action)"
}
