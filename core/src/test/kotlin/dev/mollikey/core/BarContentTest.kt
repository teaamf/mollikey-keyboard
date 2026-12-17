package dev.mollikey.core

import dev.mollikey.core.bridge.BarContent
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import org.junit.Assert.*
import org.junit.Test

/**
 * D72 (owner, 24 October): the bar above the keys follows the moment — More always, then at most three tools that fit
 * (Paste and Voice in an empty field, Copy/Cut with a selection, Undo after a change, Redo after an undo) — instead of
 * every tool at once. A steady bar (the communication board) never changes.
 */
class BarContentTest {
    private val bundle = Fixtures.bundle
    private fun bar(keyboard: String, moments: Set<BarMoment>): List<String> {
        val k = bundle.keyboard(keyboard)
        return BarContent.visible(k.groups.getValue(k.toolbarGroupId!!).keys, moments, k.barSteady).map { it.buttonId.removePrefix("tool-") }
    }

    @Test fun theBarShowsOnlyWhatFitsTheMoment() {
        assertEquals("nothing special: only More", listOf("tools"), bar("english", emptySet()))
        assertEquals(listOf("tools", "paste", "voice"), bar("english", setOf(BarMoment.EMPTY_FIELD)))
        assertEquals(listOf("tools", "copy", "cut"), bar("english", setOf(BarMoment.TEXT_SELECTED)))
        assertEquals(listOf("tools", "undo"), bar("english", setOf(BarMoment.AFTER_CHANGE)))
        assertEquals(listOf("tools", "redo", "paste"), bar("english", setOf(BarMoment.AFTER_UNDO, BarMoment.JUST_COPIED)))
        assertEquals("at most three beside More", 4, bar("english", BarMoment.entries.toSet()).size)
        assertEquals("More is always first, in its place", "tools", bar("english", BarMoment.entries.toSet()).first())
    }

    @Test fun theCommunicationBoardsBarIsSteady() {
        assertTrue(bundle.keyboard("communication").barSteady)
        assertEquals(BarTools.defaults, bar("communication", emptySet()))
        assertEquals(BarTools.defaults, bar("communication", setOf(BarMoment.TEXT_SELECTED)))
    }

    @Test fun theLastActionDecidesUndoAndRedo() {
        val ed = FakeEditor(hasAction = true); val s = Fixtures.session("english", ed)
        s.resetForNewField()
        assertEquals(setOf(BarMoment.EMPTY_FIELD), s.barMoments(fieldEmpty = true, textSelected = false, justCopied = false))
        s.type("hi"); assertNull("typing leaves nothing to undo in the bar", s.lastChange)
        s.tap("⌫"); assertEquals(BarMoment.AFTER_CHANGE, s.lastChange)
        s.type("a"); assertNull(s.lastChange)
        s.runTool(Effect.EditorAction("t", EditorActionKind.UNDO)); assertEquals(BarMoment.AFTER_UNDO, s.lastChange)
        s.resetForNewField(); assertNull("a new field starts clean", s.lastChange)
    }

    @Test fun nothingCopiedIsOfferedInAPasswordField() {
        val s = Fixtures.session("english", FakeEditor(isSensitive = true))
        assertFalse(BarMoment.JUST_COPIED in s.barMoments(fieldEmpty = false, textSelected = false, justCopied = true))
    }

    @Test fun moreRunsAnyToolEvenOneNotInTheBar() {
        val pf = FakePlatform(); val s = KeyboardSession(bundle, "english", FakeEditor(), pf)
        assertTrue("select all is under More, not in the bar", "select-all" !in BarTools.defaults)
        assertTrue(s.runTool(BarTools.tool("select-all").effect("t")))
    }

    /** Bars made before D72 (their keys declare no moments) keep showing every key, as before. */
    @Test fun olderBarsKeepShowingEverything() {
        val ws = Fixtures.builtIn.copy(buttons = Fixtures.builtIn.buttons.map { if (it.id.startsWith("tool-")) it.copy(barWhen = null) else it })
        val b = (Compiler.compile(ws) as CompileResult.Ok).bundle
        val k = b.keyboard("english")
        assertEquals(BarTools.defaults.size, BarContent.visible(k.groups.getValue(k.toolbarGroupId!!).keys, emptySet(), k.barSteady).size)
    }
}
