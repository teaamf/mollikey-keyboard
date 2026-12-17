package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.*
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** D46: copies of built-ins, deleting your own objects, ways between groups, templates, and undo. */
class EditorPhaseOneTest {
    @get:Rule val tmp = TemporaryFolder()
    private val base = Templates.workspace()
    private fun ok(ws: Workspace) = Compiler.compile(ws).let { assertTrue((it as? CompileResult.Rejected)?.report?.errors.toString(), it is CompileResult.Ok) }

    @Test fun aCopiedKeyboardIsEntirelyItsOwnAndSharesOnlyResources() {
        val (ws, id) = Copying.copyKeyboard(base, "english", "My English")
        ok(ws)
        val copy = ws.keyboards.single { it.id == id }
        val original = base.keyboards.single { it.id == "english" }
        assertEquals("My English", copy.name)
        assertTrue("its groups are new", copy.groupIds.none { it in original.groupIds })
        val copiedKeys = copy.groupIds.flatMap { g -> ws.groups.firstOrNull { it.id == g }?.placements.orEmpty().map { it.buttonId } }
        assertTrue("its keys are new", copiedKeys.isNotEmpty() && copiedKeys.none { k -> base.buttons.any { it.id == k } })
        // Keys that go to another group go to the copy's group, not the original's.
        val navTargets = copiedKeys.flatMap { k -> ws.buttons.single { it.id == k }.bindings }.mapNotNull { b -> ws.effects.single { it.id == b.effectId } as? Effect.Navigate }
            .map { it.groupId }
        assertTrue("navigation stays inside the copy: $navTargets", navTargets.isNotEmpty() && navTargets.all { it in copy.groupIds || ws.groupVariants.any { v -> v.id == it } })
        // Shared resources are reused, not duplicated.
        assertEquals(base.states, ws.states); assertEquals(base.themes, ws.themes); assertEquals(base.languageProfiles, ws.languageProfiles)
        assertEquals(original.languageProfileId, copy.languageProfileId)
        // Changing the copy leaves the original as it was.
        val firstKey = copiedKeys.first()
        val changed = ButtonEditing.setPresentation(ws, firstKey, "changed", null, null, "changed")
        assertEquals(base.buttons, changed.buttons.filter { b -> base.buttons.any { it.id == b.id } })
    }

    @Test fun aCopiedGroupKeepsGoingToTheOriginalNeighbours() {
        val letters = base.keyboards.single { it.id == "english" }.groupIds.first()
        val (ws, gid) = Copying.copyGroup(base, letters)
        ok(ws)
        val keys = ws.groups.single { it.id == gid }.placements.map { it.buttonId }
        assertTrue(keys.none { k -> base.buttons.any { it.id == k } })
        val nav = keys.flatMap { k -> ws.buttons.single { it.id == k }.bindings }.mapNotNull { b -> ws.effects.single { it.id == b.effectId } as? Effect.Navigate }
        assertTrue("navigation targets are the originals: $nav", nav.all { n -> base.groups.any { it.id == n.groupId } || base.groupVariants.any { it.id == n.groupId } })
    }

    @Test fun deletingRefusesWhatWouldBreakAndRemovesOnlyWhatItSays() {
        val (w1, kid) = CreationFlows.newKeyboard(base, "Mine", CreationFlows.GroupChoice.New("Main", 1, 3, CreationFlows.KeyChoice.New("a", KeyAction.TypeText("a"))))
        val gid = w1.keyboards.single { it.id == kid }.groupIds.single()
        val onlyKey = w1.groups.single { it.id == gid }.placements.single().buttonId
        assertThrows(Refusal::class.java) { Deleting.deleteKey(w1, onlyKey) }
        assertThrows(Refusal::class.java) { Deleting.deleteGroup(w1, gid) }
        val (w2, other) = CreationFlows.newKeyAt(w1, "b", KeyAction.TypeText("b"), gid, 0, 1)
        val w3 = Deleting.deleteKey(w2, onlyKey); ok(w3)
        assertEquals(listOf(other), w3.groups.single { it.id == gid }.placements.map { it.buttonId })
        assertTrue("its now-unused action went with it", w3.effects.size < w2.effects.size)
        val w4 = Deleting.deleteKeyboard(w3, kid); ok(w4)
        assertTrue(w4.keyboards.none { it.id == kid }); assertTrue("the group stays in the library", w4.groups.any { it.id == gid })
    }

