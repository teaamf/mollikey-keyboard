package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.*
import dev.mollikey.core.edit.GroupEditing
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlacementBackgroundTest {
    @get:Rule val folder = TemporaryFolder()
    private val blue = "#FF2B5CC2"
    private val green = "#FF1E7D4F"
    private val red = "#FFB00020"
    private val groupId = "colour-positions"
    private val keyboardId = "colour-board"

    private fun fixture(): Workspace {
        val base = Templates.workspace()
        val state = StateDef("colour-test-state", listOf("off", "on"), "off")
        val shared = Button("colour-shared", presentation = Presentation(text = "Shared", contentDescription = "Shared words"),
            bindings = listOf(Binding(Trigger.TAP, "colour-test-a")), styleOverride = StyleProperties(background = green, fontSizeSp = 18f),
            stateVariants = listOf(StateVariant(StateCondition(state.id, "on"), styleOverride = StyleProperties(background = red))))
        val local = Button("colour-local", presentation = Presentation(text = "Local"), bindings = listOf(Binding(Trigger.TAP, "colour-test-b")))
        val group = Group(groupId, layoutId = "colour-grid", placements = listOf(
            Placement(shared.id, 1, 2), Placement(shared.id, 0, 0), Placement(local.id, 1, 1), Placement(shared.id, 1, 0)),
            rowAlignments = mapOf(1 to RowAlignment.RIGHT))
        val other = Group("colour-other", layoutId = group.layoutId, placements = listOf(Placement(shared.id, 0, 0)))
        val variant = GroupVariant("colour-replacement", baseGroupId = groupId, overrides = listOf(VariantOverride(shared.id, replaceWithButtonId = local.id)))
        return base.copy(groups = base.groups + listOf(group, other), groupVariants = base.groupVariants + variant,
            buttons = base.buttons + listOf(shared, local), layouts = base.layouts + Layout(group.layoutId, 2, 4), states = base.states + state,
            effects = base.effects + listOf(Effect.CommitText("colour-test-a", "a"), Effect.CommitText("colour-test-b", "b")),
            keyboards = base.keyboards + listOf(Keyboard(keyboardId, groupIds = listOf(groupId, variant.id), stateIds = listOf(state.id)),
                Keyboard("colour-other-board", groupIds = listOf(groupId, other.id), stateIds = listOf(state.id))))
    }

    private fun service(dir: File = folder.root) = LocalConfigurationService(GenerationStore(dir), builtIn = Templates::workspace)
    private fun Workspace.group() = groups.single { it.id == groupId }
    private fun Workspace.selected() = group().placements.drop(1).toSet()

    @Test fun oneChangeKeepsSharedActionsAndHistoryAndResolvesEachOccurrence() {
        val s = service()
        val original = fixture()
        assertTrue((s.saveDraftJson(Codec.encode(original)) as CheckResult.Checked).report.errors.isEmpty())
        val before = s.draftJson()
        val beforeBundle = s.draft().bundle!!
        s.nameNextChange("Colour selected keys")
        val result = s.setPlacementBackground(groupId, original.selected(), blue) as EditResult.Applied
        val edited = result.state.workspace!!
        val compiled = result.state.bundle!!
        assertEquals("Colour selected keys", s.undoLabel())
        assertEquals(original.buttons, edited.buttons)
        assertEquals(original.groupVariants, edited.groupVariants)
        assertEquals(original.group().placements, edited.group().placements.map { it.copy(background = null) })
        for ((board, group) in listOf(keyboardId to groupId, "colour-other-board" to groupId, keyboardId to "colour-replacement")) {
            val keys = compiled.keyboard(board).groups.getValue(group).keys
            val originalKeys = beforeBundle.keyboard(board).groups.getValue(group).keys
            assertEquals(originalKeys.map { it.base.bindings }, keys.map { it.base.bindings })
            assertEquals(originalKeys.map { it.base.presentation }, keys.map { it.base.presentation })
            assertEquals(originalKeys.first().base.style, keys.first().base.style)
            assertEquals(listOf(blue, blue, blue), keys.drop(1).map { it.base.style.background })
            assertEquals(originalKeys.drop(1).map { it.base.style }, keys.drop(1).zip(originalKeys.drop(1)).map { (now, old) ->
                now.base.style.copy(background = old.base.style.background)
            })
        }
        val shared = compiled.keyboard(keyboardId).groups.getValue(groupId).keys[1]
        assertEquals(red, shared.face(mapOf("colour-test-state" to "on")).style.background)
        assertEquals(beforeBundle.keyboard(keyboardId).groups.getValue(groupId).keys[1].base.pressedStyle, shared.base.pressedStyle)
        assertEquals(green, compiled.keyboard("colour-other-board").groups.getValue("colour-other").keys.single().base.style.background)
        assertEquals("placement", s.explain(keyboardId, groupId, shared.buttonId, 0 to 0)["style.background"])
        assertEquals("button 'colour-shared' override", s.explain(keyboardId, groupId, shared.buttonId, 1 to 2)["style.background"])

        val after = s.draftJson()
        assertTrue(s.undo() is EditResult.Applied)
        assertEquals(before, s.draftJson())
        assertTrue(s.redo() is EditResult.Applied)
        assertEquals(after, s.draftJson())
        assertTrue(s.setPlacementBackground(groupId, edited.group().placements.drop(1).toSet(), null) is EditResult.Applied)
        assertEquals(before, s.draftJson())
    }

    @Test fun aStaleSelectionInvalidColourReadOnlyGroupOrFailedWriteNeverSaves() {
        val s = service()
        val original = fixture()
        s.saveDraftJson(Codec.encode(original))
        val before = s.draftJson()
        val undo = s.undoLabel()
        val selected = original.selected()
        val moved = selected.first().copy(column = 3)
        assertTrue(s.setPlacementBackground(groupId, selected + moved, blue) is EditResult.Unavailable)
        assertTrue(s.setPlacementBackground(groupId, selected, "blue") is EditResult.Rejected)
        assertTrue(s.setPlacementBackground(groupId, emptySet(), blue) is EditResult.Unavailable)
        val blocked = File(folder.root, ".workspace.json.tmp")
        assertTrue(blocked.mkdir())
        try {
            assertTrue(s.setPlacementBackground(groupId, selected, blue) is EditResult.Unavailable)
            assertEquals(before, s.draftJson())
            assertEquals(undo, s.undoLabel())
        } finally {
            assertTrue(blocked.delete())
        }
        val readOnly = original.copy(packs = listOf(InstalledPack("colour-pack", "Colour pack", 1, "CC0-1.0",
            objects = listOf("GROUP:$groupId"))))
        s.saveDraftJson(Codec.encode(readOnly))
        val installed = s.draftJson()
        assertTrue(s.setPlacementBackground(groupId, selected, blue) is EditResult.Unavailable)
        assertEquals(installed, s.draftJson())
    }

    @Test fun coloursTravelThroughTheKeyboardArchiveAndWithASwappedKey() {
        val s = service()
        val fixture = fixture()
        s.saveDraftJson(Codec.encode(fixture))
        assertTrue(s.setPlacementBackground(groupId, fixture.selected(), blue) is EditResult.Applied)
        val bytes = (s.exportKeyboardArchive(keyboardId) as ArchiveExport.Exported).bytes
        val target = service(folder.newFolder())
        val imported = target.importKeyboardArchive(bytes) as ImportResult.Imported
        val actual = imported.state.workspace!!.group()
        assertEquals(fixture.group().placements.map { if (it in fixture.selected()) it.copy(background = blue) else it }, actual.placements)
        assertEquals(blue, imported.state.bundle!!.keyboard(imported.keyboardId).groups.getValue(groupId).keys[1].base.style.background)
        val afterSwap = GroupEditing.swapPlacements(imported.state.workspace, groupId, 0, 0, 1, 2).group().placements
        assertNull(afterSwap.single { it.row == 0 && it.column == 0 }.background)
        assertEquals(blue, afterSwap.single { it.row == 1 && it.column == 2 }.background)
    }

    @Test fun olderPlacementsKeepTheirOriginalCanonicalShape() {
        val legacy = """{"buttonId":"key-a","row":0,"column":1,"rowSpan":1,"columnSpan":1}"""
        val decoded = Codec.canonical.decodeFromString(Placement.serializer(), legacy)
        assertNull(decoded.background)
        assertEquals(legacy, Codec.canonical.encodeToString(Placement.serializer(), decoded))
        assertEquals(decoded.copy(background = blue), Codec.canonical.decodeFromString(Placement.serializer(),
            Codec.canonical.encodeToString(Placement.serializer(), decoded.copy(background = blue))))
        val oldWorkspace = javaClass.getResource("/compatibility/workspace-serialization-1.8.json")!!.readText()
        assertTrue((Codec.decode(oldWorkspace) as Codec.Result.Ok).workspace.groups.all { group -> group.placements.all { it.background == null } })
    }

    @Test fun aLargeEditUsesReadableCompactBytesOrRefusesTheWholeBatch() {
        val codec = Json { classDiscriminator = "type" }
        val base = fixture()
        fun encodeWithRoom(remaining: Int): String {
            fun encode(name: String) = codec.encodeToString(Workspace.serializer(), base.copy(groups = base.groups.map {
                if (it.id == groupId) it.copy(name = name) else it
            }))
            val overhead = encode("").encodeToByteArray().size
            return encode("x".repeat(Codec.MAX_JSON_BYTES - overhead - remaining))
        }

        val s = service()
        val tooClose = encodeWithRoom(3)
        assertTrue(s.saveDraftJson(tooClose) is CheckResult.Checked)
        val history = s.undoLabel()
        assertTrue(s.setPlacementBackground(groupId, base.selected(), blue) is EditResult.Unavailable)
        assertEquals(tooClose, s.draftJson())
        assertEquals(history, s.undoLabel())

        val withRoom = encodeWithRoom(256)
        assertTrue(s.saveDraftJson(withRoom) is CheckResult.Checked)
        assertTrue(s.setPlacementBackground(groupId, base.selected(), blue) is EditResult.Applied)
        assertTrue(s.draftJson().encodeToByteArray().size <= Codec.MAX_JSON_BYTES)
        val cold = service().draft()
        assertEquals(listOf(null, blue, blue, blue), cold.workspace!!.group().placements.map { it.background })
        assertTrue(s.undo() is EditResult.Applied)
        assertEquals(withRoom, s.draftJson())
    }
}
