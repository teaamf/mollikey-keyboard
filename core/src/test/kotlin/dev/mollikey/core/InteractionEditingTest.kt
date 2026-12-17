package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.semantics.EffectSemantics
import dev.mollikey.core.semantics.ParamType
import dev.mollikey.core.semantics.RefKind
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Visual editor, interaction slice: any trigger of a key can be bound to any Effect type, with its parameters, through
 * service commands. The Effect forms are generated from the model (D29), so no Effect type is left out.
 */
class InteractionEditingTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun everyEffectTypeIsOfferedWithATitleAndParameters() {
        val subtypes = Effect.serializer().descriptor.getElementDescriptor(1).elementsCount
        assertEquals(subtypes, EffectSemantics.types.size)
        for (t in EffectSemantics.types) assertNotEquals("${t.name} needs a plain title", t.name, t.title)
        assertEquals("a new interaction starts as typing text", "CommitText", EffectSemantics.types.first().name)
        fun params(name: String) = EffectSemantics.types.single { it.name == name }.params.associate { it.field to it.type }
        assertEquals(mapOf("text" to ParamType.Text), params("CommitText"))
        assertEquals(mapOf("groupId" to ParamType.Ref(RefKind.GROUP)), params("Navigate"))
        assertEquals(mapOf("stateId" to ParamType.Ref(RefKind.STATE), "value" to ParamType.Text), params("SetState"))
        assertEquals(mapOf("assetId" to ParamType.Ref(RefKind.ASSET)), params("DeliverAsset"))
        assertEquals(mapOf("index" to ParamType.Number), params("SelectCandidate"))
        assertEquals(ParamType.Choice(CursorDirection.entries.map { it.name }), params("MoveCursor")["direction"])
        assertTrue(params("DeleteBackward").isEmpty())
    }

    /** What the editor shows for an Effect builds the same Effect back, for every built-in Effect. */
    @Test fun valuesRoundTripForEveryBuiltInEffect() {
        val samples = Templates.workspace().effects + listOf(Effect.SelectCandidate("s", 2), Effect.MoveCursor("m", CursorDirection.END),
            Effect.EditorAction("e", EditorActionKind.PASTE), Effect.SetState("st", "case", "upper"))
        for (e in samples) {
            val rebuilt = EffectSemantics.build(EffectSemantics.typeOf(e), EffectSemantics.values(e))!!
            // build() leaves the id empty (the service assigns one); give it back and compare exactly.
            assertEquals(e.id, e, References.rewriteObject(rebuilt, References.Mapper { _, _ -> e.id }, References.identity))
        }
        val select = EffectSemantics.types.single { it.name == "SelectCandidate" }
        assertNull("a non-number index is refused", EffectSemantics.build(select, mapOf("index" to "two")))
        assertEquals("spaces around a typed number are forgiven", Effect.SelectCandidate("", 2), EffectSemantics.build(select, mapOf("index" to " 2 ")))
        val commit = EffectSemantics.types.single { it.name == "CommitText" }
        assertNull("an empty field is unfilled (found in the manual check)", EffectSemantics.build(commit, mapOf("text" to "")))
        assertNull(EffectSemantics.build(commit, emptyMap()))
        assertEquals("a space is a value", Effect.CommitText("", " "), EffectSemantics.build(commit, mapOf("text" to " ")))
    }

    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun key(s: LocalConfigurationService, id: String) = s.draft().bundle!!.keyboard("english").groups.getValue("latin").keys.first { it.buttonId == id }

    @Test fun anyTriggerCanBeBoundToAParameterisedEffectAndRemoved() {
        val s = svc()
        val commit = EffectSemantics.build(EffectSemantics.types.single { it.name == "CommitText" }, mapOf("text" to "Q!"))!!
        assertTrue(s.setInteractionBinding("key-q", Trigger.DOUBLE_TAP, commit) is EditResult.Applied)
        val popup = EffectSemantics.build(EffectSemantics.types.single { it.name == "ShowPopup" }, mapOf("groupId" to "symbols"))!!
        assertTrue(s.setInteractionBinding("key-w", Trigger.LONG_PRESS, popup) is EditResult.Applied)
        val q = key(s, "key-q")
        assertEquals(Effect.CommitText(q.base.bindings.getValue(Trigger.DOUBLE_TAP), "Q!"), s.draft().bundle!!.effects.getValue(q.base.bindings.getValue(Trigger.DOUBLE_TAP)))
        assertTrue(Trigger.TAP in q.base.bindings)
        assertTrue(s.removeInteractionBinding("key-q", Trigger.DOUBLE_TAP) is EditResult.Applied)
        assertFalse(Trigger.DOUBLE_TAP in key(s, "key-q").base.bindings)
        assertTrue("other bindings are kept", Trigger.TAP in key(s, "key-q").base.bindings)
    }

    @Test fun invalidBindingsAreRejectedAndNotSaved() {
        val s = svc()
        val before = s.draftJson()
        // Long-press and repeat both act on a held key (VAL-022): delete already repeats.
        val commit = Effect.CommitText("", "x")
        val r = s.setInteractionBinding("delete", Trigger.LONG_PRESS, commit)
        assertTrue(r is EditResult.Rejected && r.report.errors.any { it.rule == "VAL-022" })
        // A reference to nothing (VAL-002) and a state value that doesn't exist (VAL-008).
        assertTrue(s.setInteractionBinding("key-q", Trigger.TAP, Effect.Navigate("", "no-such-group")) is EditResult.Rejected)
        assertTrue(s.setInteractionBinding("key-q", Trigger.TAP, Effect.SetState("", "case", "sideways")) is EditResult.Rejected)
        assertEquals(before, s.draftJson())
    }

    /** Author → activate → the keyboard behaves: a long-press added in the editor types its text at runtime. */
    @Test fun anAddedLongPressWorksAfterActivation() {
        val s = svc()
        s.setInteractionBinding("key-q", Trigger.LONG_PRESS, Effect.CommitText("", "§"))
        assertTrue(s.activate() is ActivateResult.Activated)
        val ed = FakeEditor(); val session = KeyboardSession(s.active().bundle, "english", ed, FakePlatform())
        session.tap("q", Trigger.LONG_PRESS)
        assertEquals("§", ed.visible)
    }
}
