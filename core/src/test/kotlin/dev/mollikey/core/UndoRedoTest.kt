package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.semantics.EffectSemantics
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Test

/**
 * FEATURES §50, D32: undo and redo are host editor commands. MolliKey keeps no text history; it asks the editor and
 * reports the editor's answer. Real history behaviour is certified on device (`undo…` in ImeEndToEndTest).
 */
class UndoRedoTest {
    private fun session(ed: FakeEditor, pf: FakePlatform, keyboard: String = "english"): KeyboardSession {
        val ws = Templates.workspace().let { w ->
            w.copy(
                keyboards = w.keyboards.map { if (it.id == keyboard) it.copy(groupIds = it.groupIds + "history") else it },
                layouts = w.layouts + Layout("history-row", rows = 1, columns = 5),
                groups = w.groups + Group("history", layoutId = "history-row", placements = listOf("undo", "redo", "copy", "cut", "paste").mapIndexed { i, id -> Placement(id, 0, i) }),
                buttons = w.buttons + Button("undo", presentation = Presentation("↶", contentDescription = "Undo"), bindings = listOf(Binding(Trigger.TAP, "undo"))) +
                    Button("redo", presentation = Presentation("↷", contentDescription = "Redo"), bindings = listOf(Binding(Trigger.TAP, "redo"))) +
                    listOf("copy", "cut", "paste").map { Button(it, presentation = Presentation(it.uppercase()), bindings = listOf(Binding(Trigger.TAP, it))) },
                effects = w.effects + Effect.EditorAction("undo", EditorActionKind.UNDO) + Effect.EditorAction("redo", EditorActionKind.REDO) +
                    Effect.EditorAction("copy", EditorActionKind.COPY) + Effect.EditorAction("cut", EditorActionKind.CUT) + Effect.EditorAction("paste", EditorActionKind.PASTE),
            )
        }
        return KeyboardSession((Compiler.compile(ws) as CompileResult.Ok).bundle, keyboard, ed, pf)
    }

    @Test fun undoAndRedoAskTheEditorAndKeepNoHistory() {
        val ed = FakeEditor(hasAction = true); val pf = FakePlatform(); val s = session(ed, pf)
        s.type("abc")
        s.showGroup("history"); s.tap("Undo"); s.tap("Redo")
        assertEquals(listOf(EditorActionKind.UNDO, EditorActionKind.REDO), ed.actions)
        assertEquals("the keyboard never edits text itself to undo", "abc", ed.visible)
        assertTrue(pf.notices.isEmpty())
    }

    @Test fun anEditorThatRefusesIsReportedNotClaimedAsSuccess() {
        val ed = FakeEditor(hasAction = false); val pf = FakePlatform(); val s = session(ed, pf)
        s.showGroup("history"); s.tap("Undo")
        assertEquals(listOf("This app doesn't support undo from the keyboard"), pf.notices)
        assertEquals("", ed.visible)
    }

    @Test fun undoFinishesTheCompositionFirst() {
        val ed = FakeEditor(hasAction = true); val pf = FakePlatform(); val s = session(ed, pf, "chinese-pinyin")
        s.type("ni"); s.showGroup("history"); s.tap("Undo")
        assertEquals("", ed.composing)
        assertEquals(listOf(EditorActionKind.UNDO), ed.actions)
    }

    @Test fun undoAndRedoAreInTheEditorsCatalogue() {
        val commands = EffectSemantics.types.single { it.name == "EditorAction" }.params.single().type as dev.mollikey.core.semantics.ParamType.Choice
        assertTrue(commands.values.containsAll(listOf("UNDO", "REDO", "COPY", "CUT", "PASTE")))
        val described = listOf(EditorActionKind.UNDO, EditorActionKind.REDO, EditorActionKind.COPY, EditorActionKind.CUT, EditorActionKind.PASTE)
            .map { EffectSemantics.describe(Effect.EditorAction("", it)) }
        assertTrue(described.containsAll(listOf("Undo", "Redo", "Copy", "Cut", "Paste")))
    }

    /** D33: copy, cut and paste are host commands exactly like undo/redo; the keyboard never edits text for them. */
    @Test fun clipboardCommandsAreHostCommandsAndKeepNoContent() {
        assertEquals(setOf(EditorActionKind.UNDO, EditorActionKind.REDO, EditorActionKind.COPY, EditorActionKind.CUT, EditorActionKind.PASTE),
            EditorActionKind.entries.filter { it.isHostCommand }.toSet())
        val ed = FakeEditor(hasAction = true); val pf = FakePlatform(); val s = session(ed, pf)
        s.type("abc")
        s.showGroup("history")
        s.tap("COPY"); s.tap("CUT"); s.tap("PASTE")
        assertEquals(listOf(EditorActionKind.COPY, EditorActionKind.CUT, EditorActionKind.PASTE), ed.actions)
        assertEquals("the keyboard never inserts or removes text itself", "abc", ed.visible)
        // A refusing host is reported, never claimed as success.
        val refusing = FakeEditor(hasAction = false); val pf2 = FakePlatform(); val s2 = session(refusing, pf2)
        s2.showGroup("history"); s2.tap("PASTE")
        assertEquals(listOf("This app doesn't support paste from the keyboard"), pf2.notices)
    }
}
