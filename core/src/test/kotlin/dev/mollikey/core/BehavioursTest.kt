package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.CompiledBundle
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.AppSettings
import dev.mollikey.core.runtime.BehaviourCount
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.runtime.SentenceCapitals
import dev.mollikey.core.runtime.EditorPort
import dev.mollikey.core.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** D81: automatic behaviours live in their own boxes: named, switched off at compile time, counted, cheap per key. */
class BehavioursTest {
    private fun bundle(caps: Boolean?): CompiledBundle =
        (Compiler.compile(Fixtures.builtIn.copy(app = AppSettings(autoCapitalize = caps))) as CompileResult.Ok).bundle
    private fun session(b: CompiledBundle, ed: FakeEditor) = KeyboardSession(b, "english", ed, FakePlatform()).also { it.resetForNewField() }
    private fun KeyboardSession.type(text: String) = text.forEach { c ->
        val key = if (c == ' ') "space" else c.toString(); runCatching { tap(key) }.getOrElse { tap(key.uppercase()) } }

    @Test fun ineligibleBoxesNeverAskTheHostForText() {
        listOf(FakeEditor(), FakeEditor(isSensitive = true).apply { sentenceCaps = true }).forEach { ed ->
            val s = session(bundle(true), ed)
            s.type("hi")
            assertEquals("ineligible capitals must not read the field", 0, ed.beforeReads)
            assertEquals("hi", ed.visible)
        }
        val composing = FakeEditor().apply { sentenceCaps = true }
        val s = KeyboardSession(bundle(true), "chinese-pinyin", composing, FakePlatform()).also { it.resetForNewField() }
        composing.beforeReads = 0
        s.type("ni")
        assertTrue("the real composing engine is in use", s.engine.composing.isNotEmpty())
        assertEquals("composition needs no capitals context", 0, composing.beforeReads)
    }

    @Test fun passwordRestartClearsOnlyAutomaticCapitalsWithoutReadingText() {
        val ed = FakeEditor().apply { sentenceCaps = true }
        var sensitive = false
        val port = object : EditorPort by ed { override val isSensitive get() = sensitive }
        val s = KeyboardSession(bundle(true), "english", port, FakePlatform()).also { it.resetForNewField() }
        ed.beforeReads = 0; sensitive = true; s.fieldRestarted(); s.type("a")
        assertEquals("automatic capitals cleared", "a", ed.visible)
        assertEquals("restart must not read a password", 0, ed.beforeReads)

        sensitive = false; ed.committed.clear(); s.resetForNewField()
        s.tap("⇧"); s.tap("⇧") // explicit upper after declining the automatic upper
        sensitive = true; ed.beforeReads = 0; s.fieldRestarted(); s.type("a")
        assertEquals("the person's explicit Shift survives", "A", ed.visible)
        assertEquals(0, ed.beforeReads)
    }

    @Test fun sensitivityRestartClearsLastBehaviourAndLastChangeWhileRevertingAutomaticCapitals() {
        val ed = FakeEditor().apply { sentenceCaps = true }
        var sensitive = false
        val port = object : EditorPort by ed { override val isSensitive get() = sensitive }
        val s = KeyboardSession(bundle(true), "english", port, FakePlatform()).also { it.resetForNewField() }
        assertEquals("Capitals at sentence start", s.lastBehaviour)
        assertEquals("upper", s.state.values["case"])
        assertNotNull(s.behaviourStatus().single().recovery)
        assertTrue(s.runTool(Effect.DeleteBackward("tool")))
        assertEquals(BarMoment.AFTER_CHANGE, s.lastChange)

        sensitive = true
        s.fieldRestarted()
        assertNull("sensitivity restart clears lastBehaviour", s.lastBehaviour)
        assertNull("sensitivity restart clears lastChange", s.lastChange)
        assertEquals("automatic capital is reverted before clearing", "lower", s.state.values["case"])
        assertNull("no recovery offered in sensitive field", s.behaviourStatus().single().recovery)
        assertFalse(BarMoment.AFTER_CHANGE in s.barMoments(fieldEmpty = true, textSelected = false, justCopied = false))
        s.type("a")
        assertEquals("a", ed.visible)

        // Transitioning back from sensitive to plain must not carry prior lastChange either.
        assertTrue(s.runTool(Effect.DeleteBackward("tool")))
        assertEquals(BarMoment.AFTER_CHANGE, s.lastChange)
        sensitive = false
        s.fieldRestarted()
        assertNull(s.lastChange)
        assertEquals("upper", s.state.values["case"])
        assertEquals("Capitals at sentence start", s.lastBehaviour)
    }

