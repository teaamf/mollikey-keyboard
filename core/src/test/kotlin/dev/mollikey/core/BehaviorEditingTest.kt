package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.Describe
import dev.mollikey.core.model.Effect
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Authoring the interaction layer through the configuration service: repeat on/off and per-key repeat speed. */
class BehaviorEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun key(s: LocalConfigurationService, id: String) =
        s.draft().bundle!!.keyboard("english").groups.getValue("latin").keys.first { it.buttonId == id }

    @Test fun repeatCanBeTurnedOnAndOffAndReusesTheTapAction() {
        val s = svc()
        assertTrue(s.setRepeat("key-q", true) is EditResult.Applied)
        val q = key(s, "key-q")
        assertEquals(q.base.bindings[Trigger.TAP], q.base.bindings[Trigger.REPEAT])
        assertTrue(s.setRepeat("key-q", false) is EditResult.Applied)
        assertNull(key(s, "key-q").base.bindings[Trigger.REPEAT])
    }

    @Test fun repeatOnALongPressKeyIsRejectedByValidation() {
        val s = svc()
        // The space key uses long-press to switch keyboards; repeat would conflict (VAL-022) and must not be saved.
        val before = s.draftJson()
        val r = s.setRepeat("space", true)
        assertTrue(r is EditResult.Rejected)
        assertTrue((r as EditResult.Rejected).report.errors.any { it.rule == "VAL-022" })
        assertEquals(before, s.draftJson())
    }

    @Test fun perKeyRepeatSpeedIsSparseAndResettable() {
        val s = svc()
        s.setRepeatTiming("delete", 300, 35)
        val t = key(s, "delete").timing
        assertEquals(300L, t.repeatInitialDelayMs); assertEquals(35L, t.repeatIntervalMs); assertEquals(450L, t.longPressMs)
        assertEquals("button 'delete'", s.explain("english", "latin", "delete")["interaction.repeatIntervalMs"])
        s.setRepeatTiming("delete", null, null)
        assertEquals(Templates.workspace(), s.draft().workspace)          // back to exactly the inherited configuration
        assertTrue(s.setRepeatTiming("delete", 5, 1) is EditResult.Rejected)   // out of range (VAL-012)
    }

    @Test fun descriptionsArePlainLanguage() {
        assertEquals("Types “a”", Describe.effect(Effect.CommitText("x", "a")))
        assertEquals("Types a space", Describe.effect(Effect.CommitText("x", " ")))
        assertEquals("Deletes backward", Describe.effect(Effect.DeleteBackward("x")))
        assertEquals("Opens Symbols", Describe.effect(Effect.Navigate("x", "symbols")) { "Symbols" })
        assertEquals("Hold (repeats)", Describe.trigger(Trigger.REPEAT))
        // Every effect type has a description (a new type must be given one).
        val all = listOf(Effect.CommitText("a", "a"), Effect.SendInputToken("a", "a"), Effect.DeleteBackward("a"),
            Effect.EditorAction("a", dev.mollikey.core.model.EditorActionKind.SEND), Effect.SetState("a", "s", "v"), Effect.ToggleState("a", "s"),
            Effect.Navigate("a", "g"), Effect.NavigateHome("a"), Effect.ShowPopup("a", "g"), Effect.SetInputMethod("a", "l"),
            Effect.DeliverAsset("a", "x"), Effect.DeliverCommunicationPayload("a", "p"), Effect.SwitchInputMethod("a"))
        assertTrue(all.map { Describe.effect(it) }.none { it.isBlank() || "missing" in it })
    }
}
