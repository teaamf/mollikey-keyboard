package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.*
import dev.mollikey.core.edit.*
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KeyWidthEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun fixture(direction: HorizontalDirection = HorizontalDirection.LTR): Workspace = Templates.workspace().let { w -> w.copy(
        layouts = w.layouts + Layout("sizing-grid", 2, 10, horizontalDirection = direction),
        groups = w.groups + Group("sizing-group", layoutId = "sizing-grid", placements = listOf(Placement("key-a", 0, 0), Placement("key-a", 0, 3))),
        keyboards = w.keyboards + Keyboard("sizing-board", groupIds = listOf("sizing-group"), stateIds = w.states.map { it.id }),
    ) }
    private fun Workspace.grid() = layouts.single { it.id == "sizing-grid" }
    private fun Workspace.group() = groups.single { it.id == "sizing-group" }
    private fun EditResult.ok() = this as? EditResult.Applied ?: error("Expected Applied: $this")
    private fun service(w: Workspace = fixture()) = LocalConfigurationService(GenerationStore(tmp.root)) { w }

    private fun installedAlignedBar(): Pair<LocalConfigurationService, String> {
        val w = Workspace(
            layouts = listOf(Layout("main-grid", 1, 1), Layout("bar-grid", 1, 20, columnScale = 2)),
            buttons = listOf(Button("text-key", presentation = Presentation(text = "Fixture"), bindings = listOf(Binding(Trigger.TAP, "text"))),
                Button("copy-key", presentation = Presentation(text = "Copy"), bindings = listOf(Binding(Trigger.TAP, "copy")))),
            effects = listOf(Effect.CommitText("text", "fixture"), Effect.EditorAction("copy", EditorActionKind.COPY)),
            groups = listOf(Group("main", layoutId = "main-grid", placements = listOf(Placement("text-key", 0, 0))),
                Group("bar", layoutId = "bar-grid", placements = (0..4).map { Placement("copy-key", 0, 5 + it * 2, columnSpan = 2) },
                    rowAlignments = mapOf(0 to RowAlignment.CENTRE))),
            keyboards = listOf(Keyboard("board", "Retained pack bar", listOf("main"), toolbarGroupId = "bar")),
        )
        val s = LocalConfigurationService(GenerationStore(tmp.newFolder())) { Templates.workspace() }
        val installed = s.installPack(PackArchive.write("org.example.alignedbar", "Aligned bar", 1, "CC0-1.0", null, w))
        assertTrue(installed.toString(), installed is PackResult.Installed)
        return s to s.draft().workspace!!.keyboards.single { it.name == "Retained pack bar" }.id
    }

    private fun assertBarCentred(w: Workspace, keyboardId: String) {
        val g = w.groups.single { it.id == w.keyboards.single { k -> k.id == keyboardId }.toolbarGroupId }
        val l = w.layouts.single { it.id == g.layoutId }
        assertEquals(g.placements.minOf { it.column }, l.columns - g.placements.maxOf { it.column + it.columnSpan })
        assertTrue(Validator.validate(w).isActivatable)
    }

    @Test fun aCoarseKeyWidensByHalfAndOneUndoRestoresItsEntireGrid() {
        val s = service(); val original = s.draftJson()
        val changed = s.resizePlacementHalfColumns("sizing-group", 0, 3, 1, 3).ok()
        val w = changed.state.workspace!!
        assertEquals(20, w.grid().columns); assertEquals(2, w.grid().columnScale)
        assertEquals(Placement("key-a", 0, 6, columnSpan = 3), w.group().placements.single { it.column == 6 })
        assertEquals(6, changed.createdPlacement!!.column)
        assertEquals(Placement("key-a", 0, 0, columnSpan = 2), w.group().placements.single { it.column == 0 })
        val widened = s.draftJson(); s.undo().ok(); assertEquals(original, s.draftJson())
        s.redo().ok(); assertEquals(widened, s.draftJson())
        s.resizePlacementHalfColumns("sizing-group", 0, 6, 1, 4).ok()
        assertEquals("the original ordinary width survives widening", 2, s.draft().workspace!!.group().placements.single { it.column == 6 }.columnSpan)
        val beforeRefusal = s.draftJson()
        assertTrue(s.resizePlacementHalfColumns("sizing-group", 0, 6, 1, 3) is EditResult.Unavailable)
        assertEquals(beforeRefusal, s.draftJson())
    }

    @Test fun refinementPreservesSharedGeometryPopupSizeDirectionAndTallObstacles() {
        for (direction in HorizontalDirection.entries) {
            val w = fixture(direction).let { it.copy(groups = it.groups + Group("shared-sizing", layoutId = "sizing-grid",
                placements = listOf(Placement("key-b", 0, 5, rowSpan = 2, columnSpan = 2)))) }
            val before = (Compiler.compile(w) as CompileResult.Ok).bundle.keyboard("sizing-board").groups.getValue("sizing-group")
            val a = KeyWidthEditing.resize(w, "sizing-group", 0, 3, 1, 3).workspace
            val after = (Compiler.compile(a) as CompileResult.Ok).bundle.keyboard("sizing-board").groups.getValue("sizing-group")
            assertEquals(before.popupWidth(42f, 3f), after.popupWidth(42f, 3f), 0.001f)
            assertEquals(Placement("key-b", 0, 10, 2, 4), a.groups.single { it.id == "shared-sizing" }.placements.single())
            assertEquals(direction, a.grid().horizontalDirection)
            assertTrue(Validator.validate(a).isActivatable)
        }
    }

    @Test fun legacyHalfCellsJoinIntoOrdinaryTargetsForNewAndExistingKeys() {
        val w = fixture().let { it.copy(layouts = it.layouts.map { l -> if (l.id == "sizing-grid") l.copy(columns = 20, keyWidthUnit = 2) else l },
            groups = it.groups.map { g -> if (g.id == "sizing-group") g.copy(placements = listOf(
                Placement("key-a", 0, 0), Placement("key-b", 0, 3, columnSpan = 17))) else g }) }
        val slots = GroupEditing.freeSlots(w.group(), w.grid())
        assertEquals(listOf(GroupEditing.FreeSlot(0, 1, 2)), slots.filter { it.row == 0 })
        assertEquals(0 to 1, GroupEditing.firstFreeCell(w, "sizing-group"))
        val (made, id) = CreationFlows.newKeyAt(w, "Fixture", KeyAction.TypeText("fixture"), "sizing-group", 0, 1)
        assertEquals(2, made.group().placements.single { it.buttonId == id }.columnSpan)
        assertTrue(Validator.validate(made).isActivatable)
        val (newGroup, gid) = GroupEditing.createGroup(w, "A second group", "sizing-grid", "key-c")
        assertEquals(2, newGroup.groups.single { it.id == gid }.placements.single().columnSpan)
        assertTrue(GroupEditing.freeSlots(made.group(), made.grid()).none { it.row == 0 })
        val s = service(w)
        s.addPlacement("sizing-group", "key-z", 0, 1).ok()
        assertEquals("the Library/default path also uses an ordinary width", 2,
            s.draft().workspace!!.group().placements.single { it.buttonId == "key-z" }.columnSpan)
    }

    @Test fun aReferenceKeyChangesOnlySharedAuthoringMetadataAndUndoRestoresIt() {
        val s = service(fixture().let { w -> w.copy(groups = w.groups.map { g -> if (g.id == "sizing-group") g.copy(
            placements = listOf(Placement("key-a", 0, 0, columnSpan = 2), Placement("key-b", 0, 3, columnSpan = 3))) else g }) })
        val before = s.draftJson(); val old = s.draft().workspace!!
        s.useKeyWidthAsUnit("sizing-group", 0, 0).ok()
        val w = s.draft().workspace!!
        assertEquals(2, KeyWidthEditing.unit(w.grid())); assertEquals(old.group().placements, w.group().placements)
        assertEquals(old.grid().copy(keyWidthUnit = 2), w.grid())
        s.undo().ok(); assertEquals(before, s.draftJson())
    }

    @Test fun halfWidthsAndUnitsSurviveHistoryRestartAndPackRoundTrip() {
        val s = service()
        s.useKeyWidthAsUnit("sizing-group", 0, 0).ok()
        s.resizePlacementHalfColumns("sizing-group", 0, 3, 1, 3).ok()
        val json = s.draftJson()
        assertEquals(json, service().draftJson())
        val pack = KeyboardPackages.export(s.draft().workspace!!, "sizing-board")!!
        val decoded = KeyboardPackages.decode(KeyboardPackages.encode(pack)).first!!
        assertTrue(KeyboardPackages.check(decoded).isEmpty())
        assertEquals(2, decoded.workspace.grid().keyWidthUnit)
        assertEquals(s.draft().workspace!!.group().placements, decoded.workspace.group().placements)
        val editor = FakeEditor()
        val session = dev.mollikey.core.runtime.KeyboardSession((Compiler.compile(decoded.workspace) as CompileResult.Ok).bundle,
            "sizing-board", editor, FakePlatform())
        session.tap("a"); assertEquals("a", editor.visible)
    }

    @Test fun impossibleHalfWidthsPackOwnedGridsAndStorageFailurePublishNothing() {
        val s = service(); val before = s.draftJson()
        for (width in listOf(Int.MIN_VALUE, 0, 1, 21, Int.MAX_VALUE)) {
            assertTrue(s.resizePlacementHalfColumns("sizing-group", 0, 3, 1, width) is EditResult.Unavailable)
            assertEquals(before, s.draftJson())
        }
        File(tmp.root, ".workspace.json.tmp").mkdir()
        assertTrue(s.resizePlacementHalfColumns("sizing-group", 0, 3, 1, 3) is EditResult.Unavailable)
        assertEquals(before, s.draftJson())
        val owned = fixture().let { it.copy(packs = listOf(InstalledPack("sizing-pack", "Fixture", 1, "CC0",
            objects = listOf("LAYOUT:sizing-grid")))) }
        try { KeyWidthEditing.resize(owned, "sizing-group", 0, 3, 1, 3); fail("Pack grid must not be refined") } catch (_: Refusal) { }
        val bounded = fixture().let { it.copy(layouts = it.layouts.map { l -> if (l.id == "sizing-grid") l.copy(columnScale = 4) else l }) }
        try { KeyWidthEditing.resize(bounded, "sizing-group", 0, 3, 1, 9); fail("A fifth subdivision must refuse") } catch (_: Refusal) { }
    }

    @Test fun invalidWidthMetadataCannotCompileOrCrashTheReadableGrid() {
        for (unit in listOf(0, -1, 11, Int.MAX_VALUE)) {
            val w = fixture().let { it.copy(layouts = it.layouts.map { l -> if (l.id == "sizing-grid") l.copy(keyWidthUnit = unit) else l }) }
            assertTrue(Validator.validate(w).errors.any { it.rule == "VAL-012" })
            assertTrue(GroupEditing.freeSlots(w.group(), w.grid()).isEmpty())
            assertTrue(KeyWidthEditing.stepInHalfColumns(w.grid(), w.group()) > 0)
        }
    }

    @Test fun builtinUpgradeChangesOnlyUneditedLayoutMetadataAndKeepsItsPixels() {
        val current = Templates.workspace()
        val old = current.copy(builtInVersion = 4, layouts = current.layouts.map { it.copy(keyWidthUnit = null) })
        val refreshed = BuiltInSync.sync(old, current)
        assertEquals(2, refreshed.layouts.single { it.id == "qwerty" }.keyWidthUnit)
        assertEquals(old.groups, refreshed.groups)
        val mine = old.copy(layouts = old.layouts.map { if (it.id == "qwerty") it.copy(horizontalGap = 9f) else it }, editedBuiltIns = listOf("LAYOUT:qwerty"))
        val kept = BuiltInSync.sync(mine, current)
        assertEquals(mine.layouts.single { it.id == "qwerty" }, kept.layouts.single { it.id == "qwerty" })
        assertEquals(2, kept.layouts.single { it.id == "arabic" }.keyWidthUnit)
        assertTrue((Codec.decode(Codec.encode(old)) as Codec.Result.Ok).workspace.layouts.all { it.keyWidthUnit == null })
    }

    @Test fun choosingOrResettingTheReferenceDoesNotReflowRetainedPolicies() {
        val w = fixture().let { it.copy(groups = it.groups.map { g -> if (g.id == "sizing-group")
            g.copy(rowAlignments = mapOf(0 to RowAlignment.RIGHT)) else g }) }
        val s = service(w)
        s.useKeyWidthAsUnit("sizing-group", 0, 0).ok()
        assertEquals(w.group().placements, s.draft().workspace!!.group().placements)
        s.resetGridKeyWidthUnit("sizing-grid").ok()
        assertNull(s.draft().workspace!!.grid().keyWidthUnit)
        assertEquals(w.group().placements, s.draft().workspace!!.group().placements)
    }

    @Test fun halfResizeAndPostEditCentringShareOneHistoryEntryAndOccurrenceLocation() {
        val s = service()
        s.setRowAlignment("sizing-group", setOf(0), RowAlignment.CENTRE).ok()
        val before = s.draftJson()
        val resized = s.resizePlacementHalfColumns("sizing-group", 0, 4, 1, 3).ok()
        val w = resized.state.workspace!!
        assertEquals(4, w.grid().columnScale); assertEquals(40, w.grid().columns)
        assertEquals(listOf(15, 21), w.group().placements.map { it.column })
        assertEquals(listOf(6, 4), w.group().placements.map { it.columnSpan })
        assertEquals(15, resized.createdPlacement!!.column)
        assertEquals(15, 40 - w.group().placements.last().let { it.column + it.columnSpan })
        s.undo().ok(); assertEquals(before, s.draftJson())
    }

    @Test fun ordinaryInsertionReportsTheNewRepeatedOccurrenceAfterAlignment() {
        val s = service()
        s.setRowAlignment("sizing-group", setOf(0), RowAlignment.CENTRE).ok()
        val before = s.draftJson()
        val added = s.addPlacement("sizing-group", "key-a", 0, 0).ok()
        val w = added.state.workspace!!
        assertEquals(20, w.grid().columns)
        assertEquals(listOf(7, 9, 11), w.group().placements.map { it.column })
        assertEquals("the new first occurrence, not the old last one", 7, added.createdPlacement!!.column)
        assertTrue(w.group().placements.all { it.columnSpan == 2 })
        s.undo().ok(); assertEquals(before, s.draftJson())
    }

    @Test fun automaticNavigationLinksUseFullWidthsInBothGroups() {
        val w = fixture().let { it.copy(
            layouts = it.layouts.map { l -> if (l.id == "sizing-grid") l.copy(keyWidthUnit = 2) else l } + Layout("destination-grid", 1, 4, keyWidthUnit = 2),
            groups = it.groups + Group("destination", "Destination", "destination-grid", listOf(Placement("key-b", 0, 0, columnSpan = 2))),
            keyboards = it.keyboards.map { k -> if (k.id == "sizing-board") k.copy(groupIds = k.groupIds + "destination") else k }) }
        val a = Wayfinding.addWayThereAndBack(w, "sizing-board", "destination")
        assertEquals(2, a.group().placements.single { it.buttonId !in w.group().placements.map { p -> p.buttonId } }.columnSpan)
        assertEquals(2, a.groups.single { it.id == "destination" }.placements.single { it.column == 2 }.columnSpan)
        assertTrue(Validator.validate(a).isActivatable)
    }

    @Test fun toolbarGrowthReservesTheWholeWidthAndRemovalKeepsItsMinimumGrid() {
        val w = fixture().let { it.copy(layouts = it.layouts.map { l -> if (l.id == "sizing-grid") l.copy(columns = 5, keyWidthUnit = 2) else l },
            groups = it.groups + Group("shared-width", layoutId = "sizing-grid", placements = listOf(Placement("key-c", 1, 0, columnSpan = 2)))) }
        val result = runCatching { BarEditing.addTool(w, "sizing-group", "copy") }
        assertTrue("adding a full-width tool must reserve enough room", result.isSuccess)
        val (a, id) = result.getOrThrow()
        val g = a.group(); val l = a.layouts.single { it.id == g.layoutId }
        assertEquals(6, l.columns); assertEquals(2, KeyWidthEditing.unit(l))
        assertEquals(2, g.placements.single { it.buttonId == id }.columnSpan)
        assertEquals("the shared source grid is unchanged", w.grid(), a.grid())
        assertEquals(w.groups.single { it.id == "shared-width" }, a.groups.single { it.id == "shared-width" })
        assertTrue(Validator.validate(a).isActivatable)

        val one = fixture().let { it.copy(layouts = it.layouts.map { l0 -> if (l0.id == "sizing-grid") l0.copy(columns = 2, keyWidthUnit = 2) else l0 },
            groups = it.groups.map { g0 -> if (g0.id == "sizing-group") g0.copy(placements = listOf(Placement("key-a", 0, 0))) else g0 }) }
        val (withTool, tool) = BarEditing.addTool(one, "sizing-group", "copy")
        val removed = BarEditing.removeTool(withTool, "sizing-group", BarEditing.tools(withTool, "sizing-group").indexOfFirst { it.first == tool })
        assertEquals(2, removed.grid().columns)
        assertEquals(one.group().placements, removed.group().placements)
        assertTrue(Validator.validate(removed).isActivatable)
    }

    @Test fun pureRefinementDoesNotApplyAnotherGroupsRetainedPolicy() {
        for (direction in HorizontalDirection.entries) {
            val w = fixture(direction).let { it.copy(groups = it.groups + Group("retained-other", layoutId = "sizing-grid",
                placements = listOf(Placement("key-b", 1, 1, columnSpan = 3)), rowAlignments = mapOf(1 to RowAlignment.RIGHT))) }
            val s = LocalConfigurationService(GenerationStore(tmp.newFolder())) { w }
            val after = s.resizePlacementHalfColumns("sizing-group", 0, 0, 1, 3).ok().state.workspace!!
            assertEquals("only the lattice, not the other group's physical position, changes",
                Placement("key-b", 1, 2, columnSpan = 6), after.groups.single { it.id == "retained-other" }.placements.single())
            assertEquals(mapOf(1 to RowAlignment.RIGHT), after.groups.single { it.id == "retained-other" }.rowAlignments)
        }
    }

    @Test fun makingAGridItsOwnPreservesRetainedPositions() {
        val w = fixture().let { it.copy(groups = it.groups.map { g -> if (g.id == "sizing-group")
            g.copy(rowAlignments = mapOf(0 to RowAlignment.RIGHT)) else g }) }
        val s = service(w)
        s.copyLayoutForGroup("sizing-group").ok()
        val g = s.draft().workspace!!.group()
        assertTrue(g.layoutId != w.group().layoutId)
        assertEquals(w.group().placements, g.placements)
        assertEquals(w.group().rowAlignments, g.rowAlignments)
    }

    @Test fun copyingAGroupKeepsItsAuthoredPositionsUntilAGeometryEdit() {
        val w = fixture().let { it.copy(groups = it.groups.map { g -> if (g.id == "sizing-group")
            g.copy(rowAlignments = mapOf(0 to RowAlignment.RIGHT)) else g }) }
        val s = service(w); var copiedId = ""
        s.edit { source -> Copying.copyGroup(source, "sizing-group").let { copiedId = it.second; it.first } }.ok()
        val g = s.draft().workspace!!.groups.single { it.id == copiedId }
        assertEquals(listOf(0, 3), g.placements.map { it.column })
        assertEquals(w.group().rowAlignments, g.rowAlignments)
        val moved = s.movePlacement(copiedId, 0, 0, 0, 1).ok()
        assertEquals("a later geometry edit still applies the retained policy", listOf(8, 9),
            moved.state.workspace!!.groups.single { it.id == copiedId }.placements.map { it.column })
    }

    @Test fun keyboardArchiveImportKeepsAuthoredPositionsAndTheWidthReference() {
        val w = fixture().let { it.copy(layouts = it.layouts.map { l -> if (l.id == "sizing-grid") l.copy(keyWidthUnit = 2) else l },
            groups = it.groups.map { g -> if (g.id == "sizing-group") g.copy(rowAlignments = mapOf(0 to RowAlignment.RIGHT)) else g }) }
        val source = service(w)
        val archive = source.exportKeyboardArchive("sizing-board") as ArchiveExport.Exported
        val target = LocalConfigurationService(GenerationStore(tmp.newFolder())) { Templates.workspace() }
        val imported = target.importKeyboardArchive(archive.bytes) as ImportResult.Imported
        val after = imported.state.workspace!!
        val kb = after.keyboards.single { it.id == imported.keyboardId }
        val group = after.groups.single { it.id == kb.groupIds.first() }
        assertEquals(listOf(0, 3), group.placements.map { it.column })
        assertEquals(mapOf(0 to RowAlignment.RIGHT), group.rowAlignments)
        assertEquals(2, after.layouts.single { it.id == group.layoutId }.keyWidthUnit)
    }

    @Test fun aWidthEditDoesNotReapplyAnotherRowsRetainedPolicy() {
        val w = fixture().let { it.copy(groups = it.groups.map { g -> if (g.id == "sizing-group") g.copy(
            placements = g.placements + Placement("key-b", 1, 1, columnSpan = 3), rowAlignments = mapOf(1 to RowAlignment.RIGHT)) else g }) }
        val s = service(w)
        val a = s.resizePlacementHalfColumns("sizing-group", 0, 0, 1, 3).ok().state.workspace!!
        assertEquals(Placement("key-b", 1, 2, columnSpan = 6), a.group().placements.single { it.row == 1 })
    }

    @Test fun settingOneRowsPolicyDoesNotApplyAnotherRowsRetainedPolicy() {
        val w = fixture().let { it.copy(groups = it.groups.map { g -> if (g.id == "sizing-group") g.copy(
            placements = g.placements + Placement("key-b", 1, 1, columnSpan = 3), rowAlignments = mapOf(1 to RowAlignment.RIGHT)) else g }) }
        val a = RowAlignmentEditing.set(w, "sizing-group", setOf(0), RowAlignment.CENTRE)
        assertEquals(listOf(4, 5), a.group().placements.filter { it.row == 0 }.map { it.column })
        assertEquals(Placement("key-b", 1, 1, columnSpan = 3), a.group().placements.single { it.row == 1 })
    }

    @Test fun detachingAKeyDoesNotReflowRetainedPositions() {
        val w = fixture().let { it.copy(groups = it.groups.map { g -> if (g.id == "sizing-group")
            g.copy(rowAlignments = mapOf(0 to RowAlignment.RIGHT)) else g }) }
        val s = service(w)
        val detached = s.detachCopy("sizing-group", 0, 0).ok()
        val g = detached.state.workspace!!.group()
        assertTrue(g.placements.any { it.buttonId == detached.createdId })
        assertEquals(listOf(0, 3), g.placements.map { it.column })
    }

    @Test fun copyingAPackBarAndAddingAToolAppliesPolicyAfterTheGeometryChange() {
        val (s, id) = installedAlignedBar()
        val before = s.draft().workspace!!
        val result = s.addBarTool(id, "select-all").ok()
        assertTrue(id != result.createdId)
        val after = result.state.workspace!!
        assertBarCentred(after, result.createdId!!)
        val original = before.groups.single { it.id == before.keyboards.single { k -> k.id == id }.toolbarGroupId }
        assertEquals(original, after.groups.single { it.id == original.id })
    }

    @Test fun copyingAPackBarAndRemovingAToolAppliesPolicyAfterTheGeometryChange() {
        val (s, id) = installedAlignedBar()
        val before = s.draft().workspace!!
        val result = s.removeBarTool(id, 0).ok()
        assertTrue(id != result.createdId)
        val after = result.state.workspace!!
        assertBarCentred(after, result.createdId!!)
        val original = before.groups.single { it.id == before.keyboards.single { k -> k.id == id }.toolbarGroupId }
        assertEquals(original, after.groups.single { it.id == original.id })
    }

    @Test fun anActualGridResizeStillAppliesPoliciesToAllItsRows() {
        val w = fixture().let { it.copy(groups = it.groups.map { g -> if (g.id == "sizing-group") g.copy(
            placements = g.placements + Placement("key-b", 1, 1, columnSpan = 3),
            rowAlignments = mapOf(0 to RowAlignment.CENTRE, 1 to RowAlignment.RIGHT)) else g }) }
        val s = service(w)
        val after = s.resizeLayout("sizing-grid", 2, 12).ok().state.workspace!!
        assertEquals(listOf(5, 6), after.group().placements.filter { it.row == 0 }.map { it.column })
        assertEquals(9, after.group().placements.single { it.row == 1 }.column)
    }

    @Test fun toolbarRemovalUsesTheChosenRepeatedOccurrence() {
        val w = fixture().let { it.copy(
            layouts = it.layouts.map { l -> if (l.id == "sizing-grid") l.copy(columns = 4) else l },
            groups = it.groups.map { g -> if (g.id == "sizing-group") g.copy(placements = listOf(
                Placement("key-a", 0, 0), Placement("key-a", 0, 1, columnSpan = 2), Placement("key-b", 0, 3))) else g },
            keyboards = it.keyboards.map { k -> if (k.id == "sizing-board") k.copy(toolbarGroupId = "sizing-group") else k }) }
        val s = service(w); val before = s.draftJson()
        val after = s.removeBarTool("sizing-board", 1).ok().state.workspace!!
        assertEquals(1, after.group().placements.single { it.buttonId == "key-a" }.columnSpan)
        assertEquals(1, after.group().placements.single { it.buttonId == "key-b" }.column)
        s.undo().ok(); assertEquals(before, s.draftJson())
    }
}
