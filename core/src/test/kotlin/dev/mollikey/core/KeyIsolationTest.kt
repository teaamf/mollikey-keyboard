package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.config.*
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KeyIsolationTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun service() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun EditResult.ok() = this as? EditResult.Applied ?: error("Not applied: $this")
    private fun compiled(w: Workspace) = (Compiler.compile(w) as CompileResult.Ok).bundle

    @Test fun onlyTheChosenKeyboardAndOccurrenceChangeAndOneUndoRestoresTheCopy() {
        val s = service(); val before = s.draftJson(); val original = s.draft().workspace!!
        val at = original.groups.single { it.id == "latin" }.placements.first { it.buttonId == "key-a" }
        val local = s.isolateKeyForKeyboard("english", "latin", at.row, at.column).ok()
        val ownId = requireNotNull(local.createdId); val isolatedWorkspace = requireNotNull(local.state.workspace)
        assertEquals(setOf("english"), s.usage(ownId)!!.keyboards)
        assertEquals("only one base group is copied", original.groups.size + 1, isolatedWorkspace.groups.size)
        assertEquals("navigation buttons still shared", original.buttons.size + 1, isolatedWorkspace.buttons.size)
        val isolated = s.draftJson()
        assertTrue(s.undo() is EditResult.Applied); assertEquals(before, s.draftJson())
        assertTrue(s.redo() is EditResult.Applied); assertEquals(isolated, s.draftJson())
        s.setLabel(ownId, "local", "local").ok()
        val after = s.draft().workspace!!; val b0 = compiled(original); val b1 = compiled(after)
        original.keyboards.filter { it.id != "english" }.forEach { k ->
            assertEquals("${k.id} untouched", b0.keyboard(k.id), b1.keyboard(k.id))
        }
        val nav = original.buttons.first { b -> b.bindings.any { ix -> original.effects.any { it.id == ix.effectId && it is Effect.Navigate } } }
        s.setLabel(nav.id, "shared navigation", null).ok()
        assertEquals("shared navigation", s.draft().workspace!!.buttons.single { it.id == nav.id }.presentation.text)
        assertTrue(s.activate() is ActivateResult.Activated)
        val reopened = service()
        val active = reopened.active().bundle.keyboard("english")
        assertEquals("local", active.groups.getValue(local.createdPlacement!!.contextGroupId).keys.single { it.row == at.row && it.column == at.column }.base.presentation.text)
    }

    @Test fun languageVariantAndItsOtherOverridesArePreserved() {
        val s = service(); val ws = s.draft().workspace!!; val v = ws.groupVariants.single { it.id == "latin-fr" }
        val group = WorkspaceIndex(ws).resolveGroup(v.id)!!.group
        val at = group.placements.first { it.buttonId.startsWith("key-e") }
        val before = compiled(ws).keyboard("french").groups.getValue(v.id)
        val local = s.isolateKeyForKeyboard("french", v.id, at.row, at.column).ok()
        val actual = local.state.bundle!!.keyboard("french").groups.getValue(local.createdPlacement!!.contextGroupId)
        assertEquals(before.keys.map { it.row to it.column }, actual.keys.map { it.row to it.column })
        assertEquals("selected accent binding survives", before.keys.single { it.row == at.row && it.column == at.column }.base.bindings.keys,
            actual.keys.single { it.row == at.row && it.column == at.column }.base.bindings.keys)
        assertEquals("other keyboards retain the original language variant", compiled(ws).keyboard("english"), local.state.bundle.keyboard("english"))
    }

    @Test fun aRepeatedButtonIsDetachedAtOnePlacementOnly() {
        val s = service()
        s.edit { w -> w.copy(groups = w.groups.map { g -> if (g.id != "latin") g else g.copy(placements = g.placements.map { if (it.buttonId == "key-b") it.copy(buttonId = "key-a") else it }) }) }.ok()
        val ws = s.draft().workspace!!; val at = ws.groups.single { it.id == "latin" }.placements.first { it.buttonId == "key-a" }
        val local = s.isolateKeyForKeyboard("english", "latin", at.row, at.column).ok()
        val group = local.state.bundle!!.keyboard("english").groups.getValue(local.createdPlacement!!.contextGroupId)
        assertEquals(1, group.keys.count { it.buttonId == local.createdId })
        assertEquals(1, group.keys.count { it.buttonId == "key-a" })
    }

    @Test fun popupAncestorsAndNavigationCyclesReachTheLocalCopyButOtherKeyboardsDoNot() {
        val base = Fixtures.minimal().let { w -> w.copy(
            keyboards = listOf(w.keyboards.single().copy(id = "one"), w.keyboards.single().copy(id = "two")),
            groups = w.groups + Group("pop", layoutId = "l", placements = listOf(Placement("a", 0, 0), Placement("home", 0, 1))),
            buttons = w.buttons + Button("open", presentation = Presentation("open"), bindings = listOf(Binding(Trigger.TAP, "show"))) +
                Button("home", presentation = Presentation("home"), bindings = listOf(Binding(Trigger.TAP, "home"))),
            effects = w.effects + Effect.ShowPopup("show", "pop") + Effect.Navigate("home", "g"),
        ).let { x -> x.copy(groups = x.groups.map { if (it.id == "g") it.copy(placements = it.placements + Placement("open", 0, 3)) else it }, layouts = x.layouts.map { it.copy(columns = 4) }) } }
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { base }
        val local = s.isolateKeyForKeyboard("one", "pop", 0, 0).ok()
        s.setLabel(local.createdId!!, "own", null).ok()
        val b = s.draft().bundle!!
        val ed = FakeEditor(); val one = KeyboardSession(b, "one", ed, FakePlatform())
        one.tap("open"); assertEquals(local.createdPlacement!!.contextGroupId, one.state.popupGroupId)
        assertTrue(one.popupGroup!!.keys.any { it.base.presentation.text == "own" })
        val two = KeyboardSession(b, "two", FakeEditor(), FakePlatform()); two.tap("open")
        assertEquals("pop", two.state.popupGroupId)
        assertEquals("ordinary navigation object stays shared", base.buttons.single { it.id == "home" }, s.draft().workspace!!.buttons.single { it.id == "home" })
    }

    @Test fun staleOrForeignLocationsAreRefusedWithoutHistoryOrDraftChanges() {
        val s = service(); val before = s.draftJson(); val history = (s.undoLabel() to s.redoLabel())
        assertTrue(s.isolateKeyForKeyboard("english", "hangul", 0, 0) is EditResult.Unavailable)
        assertTrue(s.isolateKeyForKeyboard("english", "latin", 99, 99) is EditResult.Unavailable)
        assertEquals(before, s.draftJson()); assertEquals(history, (s.undoLabel() to s.redoLabel()))
    }

    @Test fun aRedirectedPopupLinkRetainsItsGroupVariantDragDistance() {
        val w = Fixtures.minimal()
        val trigger = Trigger.DRAG_STEP_RIGHT
        val base = w.copy(
            keyboards = listOf(w.keyboards.single().copy(groupIds = listOf("entry"))),
            groups = w.groups + Group("pop", layoutId = "l", placements = listOf(Placement("del", 0, 0))),
            groupVariants = listOf(GroupVariant("entry", baseGroupId = "g",
                overrides = listOf(VariantOverride("a", trigger = trigger, effectId = "show", stepDistanceDp = 10f)))),
            buttons = w.buttons.map {
                if (it.id == "a") it.copy(bindings = it.bindings + Binding(trigger, "show", 16f)) else it
            },
            effects = w.effects + Effect.ShowPopup("show", "pop"),
        )
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { base }
        val local = s.isolateKeyForKeyboard("kb", "pop", 0, 0).ok()
        val bundle = local.state.bundle!!
        val keyboard = bundle.keyboard("kb")
        val link = keyboard.groups.getValue(keyboard.initialGroupId).keys.single { trigger in it.base.bindings }.base
        assertEquals(10f, link.stepDistancesDp[trigger])
        val effect = bundle.effects.getValue(link.bindings.getValue(trigger)) as Effect.ShowPopup
        assertEquals(local.createdPlacement!!.contextGroupId, effect.groupId)

        val inheritedBase = base.copy(groupVariants = base.groupVariants.map { variant ->
            variant.copy(overrides = variant.overrides.map { it.copy(stepDistanceDp = null) })
        })
        val inherited = LocalConfigurationService(GenerationStore(tmp.newFolder())) { inheritedBase }
        val isolated = inherited.isolateKeyForKeyboard("kb", "pop", 0, 0).ok()
        val isolatedWorkspace = isolated.state.workspace!!
        val redirected = isolatedWorkspace.groupVariants.single { it.id == isolatedWorkspace.keyboards.single().groupIds.single() }
        assertNull(redirected.overrides.single { it.trigger == trigger }.stepDistanceDp)
        val updated = inherited.setInteractionBinding("a", trigger, Effect.ShowPopup("", "pop"), 20f).ok()
        val updatedKeyboard = updated.state.bundle!!.keyboard("kb")
        val updatedLink = updatedKeyboard.groups.getValue(updatedKeyboard.initialGroupId).keys.single { trigger in it.base.bindings }.base
        assertEquals(20f, updatedLink.stepDistancesDp[trigger])
    }

    @Test fun aStateDependentPopupKeepsItsConditionAndReachesOnlyTheLocalKey() {
        val base = Fixtures.minimal().let { w -> w.copy(
            keyboards = listOf(w.keyboards.single().copy(id = "one"), w.keyboards.single().copy(id = "two")),
            layouts = w.layouts.map { it.copy(columns = 4) },
            groups = w.groups.map { it.copy(placements = it.placements + Placement("open", 0, 3)) } +
                Group("pop", layoutId = "l", placements = listOf(Placement("del", 0, 0))),
            buttons = w.buttons + Button("open", presentation = Presentation("open"),
                stateVariants = listOf(StateVariant(StateCondition("case", "upper"), bindings = listOf(Binding(Trigger.TAP, "show"))))),
            effects = w.effects + Effect.ShowPopup("show", "pop"),
        ) }
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { base }
        val local = s.isolateKeyForKeyboard("one", "pop", 0, 0).ok()
        s.setLabel(local.createdId!!, "own", null).ok()
        val bundle = s.draft().bundle!!
        val editor = FakeEditor().apply { commitText("ab") }
        val one = KeyboardSession(bundle, "one", editor, FakePlatform())
        assertNull(one.face(one.activeGroup.keys.single { it.base.presentation.text == "open" }).bindings[Trigger.TAP])
        one.tap("Shift"); one.tap("open")
        assertEquals(local.createdPlacement!!.contextGroupId, one.state.popupGroupId)
        assertTrue(one.popupGroup!!.keys.any { one.face(it).presentation.text == "own" })
        one.tap("own"); assertEquals("a", editor.visible)
        assertEquals(compiled(base).keyboard("two"), bundle.keyboard("two"))
        val two = KeyboardSession(bundle, "two", FakeEditor(), FakePlatform())
        two.tap("Shift"); two.tap("open")
        assertEquals("pop", two.state.popupGroupId)
        assertEquals("⌫", two.face(two.popupGroup!!.keys.single()).presentation.text)
    }

    @Test fun failedIsolationWriteKeepsTheUsableDraftActivationAndHistory() {
        val s = service(); s.setLabel("key-q", "Q", null).ok(); assertTrue(s.activate() is ActivateResult.Activated)
        val before = s.draftJson(); val active = s.active(); val history = s.undoLabel() to s.redoLabel()
        val blocker = File(tmp.root, ".workspace.json.tmp"); assertTrue(blocker.mkdir())
        val r = s.isolateKeyForKeyboard("english", "latin", 1, 1)
        assertTrue(r.toString(), r is EditResult.Unavailable)
        assertTrue("a storage refusal, not a bad-location refusal", (r as EditResult.Unavailable).message.startsWith("Could not save"))
        assertEquals(before, s.draftJson()); assertEquals(active, s.active())
        assertEquals(history, s.undoLabel() to s.redoLabel())
        assertTrue(blocker.delete())
    }

    @Test fun aPackKeyboardCannotBeRepointedByLocalIsolation() {
        val base = Templates.workspace().let { it.copy(packs = listOf(InstalledPack("org.example.readonly", "Example", 1, "CC0-1.0", objects = listOf("KEYBOARD:english")))) }
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { base }
        assertTrue(ObjectRef(Kind.KEYBOARD, "english") in s.readOnlyObjects())
        val before = s.draftJson()
        assertTrue(s.isolateKeyForKeyboard("english", "latin", 1, 1) is EditResult.Unavailable)
        assertEquals(before, s.draftJson()); assertNull(s.undoLabel())
    }
}

