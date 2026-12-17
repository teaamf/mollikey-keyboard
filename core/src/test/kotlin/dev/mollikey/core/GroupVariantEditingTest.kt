package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.config.PackResult
import dev.mollikey.core.edit.PackArchive
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** D41: GroupVariant authoring commands, validation, pack ownership, undo/redo, BuiltInSync, and runtime isolation. */
class GroupVariantEditingTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun LocalConfigurationService.ws() = draft().workspace!!
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")
    private fun EditResult.refusal(): String = (this as? EditResult.Unavailable ?: error("expected Unavailable, got $this")).message
    private fun EditResult.rejectedRules(): Set<String> = (this as? EditResult.Rejected ?: error("expected Rejected, got $this")).report.errors.map { it.rule }.toSet()

    @Test fun createRenameOverrideReplaceAndDeleteLifecycle() {
        val s = svc()
        val customBtn = s.createButton("ŵ").ok().createdId!!
        s.setInteractionBinding(customBtn, Trigger.TAP, Effect.CommitText("", "ŵ")).ok()

        val created = s.createGroupVariant("Latin Custom", "latin").ok()
        val variantId = created.createdId!!
        assertEquals("latin-custom", variantId)
        assertEquals("Latin Custom", s.ws().groupVariants.single { it.id == variantId }.name)

        s.renameGroupVariant(variantId, "Latin Custom 2").ok()
        assertEquals("Latin Custom 2", s.ws().groupVariants.single { it.id == variantId }.name)

        s.setVariantButtonReplacement(variantId, "key-w", customBtn).ok()
        s.setVariantBindingOverride(variantId, "key-q", Trigger.LONG_PRESS, Effect.CommitText("", "§")).ok()
        s.setVariantBindingOverride(variantId, "key-e", Trigger.DRAG_STEP_LEFT, Effect.MoveCursor("", CursorDirection.LEFT), stepDistanceDp = 20f).ok()

        val v = s.ws().groupVariants.single { it.id == variantId }
        assertTrue(v.overrides.any { it.buttonId == "key-w" && it.replaceWithButtonId == customBtn })
        assertTrue(v.overrides.any { it.buttonId == "key-q" && it.trigger == Trigger.LONG_PRESS })
        assertTrue(v.overrides.any { it.buttonId == "key-e" && it.trigger == Trigger.DRAG_STEP_LEFT && it.stepDistanceDp == 20f })

        // Clearing replacement and binding overrides leaves overrides empty cleanly
        s.setVariantButtonReplacement(variantId, "key-w", null).ok()
        s.setVariantBindingOverride(variantId, "key-q", Trigger.LONG_PRESS, null).ok()
        s.setVariantBindingOverride(variantId, "key-e", Trigger.DRAG_STEP_LEFT, null).ok()
        assertTrue(s.ws().groupVariants.single { it.id == variantId }.overrides.isEmpty())

        // Adding to a keyboard and deleting strips it from Keyboard.groupIds cleanly
        s.addGroupToKeyboard("english", variantId).ok()
        assertTrue(variantId in s.ws().keyboards.single { it.id == "english" }.groupIds)
        s.deleteGroupVariant(variantId).ok()
        assertTrue(s.ws().groupVariants.none { it.id == variantId })
        assertFalse(variantId in s.ws().keyboards.single { it.id == "english" }.groupIds)
    }

    @Test fun enforcesDepthOneAndInputRefusals() {
        val s = svc()
        val before = s.draftJson()

        assertTrue("blank name", s.createGroupVariant("   ", "latin").refusal().isNotBlank())
        assertTrue("depth-1 built-in variant", s.createGroupVariant("Nested", "latin-fr").refusal().contains("not another variant"))
        assertTrue("missing base group", s.createGroupVariant("Orphan", "no-such-group").refusal().contains("no group"))

        val vId = s.createGroupVariant("V1", "latin").ok().createdId!!
        assertTrue("depth-1 personal variant", s.createGroupVariant("Nested", vId).refusal().contains("not another variant"))
        assertTrue("blank rename", s.renameGroupVariant(vId, "").refusal().isNotBlank())
        assertTrue("missing variant", s.renameGroupVariant("no-such-variant", "X").refusal().contains("no group variant"))
        assertTrue("button not in base", s.setVariantButtonReplacement(vId, "jamo-3142", "key-a").refusal().contains("not in"))
        assertTrue("missing replacement button", s.setVariantButtonReplacement(vId, "key-a", "no-such-button").refusal().contains("no key"))
        assertTrue("button not in base for binding", s.setVariantBindingOverride(vId, "jamo-3142", Trigger.TAP, Effect.CommitText("", "x")).refusal().contains("not in"))

        s.undo().ok()
        assertEquals(before, s.draftJson())
    }

    @Test fun packOwnedVariantsAndPackKeyboardsAreProtected() {
        val s = svc()
        val packVariant = GroupVariant("pack-variant", "Pack Variant", baseGroupId = "latin", overrides = emptyList())
        val archive = PackArchive.write(
            id = "org.example.variant-pack",
            name = "Variant Pack",
            packVersion = 1,
            licence = "CC0-1.0",
            attribution = null,
            workspace = Workspace(groupVariants = listOf(packVariant)),
        )
        assertTrue(s.installPack(archive) is PackResult.Installed)
        val before = s.draftJson()

        assertTrue(s.renameGroupVariant(packVariant.id, "Renamed").refusal().contains("pack"))
        assertTrue(s.setVariantButtonReplacement(packVariant.id, "key-a", "key-b").refusal().contains("pack"))
        assertTrue(s.setVariantBindingOverride(packVariant.id, "key-a", Trigger.LONG_PRESS, Effect.CommitText("", "á")).refusal().contains("pack"))
        assertTrue(s.deleteGroupVariant(packVariant.id).refusal().contains("pack"))
        assertEquals(before, s.draftJson())

        // Personal variant referenced by a pack-owned keyboard cannot be deleted until the pack is removed
        val personalId = s.createGroupVariant("Personal For Pack", "latin").ok().createdId!!
        val packBoard = Keyboard("pack-var-board", "Pack Var Board", listOf(personalId), listOf("case", "caps-lock"))
        val boardArchive = PackArchive.write(
            id = "org.example.variant-board-pack",
            name = "Board Pack",
            packVersion = 1,
            licence = "CC0-1.0",
            attribution = null,
            workspace = Workspace(keyboards = listOf(packBoard)),
        )
        assertTrue(s.installPack(boardArchive) is PackResult.Installed)
        val beforeDelete = s.draftJson()
        assertTrue(s.deleteGroupVariant(personalId).refusal().contains("installed from a pack"))
        assertEquals(beforeDelete, s.draftJson())
    }

    @Test fun deletionRefusesLastGroupAndNavigationTargets() {
        val s = svc()
        val vId = s.createGroupVariant("Solo Variant", "latin").ok().createdId!!
        val kbId = s.createKeyboard("Solo Board", vId, declareNeededStates = true).ok().createdId!!
        val before = s.draftJson()

        assertTrue("VAL-003 sole group", s.deleteGroupVariant(vId).refusal().contains("only group"))
        assertEquals(before, s.draftJson())

        // Add another group to kb, then point a button at vId via Navigate -> delete still refused
        s.addGroupToKeyboard(kbId, "symbols").ok()
        val navBtn = s.createButton("Go").ok().createdId!!
        s.setInteractionBinding(navBtn, Trigger.TAP, Effect.Navigate("", vId)).ok()
        assertTrue("Navigate target", s.deleteGroupVariant(vId).refusal().contains("goes to this variant"))

        // Remove Navigate binding -> deletion succeeds and cleans up
        s.removeInteractionBinding(navBtn, Trigger.TAP).ok()
        s.deleteGroupVariant(vId).ok()
        assertTrue(s.ws().groupVariants.none { it.id == vId })
    }

    @Test fun validatorEnforcesHoldConflictStepDistanceAndUndeclaredStates() {
        val s = svc()
        val vId = s.createGroupVariant("Validation Variant", "latin").ok().createdId!!
        s.addGroupToKeyboard("english", vId).ok()
        val before = s.draftJson()

        // VAL-022: delete already binds REPEAT, so adding LONG_PRESS on delete inside variant is rejected
        assertTrue("VAL-022 hold conflict", "VAL-022" in s.setVariantBindingOverride(vId, "delete", Trigger.LONG_PRESS, Effect.CommitText("", "x")).rejectedRules())

        // VAL-033: stepDistanceDp on non-step trigger or out of 1..400 range is rejected
        assertTrue("VAL-033 non-step", "VAL-033" in s.setVariantBindingOverride(vId, "key-q", Trigger.TAP, Effect.CommitText("", "q"), stepDistanceDp = 12f).rejectedRules())
        assertTrue("VAL-033 out of range", "VAL-033" in s.setVariantBindingOverride(vId, "key-q", Trigger.DRAG_STEP_LEFT, Effect.MoveCursor("", CursorDirection.LEFT), stepDistanceDp = 500f).rejectedRules())

        // VAL-008: binding override referencing state not declared on 'english' is rejected
        assertTrue("VAL-008 undeclared state", "VAL-008" in s.setVariantBindingOverride(vId, "key-q", Trigger.LONG_PRESS, Effect.SetState("", "hangul-shift", "on")).rejectedRules())
        assertEquals(before, s.draftJson())
    }

    @Test fun undoRedoAndBuiltInSyncRestoreWorkOnLatinFr() {
        val s = svc()
        val stockJson = s.draftJson()
        assertTrue(s.editedBuiltIns().isEmpty())

        s.setVariantBindingOverride("latin-fr", "key-q", Trigger.LONG_PRESS, Effect.CommitText("", "œ")).ok()
        s.setVariantButtonReplacement("latin-fr", "key-w", "key-z").ok()
        val editedJson = s.draftJson()
        assertTrue(ObjectRef(Kind.GROUP, "latin-fr") in s.editedBuiltIns())

        s.undo().ok()
        s.undo().ok()
        assertEquals(stockJson, s.draftJson())
        assertTrue(s.editedBuiltIns().isEmpty())

        s.redo().ok()
        s.redo().ok()
        assertEquals(editedJson, s.draftJson())
        assertTrue(ObjectRef(Kind.GROUP, "latin-fr") in s.editedBuiltIns())

        s.restoreOriginal(ObjectRef(Kind.GROUP, "latin-fr")).ok()
        assertEquals(
            Templates.workspace().groupVariants.single { it.id == "latin-fr" },
            s.ws().groupVariants.single { it.id == "latin-fr" },
        )
        assertTrue(s.editedBuiltIns().isEmpty())
    }

    @Test fun runtimeSessionExecutesVariantOverridesWithoutMutatingBaseGroup() {
        val s = svc()
        val customBtn = s.createButton("ŵ").ok().createdId!!
        s.setInteractionBinding(customBtn, Trigger.TAP, Effect.CommitText("", "ŵ")).ok()

        val vId = s.createGroupVariant("Latin Runtime", "latin").ok().createdId!!
        s.setVariantButtonReplacement(vId, "key-w", customBtn).ok()
        s.setVariantBindingOverride(vId, "key-q", Trigger.LONG_PRESS, Effect.CommitText("", "§")).ok()
        s.addGroupToKeyboard("english", vId).ok()
        assertTrue(s.activate() is ActivateResult.Activated)

        val ed = FakeEditor()
        val session = KeyboardSession(s.active().bundle, "english", ed, FakePlatform())

        // In the variant group: replacement and binding override both take effect
        session.showGroup(vId)
        session.tap("ŵ")
        session.tap("q", Trigger.LONG_PRESS)
        assertEquals("ŵ§", ed.visible)

        // D31 negative control: base 'latin' group is completely unchanged
        session.showGroup("latin")
        session.tap("w")
        val baseQ = session.activeGroup.keys.single { it.buttonId == "key-q" }
        assertFalse("base key-q must NOT inherit variant long-press", session.trigger(baseQ, Trigger.LONG_PRESS))
        assertEquals("ŵ§w", ed.visible)
    }
}
