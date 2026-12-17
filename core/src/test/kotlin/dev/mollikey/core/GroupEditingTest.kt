package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.config.PackResult
import dev.mollikey.core.edit.Deleting
import dev.mollikey.core.edit.GroupEditing
import dev.mollikey.core.edit.PackArchive
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Visual editor slice 3: groups, reusable layouts and identity-free placements, edited through semantic commands. */
class GroupEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun LocalConfigurationService.ws() = draft().workspace!!
    private fun LocalConfigurationService.group(id: String) = ws().groups.single { it.id == id }
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")
    private fun EditResult.refusal(): String = (this as? EditResult.Unavailable ?: error("expected a refusal, got $this")).message

    @Test fun aPersonalGroupUsedByAnInstalledKeyboardCanBeDeletedAfterRemovingThePack() {
        val config = svc()
        val (group, _) = config.pad()
        val board = Keyboard("installed-board", "Pack board", listOf(group, "symbols"), listOf("case", "caps-lock"))
        val packId = "org.example.group-reference"
        val archive = PackArchive.write(packId, "Fixture pack", 1, "CC0-1.0", null, Workspace(keyboards = listOf(board)))
        assertTrue(config.installPack(archive) is PackResult.Installed)
        assertTrue(config.activate() is ActivateResult.Activated)
        val before = config.draftJson()
        val history = config.undoLabel()
        val active = config.active().generation
        val result = config.edit { Deleting.deleteGroup(it, group) }.refusal()
        assertTrue(result, "Pack board" in result && "Remove the pack" in result)
        assertEquals(before, config.draftJson())
        assertEquals(history, config.undoLabel())
        assertEquals(active, config.active().generation)

        config.removePack(packId).ok()
        config.edit { Deleting.deleteGroup(it, group) }.ok()
        assertTrue(config.ws().groups.none { it.id == group })
        config.undo().ok()
        config.undo().ok()
        assertEquals(before, config.draftJson())
        assertTrue(config.activate() is ActivateResult.Activated)
        assertEquals(group, svc().active().bundle.keyboard(board.id).initialGroupId)
    }

    @Test fun deletingTheBaseOfAnInstalledKeyboardVariantIsRefused() {
        val config = svc()
        val (group, _) = config.pad()
        val variant = GroupVariant("personal-variant", baseGroupId = group, overrides = emptyList())
        config.edit { it.copy(groupVariants = it.groupVariants + variant) }.ok()
        val board = Keyboard("variant-board", "Pack variant board", listOf("symbols", variant.id), listOf("case", "caps-lock"))
        val archive = PackArchive.write("org.example.variant-reference", "Fixture pack", 1, "CC0-1.0", null,
            Workspace(keyboards = listOf(board)))
        assertTrue(config.installPack(archive) is PackResult.Installed)
        val before = config.draftJson()
        val result = config.edit { Deleting.deleteGroup(it, group) }.refusal()
        assertTrue(result, "Pack variant board" in result)
        assertEquals(before, config.draftJson())
    }

    @Test fun deletingTheLastPersonalGroupUsingAnInstalledLayoutPreservesTheLayout() {
        val config = svc()
        val layout = Layout("installed-layout", rows = 1, columns = 2)
        val archive = PackArchive.write("org.example.layout-reference", "Fixture pack", 1, "CC0-1.0", null,
            Workspace(layouts = listOf(layout)))
        assertTrue(config.installPack(archive) is PackResult.Installed)
        val group = config.createGroup("Personal row", layout.id, "key-a").ok().createdId!!
        config.edit { Deleting.deleteGroup(it, group) }.ok()
        assertTrue(config.ws().groups.none { it.id == group })
        assertEquals(layout, config.ws().layouts.single { it.id == layout.id })
        assertTrue(ObjectRef(Kind.LAYOUT, layout.id) in config.readOnlyObjects())
    }

    @Test fun aPackOwnedVariantStillProtectsItsBaseWithoutAnInstalledKeyboard() {
        val config = svc()
        val (group, _) = config.pad()
        val variant = GroupVariant("installed-variant", baseGroupId = group, overrides = emptyList())
        val archive = PackArchive.write("org.example.owned-variant", "Fixture pack", 1, "CC0-1.0", null,
            Workspace(groupVariants = listOf(variant)))
        assertTrue(config.installPack(archive) is PackResult.Installed)
        val before = config.draftJson()
        assertTrue("installed pack" in config.edit { Deleting.deleteGroup(it, group) }.refusal())
        assertEquals(before, config.draftJson())
    }

    @Test fun aToolbarReferenceFromAnInstalledKeyboardProtectsTheGroup() {
        val config = svc()
        val toolbar = config.group("toolbar").copy(id = "personal-toolbar")
        config.edit { it.copy(groups = it.groups + toolbar) }.ok()
        val board = Keyboard("toolbar-board", "Pack toolbar board", listOf("symbols"), toolbarGroupId = toolbar.id)
        val archive = PackArchive.write("org.example.toolbar-reference", "Fixture pack", 1, "CC0-1.0", null,
            Workspace(keyboards = listOf(board)))
        assertTrue(config.installPack(archive) is PackResult.Installed)
        val before = config.draftJson()
        assertTrue("Pack toolbar board" in config.edit { Deleting.deleteGroup(it, toolbar.id) }.refusal())
        assertEquals(before, config.draftJson())
    }

    /** A small pad: a 2×3 grid with a, b and a wide space bar, built only through commands. */
    private fun LocalConfigurationService.pad(): Pair<String, String> {
        val layout = createLayout(2, 3).ok().createdId!!
        val group = createGroup("Pad", layout, "key-a").ok().createdId!!
        addPlacement(group, "key-b", 0, 1).ok()
        addPlacement(group, "space", 1, 0, columnSpan = 3).ok()
        return group to layout
    }

    /** The owner's completion chain, in core: create → layout → place → move → resize → remove → assign → activate. */
    @Test fun aGroupBuiltWithCommandsCompilesToExactlyTheAuthoredGeometry() {
        val s = svc()
        val (group, layout) = s.pad()
        assertEquals("grid-2x3", layout)
        s.movePlacement(group, 0, 1, 0, 2).ok()                       // b: column 1 → 2
        s.resizePlacement(group, 0, 0, 1, 2).ok()                     // a: 1 → 2 columns wide
        s.addPlacement(group, "key-c", 0, 2).let { assertTrue("c can't go where b now is", it.refusal().contains("occupied by 'b'")) }
        s.removePlacement(group, 0, 2).ok()                           // b removed from the pad
        s.addPlacement(group, "key-c", 0, 2).ok()
        s.addGroupToKeyboard("english", group).ok()
        assertTrue(s.activate() is ActivateResult.Activated)
        val compiled = s.active().bundle.keyboard("english").groups.getValue(group)
        assertEquals(listOf(
            listOf("key-a", 0, 0, 1, 2), listOf("key-c", 0, 2, 1, 1), listOf("space", 1, 0, 1, 3),
        ), compiled.keys.map { listOf(it.buttonId, it.row, it.column, it.rowSpan, it.columnSpan) })
        assertEquals(2 to 3, compiled.rows to compiled.columns)
        val ed = FakeEditor(); val session = KeyboardSession(s.active().bundle, "english", ed, FakePlatform())
        session.showGroup(group); session.tap("a"); session.tap("space"); session.tap("c")
        assertEquals("a c", ed.visible)
    }

    /** Placement commands change geometry in one group only: no Button, no Layout, no other group changes. */
    @Test fun placementCommandsNeverTouchButtonsLayoutsOrOtherGroups() {
        val s = svc()
        val (group, _) = s.pad()
        val before = s.ws()
        s.movePlacement(group, 0, 1, 0, 2).ok()
        s.resizePlacement(group, 0, 0, 1, 2).ok()
        s.swapPlacements(group, 0, 0, 1, 0).ok()                      // a (2 wide) and space (3 wide) swap slots
        s.replacePlacementButton(group, 0, 2, "key-z").ok()
        s.removePlacement(group, 0, 2).ok()
        val after = s.ws()
        assertEquals("buttons untouched", before.buttons, after.buttons)
        assertEquals("layouts untouched", before.layouts, after.layouts)
        assertEquals("other groups untouched", before.groups.filter { it.id != group }, after.groups.filter { it.id != group })
        assertTrue("a removed key's Button is still used by the latin group", after.groups.single { it.id == "latin" }.placements.any { it.buttonId == "key-z" })
    }

    /** Placements stay in reading order after any geometry change, so screen readers announce keys in visual order. */
    @Test fun swappingIsExplicitAndExact() {
        val s = svc()
        val (group, _) = s.pad()
        s.swapPlacements(group, 0, 0, 0, 1).ok()
        assertEquals(listOf("key-b" to (0 to 0), "key-a" to (0 to 1), "space" to (1 to 0)),
            s.group(group).placements.map { it.buttonId to (it.row to it.column) })
    }

    /**
     * Owner (15 October): swapping keys of different widths must just work. Each key moves into the other's slot and
     * takes its size; the grid stays full, nothing overlaps, and the keyboard types from the new places.
     */
    @Test fun swappingKeysOfDifferentWidthsExchangesTheirSlots() {
        val s = svc()
        val (group, _) = s.pad()                                      // a (0,0) · b (0,1) · space (1,0) 3 wide
        s.swapPlacements(group, 0, 1, 1, 0).ok()                      // b ⇄ space
        assertEquals(listOf(
            listOf("key-a", 0, 0, 1, 1), listOf("space", 0, 1, 1, 1), listOf("key-b", 1, 0, 1, 3),
        ), s.group(group).placements.map { listOf(it.buttonId, it.row, it.column, it.rowSpan, it.columnSpan) })
        s.swapPlacements(group, 1, 2, 0, 1).ok()                      // any cell of the wide key selects it; swapping back restores
        assertEquals(listOf(
            listOf("key-a", 0, 0, 1, 1), listOf("key-b", 0, 1, 1, 1), listOf("space", 1, 0, 1, 3),
        ), s.group(group).placements.map { listOf(it.buttonId, it.row, it.column, it.rowSpan, it.columnSpan) })
        s.swapPlacements(group, 0, 1, 1, 0).ok()
        s.addGroupToKeyboard("english", group).ok()
        assertTrue(s.activate() is ActivateResult.Activated)
        val ed = FakeEditor(); val session = KeyboardSession(s.active().bundle, "english", ed, FakePlatform())
        session.showGroup(group); session.tap("a"); session.tap("space"); session.tap("b")
        assertEquals("a b", ed.visible)
    }

    /**
     * D71 (owner, 24 October): moving next to a key shifts instead of refusing. Arrows: the two change places and keep
     * their widths. Along the row: the keys in between slide into the space left. Into another row: the keys there slide
     * to free cells, or one key of the same width swaps. Wider pushes neighbours. Other rows never move; one Undo each.
     */
    @Test fun movingNextToKeysShiftsThemInsteadOfRefusing() {
        val s = svc()
        val layout = s.createLayout(2, 6).ok().createdId!!
        val g = s.createGroup("Row", layout, "key-a").ok().createdId!!
        listOf("key-b", "key-c", "key-d").forEachIndexed { i, k -> s.addPlacement(g, k, 0, i + 1).ok() }
        s.addPlacement(g, "space", 1, 0, columnSpan = 2).ok(); s.addPlacement(g, "key-z", 1, 2).ok()
        fun row(r: Int) = s.group(g).placements.filter { it.row == r }.sortedBy { it.column }.map { it.buttonId.removePrefix("key-") to it.column }
        val second = row(1)

        s.movePlacement(g, 0, 0, 0, 1).ok()                       // a → right, next to b
        assertEquals(listOf("b" to 0, "a" to 1, "c" to 2, "d" to 3), row(0))
        s.movePlacement(g, 0, 1, 0, 0).ok()                       // and back
        assertEquals(listOf("a" to 0, "b" to 1, "c" to 2, "d" to 3), row(0))
        s.movePlacement(g, 0, 0, 0, 3).ok()                       // a dragged onto d: b, c, d slide left
        assertEquals(listOf("b" to 0, "c" to 1, "d" to 2, "a" to 3), row(0))
        s.movePlacement(g, 0, 3, 0, 0).ok()                       // and back to the start: they slide right
        assertEquals(listOf("a" to 0, "b" to 1, "c" to 2, "d" to 3), row(0))
        assertEquals("other rows never move", second, row(1))

        s.movePlacement(g, 1, 2, 1, 1).ok()                       // z steps left over the wide space bar: each keeps its width
        assertEquals(listOf("z" to 0, "space" to 1), row(1))
        assertEquals(2, s.group(g).placements.single { it.buttonId == "space" }.columnSpan)

        s.movePlacement(g, 0, 1, 1, 0).ok()                       // b down onto z (same width): row 1 slides right
        assertEquals(listOf("b" to 0, "z" to 1, "space" to 2), row(1).map { (n, c) -> n to c })
        assertEquals("b's old cell stays empty", listOf("a" to 0, "c" to 2, "d" to 3), row(0))

        s.resizePlacement(g, 0, 0, 1, 2).ok()                     // a wider: nothing in the way at column 1 now
        s.resizePlacement(g, 0, 0, 1, 3).ok()                     // wider again: c and d are pushed right
        assertEquals(listOf("a" to 0, "c" to 3, "d" to 4), row(0))
        assertTrue(s.resizePlacement(g, 0, 0, 1, 6).refusal().contains("no room"))
        val before = s.draftJson()
        s.movePlacement(g, 0, 3, 0, 4).ok(); s.undo()
        assertEquals("one Undo per move", before, s.draftJson())
    }

    @Test fun arrangementResultsIdentifyTheMovedOccurrenceWhenRepeatedKeysHaveDifferentWidths() {
        val s = svc()
        val l = s.createLayout(1, 10).ok().createdId!!
        val g = s.createGroup("Repeated keys", l, "key-a").ok().createdId!!
        s.resizePlacement(g, 0, 0, 1, 2).ok()
        s.addPlacement(g, "key-a", 0, 2, columnSpan = 4).ok()
        s.addPlacement(g, "key-b", 0, 6, columnSpan = 2).ok()
        val moved = s.movePlacement(g, 0, 0, 0, 6).ok()
        assertEquals(0 to 6, moved.createdPlacement!!.let { it.row to it.column })
        assertEquals(listOf(0 to 4, 6 to 2), s.group(g).placements.filter { it.buttonId == "key-a" }.map { it.column to it.columnSpan })
        val resized = s.resizePlacement(g, 0, 6, 1, 3).ok()
        assertEquals(0 to 6, resized.createdPlacement!!.let { it.row to it.column })
        val swapped = s.swapPlacements(g, 0, 6, 0, 1).ok() // an interior cell of the wide other occurrence
        assertEquals(0 to 0, swapped.createdPlacement!!.let { it.row to it.column })
    }

    @Test fun impossibleGeometryIsRefusedWithAReasonAndNothingIsSaved() {
        val s = svc()
        val (group, _) = s.pad()
        val before = s.draftJson()
        assertTrue(s.movePlacement(group, 0, 0, 0, 3).refusal().contains("outside the 2×3 layout"))
        assertTrue(s.resizePlacement(group, 0, 1, 1, 3).refusal().contains("no room"))           // D71: a full row says so
        assertTrue(s.resizePlacement(group, 0, 0, 0, 1).refusal().contains("at least one cell"))
        assertTrue(s.addPlacement(group, "key-c", 2, 0).refusal().contains("outside"))
        assertTrue(s.addPlacement(group, "no-such-key", 0, 2).refusal().contains("no key"))
        assertTrue(s.removePlacement(group, 0, 2).refusal().contains("no key at row 1, column 3"))
        assertTrue(s.addPlacement("latin-fr", "key-c", 0, 0).refusal().contains("variant"))
        assertEquals(before, s.draftJson())
        val lone = s.createGroup("Lone", "grid-2x3", "key-a").ok().createdId!!
        assertTrue(s.removePlacement(lone, 0, 0).refusal().contains("at least one key"))
    }

    /** Layouts are reusable: choosing one, copying it for one group, and changing a shared one are different edits. */
    @Test fun sharedLayoutsAreChangedOnlyDeliberately() {
        val s = svc()
        val (group, layout) = s.pad()
        val other = s.createGroup("Other pad", layout, "key-q").ok().createdId!!
        assertEquals(listOf(group, other), GroupEditing.groupsUsingLayout(s.ws(), layout))
        // A copy for one group: changing it leaves the shared layout, and the other group, alone.
        val own = s.copyLayoutForGroup(group).ok().createdId!!
        s.resizeLayout(own, 3, 3).ok()
        assertEquals(2 to 3, s.ws().layouts.single { it.id == layout }.let { it.rows to it.columns })
        assertEquals(layout, s.group(other).layoutId)
        // Changing the shared layout affects every group on it, and is refused if any of them would lose keys.
        s.addPlacement(other, "key-w", 1, 2).ok()
        assertTrue(s.resizeLayout(layout, 2, 2).refusal().contains("1 key in Other pad"))
        s.resizeLayout(layout, 4, 3).ok()
        assertEquals(4, s.ws().layouts.single { it.id == layout }.rows)
        // Choosing another layout for one group is refused if keys would fall outside it.
        assertTrue(s.setGroupLayout(group, "popup-row").refusal().contains("outside"))
    }

    /**
     * In an RTL layout, columns are logical (column 0 is drawn at the right, as the renderer computes it). After an
     * edit, placement order must still run right to left on screen, so a screen reader reads the row in order.
     */
    @Test fun readingOrderAfterEditsFollowsAnRtlLayout() {
        val s = svc()
        val arabic = s.group("arabic")
        val layout = s.ws().layouts.single { it.id == arabic.layoutId }
        assertEquals(HorizontalDirection.RTL, layout.horizontalDirection)
        // The layout is full, so shuffle by swapping the first two keys of the first row, then check the order.
        val (p0, p1) = arabic.placements.filter { it.row == 0 }.let { it[0] to it[1] }
        s.swapPlacements("arabic", p0.row, p0.column, p1.row, p1.column).ok()
        val row = s.group("arabic").placements.filter { it.row == 0 }
        // The renderer's own mapping from logical column to visual position in an RTL layout:
        val visualLeft = row.map { layout.columns - it.column - it.columnSpan }
        assertTrue("reading order runs right to left on screen: $visualLeft", visualLeft.zipWithNext().all { (a, b) -> b < a })
    }

    /** Pop-up groups stay Groups; pickers filter them by the role their references give them. */
    @Test fun popupOnlyGroupsAreInferredFromReferences() {
        val popups = GroupEditing.popupOnlyGroups(Templates.workspace())
        assertTrue(popups.toString(), popups.containsAll(listOf("fr-e-popup", "fr-a-popup")))
        assertFalse(popups.any { it in listOf("latin", "symbols", "emoji", "aac-emergency") })
    }

    @Test fun anyGroupCanBePreviewedEvenIfNoKeyboardUsesIt() {
        val s = svc()
        val (group, _) = s.pad()
        val preview = s.groupPreview(group)!!
        assertEquals(listOf("key-a", "key-b", "space"), preview.bundle.keyboard(preview.keyboardId).groups.getValue(group).keys.map { it.buttonId })
        assertTrue("the preview is never saved", s.ws().keyboards.none { it.id == preview.keyboardId })
    }

    @Test fun removePlacementsDeletesSelectedAtomicallyAndRefusesEmptyingGroup() {
        val s = svc()
        val (group, _) = s.pad()
        s.addPlacement(group, "key-c", 0, 2).ok()
        val selected = s.group(group).placements.filter { it.buttonId in setOf("key-b", "key-c") }.toSet()
        s.removePlacements(group, selected).ok()
        assertEquals(listOf("key-a", "space"), s.group(group).placements.map { it.buttonId })

        val refused = s.removePlacements(group, s.group(group).placements.toSet()).refusal()
        assertTrue(refused, "at least one key" in refused)
        assertEquals(listOf("key-a", "space"), s.group(group).placements.map { it.buttonId })
    }
}