    @Test fun moreToolsAndKeysReconcileCapitalsTheSameWay() {
        listOf(false, true).forEach { more ->
            val ed = FakeEditor().apply { sentenceCaps = true }; val s = session(bundle(true), ed)
            s.type("h")
            if (more) s.runTool(Effect.DeleteBackward("tool")) else s.tap("⌫")
            s.type("a")
            assertEquals("Delete via ${if (more) "More" else "a key"} starts the next sentence", "A", ed.visible)
        }
    }

    @Test fun explicitStateToolsRelinquishAutomaticOwnership() {
        val ed = FakeEditor().apply { sentenceCaps = true }; val s = session(bundle(true), ed)
        val stateId = s.keyboard.stateIds.first { s.bundle.states.getValue(it).sentenceStartValue != null }
        val upper = s.bundle.states.getValue(stateId).sentenceStartValue!!
        assertTrue(s.runTool(Effect.SetState("manual", stateId, upper)))
        ed.sentenceCaps = false; s.fieldRestarted(); s.type("a")
        assertEquals("an explicit same-value choice belongs to the person", "A", ed.visible)
    }

    @Test fun sentenceCapitalsIsANamedBoxAndAnOffBoxIsNotThereAtAll() {
        assertEquals(listOf(SentenceCapitals), session(bundle(null), FakeEditor()).behaviours)
        assertEquals("off: left out when the bundle is compiled, so it costs nothing per key", emptyList<Any>(), session(bundle(false), FakeEditor()).behaviours)
        assertEquals("Capitals at sentence start", SentenceCapitals.name)
    }

    @Test fun aSentenceStartValueAlreadyAtRestIsNotCountedAsAnAction() {
        val original = Fixtures.builtIn
        val w = original.copy(app = AppSettings(autoCapitalize = true), states = original.states.map { def ->
            if (def.sentenceStartValue == null) def else def.copy(sentenceStartValue = def.resetValue ?: def.initial)
        })
        val b = (Compiler.compile(w) as CompileResult.Ok).bundle
        val s = session(b, FakeEditor().apply { sentenceCaps = true })
        assertNull("a no-op did not act", s.lastBehaviour)
        assertTrue(s.behaviourCounts().values.all { it.acted == 0 && it.overridden == 0 })
    }

    @Test fun pendingRecoveryChangesTheNextKeyWithoutReadingOrUndoingHostText() {
        val ed = FakeEditor().apply { sentenceCaps = true; committed.append("Hi. ") }
        val s = session(bundle(true), ed)
        val status = s.behaviourStatus().single()
        assertEquals("Capitals at sentence start", status.name)
        assertEquals(BehaviourCount(1, 0), status.count)
        val recovery = status.recovery!!
        ed.beforeReads = 0
        assertTrue(s.undoBehaviour(recovery))
        assertEquals("Hi. ", ed.visible)
        assertEquals(emptyList<EditorActionKind>(), ed.actions)
        assertEquals("recovery needs no host context", 0, ed.beforeReads)
        assertEquals(BehaviourCount(1, 1), s.behaviourStatus().single().count)
        assertNull(s.behaviourStatus().single().recovery)
        assertFalse("the same decision is consumed once", s.undoBehaviour(recovery))
        s.type("a")
        assertEquals("Hi. a", ed.visible)
    }

