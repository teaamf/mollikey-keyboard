package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.GroupEditing
import dev.mollikey.core.edit.KeyboardPackages
import dev.mollikey.core.edit.RowAlignmentEditing
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RowAlignmentTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun fixture(keys: List<Placement> = (0..8).map { Placement("key-a", 0, it) },
                        columns: Int = 10, direction: HorizontalDirection = HorizontalDirection.LTR): Workspace {
        val w = Templates.workspace()
        return w.copy(
            layouts = w.layouts + Layout("row-grid", 2, columns, horizontalDirection = direction),
            groups = w.groups + Group("row-group", layoutId = "row-grid", placements = keys),
            keyboards = w.keyboards + Keyboard("row-board", groupIds = listOf("row-group"), stateIds = w.states.map { it.id }),
        )
    }
    private fun Workspace.group() = groups.single { it.id == "row-group" }
    private fun Workspace.grid() = layouts.single { it.id == "row-grid" }
    private fun Workspace.compiled() = (Compiler.compile(this) as CompileResult.Ok).bundle.keyboard("row-board").groups.getValue("row-group")
    private fun EditResult.ok() = this as? EditResult.Applied ?: error("Expected applied, got $this")

    @Test fun existingLayoutsRemainFreeAndRetainTheirCoordinates() {
        val w = fixture()
        val decoded = (Codec.decode(Codec.encode(w)) as Codec.Result.Ok).workspace
        assertEquals(1, decoded.grid().columnScale)
        assertTrue(decoded.group().rowAlignments.isEmpty())
        assertEquals(decoded, RowAlignmentEditing.apply(decoded).workspace)
        val legacy = javaClass.getResource("/compatibility/workspace-serialization-1.8.json")!!.readText()
        val old = (Codec.decode(legacy) as Codec.Result.Ok).workspace
        assertTrue(old.layouts.all { it.columnScale == 1 })
        assertTrue(old.groups.all { it.rowAlignments.isEmpty() })
        assertTrue(Compiler.compile(old) is CompileResult.Ok)
    }

    @Test fun nineWholeKeysAreExactlyCentredWithoutManualColumnDoubling() {
        val before = fixture()
        val after = RowAlignmentEditing.set(before, "row-group", setOf(0), RowAlignment.CENTRE)
        assertEquals(20, after.grid().columns)
        assertEquals(2, after.grid().columnScale)
        assertEquals((1..17 step 2).toList(), after.group().placements.map { it.column })
        assertTrue(after.group().placements.all { it.columnSpan == 2 })
        assertEquals(1, after.group().placements.first().column)
        assertEquals(1, 20 - after.group().placements.last().let { it.column + it.columnSpan })
        assertEquals(after, RowAlignmentEditing.apply(after).workspace)
        assertTrue(Validator.validate(after).isActivatable)
    }

    @Test fun leftAndRightMeanPhysicalDirectionsOnBothLayouts() {
        for (direction in HorizontalDirection.entries) {
            val w = fixture(listOf(Placement("key-a", 0, 3), Placement("key-b", 0, 6)), direction = direction)
            val left = RowAlignmentEditing.set(w, "row-group", setOf(0), RowAlignment.LEFT).group().placements
            val right = RowAlignmentEditing.set(w, "row-group", setOf(0), RowAlignment.RIGHT).group().placements
            assertEquals(if (direction == HorizontalDirection.LTR) listOf(0, 1) else listOf(8, 9), left.map { it.column })
            assertEquals(if (direction == HorizontalDirection.LTR) listOf(8, 9) else listOf(0, 1), right.map { it.column })
            assertEquals(listOf("key-a", "key-b"), left.map { it.buttonId })
        }
    }

    @Test fun tallKeysRemainFixedAndRowsPackOnlyWithinTheirFreeIntervals() {
        val w = fixture(listOf(Placement("key-a", 0, 1), Placement("key-b", 0, 4, rowSpan = 2, columnSpan = 2),
            Placement("key-c", 0, 8), Placement("key-d", 1, 2)))
        val a = RowAlignmentEditing.set(w, "row-group", setOf(0), RowAlignment.CENTRE)
        val by = a.group().placements.associateBy { it.buttonId }
        assertEquals(3, by.getValue("key-a").column)
        assertEquals(15, by.getValue("key-c").column)
        assertEquals(Placement("key-b", 0, 8, 2, 4), by.getValue("key-b"))
        assertEquals("unselected row only changes lattice", Placement("key-d", 1, 4, 1, 2), by.getValue("key-d"))
        assertTrue(Validator.validate(a).isActivatable)
    }

    @Test fun sharedRefinementKeepsOtherGroupsAndPopupDimensionsPhysicallyIdentical() {
        val w = fixture().let { it.copy(groups = it.groups + Group("other-row", layoutId = "row-grid",
            placements = listOf(Placement("key-z", 1, 2, columnSpan = 3)))) }
        val before = w.compiled()
        val a = RowAlignmentEditing.set(w, "row-group", setOf(0), RowAlignment.CENTRE)
        val after = a.compiled()
        assertEquals(before.popupWidth(42f, 2.75f), after.popupWidth(42f, 2.75f), 0.001f)
        assertEquals(Placement("key-z", 1, 4, 1, 6), a.groups.single { it.id == "other-row" }.placements.single())
        // Independent proportional oracle: subdivision preserves the other key's start and width at any viewport.
        for (width in listOf(320f, 393f, 600f)) {
            val oldPitch = (width - 8f + 4f) / 10
            val newPitch = (width - 8f + 4f) / 20
            assertEquals(4f + 2 * oldPitch, 4f + 4 * newPitch, 0.001f)
            assertEquals(3 * oldPitch - 4f, 6 * newPitch - 4f, 0.001f)
        }
    }

    @Test fun policyAndGeometryAreOneHistoryStepAndSurviveRestartAndKeyboardExport() {
        val root = tmp.newFolder()
        val s = LocalConfigurationService(GenerationStore(root)) { fixture() }
        val before = s.draftJson()
        s.setRowAlignment("row-group", setOf(0), RowAlignment.CENTRE).ok()
        val aligned = s.draftJson()
        s.undo().ok(); assertEquals(before, s.draftJson())
        s.redo().ok(); assertEquals(aligned, s.draftJson())
        val restarted = LocalConfigurationService(GenerationStore(root)) { fixture() }
        assertEquals(aligned, restarted.draftJson())
        val pack = KeyboardPackages.export(restarted.draft().workspace!!, "row-board")!!
        val decoded = KeyboardPackages.decode(KeyboardPackages.encode(pack)).first!!
        assertEquals(2, decoded.workspace.grid().columnScale)
        assertEquals(mapOf(0 to RowAlignment.CENTRE), decoded.workspace.group().rowAlignments)
        assertTrue(KeyboardPackages.check(decoded).isEmpty())
        val editor = FakeEditor()
        val bundle = decoded.workspace.compiled()
        assertEquals((1..17 step 2).toList(), bundle.keys.map { it.column })
        val session = dev.mollikey.core.runtime.KeyboardSession((Compiler.compile(decoded.workspace) as CompileResult.Ok).bundle, "row-board", editor, FakePlatform())
        session.tap("a"); assertEquals("a", editor.visible)
    }

    @Test fun subsequentEditsApplyPolicyAfterwardsAndReportTheExactRepeatedOccurrence() {
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { fixture(listOf(Placement("key-a", 0, 0), Placement("key-a", 0, 4))) }
        s.setRowAlignment("row-group", setOf(0), RowAlignment.RIGHT).ok()
        val before = s.draft().workspace!!
        val preview = GroupEditing.moveWithLocation(before, "row-group", 0, 8, 0, 7)
        assertEquals("preview keeps the raw requested location", 7, preview.placement.column)
        val moved = s.movePlacement("row-group", 0, 8, 0, 7).ok()
        assertEquals(8, moved.createdPlacement!!.column)
        assertEquals(listOf(8, 9), moved.state.workspace!!.group().placements.map { it.column })
        s.removePlacement("row-group", 0, 9).ok()
        assertEquals(9, s.draft().workspace!!.group().placements.single().column)
        val positions = s.draft().workspace!!.group().placements
        s.setRowAlignment("row-group", setOf(0), null).ok()
        assertTrue(s.draft().workspace!!.group().rowAlignments.isEmpty())
        assertEquals("Free does not move keys again", positions, s.draft().workspace!!.group().placements)
    }

    @Test fun invalidRowsAndInvalidSubdivisionCannotPublish() {
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { fixture() }
        val before = s.draftJson()
        assertTrue(s.setRowAlignment("row-group", setOf(2), RowAlignment.CENTRE) is EditResult.Unavailable)
        assertEquals(before, s.draftJson())
        for (scale in listOf(0, -1, 3, Int.MAX_VALUE)) {
            val invalid = fixture().let { w -> w.copy(layouts = w.layouts.map { if (it.id == "row-grid") it.copy(columnScale = scale) else it }) }
            assertTrue(Validator.validate(invalid).errors.any { it.rule == "VAL-012" })
            assertTrue("invalid drafts must not create an unbounded Add scan", GroupEditing.freeSlots(invalid.group(), invalid.grid()).isEmpty())
        }
    }

    @Test fun aHalfKeyWideningGetsAnExactQuarterCellCentreAndOneUndo() {
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { fixture() }
        s.setRowAlignment("row-group", setOf(0), RowAlignment.CENTRE).ok()
        val before = s.draftJson()
        val resized = s.resizePlacement("row-group", 0, 1, 1, 3).ok()
        val w = resized.state.workspace!!
        assertEquals(4, w.grid().columnScale)
        assertEquals(40, w.grid().columns)
        assertEquals(6, w.group().placements.first().columnSpan)
        assertEquals(1, w.group().placements.first().column)
        assertEquals(1, 40 - w.group().placements.last().let { it.column + it.columnSpan })
        assertEquals(1, resized.createdPlacement!!.column)
        assertTrue(Validator.validate(w).isActivatable)
        s.undo().ok(); assertEquals(before, s.draftJson())
    }

    @Test fun adjacentFreeSubdivisionsBecomeOneFullKeyTargetAndNewKey() {
        val w = RowAlignmentEditing.set(fixture(), "row-group", setOf(0), RowAlignment.CENTRE)
        val slots = GroupEditing.freeSlots(w.group(), w.grid())
        assertTrue("isolated half slots on the centred row cannot create a full key", slots.none { it.row == 0 })
        assertEquals((0..18 step 2).toList(), slots.filter { it.row == 1 }.map { it.column })
        val next = dev.mollikey.core.edit.CreationFlows.newKeyAt(w, "New", dev.mollikey.core.edit.KeyAction.TypeText("new"), "row-group", 1, 0).first
        assertEquals(2, next.group().placements.single { it.row == 1 }.columnSpan)
        assertTrue(Validator.validate(next).isActivatable)
        val preview = GroupEditing.freeSlots(w.group(), w.grid(), Placement("key-a", 1, 0, columnSpan = 4))
        assertEquals(4, preview.first { it.row == 1 }.column)
    }

    @Test fun labelsAndSettingsDoNotReflowRetainedGroups() {
        val initial = fixture().let { w -> w.copy(groups = w.groups.map { g ->
            if (g.id == "row-group") g.copy(rowAlignments = mapOf(0 to RowAlignment.RIGHT)) else g
        }) }
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { initial }
        s.setLabel("key-a", "Changed", null).ok()
        assertEquals("a label is not a geometry edit", initial.group().placements, s.draft().workspace!!.group().placements)
        s.setAppKeyHeight(52f).ok()
        assertEquals("app settings leave retained geometry alone", initial.group().placements, s.draft().workspace!!.group().placements)
    }

    @Test fun deletingAnEmptyRowAlsoRemovesItsPolicyInTheSameUndoStep() {
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { fixture() }
        s.setRowAlignment("row-group", setOf(0, 1), RowAlignment.CENTRE).ok()
        val before = s.draftJson()
        s.resizeLayout("row-grid", 1, 20).ok()
        assertEquals(mapOf(0 to RowAlignment.CENTRE), s.draft().workspace!!.group().rowAlignments)
        s.undo().ok(); assertEquals(before, s.draftJson())
    }
}
