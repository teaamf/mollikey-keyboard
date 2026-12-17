package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.config.PackResult
import dev.mollikey.core.edit.Copying
import dev.mollikey.core.edit.KeyboardEditing
import dev.mollikey.core.edit.PackArchive
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Visual editor slice 2: keyboard-level editing through explicit commands that change only the keyboard's references. */
class KeyboardEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun LocalConfigurationService.ws() = draft().workspace!!
    private fun LocalConfigurationService.kb(id: String) = ws().keyboards.single { it.id == id }
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")
    private fun EditResult.refusal(): String = (this as? EditResult.Unavailable ?: error("expected a refusal, got $this")).message

    /** The owner's completion test, in core: create → groups → start → language → feedback → theme → states → activate. */
    @Test fun aKeyboardBuiltFromScratchActivatesAndStartsWhereChosen() {
        val s = svc()
        val id = s.createKeyboard("Test pad", "symbols").ok().createdId!!
        assertEquals("test-pad", id)
        assertTrue(s.addGroupToKeyboard(id, "latin", declareNeededStates = true) is EditResult.Applied)
        s.setInitialGroup(id, "latin").ok()
        s.setLanguageProfile(id, "fr").ok()
        s.setFeedbackProfile(id, "spoken").ok()
        s.setTheme(id, "high-contrast").ok()
        assertEquals(Keyboard(id, "Test pad", listOf("latin", "symbols"), listOf("case", "caps-lock"), "fr", "spoken", "high-contrast"), s.kb(id))
        assertTrue(s.activate() is ActivateResult.Activated)
        val ed = FakeEditor(); val session = KeyboardSession(s.active().bundle, id, ed, FakePlatform())
        assertEquals("starts in the chosen group", "latin", session.state.groupId)
        session.tap("⇧"); session.type("Hi")
        assertEquals("the declared states work: shift is one-shot", "Hi", ed.visible)
    }

    @Test fun groupsThatUseUndeclaredStatesAreRefusedWithTheStatesNamed() {
        val s = svc()
        val refusal = s.createKeyboard("Pad", "latin").refusal()
        assertTrue(refusal, "case" in refusal && "caps-lock" in refusal && "Declare them too" in refusal)
        assertTrue("nothing was created", s.ws().keyboards.none { it.name == "Pad" })
        val id = s.createKeyboard("Pad", "latin", declareNeededStates = true).ok().createdId!!
        assertEquals(listOf("case", "caps-lock"), s.kb(id).stateIds)
    }

    @Test fun addingAGroupToAnInstalledKeyboardRefusesBeforeChangingDraftHistoryOrActivation() {
        val config = svc()
        val pack = "org.example.keyboards"
        val installed = Keyboard("fixture-board", "Pack board", listOf("symbols"))
        val archive = PackArchive.write(pack, "Fixture pack", 1, "CC0-1.0", null, Workspace(keyboards = listOf(installed)))
        assertTrue(config.installPack(archive) is PackResult.Installed)
        assertTrue(config.activate() is ActivateResult.Activated)
        val activeGeneration = config.active().generation
        config.createKeyboard("Unrelated personal board", "symbols").ok()
        val future = config.draftJson()
        config.undo().ok()
        assertTrue(config.canRedo())
        val before = config.draftJson()
        val undo = config.undoLabel()
        val redo = config.redoLabel()

        val refusals = listOf(
            config.addGroupToKeyboard(installed.id, "latin").refusal(),
            config.addGroupToKeyboard(installed.id, "latin", declareNeededStates = true).refusal(),
            config.edit { KeyboardEditing.addGroup(it, installed.id, "latin", declareNeededStates = true) }.refusal(),
        )
        refusals.forEach { assertTrue(it, "Make a copy" in it) }
        assertEquals(installed, config.kb(installed.id))
        assertEquals(before, config.draftJson())
        assertEquals(undo, config.undoLabel())
        assertEquals(redo, config.redoLabel())
        assertEquals(activeGeneration, config.active().generation)
        config.redo().ok()
        assertEquals(future, config.draftJson())
    }

    @Test fun addingGroupsToShippedAndCopiedKeyboardsStillWorksThroughPackRemovalUndoAndRestart() {
        val config = svc()
        val pack = "org.example.keyboards"
        val installed = Keyboard("fixture-board", "Pack board", listOf("symbols"))
        val archive = PackArchive.write(pack, "Fixture pack", 1, "CC0-1.0", null, Workspace(keyboards = listOf(installed)))
        assertTrue(config.installPack(archive) is PackResult.Installed)
        config.edit { Copying.copyKeyboard(it, installed.id, "Personal copy").first }.ok()
        val copy = config.ws().keyboards.single { it.name == "Personal copy" }.id
        val copiedGroups = config.kb(copy).groupIds
        assertNotEquals(installed.groupIds.single(), copiedGroups.single())
        config.addGroupToKeyboard(copy, "latin", declareNeededStates = true).ok()
        val ownLayout = config.createLayout(1, 2).ok().createdId!!
        val ownGroup = config.createGroup("Personal row", ownLayout, "key-a").ok().createdId!!
        config.addGroupToKeyboard("english", ownGroup).ok()
        config.removePack(pack).ok()
        assertTrue(config.ws().keyboards.none { it.id == installed.id })
        assertEquals(copiedGroups + "latin", config.kb(copy).groupIds)
        config.undo().ok()
        assertEquals(installed, config.kb(installed.id))
        assertTrue(config.activate() is ActivateResult.Activated)

        val reopened = svc()
        assertEquals(copiedGroups + "latin", reopened.kb(copy).groupIds)
        assertTrue(ownGroup in reopened.active().bundle.keyboard("english").navigableGroupIds)
        assertEquals(installed, reopened.kb(installed.id))
    }

    @Test fun theStartingGroupIsAlwaysOneOfTheKeyboardsGroupsAndNeverChosenSilently() {
        val s = svc()
        assertTrue(s.setInitialGroup("english", "hangul").refusal().contains("before starting with it"))
        val before = s.draftJson()
        assertTrue(s.removeGroupFromKeyboard("english", "latin").refusal().contains("choose another starting group"))
        assertTrue(s.removeGroupFromKeyboard("english", "latin", newStartGroupId = "hangul").refusal().contains("choose another starting group"))
        assertEquals("refusals save nothing", before, s.draftJson())
        s.removeGroupFromKeyboard("english", "latin", newStartGroupId = "symbols").ok()
        assertEquals(listOf("symbols", "emoji"), s.kb("english").groupIds)
        val pad = s.createKeyboard("Solo", "emoji").ok().createdId!!
        assertTrue(s.removeGroupFromKeyboard(pad, "emoji", "emoji").refusal().contains("at least one group"))
    }

    /** Removing a group from a keyboard is membership only: the group, and every other keyboard using it, are untouched. */
    @Test fun removingAGroupFromAKeyboardNeverDeletesTheGroup() {
        val s = svc()
        val before = s.ws()
        s.removeGroupFromKeyboard("english", "symbols").ok()
        val after = s.ws()
        assertEquals(before.groups, after.groups)
        assertEquals(before.keyboards.filter { it.id != "english" }, after.keyboards.filter { it.id != "english" })
        assertTrue("symbols" in after.keyboards.single { it.id == "french" }.groupIds)
    }

    @Test fun aStateInUseCantBeRemovedAndTheRefusalSaysWhatUsesIt() {
        val s = svc()
        val refusal = s.removeStateFromKeyboard("english", "case").refusal()
        assertEquals("names the group by its display name, with a count", "Can't remove 'case': 27 keys in Latin letters use it", refusal)
        assertTrue("case" in s.kb("english").stateIds)
        // An unused state can be declared and removed again.
        val pad = s.createKeyboard("Emoji only", "emoji").ok().createdId!!
        s.addStateToKeyboard(pad, "case").ok()
        s.removeStateFromKeyboard(pad, "case").ok()
        assertEquals(emptyList<String>(), s.kb(pad).stateIds)
    }

    /** Changing a keyboard's references never modifies the referenced objects, nor anything but that keyboard. */
    @Test fun referenceChangesTouchOnlyTheKeyboard() {
        val s = svc()
        val before = s.ws()
        s.setTheme("english", "light").ok(); s.setFeedbackProfile("english", "spoken").ok(); s.setLanguageProfile("english", null).ok()
        s.renameKeyboard("english", "My English").ok()
        val after = s.ws()
        assertEquals(before.copy(keyboards = emptyList()), after.copy(keyboards = emptyList(), editedBuiltIns = emptyList()))
        assertEquals("the built-in keyboard now counts as changed (D57)", listOf("KEYBOARD:english"), after.editedBuiltIns)
        assertEquals(before.keyboards.filter { it.id != "english" }, after.keyboards.filter { it.id != "english" })
        assertEquals(Keyboard("english", "My English", listOf("latin", "symbols", "emoji"), listOf("case", "caps-lock"), null, "spoken", "light", toolbarGroupId = "toolbar"), s.kb("english"))
        assertTrue(s.setTheme("english", "no-such-theme").refusal().isNotEmpty())
        assertTrue(s.renameKeyboard("english", " ").refusal().isNotEmpty())
    }

    @Test fun sharedUseIsVisible() {
        val s = svc()
        val latinUsers = s.keyboardsUsing(ObjectRef(Kind.GROUP, "latin"))
        assertTrue(latinUsers.toString(), latinUsers.containsAll(listOf("english", "chinese-pinyin", "japanese-romaji")))
        assertFalse("korean" in latinUsers)
        assertEquals(s.ws().keyboards.count { it.themeId == "dark" }, s.keyboardsUsing(ObjectRef(Kind.THEME, "dark")).size)
        assertEquals(listOf("communication"), s.keyboardsUsing(ObjectRef(Kind.FEEDBACK_PROFILE, "spoken")))
    }

    @Test fun copyAndDeleteKeyboardRespectSetKeyboardBoundaries() {
        val s = svc()
        val firstLayout = s.createLayout(1, 3).ok().createdId!!
        val firstGroupId = s.createGroup("Switch group", firstLayout, "key-a").ok().createdId!!
        val first = s.createKeyboard("First board", firstGroupId, declareNeededStates = true).ok().createdId!!
        val second = s.createKeyboard("Second board", "emoji").ok().createdId!!
        val (wsWithKey, btnId) = dev.mollikey.core.edit.ButtonEditing.createButton(s.ws(), "To second")
        val wsBound = dev.mollikey.core.edit.Editing.setInteractionBinding(wsWithKey, btnId, Trigger.TAP, Effect.SetKeyboard("", second))
        val wsSelf = dev.mollikey.core.edit.ButtonEditing.createButton(wsBound, "To self").let { (w, selfBtn) ->
            dev.mollikey.core.edit.Editing.setInteractionBinding(w, selfBtn, Trigger.TAP, Effect.SetKeyboard("", first)) to selfBtn
        }
        val wsPlaced = dev.mollikey.core.edit.GroupEditing.addPlacement(
            dev.mollikey.core.edit.GroupEditing.addPlacement(wsSelf.first, firstGroupId, btnId, 0, 1),
            firstGroupId, wsSelf.second, 0, 2,
        )

        // Copying 'first' keeps the external SetKeyboard pointing to 'second' (without duplicating 'second') and rewrites self-target to the copy.
        val (copiedWs, copyId) = Copying.copyKeyboard(wsPlaced, first, "First copy")
        assertEquals(wsPlaced.keyboards.size + 1, copiedWs.keyboards.size)
        assertTrue(dev.mollikey.core.validation.Validator.validate(copiedWs).errors.isEmpty())
        val copyEffects = copiedWs.keyboards.single { it.id == copyId }.let { k ->
            dev.mollikey.core.validation.Reachability.forKeyboard(WorkspaceIndex(copiedWs), k).effects.mapNotNull { eid ->
                copiedWs.effects.first { it.id == eid } as? Effect.SetKeyboard
            }
        }
        assertEquals(setOf(second, copyId), copyEffects.map { it.keyboardId }.toSet())

        // Deleting 'second' is refused while a key in 'first' still switches to it.
        val refusal = assertThrows(dev.mollikey.core.edit.Refusal::class.java) {
            dev.mollikey.core.edit.Deleting.deleteKeyboard(wsPlaced, second, alsoUnused = true)
        }
        assertTrue(refusal.message!!, "To second" in refusal.message!!)

        // Deleting 'copyId' (whose own group contains a self-targeting SetKeyboard) succeeds cleanly with alsoUnused = true.
        val afterCopyDelete = dev.mollikey.core.edit.Deleting.deleteKeyboard(copiedWs, copyId, alsoUnused = true)
        assertTrue(afterCopyDelete.keyboards.none { it.id == copyId })
        assertTrue(dev.mollikey.core.validation.Validator.validate(afterCopyDelete).errors.isEmpty())
    }

    @Test fun deleteGroupClearsToolbarGroupIdWithoutDanglingValidationRef() {
        val base = svc().ws()
        val tbGroup = dev.mollikey.core.model.Group("temp-tb", name = "Temp toolbar", layoutId = "toolbar-7",
            placements = listOf(dev.mollikey.core.model.Placement("space", 0, 0)))
        val (wsWithBoard, boardId) = dev.mollikey.core.edit.KeyboardEditing.create(
            base.copy(groups = base.groups + tbGroup), "With Toolbar", "latin", declareNeededStates = true,
        )
        val attached = wsWithBoard.copy(keyboards = wsWithBoard.keyboards.map { if (it.id == boardId) it.copy(toolbarGroupId = "temp-tb") else it })
        val afterDelete = dev.mollikey.core.edit.Deleting.deleteGroup(attached, "temp-tb")
        assertNull(afterDelete.keyboards.single { it.id == boardId }.toolbarGroupId)
        assertTrue(dev.mollikey.core.validation.Validator.validate(afterDelete).errors.isEmpty())
    }

    @Test fun setKeyboardBarSteadyTogglesCompiledBarSteady() {
        val s = svc()
        assertFalse(s.draft().bundle!!.keyboard("english").barSteady)
        s.setKeyboardBarSteady("english", true).ok()
        assertTrue(s.draft().bundle!!.keyboard("english").barSteady)
        s.setKeyboardBarSteady("english", false).ok()
        assertFalse(s.draft().bundle!!.keyboard("english").barSteady)

        val wsPack = s.ws().copy(packs = listOf(dev.mollikey.core.model.InstalledPack(
            id = "ext-pack", name = "Pack", version = 1, licence = "CC0-1.0", objects = listOf("KEYBOARD:french"),
        )))
        try {
            dev.mollikey.core.edit.KeyboardEditing.setBarSteady(wsPack, "french", true)
            fail("expected pack-owned keyboard barSteady edit to be refused")
        } catch (_: dev.mollikey.core.edit.Refusal) {}
    }

    @Test fun dvorakTemplateHasAll26LettersAndCompilesCleanly() {
        val ws = dev.mollikey.core.templates.Templates.workspace()
        val (next, boardId) = dev.mollikey.core.edit.CreationFlows.newKeyboardFromTemplate(
            ws, "Dvorak", dev.mollikey.core.edit.CreationFlows.Template.DVORAK_ENGLISH)
        val report = dev.mollikey.core.validation.Validator.validate(next)
        assertEquals(emptyList<dev.mollikey.core.validation.Issue>(), report.errors)
        val bundle = (dev.mollikey.core.compile.Compiler.compile(next) as dev.mollikey.core.compile.CompileResult.Ok).bundle
        val labels = bundle.keyboard(boardId).groups.values.flatMap { g -> g.keys.mapNotNull { it.base.presentation.text } }.toSet()
        for (ch in 'a'..'z') assertTrue("Missing Dvorak letter '$ch'", ch.toString() in labels)
    }
}