    @Test fun typingAndNewFieldsRejectEarlierRecoveryOpportunities() {
        val ed = FakeEditor().apply { sentenceCaps = true }
        val s = session(bundle(true), ed)
        val first = s.behaviourStatus().single().recovery!!
        s.type("a")
        assertFalse(s.undoBehaviour(first))
        assertEquals("A", ed.visible)
        s.tap("."); s.tap("space")
        val second = s.behaviourStatus().single().recovery!!
        assertFalse(s.undoBehaviour(first))
        s.resetForNewField()
        val current = s.behaviourStatus().single().recovery!!
        assertFalse("a new field invalidates even an otherwise identical opportunity", s.undoBehaviour(second))
        assertTrue(s.undoBehaviour(current))
        s.type("a")
        assertEquals("A. a", ed.visible)
    }

    @Test fun explicitStateControlAndFieldEligibilityInvalidateRecovery() {
        val ed = FakeEditor().apply { sentenceCaps = true }
        var sensitive = false
        val port = object : EditorPort by ed { override val isSensitive get() = sensitive }
        val s = KeyboardSession(bundle(true), "english", port, FakePlatform()).also { it.resetForNewField() }
        val first = s.behaviourStatus().single().recovery!!
        val stateId = s.keyboard.stateIds.first { s.bundle.states.getValue(it).sentenceStartValue != null }
        val upper = s.bundle.states.getValue(stateId).sentenceStartValue!!
        assertTrue(s.runTool(Effect.SetState("manual", stateId, upper)))
        assertFalse(s.undoBehaviour(first))
        assertNull("an explicit choice removes the pending action", s.behaviourStatus().single().recovery)
        sensitive = true; s.fieldRestarted(); s.type("a")
        assertEquals("the explicit choice survives a password restart", "A", ed.visible)
        assertNull(s.behaviourStatus().single().recovery)

        sensitive = false; ed.committed.clear(); s.resetForNewField()
        val beforeEligibilityChange = s.behaviourStatus().single().recovery!!
        ed.sentenceCaps = false; s.fieldRestarted()
        assertFalse(s.undoBehaviour(beforeEligibilityChange))
        assertNull("ineligible fields have no pending action", s.behaviourStatus().single().recovery)
        s.type("a"); assertEquals("a", ed.visible)
    }

    @Test fun severalAutomaticStatesAreRecoveredAsOneDecisionAndKeepOtherChoices() {
        val original = Fixtures.minimal()
        val firstState = original.states.single().copy(sentenceStartValue = "upper")
        val secondState = firstState.copy(id = "second-capitals")
        val explicit = StateDef("kept-choice", listOf("keep", "other"), initial = "keep")
        val w = original.copy(app = AppSettings(autoCapitalize = true), states = listOf(firstState, secondState, explicit),
            keyboards = original.keyboards.map { kb -> kb.copy(stateIds = kb.stateIds + listOf(secondState.id, explicit.id)) },
            buttons = original.buttons.map { key -> key.copy(stateVariants = key.stateVariants.map { variant -> variant.copy(
                andWhen = variant.andWhen + listOf(StateCondition(secondState.id, "upper"), StateCondition(explicit.id, "keep"))) }) })
        val s = KeyboardSession((Compiler.compile(w) as CompileResult.Ok).bundle, "kb",
            FakeEditor().apply { sentenceCaps = true }, FakePlatform()).also { it.resetForNewField() }
        assertEquals(firstState.sentenceStartValue, s.state.values[firstState.id])
        assertEquals(secondState.sentenceStartValue, s.state.values[secondState.id])
        assertTrue(s.runTool(Effect.SetState("my-choice", explicit.id, "other")))
        s.runTool(Effect.CommitText("period", ".")); s.runTool(Effect.CommitText("space", " "))
        assertTrue(s.undoBehaviour(s.behaviourStatus().single().recovery!!))
        assertEquals(firstState.resetValue ?: firstState.initial, s.state.values[firstState.id])
        assertEquals(secondState.resetValue ?: secondState.initial, s.state.values[secondState.id])
        assertEquals("other", s.state.values[explicit.id])
        assertEquals(BehaviourCount(2, 1), s.behaviourStatus().single().count)
    }

