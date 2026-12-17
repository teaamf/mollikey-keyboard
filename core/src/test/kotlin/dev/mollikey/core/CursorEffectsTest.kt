package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Test

/** FEATURES §48: cursor movement is one Effect with a direction; the editor applies real directional semantics. */
class CursorEffectsTest {
    private val arrows = CursorDirection.entries

    private fun session(ed: FakeEditor): KeyboardSession {
        val ws = Templates.workspace().let { w ->
            val buttons = arrows.map { d -> Button("mv-${d.name.lowercase()}", presentation = Presentation(d.name), bindings = listOf(Binding(Trigger.TAP, "move-${d.name.lowercase()}"))) }
            w.copy(
                keyboards = w.keyboards.map { if (it.id == "english") it.copy(groupIds = it.groupIds + "cursor") else it },
                layouts = w.layouts + Layout("cursor-row", rows = 1, columns = arrows.size),
                groups = w.groups + Group("cursor", layoutId = "cursor-row", placements = buttons.mapIndexed { i, b -> Placement(b.id, 0, i) }),
                buttons = w.buttons + buttons,
                effects = w.effects + arrows.map { d -> Effect.MoveCursor("move-${d.name.lowercase()}", d) },
            )
        }
        val r = Compiler.compile(ws)
        assertTrue("$r", r is CompileResult.Ok)
        return KeyboardSession((r as CompileResult.Ok).bundle, "english", ed, FakePlatform())
    }

    @Test fun everyDirectionReachesTheEditorAsADirectionNotAnOffset() {
        val ed = FakeEditor(isMultiLine = true); val s = session(ed)
        s.showGroup("cursor")
        for (d in arrows) s.tap(d.name)
        assertEquals(arrows, ed.moves)
    }

    @Test fun upAndDownAreUnavailableInSingleLineFields() {
        val ed = FakeEditor(isMultiLine = false); val s = session(ed)
        s.showGroup("cursor")
        val up = s.activeGroup.keys.single { it.buttonId == "mv-up" }
        assertTrue(s.status(up).disabled)
        assertFalse(s.trigger(up, Trigger.TAP))
        s.tap("LEFT")
        assertEquals(listOf(CursorDirection.LEFT), ed.moves)
    }

    @Test fun movingFinishesTheCompositionFirst() {
        val ed = FakeEditor(isMultiLine = true)
        val ws = Templates.workspace()
        val bundle = (Compiler.compile(ws.copy(effects = ws.effects + Effect.MoveCursor("mv", CursorDirection.LEFT),
            buttons = ws.buttons.map { if (it.id == "space") it.copy(bindings = it.bindings + Binding(Trigger.DOUBLE_TAP, "mv")) else it })) as CompileResult.Ok).bundle
        val s = KeyboardSession(bundle, "chinese-pinyin", ed, FakePlatform())
        s.type("nihao")
        assertEquals("nihao", ed.composing)
        s.tap("space", Trigger.DOUBLE_TAP)
        assertEquals("", ed.composing)
        assertEquals("nihao", ed.visible)
        assertEquals(listOf(CursorDirection.LEFT), ed.moves)
    }
}
