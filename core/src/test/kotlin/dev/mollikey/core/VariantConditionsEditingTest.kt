package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.*
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VariantConditionsEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val old = listOf(StateCondition("mode", "on"), StateCondition("tone", "quiet"))
    private val next = listOf(StateCondition("tone", "loud"), StateCondition("mode", "on"))
    private fun service() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun EditResult.ok() = this as? EditResult.Applied ?: error("Expected Applied, got $this")
    private fun LocalConfigurationService.key() = draft().workspace!!.buttons.single { it.id == "condition-key" }
    private fun fixture(): LocalConfigurationService = service().also { s ->
        s.edit { base -> base.copy(
            states = base.states + listOf(StateDef("mode", listOf("off", "on"), "off"), StateDef("tone", listOf("quiet", "loud"), "quiet"),
                StateDef("undeclared", listOf("no", "yes"), "no")),
            effects = base.effects + listOf(Effect.CommitText("condition-base", "base"), Effect.CommitText("condition-tap", "changed"),
                Effect.CommitText("condition-swipe", "swiped")),
            buttons = base.buttons + Button("condition-key", presentation = Presentation(text = "base"),
                bindings = listOf(Binding(Trigger.TAP, "condition-base")), stateVariants = listOf(
                    StateVariant(old.first(), old.drop(1),
                        presentation = Presentation(text = "Changed", imageAssetId = "img-water",
                            contentDescription = "Authored voice", symbol = "copy"),
                        bindings = listOf(Binding(Trigger.TAP, "condition-tap"), Binding(Trigger.SWIPE_UP, "condition-swipe")),
                        styleOverride = StyleProperties(background = "#202020", foreground = "#FFFFFF", cornerRadiusDp = 8f)),
                    StateVariant(StateCondition("mode", "off"), listOf(StateCondition("tone", "quiet")), presentation = Presentation(text = "Other")))),
            layouts = base.layouts + Layout("condition-grid", 1, 1),
            groups = base.groups + Group("condition-group", "Conditional keys", "condition-grid", listOf(Placement("condition-key", 0, 0))),
            keyboards = base.keyboards + Keyboard("condition-board", "Conditions board", listOf("condition-group"), stateIds = listOf("mode", "tone")),
        ) }.ok()
        assertTrue(s.activate() is ActivateResult.Activated)
    }

    @Test fun changingConditionsPreservesAllPayloadAndOtherVariantsThroughOneHistoryStepAndRestart() {
        val s = fixture()
        val before = s.draftJson()
        val original = s.key()
        s.setVariantConditions(original.id, old.reversed(), next).ok()
        val after = s.draftJson()
        val expected = original.copy(stateVariants = listOf(original.stateVariants.first().copy(condition = next.first(), andWhen = next.drop(1)), original.stateVariants.last()))
        assertEquals("Only conditions may change, including the original list position", expected, s.key())
        s.undo().ok(); assertEquals("One Undo restores every field", before, s.draftJson())
        s.redo().ok(); assertEquals("One Redo restores every field", after, s.draftJson())
        val restarted = service()
        assertEquals(expected, restarted.key())
        assertTrue(restarted.activate() is ActivateResult.Activated)
        val k = restarted.active().bundle.keyboard("condition-board").groups.getValue("condition-group").keys.single()
        val face = k.face(mapOf("mode" to "on", "tone" to "loud"))
        assertEquals("copy", face.presentation.symbol)
        assertEquals("Authored voice", face.presentation.contentDescription)
        assertEquals("condition-tap", face.bindings[Trigger.TAP])
        assertEquals("condition-swipe", face.bindings[Trigger.SWIPE_UP])
        assertEquals(8f, face.style.cornerRadiusDp)
        assertEquals("base", k.face(mapOf("mode" to "on", "tone" to "quiet")).presentation.text)
    }

    @Test fun invalidDuplicateAndUndeclaredConditionsDoNotSaveOrConsumeRedo() {
        val s = fixture()
        s.setVariantConditions("condition-key", old, next).ok(); s.undo().ok()
        val before = s.draftJson()
        val undo = s.undoLabel(); val redo = s.redoLabel(); val active = s.active()
        val invalid = listOf(emptyList(), listOf(old.first(), old.first()), listOf(old.first(), old.first().copy(value = "off")),
            listOf(StateCondition("missing", "yes")), listOf(StateCondition("mode", "missing")),
            listOf(StateCondition("undeclared", "yes")), s.key().stateVariants.last().conditions)
        invalid.forEach { conditions ->
            assertTrue("Must refuse $conditions", s.setVariantConditions("condition-key", old, conditions) is EditResult.Unavailable)
            assertEquals(before, s.draftJson()); assertEquals(undo, s.undoLabel()); assertEquals(redo, s.redoLabel())
            assertEquals(active, s.active())
        }
        val stale = s.setVariantConditions("condition-key", listOf(StateCondition("tone", "loud")), next)
        assertTrue(stale is EditResult.Unavailable)
        assertEquals(before, s.draftJson())
        s.redo().ok(); assertEquals(next.toSet(), s.key().stateVariants.first().conditions.toSet())
    }

    @Test fun newOverlapIsRejectedBeforeSavingAndOldCompiledBehaviorRemainsUsable() {
        val s = fixture()
        val before = s.draftJson(); val active = s.active(); val undo = s.undoLabel()
        val result = s.setVariantConditions("condition-key", old, listOf(StateCondition("tone", "quiet")))
        assertTrue("Removing mode would let differently named faces apply together", result is EditResult.Rejected)
        assertTrue((result as EditResult.Rejected).report.errors.any { it.rule == "VAL-025" })
        assertEquals(before, s.draftJson()); assertEquals(undo, s.undoLabel()); assertEquals(active, s.active())
    }

    @Test fun conditionOrderIsNotAnEditAndDoesNotDiscardRedo() {
        val s = fixture()
        s.setVariantConditions("condition-key", old, next).ok(); s.undo().ok()
        val before = s.draftJson(); val redo = s.redoLabel()
        s.setVariantConditions("condition-key", old.reversed(), old.reversed()).ok()
        assertEquals(before, s.draftJson()); assertTrue(s.canRedo()); assertEquals(redo, s.redoLabel())
        s.redo().ok(); assertEquals(next.toSet(), s.key().stateVariants.first().conditions.toSet())
    }

    @Test fun changedConjunctionAndItsTransitivePayloadSurviveKeyboardExportAndImport() {
        val s = fixture()
        s.setVariantConditions("condition-key", old, next).ok()
        val exported = s.exportKeyboard("condition-board") as ExportResult.Exported
        val imported = LocalConfigurationService(GenerationStore(tmp.newFolder("imported"))) { Templates.workspace() }
        val result = imported.importKeyboard(exported.json)
        assertTrue("$result", result is ImportResult.Imported)
        assertEquals(s.key(), imported.key())
        assertTrue(imported.activate() is ActivateResult.Activated)
        val k = imported.active().bundle.keyboard((result as ImportResult.Imported).keyboardId).groups.getValue("condition-group").keys.single()
        assertEquals("condition-swipe", k.face(mapOf("mode" to "on", "tone" to "loud")).bindings[Trigger.SWIPE_UP])
        assertEquals("base", k.face(mapOf("mode" to "on", "tone" to "quiet")).presentation.text)
    }

    @Test fun conditionEditsAlsoKeepIconOnlyStyleOnlyAndBindingOnlyPayloadsSparse() {
        val s = fixture()
        val original = s.key().stateVariants.first()
        val payloads = listOf(
            original.copy(presentation = Presentation(iconAssetId = "img-water")),
            original.copy(presentation = null, bindings = null),
            original.copy(presentation = null, styleOverride = null),
        )
        payloads.forEach { payload ->
            s.edit { w -> w.copy(buttons = w.buttons.map { b ->
                if (b.id != "condition-key") b else b.copy(stateVariants = listOf(payload, b.stateVariants.last()))
            }) }.ok()
            s.setVariantConditions("condition-key", old, next).ok()
            assertEquals(payload.copy(condition = next.first(), andWhen = next.drop(1)), s.key().stateVariants.first())
        }
    }

    @Test fun ambiguousConditionSelectorRefusesRatherThanChangingAnArbitraryFragment() {
        val s = fixture()
        val original = s.key().stateVariants.first()
        val first = original.copy(styleOverride = null)
        val fragment = StateVariant(old.first(), old.drop(1), styleOverride = original.styleOverride)
        s.edit { w -> w.copy(buttons = w.buttons.map { b ->
            if (b.id != "condition-key") b else b.copy(stateVariants = listOf(first, b.stateVariants.last(), fragment))
        }) }.ok()
        val before = s.draftJson()
        val undo = s.undoLabel()
        val result = s.setVariantConditions("condition-key", old, next)
        assertTrue("An ambiguous selector must be refused, got ${result::class.simpleName}", result is EditResult.Unavailable)
        assertEquals("Neither valid fragment may be changed by guessing", before, s.draftJson())
        assertEquals(undo, s.undoLabel())
    }

    @Test fun selectedNonFirstFragmentChangesAloneAndStaleOrIncompleteSelectionsDoNotSave() {
        val s = fixture()
        val original = s.key().stateVariants.first()
        val first = original.copy(styleOverride = null)
        val fragment = StateVariant(old.first(), old.drop(1), styleOverride = original.styleOverride)
        s.edit { w -> w.copy(buttons = w.buttons.map { b ->
            if (b.id != "condition-key") b else b.copy(stateVariants = listOf(first, b.stateVariants.last(), fragment))
        }) }.ok()
        val before = s.draftJson()
        s.setVariantConditions("condition-key", old, next, 2, fragment).ok()
        val after = s.draftJson()
        assertEquals(first, s.key().stateVariants.first())
        assertEquals(fragment.copy(condition = next.first(), andWhen = next.drop(1)), s.key().stateVariants[2])
        s.undo().ok(); assertEquals(before, s.draftJson())
        val redo = s.redoLabel()
        for ((index, expected) in listOf(0 to fragment, 2 to first, -1 to fragment, 3 to fragment,
                                        2 to null, null to fragment)) {
            assertTrue("Must refuse a stale or incomplete row selection", s.setVariantConditions("condition-key", old, next, index, expected) is EditResult.Unavailable)
            assertEquals(before, s.draftJson()); assertEquals(redo, s.redoLabel())
        }
        s.redo().ok(); assertEquals(after, s.draftJson())
        val undo = s.undoLabel()
        assertTrue(s.setVariantConditions("condition-key", old, next, 2, fragment) is EditResult.Unavailable)
        assertEquals(after, s.draftJson()); assertEquals(undo, s.undoLabel())
    }

    @Test fun identicalRowsIncludingSharedObjectReferencesStillTargetOnlyTheSelectedPosition() {
        val s = fixture()
        val original = s.key().stateVariants.first()
        s.edit { w -> w.copy(buttons = w.buttons.map { b ->
            if (b.id != "condition-key") b else b.copy(stateVariants = listOf(original, original, b.stateVariants.last()))
        }) }.ok()
        val before = s.key()
        s.setVariantConditions("condition-key", old, next, 1, original).ok()
        val expected = before.copy(stateVariants = listOf(original,
            original.copy(condition = next.first(), andWhen = next.drop(1)), before.stateVariants.last()))
        assertEquals("Equal payloads must remain separate author rows", expected, s.key())
        s.undo().ok(); assertEquals(before, s.key())
        s.redo().ok(); assertEquals(expected, s.key())
    }

    @Test fun addingAConflictingVariantCannotRewriteAnExistingConjunctionPayload() {
        val s = fixture()
        val before = s.draftJson(); val undo = s.undoLabel(); val active = s.active()
        val result = s.addStateVariant("condition-key", StateVariant(old.first(), old.drop(1), presentation = Presentation(text = "A conflicting new face")))
        assertTrue("Add must reject a conflict instead of rewriting the existing row, got ${result::class.simpleName}", result is EditResult.Rejected)
        assertEquals(before, s.draftJson()); assertEquals(undo, s.undoLabel()); assertEquals(active, s.active())
    }

    @Test fun addingSparseFragmentsAppendsWithoutUpsertingAndHistoryAndRestartKeepEveryRow() {
        val s = fixture()
        val fragments = listOf(
            StateVariant(old.first(), old.drop(1), styleOverride = StyleProperties(borderWidthDp = 2f, borderColor = "#008800")),
            StateVariant(old.first(), old.drop(1), bindings = listOf(Binding(Trigger.SWIPE_DOWN, "condition-swipe"))),
        )
        for (fragment in fragments) {
            val before = s.key()
            s.addStateVariant("condition-key", fragment).ok()
            val expected = before.copy(stateVariants = before.stateVariants + fragment)
            assertEquals("Creation appends a distinct row without touching existing payload", expected, s.key())
            s.undo().ok(); assertEquals(before, s.key())
            s.redo().ok(); assertEquals(expected, s.key())
        }
        val restarted = service()
        assertEquals(s.key(), restarted.key())
        assertTrue(restarted.activate() is ActivateResult.Activated)
        val face = restarted.active().bundle.keyboard("condition-board").groups.getValue("condition-group").keys.single()
            .face(mapOf("mode" to "on", "tone" to "quiet"))
        assertEquals("Authored voice", face.presentation.contentDescription)
        assertEquals("img-water", face.presentation.imageAssetId)
        assertEquals("condition-tap", face.bindings[Trigger.TAP])
        assertEquals("condition-swipe", face.bindings[Trigger.SWIPE_DOWN])
        assertEquals(2f, face.style.borderWidthDp)
    }

    @Test fun invalidOrEmptyNewRowsDoNotSaveOrConsumeRedo() {
        val s = fixture()
        s.setVariantConditions("condition-key", old, next).ok(); s.undo().ok()
        val before = s.draftJson(); val undo = s.undoLabel(); val redo = s.redoLabel(); val active = s.active()
        val shown = Presentation(text = "New face")
        val invalid = listOf(
            StateVariant(old.first()),
            StateVariant(old.first(), presentation = Presentation(), styleOverride = StyleProperties(), bindings = emptyList()),
            StateVariant(old.first(), listOf(old.first()), presentation = shown),
            StateVariant(StateCondition("missing", "yes"), presentation = shown),
            StateVariant(StateCondition("mode", "missing"), presentation = shown),
            StateVariant(StateCondition("undeclared", "yes"), presentation = shown),
            StateVariant(old.first(), bindings = listOf(Binding(Trigger.SWIPE_DOWN, "missing-effect"))),
        )
        for (variant in invalid) {
            assertFalse("Invalid creation must not publish", s.addStateVariant("condition-key", variant) is EditResult.Applied)
            assertEquals(before, s.draftJson()); assertEquals(undo, s.undoLabel()); assertEquals(redo, s.redoLabel()); assertEquals(active, s.active())
        }
        s.redo().ok(); assertEquals(next.toSet(), s.key().stateVariants.first().conditions.toSet())
    }
}