    @Test fun aGroupNoKeyOpensIsFoundAndTheWayThereAndBackIsAdded() {
        val (w1, kid) = CreationFlows.newKeyboard(base, "Mine", CreationFlows.GroupChoice.New("Main", 2, 2, CreationFlows.KeyChoice.New("a", KeyAction.TypeText("a"))))
        val (w2, g2) = CreationFlows.newGroup(w1, "Food", 2, 2, CreationFlows.KeyChoice.New("bread", KeyAction.TypeText("bread")))
        val w3 = KeyboardEditing.addGroup(w2, kid, g2)
        assertEquals(listOf(g2), Wayfinding.unreachableGroups(w3, kid))
        val w4 = Wayfinding.addWayThereAndBack(w3, kid, g2); ok(w4)
        assertEquals(emptyList<String>(), Wayfinding.unreachableGroups(w4, kid))
        val back = w4.groups.single { it.id == g2 }.placements.map { p -> w4.buttons.single { it.id == p.buttonId } }.single { it.presentation.text == "‹ Back" }
        assertTrue(w4.effects.single { it.id == back.bindings.single().effectId } is Effect.NavigateHome)
    }

    @Test fun aFullFirstGroupWithItsOwnGridGrowsARowForTheWayThere() {
        val (w1, kid) = CreationFlows.newKeyboardFromTemplate(base, "Pad", CreationFlows.Template.NUMBER_PAD)
        val (w2, g2) = CreationFlows.newGroup(w1, "Food", 2, 2, CreationFlows.KeyChoice.New("bread", KeyAction.TypeText("bread")))
        val w3 = Wayfinding.addWayThereAndBack(KeyboardEditing.addGroup(w2, kid, g2), kid, g2); ok(w3)
        val start = w3.groups.single { it.id == w3.keyboards.single { k -> k.id == kid }.groupIds.first() }
        assertEquals(5, w3.layouts.single { it.id == start.layoutId }.rows)
        assertEquals(emptyList<String>(), Wayfinding.unreachableGroups(w3, kid))
    }

    @Test fun templatesAreUsableAndEntirelyNew() {
        for (t in CreationFlows.Template.entries) {
            val (ws, kid) = CreationFlows.newKeyboardFromTemplate(base, t.title, t)
            ok(ws)
            val keys = ws.groups.single { it.id == ws.keyboards.single { k -> k.id == kid }.groupIds.single() }.placements.map { it.buttonId }
            assertTrue("$t made only new keys", keys.size >= 8 && keys.none { k -> base.buttons.any { it.id == k } })
            assertTrue("built-in ⌫ keys untouched", base.buttons.filter { it.presentation.text == "⌫" }.all { b -> ws.buttons.single { it.id == b.id } == b })
        }
    }

    @Test fun undoAndRedoWalkTheAuthorsChangesAndANewChangeClearsRedo() {
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
        assertFalse(s.canUndo())
        val created = s.createButton("one") as EditResult.Applied
        s.setLabel(created.createdId!!, "two", null)
        assertTrue(s.canUndo())
        val undone = s.undo() as EditResult.Applied
        assertEquals("one", undone.state.workspace!!.buttons.single { it.id == created.createdId }.presentation.text)
        assertTrue(s.canRedo())
        val redone = s.redo() as EditResult.Applied
        assertEquals("two", redone.state.workspace!!.buttons.single { it.id == created.createdId }.presentation.text)
        s.undo(); s.undo()
        assertTrue("back before the key existed", s.draft().workspace!!.buttons.none { it.id == created.createdId })
        s.createButton("three")
        assertFalse("a new change clears redo", s.canRedo())
        // Applying after an edit uses what the edit compiled, and the active keyboard is that draft.
        assertTrue(s.activate() is ActivateResult.Activated)
        assertTrue(s.active().bundle == s.draft().bundle)
    }

