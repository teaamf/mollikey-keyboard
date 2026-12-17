package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Test

/** FEATURES §16–17: candidate choice and navigation are ordinary Effects any key can bind; the list is continuous. */
class CandidateEffectsTest {
    private val letters = "nihaowosg"

    private fun workspace(): Workspace {
        val buttons = letters.toSet().map { c -> Button("k-$c", presentation = Presentation("$c"), bindings = listOf(Binding(Trigger.TAP, "tok-$c"))) } + listOf(
            Button("pick2", presentation = Presentation("2", contentDescription = "Pick 2"), bindings = listOf(Binding(Trigger.TAP, "pick-2"))),
            Button("pick", presentation = Presentation("OK", contentDescription = "Pick highlighted"), bindings = listOf(Binding(Trigger.TAP, "pick-hl"))),
            Button("next", presentation = Presentation("→", contentDescription = "Next"), bindings = listOf(Binding(Trigger.TAP, "cand-next"))),
            Button("prev", presentation = Presentation("←", contentDescription = "Previous"), bindings = listOf(Binding(Trigger.TAP, "cand-prev"))),
            Button("space", presentation = Presentation("space"), bindings = listOf(Binding(Trigger.TAP, "space"))),
            Button("del", presentation = Presentation("⌫"), bindings = listOf(Binding(Trigger.TAP, "del"))),
            Button("sep", presentation = Presentation("'"), bindings = listOf(Binding(Trigger.TAP, "tok-sep"))),
        )
        return Workspace(
            keyboards = listOf(Keyboard("kb", groupIds = listOf("g"), languageProfileId = "zh")),
            layouts = listOf(Layout("l", rows = 1, columns = buttons.size)),
            groups = listOf(Group("g", layoutId = "l", placements = buttons.mapIndexed { i, b -> Placement(b.id, 0, i) })),
            buttons = buttons,
            effects = letters.toSet().map { c -> Effect.SendInputToken("tok-$c", "$c") } + listOf(
                Effect.SelectCandidate("pick-2", 1), Effect.SelectHighlightedCandidate("pick-hl"),
                Effect.CandidateNext("cand-next"), Effect.CandidatePrevious("cand-prev"), Effect.CommitText("space", " "), Effect.DeleteBackward("del"),
                Effect.SendInputToken("tok-sep", "'")),
            writingSystems = listOf(WritingSystem("han", "Hans")),
            languageProfiles = listOf(LanguageProfile("zh", "zh-Hans", listOf("han"), InputMethodKind.PINYIN)),
        )
    }

    private fun session(ed: FakeEditor): KeyboardSession {
        val r = Compiler.compile(workspace())
        assertTrue("$r", r is CompileResult.Ok)
        return KeyboardSession((r as CompileResult.Ok).bundle, "kb", ed, FakePlatform())
    }

    private fun KeyboardSession.key(id: String) = activeGroup.keys.single { it.buttonId == id }

    @Test fun selectCandidateByIndexCommitsThatCandidate() {
        val ed = FakeEditor(); val s = session(ed)
        s.type("nihao")
        val second = s.engine.candidates[1]
        s.tap("Pick 2")
        assertTrue(ed.committed.startsWith(second))
    }

    @Test fun nextPreviousMoveTheHighlightAndPickHighlightedCommitsIt() {
        val ed = FakeEditor(); val s = session(ed)
        s.type("nihao")
        assertEquals(0, s.highlightedCandidate)
        assertTrue(s.status(s.key("prev")).disabled)
        s.tap("Next"); s.tap("Next")
        assertEquals(2, s.highlightedCandidate)
        s.tap("Previous")
        assertEquals(1, s.highlightedCandidate)
        assertTrue(s.status(s.key("pick2")).selected)
        val chosen = s.engine.candidates[1]
        s.tap("Pick highlighted")
        assertTrue(ed.visible.startsWith(chosen))
    }

    @Test fun spaceConfirmsTheHighlightedCandidateNotAlwaysTheFirst() {
        val ed = FakeEditor(); val s = session(ed)
        s.type("nihao")
        s.tap("Next")
        val chosen = s.engine.candidates[1]
        s.tap("space")
        assertTrue("${ed.visible} should start with $chosen", ed.visible.startsWith(chosen))
    }

    @Test fun highlightResetsWhenTheCandidatesChange() {
        val ed = FakeEditor(); val s = session(ed)
        s.type("ni"); s.tap("Next")
        assertEquals(1, s.highlightedCandidate)
        s.type("hao")
        assertEquals(0, s.highlightedCandidate)
    }

    @Test fun candidateKeysAreDisabledWithoutACompositionAndDoNothing() {
        val ed = FakeEditor(); val s = session(ed)
        for (id in listOf("pick2", "pick", "next", "prev")) assertTrue(id, s.status(s.key(id)).disabled)
        assertFalse(s.trigger(s.key("pick"), Trigger.TAP))
        assertEquals("", ed.visible)
        assertNull(s.highlightedCandidate)
    }

    @Test fun negativeCandidateIndexIsRejected() {
        val ws = workspace().let { w -> w.copy(effects = w.effects.map { if (it.id == "pick-2") Effect.SelectCandidate("pick-2", -1) else it }) }
        assertTrue(Validator.validate(ws).issues.any { it.rule == "VAL-012" && "SelectCandidate" in it.message })
    }

