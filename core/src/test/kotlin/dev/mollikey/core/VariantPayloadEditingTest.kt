package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.*
import dev.mollikey.core.model.*
import dev.mollikey.core.edit.StateEditing
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VariantPayloadEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val conditions = listOf(StateCondition("fragment-mode", "on"))
    private fun service() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun EditResult.ok() = this as? EditResult.Applied ?: error("Expected Applied, got $this")
    private fun fixture() = service().also { s ->
        s.edit { w -> w.copy(
            states = w.states + StateDef("fragment-mode", listOf("off", "on"), "on"),
            effects = w.effects + Effect.CommitText("fragment-tap", "fragment"),
            buttons = w.buttons + Button("fragment-key", presentation = Presentation(text = "base"), stateVariants = listOf(
                StateVariant(conditions.single(), presentation = Presentation(text = "face")),
                StateVariant(conditions.single(), bindings = listOf(Binding(Trigger.TAP, "fragment-tap"))),
                StateVariant(conditions.single(), styleOverride = StyleProperties(cornerRadiusDp = 8f)))),
            layouts = w.layouts + Layout("fragment-grid", 1, 1),
            groups = w.groups + Group("fragment-group", "Fragments", "fragment-grid", listOf(Placement("fragment-key", 0, 0))),
            keyboards = w.keyboards + Keyboard("fragment-board", "Fragments", listOf("fragment-group"), stateIds = listOf("fragment-mode")),
        ) }.ok()
        assertTrue(s.activate() is ActivateResult.Activated)
    }

    private fun ambiguous(command: (LocalConfigurationService) -> EditResult) {
        val s = fixture()
        val before = s.draftJson()
        val undo = s.undoLabel()
        val active = s.active()
        val result = command(s)
        assertTrue("An ambiguous row selector must refuse, got ${result::class.simpleName}", result is EditResult.Unavailable)
        assertEquals(before, s.draftJson())
        assertEquals(undo, s.undoLabel())
        assertEquals(active, s.active())
    }

    @Test fun ambiguousWordsCannotChooseTheFirstFragment() = ambiguous {
        it.setVariantPresentation("fragment-key", conditions, "changed", null, null, null)
    }

    @Test fun ambiguousActionCannotChooseTheFirstFragment() = ambiguous {
        it.setVariantBinding("fragment-key", conditions, Trigger.TAP, Effect.CommitText("", "fragment"))
    }

    @Test fun ambiguousLookCannotChooseTheFirstFragment() = ambiguous {
        it.setVariantStyleOverride("fragment-key", conditions, StyleProperties(background = "#202020"))
    }

    @Test fun ambiguousRemovalCannotDeleteAllFragments() = ambiguous {
        it.removeStateVariant("fragment-key", conditions)
    }

    private fun LocalConfigurationService.key() = draft().workspace!!.buttons.single { it.id == "fragment-key" }

    private fun selected(target: Int, output: String = "fragment", remove: Boolean = false,
                         expectedText: String = "face", corner: Float? = 8f,
                         command: (LocalConfigurationService, StateVariant) -> EditResult,
                         check: (LocalConfigurationService, StateVariant, StateVariant) -> Unit = { _, _, _ -> }) {
        val s = fixture()
        val original = s.key().stateVariants
        val row = original[target]
        val ordered = original.filterIndexed { i, _ -> i != target } + row
        s.edit { w -> w.copy(buttons = w.buttons.map { if (it.id == "fragment-key") it.copy(stateVariants = ordered) else it }) }.ok()
        val before = s.draftJson()
        command(s, row).ok()
        val after = s.draftJson()
        val changed = s.key().stateVariants
        assertEquals("Other fragments keep their fields and order", ordered.take(2), changed.take(2))
        assertEquals(if (remove) 2 else 3, changed.size)
        if (!remove) check(s, row, changed.last())
        s.undo().ok(); assertEquals("One Undo restores the whole source", before, s.draftJson())
        s.redo().ok(); assertEquals("One Redo restores the whole source", after, s.draftJson())
        val restarted = service()
        assertEquals(s.key(), restarted.key())
        assertTrue(restarted.activate() is ActivateResult.Activated)
        val editor = FakeEditor()
        val session = KeyboardSession(restarted.active().bundle, "fragment-board", editor, FakePlatform())
        val key = session.activeGroup.keys.single()
        assertEquals("The restored words reach the runtime face", expectedText, session.face(key).presentation.text)
        assertEquals("The restored look reaches the runtime face", corner ?: key.base.style.cornerRadiusDp, session.face(key).style.cornerRadiusDp)
        session.trigger(key, Trigger.TAP)
        assertEquals("The restored fragment reaches runtime", output, editor.visible)
    }

    @Test fun selectedLaterWordsKeepOtherFragmentsThroughHistoryRestartAndRuntime() = selected(0, expectedText = "changed",
        command = { s, row -> s.setVariantPresentation("fragment-key", conditions, "changed", null, null, null, 2, row) },
        check = { _, old, current -> assertEquals(old.copy(presentation = old.presentation!!.copy(text = "changed")), current) })

    @Test fun selectedLaterActionKeepsOtherFragmentsThroughHistoryRestartAndRuntime() = selected(1, output = "new fragment",
        command = { s, row -> s.setVariantBinding("fragment-key", conditions, Trigger.TAP, Effect.CommitText("", "new fragment"), 2, row) },
        check = { s, old, current ->
            assertEquals(old.copy(bindings = current.bindings), current)
            val binding = current.bindings!!.single()
            assertEquals(Trigger.TAP, binding.trigger)
            assertTrue(s.draft().workspace!!.effects.single { it.id == binding.effectId } is Effect.CommitText)
        })

    @Test fun selectedLaterLookKeepsOtherFragmentsThroughHistoryRestartAndRuntime() = selected(2, corner = 12f,
        command = { s, row -> s.setVariantStyleOverride("fragment-key", conditions, StyleProperties(cornerRadiusDp = 12f), 2, row) },
        check = { _, old, current -> assertEquals(old.copy(styleOverride = StyleProperties(cornerRadiusDp = 12f)), current) })

    @Test fun selectedRemovalKeepsTheOtherFragmentsThroughHistoryRestartAndRuntime() = selected(1, output = "", remove = true,
        command = { s, row -> s.removeStateVariant("fragment-key", conditions, 2, row) })

    @Test fun selectedWordsResetRemovesOnlyTheEmptiedRow() = selected(0, remove = true, expectedText = "base",
        command = { s, row -> s.setVariantPresentation("fragment-key", conditions, null, null, null, null, 2, row) })

    @Test fun selectedActionResetRemovesOnlyTheEmptiedRow() = selected(1, output = "", remove = true,
        command = { s, row -> s.setVariantBinding("fragment-key", conditions, Trigger.TAP, null, 2, row) })

    @Test fun selectedLookResetRemovesOnlyTheEmptiedRow() = selected(2, remove = true, corner = null,
        command = { s, row -> s.setVariantStyleOverride("fragment-key", conditions, null, 2, row) })

    @Test fun staleIncompleteAndMismatchedSelectionsDoNotSaveOrDiscardRedo() {
        val s = fixture()
        val original = s.key().stateVariants
        s.setVariantStyleOverride("fragment-key", conditions, StyleProperties(cornerRadiusDp = 12f), 2, original[2]).ok()
        s.undo().ok()
        val before = s.draftJson()
        val undo = s.undoLabel()
        val redo = s.redoLabel()
        val active = s.active()
        var notifications = 0
        val subscription = s.observeDraft { notifications++ }
        for ((index, expected) in listOf(0 to original[1], 1 to original[0], -1 to original[1], 3 to original[1],
                1 to null, null to original[1], 2 to original[2].copy(styleOverride = StyleProperties(cornerRadiusDp = 12f)))) {
            val results = listOf(
                s.setVariantPresentation("fragment-key", conditions, "new", null, null, null, index, expected),
                s.setVariantBinding("fragment-key", conditions, Trigger.SWIPE_UP, Effect.CommitText("", "unsaved"), index, expected),
                s.setVariantStyleOverride("fragment-key", conditions, null, index, expected),
                s.removeStateVariant("fragment-key", conditions, index, expected),
            )
            assertTrue("Every stale or incomplete selection must refuse", results.all { it is EditResult.Unavailable })
            assertEquals(before, s.draftJson()); assertEquals(undo, s.undoLabel()); assertEquals(redo, s.redoLabel())
            assertEquals(active, s.active())
        }
        val otherConditions = listOf(StateCondition("fragment-mode", "off"))
        val mismatched = listOf(
            s.setVariantPresentation("fragment-key", otherConditions, "new", null, null, null, 2, original[2]),
            s.setVariantBinding("fragment-key", otherConditions, Trigger.TAP, Effect.CommitText("", "unsaved"), 2, original[2]),
            s.setVariantStyleOverride("fragment-key", otherConditions, null, 2, original[2]),
            s.removeStateVariant("fragment-key", otherConditions, 2, original[2]),
        )
        assertTrue("Conditions must match the selected snapshot too", mismatched.all { it is EditResult.Unavailable })
        assertEquals(before, s.draftJson()); assertEquals(undo, s.undoLabel()); assertEquals(redo, s.redoLabel())
        assertEquals(active, s.active())
        assertEquals("Refusals publish no draft-change notification", 0, notifications)
        subscription.cancel()
        s.redo().ok()
        assertEquals(12f, s.key().stateVariants[2].styleOverride!!.cornerRadiusDp)
    }

    @Test fun agreeingSharedObjectRowsAreStillSeparateAuthorPositions() {
        val w = fixture().draft().workspace!!
        val old = w.buttons.single { it.id == "fragment-key" }
        val row = old.stateVariants.first()
        val duplicated = w.copy(buttons = w.buttons.map { if (it.id == old.id) it.copy(stateVariants = listOf(row, row)) else it })
        val words = StateEditing.setVariantPresentation(duplicated, old.id, conditions, "face", null, null, "voice", 1, row)
            .buttons.single { it.id == old.id }.stateVariants
        assertEquals(row, words.first())
        assertEquals(row.copy(presentation = row.presentation!!.copy(contentDescription = "voice")), words.last())
        val removed = StateEditing.removeVariant(duplicated, old.id, conditions, 1, row).buttons.single { it.id == old.id }.stateVariants
        assertEquals(listOf(row), removed)
    }
}
