package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.semantics.EffectSemantics
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * FEATURES §49: selection composes with cursor movement (same directions, same editor semantics) instead of being a
 * parallel subsystem. Real anchor/extent behaviour is certified on device (`selection…` in ImeEndToEndTest).
 */
class SelectionEffectsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun session(ed: FakeEditor, keyboard: String = "english", extra: List<Pair<String, Effect>> = emptyList()): KeyboardSession {
        val ws = Templates.workspace().let { w ->
            val buttons = extra.map { (label, e) -> Button("sel-${e.id}", presentation = Presentation(label), bindings = listOf(Binding(Trigger.TAP, e.id))) }
            w.copy(
                keyboards = w.keyboards.map { if (it.id == keyboard) it.copy(groupIds = it.groupIds + "sel") else it },
                layouts = w.layouts + Layout("sel-row", rows = 1, columns = maxOf(1, buttons.size)),
                groups = w.groups + Group("sel", layoutId = "sel-row", placements = buttons.mapIndexed { i, b -> Placement(b.id, 0, i) }),
                buttons = w.buttons + buttons, effects = w.effects + extra.map { it.second },
            )
        }
        val r = Compiler.compile(ws); assertTrue("$r", r is CompileResult.Ok)
        return KeyboardSession((r as CompileResult.Ok).bundle, keyboard, ed, FakePlatform()).also { it.showGroup("sel") }
    }

    private val keys = CursorDirection.entries.map { d -> "⇧${d.name}" to Effect.ExtendSelection("extend-${d.name.lowercase()}", d) } +
        ("ALL" to Effect.SelectAll("select-all"))

    @Test fun extendSelectionReachesTheEditorAsADirection() {
        val ed = FakeEditor(isMultiLine = true); val s = session(ed, extra = keys)
        CursorDirection.entries.forEach { s.tap("⇧${it.name}") }
        s.tap("ALL")
        assertEquals(CursorDirection.entries, ed.extends)
        assertEquals(1, ed.selectAlls)
        assertTrue("selection never moves the cursor instead", ed.moves.isEmpty())
    }

    @Test fun verticalSelectionFollowsTheSingleLinePolicy() {
        val ed = FakeEditor(isMultiLine = false); val s = session(ed, extra = keys)
        val up = s.activeGroup.keys.single { it.buttonId == "sel-extend-up" }
        assertTrue(s.status(up).disabled)
        assertFalse(s.trigger(up, Trigger.TAP))
        s.tap("⇧LEFT"); s.tap("ALL")
        assertEquals(listOf(CursorDirection.LEFT), ed.extends); assertEquals(1, ed.selectAlls)
    }

    @Test fun selectingFinishesTheCompositionFirst() {
        val ed = FakeEditor(isMultiLine = true); val s = session(ed, keyboard = "chinese-pinyin", extra = keys)
        s.showGroup("latin"); s.type("ni"); s.showGroup("sel")
        s.tap("⇧LEFT")
        assertEquals("", ed.composing)
        assertEquals("ni", ed.visible)
    }

    @Test fun selectionCommandsAreInTheEditorsCatalogueAndDescribedPlainly() {
        val titles = EffectSemantics.types.map { it.title }
        assertTrue(titles.containsAll(listOf("Extend the selection", "Select all", "Move the cursor")))
        val described = CursorDirection.entries.map { EffectSemantics.describe(Effect.ExtendSelection("", it)) } + EffectSemantics.describe(Effect.SelectAll(""))
        assertTrue(described.containsAll(listOf("Extends the selection left", "Selects to the start", "Selects all text")))
        assertEquals(described.size, described.toSet().size)
    }

    // --- Editor exposure: choosing what a key does, through the configuration service ------------------------------

    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun draftKey(s: LocalConfigurationService, id: String) =
        s.draft().bundle!!.keyboard("english").groups.getValue("latin").keys.first { it.buttonId == id }

    @Test fun choosingAnActionAddsOneReadableEffectAndReusesIt() {
        val s = svc()
        assertTrue(s.setInteractionBinding("key-q", Trigger.TAP, Effect.ExtendSelection("ignored", CursorDirection.LEFT)) is EditResult.Applied)
        assertTrue(s.setInteractionBinding("key-w", Trigger.TAP, Effect.ExtendSelection("other", CursorDirection.LEFT)) is EditResult.Applied)
        val ws = s.draft().workspace!!
        assertEquals(listOf("extend-selection-left"), ws.effects.filterIsInstance<Effect.ExtendSelection>().map { it.id })
        assertEquals("extend-selection-left", draftKey(s, "key-q").base.bindings[Trigger.TAP])
        assertEquals("extend-selection-left", draftKey(s, "key-w").base.bindings[Trigger.TAP])
        // An existing equivalent Effect is reused rather than duplicated.
        s.setInteractionBinding("key-e", Trigger.TAP, Effect.DeleteBackward("x"))
        assertEquals(draftKey(s, "delete").base.bindings[Trigger.TAP], draftKey(s, "key-e").base.bindings[Trigger.TAP])
    }

    @Test fun repeatKeepsFollowingTheTapAction() {
        val s = svc()
        s.setRepeat("key-q", true)
        s.setInteractionBinding("key-q", Trigger.TAP, Effect.MoveCursor("", CursorDirection.RIGHT))
        val q = draftKey(s, "key-q")
        assertEquals("move-cursor-right", q.base.bindings[Trigger.TAP])
        assertEquals(q.base.bindings[Trigger.TAP], q.base.bindings[Trigger.REPEAT])
    }

    @Test fun invalidChoiceIsRejectedAndNotSaved() {
        val s = svc()
        val before = s.draftJson()
        val r = s.setInteractionBinding("key-q", Trigger.TAP, Effect.Navigate("", "no-such-group"))
        assertTrue(r is EditResult.Rejected)
        assertEquals(before, s.draftJson())
    }

    @Test fun chosenSelectionActionWorksAfterActivation() {
        val s = svc()
        s.setInteractionBinding("key-q", Trigger.TAP, Effect.SelectAll(""))
        val bundle = (s.activate() as dev.mollikey.core.config.ActivateResult.Activated).let { s.active().bundle }
        val ed = FakeEditor()
        val session = KeyboardSession(bundle, "english", ed, FakePlatform())
        session.trigger(session.activeGroup.keys.first { it.buttonId == "key-q" }, Trigger.TAP)
        assertEquals(1, ed.selectAlls)
    }
}