    @Test fun oneCandidateHasNowhereToMove() {
        val ed = FakeEditor(); val s = session(ed)
        val one = (1..6).asSequence().flatMap { len -> sequenceOf("n", "h", "s", "g", "w").map { it.repeat(len) } }
            .firstOrNull { input -> session(FakeEditor()).also { it.type(input) }.engine.candidates.size == 1 }

        org.junit.Assume.assumeTrue("the seed lexicon offers no single-candidate input", one != null)
        s.type(one!!)
        assertEquals(0, s.highlightedCandidate)
        assertTrue(s.status(s.key("next")).disabled); assertTrue(s.status(s.key("prev")).disabled)
        assertTrue(s.status(s.key("pick2")).disabled); assertFalse(s.status(s.key("pick")).disabled)
    }

    @Test fun staleIndexIsRefusedWithANoticeAndChangesNothing() {
        val ed = FakeEditor(); val pf = FakePlatform()
        val s = KeyboardSession((Compiler.compile(workspace()) as CompileResult.Ok).bundle, "kb", ed, pf)
        s.type("ni"); s.selectCandidate(0)          // the composition is consumed: candidate 2 is now stale
        val before = ed.visible
        assertFalse(s.trigger(s.key("pick2"), Trigger.TAP))
        assertEquals(before, ed.visible)
        assertEquals(listOf("Not available here"), pf.notices)
        s.selectCandidate(5)                         // a stale tap on the bar is ignored too
        assertEquals(before, ed.visible)
    }

    /** The reset follows the composition itself, not list inequality: a new composition with equal candidates resets too. */
    @Test fun newCompositionWithEqualCandidatesStillResetsTheHighlight() {
        val ed = FakeEditor(); val s = session(ed)
        s.type("ni")
        val candidates = s.engine.candidates
        assertTrue("precondition: at least 3 candidates, got $candidates", candidates.size >= 3)
        s.tap("Next"); s.tap("Next")
        assertEquals(2, s.highlightedCandidate)
        s.tap("'")                                         // syllable separator: composition A -> B
        assertEquals("ni'", ed.composing)
        assertEquals("precondition: same candidates", candidates, s.engine.candidates)
        assertEquals(0, s.highlightedCandidate)
    }

    @Test fun listBecomingEmptyClearsTheHighlight() {
        val ed = FakeEditor(); val s = session(ed)
        s.type("ni"); s.tap("Next")
        s.tap("⌫"); s.tap("⌫")
        assertNull(s.highlightedCandidate)
        s.type("ni")
        assertEquals("a new composition starts at the first candidate", 0, s.highlightedCandidate)
    }

    /**
     * State-machine property test: random operations, checked after every step against an independent model of the
     * highlight and of availability. It also asserts that the interesting states were actually reached.
     */
    @Test fun randomOperationsKeepCandidateInvariants() {
        val seen = HashSet<String>()
        for (seed in 1..40) {
            val rnd = java.util.Random(seed.toLong())
            val ed = FakeEditor(); val s = session(ed)
            repeat(120) { step ->
                val before = s.engine.composing to s.engine.candidates
                val h0 = s.highlightedCandidate
                val op = rnd.nextInt(10)
                val keyLabel = when (op) {
                    in 0..3 -> letters[rnd.nextInt(letters.length)].toString()
                    4 -> "⌫"; 5 -> "Next"; 6 -> "Previous"; 7 -> "Pick highlighted"; 8 -> "Pick 2"; else -> "space"
                }
                val barTap = rnd.nextInt(8) == 0
                val label = if (barTap) "candidate bar" else keyLabel
                val key = s.activeGroup.keys.first { s.face(it).presentation.text == keyLabel || s.face(it).presentation.contentDescription == keyLabel }
                if (barTap) s.selectCandidate(rnd.nextInt(6)) else s.trigger(key, Trigger.TAP)
                val after = s.engine.composing to s.engine.candidates
                val n = after.second.size
                val expected = when {
                    n == 0 -> null
                    after != before -> 0
                    label == "Next" && h0 != null && h0 < n - 1 -> h0 + 1
                    label == "Previous" && h0 != null && h0 > 0 -> h0 - 1
                    else -> h0
                }
                val where = "seed $seed step $step after '$label'"
                assertEquals(where, expected, s.highlightedCandidate)
                assertEquals(where, s.engine.composing, ed.composing)
                val h = s.highlightedCandidate
                assertEquals(where, !(h != null && h < n - 1), s.status(s.key("next")).disabled)
                assertEquals(where, !(h != null && h > 0), s.status(s.key("prev")).disabled)
                assertEquals(where, n < 2, s.status(s.key("pick2")).disabled)
                assertEquals(where, n == 0, s.status(s.key("pick")).disabled)
                assertEquals(where, h == 1, s.status(s.key("pick2")).selected)
                seen += when { n == 0 -> "empty"; n == 1 -> "one"; else -> "many" }
                if (label == "Next" && h0 == n - 1 && n > 0 && after == before) seen += "next-at-end"
                if (label == "Previous" && h0 == 0 && after == before) seen += "previous-at-start"
                if (before.second.size > n && n > 0) seen += "shrank"
                if (before.second.isNotEmpty() && n == 0) seen += "became-empty"
            }
        }
        assertTrue("states reached: $seen", seen.containsAll(listOf("empty", "many", "next-at-end", "previous-at-start", "shrank", "became-empty")))
    }
}