    @Test fun deletingACopiedKeyboardLeavesNoOrphansAndKeepsWhatIsStillUsed() {
        val builtIn = dev.mollikey.core.model.References.objects(base).map { it.first }.toSet()
        val (w1, copy) = Copying.copyKeyboard(base, "english", "My English")
        val copiedGroups = w1.keyboards.single { it.id == copy }.groupIds
        val w2 = Deleting.deleteKeyboard(w1, copy, alsoUnused = true, builtIn = builtIn); ok(w2)
        assertTrue("its own groups went", copiedGroups.none { g -> w2.groups.any { it.id == g } })
        assertEquals("built-ins untouched", base.groups, w2.groups.filter { g -> base.groups.any { it.id == g.id } })
        assertEquals("nothing else left behind", base.buttons.size, w2.buttons.size)
        // A group another keyboard still uses stays.
        val (w3, copy2) = Copying.copyKeyboard(base, "english", "Mine")
        val shared = w3.keyboards.single { it.id == copy2 }.groupIds.first()
        val (w4, other) = CreationFlows.newKeyboard(w3, "Other", CreationFlows.GroupChoice.Existing(shared), declareNeededStates = true)
        val w5 = Deleting.deleteKeyboard(w4, copy2, alsoUnused = true, builtIn = builtIn); ok(w5)
        assertTrue(w5.groups.any { it.id == shared }); assertTrue(w5.keyboards.any { it.id == other })
    }

    /** Deletion collects by reference, not by origin: sharing that arises later, by any reference, keeps things. */
    @Test fun deletingAKeyboardTakesOnlyWhatNothingElseRefersTo() {
        val builtIn = References.objects(base).map { it.first }.toSet()
        fun g(ws: Workspace, kid: String) = ws.keyboards.single { it.id == kid }.groupIds.single()
        // "Food" is made for keyboard A; later a key of keyboard B opens it (B never lists it among its groups).
        val (w1, a) = CreationFlows.newKeyboard(base, "A", CreationFlows.GroupChoice.New("Food", 2, 2, CreationFlows.KeyChoice.New("bread", KeyAction.TypeText("bread"))))
        val food = g(w1, a)
        val (w2, _) = CreationFlows.newKeyboard(w1, "B", CreationFlows.GroupChoice.New("Main", 2, 2, CreationFlows.KeyChoice.New("go", KeyAction.GoTo(food))))
        assertEquals("a group another keyboard's key opens is not collected", emptySet<ObjectRef>(), Deleting.unusedAfterDeleting(w2, a, builtIn))

        // A key of keyboard C is also in a Library group no keyboard uses: C's own group goes, the key stays.
        val (w3, c) = CreationFlows.newKeyboard(base, "C", CreationFlows.GroupChoice.New("Mine", 2, 2, CreationFlows.KeyChoice.New("x", KeyAction.TypeText("x"))))
        val mine = g(w3, c); val x = w3.groups.single { it.id == mine }.placements.single().buttonId
        val (w4, lib) = CreationFlows.newGroup(w3, "Lib", 2, 2, CreationFlows.KeyChoice.Existing(x))
        val gone = Deleting.unusedAfterDeleting(w4, c, builtIn)
        assertTrue(ObjectRef(Kind.GROUP, mine) in gone)
        assertTrue("the key another group holds stays", ObjectRef(Kind.BUTTON, x) !in gone)
        assertTrue("and so does what it does", w4.buttons.single { it.id == x }.bindings.none { ObjectRef(Kind.EFFECT, it.effectId) in gone })
        val w5 = Deleting.deleteKeyboard(w4, c, alsoUnused = true, builtIn = builtIn); ok(w5)
        assertTrue(w5.groups.any { it.id == lib } && w5.buttons.any { it.id == x } && w5.groups.none { it.id == mine })
        assertEquals("built-ins are never collected", emptySet<ObjectRef>(), Deleting.unusedAfterDeleting(w4, "english", builtIn))
    }