    @Test fun ordinaryUndoStillInvokesTheHostAndOffBoxesHaveNoActivity() {
        val ed = FakeEditor(hasAction = true).apply { sentenceCaps = true }
        val s = session(bundle(true), ed)
        assertTrue(s.runTool(Effect.EditorAction("ordinary-undo", EditorActionKind.UNDO)))
        assertEquals(listOf(EditorActionKind.UNDO), ed.actions)
        assertEquals(emptyList<Any>(), session(bundle(false), FakeEditor()).behaviourStatus())
    }

    @Test fun recoveryFromAnotherSessionCannotUndoThisSessionsPendingState() {
        val b = bundle(true)
        val a = session(b, FakeEditor().apply { sentenceCaps = true })
        val ed = FakeEditor().apply { sentenceCaps = true }
        val current = session(b, ed)
        assertFalse(current.undoBehaviour(a.behaviourStatus().single().recovery!!))
        current.type("a"); assertEquals("A", ed.visible)
    }

    @Test fun aNewlySensitiveFieldCannotExposeOrAcceptAnOldRecovery() {
        val ed = FakeEditor().apply { sentenceCaps = true }
        var sensitive = false
        val port = object : EditorPort by ed { override val isSensitive get() = sensitive }
        val s = KeyboardSession(bundle(true), "english", port, FakePlatform()).also { it.resetForNewField() }
        val old = s.behaviourStatus().single().recovery!!
        sensitive = true
        assertNull(s.behaviourStatus().single().recovery)
        assertFalse("guard the click even before restart bookkeeping arrives", s.undoBehaviour(old))
        assertEquals(BehaviourCount(1, 0), s.behaviourStatus().single().count)
    }

    @Test fun theBoxThatActedIsNamedAndCountedAndThePersonWins() {
        val ed = FakeEditor().apply { sentenceCaps = true }
        val s = session(bundle(null), ed)
        assertEquals("the field starts a sentence", "Capitals at sentence start", s.lastBehaviour)
        s.type("hi"); s.tap("."); s.tap("space")
        s.tap("⇧")   // the person turns the capital back off before typing: the box's change is overridden
        s.type("no")
        assertEquals("Hi. no", ed.visible)
        assertEquals(BehaviourCount(acted = 2, overridden = 1), s.behaviourCounts()[SentenceCapitals.id])
        val plain = session(bundle(null), FakeEditor())
        assertNull("a field that doesn't ask: no box acted", plain.lastBehaviour)
    }

    /** The real cost of a box on a phone is asking the app for text: boxes add at most one read per key press. */
    @Test fun boxesShareOneReadingOfTheFieldPerKeyPress() {
        fun readsPerKey(caps: Boolean): Double {
            val ed = FakeEditor().apply { sentenceCaps = true }; val s = session(bundle(caps), ed)
            val keys = "the quick brown fox. jumps over. the lazy dog"
            ed.beforeReads = 0; s.type(keys); return ed.beforeReads.toDouble() / keys.length
        }
        val extra = readsPerKey(true) - readsPerKey(false)
        assertTrue("boxes on add $extra reads per key", extra <= 1.0)
        // A measurement for the record, not an assertion (timings vary with the machine).
        fun nsPerKey(caps: Boolean, fieldAsks: Boolean = true): Long {
            val s = session(bundle(caps), FakeEditor().apply { sentenceCaps = fieldAsks })
            repeat(400) { s.type("a. ") }   // warm up first
            val t = System.nanoTime(); repeat(400) { s.type("a. ") }; return (System.nanoTime() - t) / 1200
        }
        // Off; on but the field doesn't ask (the box runs and does nothing); on and acting (a capital after every ". ").
        println("D81 typing ns per key (JVM, fake editor): off ${nsPerKey(false)}, box runs ${nsPerKey(true, fieldAsks = false)}, box acts ${nsPerKey(true)}")
    }
}