    /**
     * Reachability, not reference counting: two groups that open each other are kept only if something that stays
     * reaches them. Deleting the only keyboard that reached the cycle takes the whole cycle; a surviving keyboard that
     * reaches it keeps all of it.
     */
    @Test fun aCycleOfGroupsGoesWithTheKeyboardThatAloneReachedIt() {
        val builtIn = References.objects(base).map { it.first }.toSet()
        fun cycle(ws: Workspace): Triple<Workspace, String, Pair<String, String>> {
            val (w1, gb) = CreationFlows.newGroup(ws, "B", 2, 2, CreationFlows.KeyChoice.New("b", KeyAction.TypeText("b")))
            val (w2, a) = CreationFlows.newKeyboard(w1, "A", CreationFlows.GroupChoice.New("GA", 2, 2, CreationFlows.KeyChoice.New("to B", KeyAction.GoTo(gb))))
            val ga = w2.keyboards.single { it.id == a }.groupIds.single()
            val (w3, _) = CreationFlows.newKeyAt(w2, "to A", KeyAction.GoTo(ga), gb, 0, 1)
            return Triple(w3, a, ga to gb)
        }
        // Keyboard A → GA ⇄ GB; nothing else reaches either group.
        val (w, a, groups) = cycle(base)
        val (ga, gb) = groups
        val gone = Deleting.unusedAfterDeleting(w, a, builtIn)
        assertTrue("the whole cycle goes: $gone", ObjectRef(Kind.GROUP, ga) in gone && ObjectRef(Kind.GROUP, gb) in gone)
        assertTrue("with its keys", w.groups.filter { it.id == ga || it.id == gb }.flatMap { it.placements }.all { ObjectRef(Kind.BUTTON, it.buttonId) in gone })

        // The converse: keyboard K starts in GB, so GB → GA stays reachable after A goes, and all of it survives.
        val (w2, k) = CreationFlows.newKeyboard(w, "K", CreationFlows.GroupChoice.Existing(gb))
        val kept = Deleting.unusedAfterDeleting(w2, a, builtIn)
        assertEquals("nothing K reaches is collected", emptySet<ObjectRef>(), kept)
        val after = Deleting.deleteKeyboard(w2, a, alsoUnused = true, builtIn = builtIn)
        assertTrue(after.groups.any { it.id == ga } && after.groups.any { it.id == gb } && after.keyboards.any { it.id == k })
    }

    /** Any retained object is a root, not only keyboards: what a root reaches stays, with everything it reaches. */
    @Test fun whateverARetainedRootReachesStays() {
        val builtIn = References.objects(base).map { it.first }.toSet()
        fun key(label: String, tap: KeyAction) = CreationFlows.KeyChoice.New(label, tap)
        // A retained Library group (in no keyboard) opens GB, which is in a cycle with GA; keyboard A reaches GA.
        val (w1, gb) = CreationFlows.newGroup(base, "B", 2, 2, key("b", KeyAction.TypeText("b")))
        val (w2, a) = CreationFlows.newKeyboard(w1, "A", CreationFlows.GroupChoice.New("GA", 2, 2, key("to B", KeyAction.GoTo(gb))))
        val ga = w2.keyboards.single { it.id == a }.groupIds.single()
        val (w3, _) = CreationFlows.newKeyAt(w2, "to A", KeyAction.GoTo(ga), gb, 0, 1)
        val (w4, lib) = CreationFlows.newGroup(w3, "Lib", 2, 2, key("to B", KeyAction.GoTo(gb)))
        assertEquals("a retained Library group keeps the cycle it reaches", emptySet<ObjectRef>(), Deleting.unusedAfterDeleting(w4, a, builtIn))
        assertTrue(lib.isNotEmpty())

        // Keyboard D → GA2 → GB2 → GC; a retained Library group also opens GC: GC and what it reaches stay, the rest goes.
        val (v1, gc) = CreationFlows.newGroup(base, "C", 2, 2, key("c", KeyAction.TypeText("c")))
        val (v2, gb2) = CreationFlows.newGroup(v1, "B2", 2, 2, key("to C", KeyAction.GoTo(gc)))
        val (v3, d) = CreationFlows.newKeyboard(v2, "D", CreationFlows.GroupChoice.New("GA2", 2, 2, key("to B2", KeyAction.GoTo(gb2))))
        val ga2 = v3.keyboards.single { it.id == d }.groupIds.single()
        val (v4, _) = CreationFlows.newGroup(v3, "Keeps C", 2, 2, key("to C", KeyAction.GoTo(gc)))
        val gone = Deleting.unusedAfterDeleting(v4, d, builtIn)
        assertTrue(ObjectRef(Kind.GROUP, ga2) in gone && ObjectRef(Kind.GROUP, gb2) in gone)
        assertTrue("C is kept by another root", ObjectRef(Kind.GROUP, gc) !in gone)
        val cKey = v4.groups.single { it.id == gc }.placements.single().buttonId
        assertTrue("and so is what C reaches", ObjectRef(Kind.BUTTON, cKey) !in gone)
    }

    @Test fun undoAndRedoNameWhatTheyWouldChange() {
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
        s.nameNextChange("Created the key “one”."); s.createButton("one")
        s.createButton("two")
        assertEquals("the last change", s.undoLabel())
        s.undo()
        assertEquals("Created the key “one”.", s.undoLabel()); assertEquals("the last change", s.redoLabel())
    }
}
