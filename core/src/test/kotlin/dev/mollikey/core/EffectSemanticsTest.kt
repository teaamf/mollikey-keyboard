package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.semantics.EffectRole
import dev.mollikey.core.semantics.EffectSemantics
import dev.mollikey.core.semantics.PrivacyClass
import org.junit.Assert.*
import org.junit.Test

/** D29: one authoritative registry of what each Effect means, and the invariants every consumer relies on. */
class EffectSemanticsTest {
    /** One instance of every Effect type. */
    private val samples = listOf(
        Effect.CommitText("a", "a"), Effect.SendInputToken("a", "a"), Effect.DeleteBackward("a"),
        Effect.EditorAction("a", EditorActionKind.SEND), Effect.SetState("a", "s", "v"), Effect.ToggleState("a", "s"),
        Effect.SetStateAndReset("a", "s", "v", "temporary"),
        Effect.Navigate("a", "g"), Effect.NavigateHome("a"), Effect.ShowPopup("a", "g"), Effect.SetInputMethod("a", "l"), Effect.SetKeyboard("a", "k"),
        Effect.DeliverAsset("a", "x"), Effect.DeliverCommunicationPayload("a", "p"), Effect.SwitchInputMethod("a"),
        Effect.MoveCursor("a", CursorDirection.UP), Effect.ExtendSelection("a", CursorDirection.LEFT), Effect.SelectAll("a"), Effect.VoiceInput("v"), Effect.OpenMolliKey("o"), Effect.ShowTools("t"), Effect.SelectCandidate("a", 0), Effect.SelectHighlightedCandidate("a"),
        Effect.CandidateNext("a"), Effect.CandidatePrevious("a"),
    )

    @Test fun everyEffectTypeHasAnEntryWithAPlainDescription() {
        // The serializer knows every subtype, so a new Effect type without a sample here fails this test.
        val subtypes = Effect.serializer().descriptor.getElementDescriptor(1).elementsCount
        assertEquals(subtypes, samples.map { it::class }.toSet().size)
        for (e in samples) {
            val d = EffectSemantics.describe(e)
            assertTrue("$e: '$d'", d.isNotBlank() && "missing" !in d)
        }
    }

    @Test fun onlyChoicesCanBeSelected() {
        val choices = samples.filter { EffectSemantics.of(it).role == EffectRole.CHOICE }.map { it::class.simpleName }.toSet()
        assertEquals(setOf("SetState", "Navigate", "SetInputMethod", "SetKeyboard", "SelectCandidate"), choices)
    }

    @Test fun contentProducersAreNeverPrivacyNeutral() {
        for (e in samples.filter { EffectSemantics.of(it).consumesOneShot })
            assertNotEquals("$e", PrivacyClass.NONE, EffectSemantics.of(e).privacy)
    }

    @Test fun referencesDriveBothValidationAndReachability() {
        val m = Fixtures.minimal()
        val ws = m.copy(effects = m.effects + Effect.Navigate("go", "nowhere"),
            buttons = m.buttons.map { if (it.id == "a") it.copy(bindings = it.bindings + Binding(Trigger.LONG_PRESS, "go")) else it })
        val issue = dev.mollikey.core.validation.Validator.validate(ws).issues.single { it.rule == "VAL-002" }
        assertEquals("effect 'go'", issue.where)
        assertTrue(issue.message, "groupId" in issue.message && "group 'nowhere'" in issue.message)
    }

    @Test fun stateTransitionRefusesAnUndeclaredResetReferenceAndCannotResetItsOwnTarget() {
        val minimal = Fixtures.minimal()
        val transition = Effect.SetStateAndReset("transition", "case", "upper", "temporary")
        val ws = minimal.copy(states = minimal.states + StateDef("temporary", listOf("off", "on"), "off"),
            effects = minimal.effects + transition, buttons = minimal.buttons.map {
                if (it.id == "shift") it.copy(bindings = listOf(Binding(Trigger.TAP, transition.id))) else it
            })
        val notDeclared = dev.mollikey.core.validation.Validator.validate(ws)
        assertTrue(notDeclared.issues.any { it.rule == "VAL-008" && "temporary" in it.message })
        val ambiguous = ws.copy(effects = ws.effects.map { if (it.id == transition.id) transition.copy(resetStateId = "case") else it })
        assertTrue(dev.mollikey.core.validation.Validator.validate(ambiguous).issues.any {
            it.rule == "VAL-008" && "different state" in it.message
        })
    }

    // --- Selected / disabled are semantic states (STYLE-006) -------------------------------------------------------

    private fun twoTriggerWorkspace(selectedStyle: StyleProperties?, disabledStyle: StyleProperties?): Workspace {
        val m = Fixtures.minimal()
        return m.copy(
            layouts = listOf(Layout("l", rows = 1, columns = 4)),
            groups = listOf(m.groups.single().copy(styleProfileId = "keys", placements = m.groups.single().placements + Placement("pic", 0, 3))),
            // Tap sends a picture; long-press still types. The key is only disabled if both are unavailable.
            buttons = m.buttons + Button("pic", presentation = Presentation("🖼", contentDescription = "Picture"),
                bindings = listOf(Binding(Trigger.TAP, "send-pic"), Binding(Trigger.LONG_PRESS, "commit-a"))),
            effects = m.effects + Effect.DeliverAsset("send-pic", "pic-asset"),
            assets = listOf(Asset("pic-asset", AssetType.IMAGE, "image/png", "builtin/pic.png")),
            styleProfiles = listOf(StyleProfile("keys", selected = selectedStyle, disabled = disabledStyle)),
        )
    }

    private fun session(ws: Workspace, ed: FakeEditor) = KeyboardSession((Compiler.compile(ws) as CompileResult.Ok).bundle, "kb", ed, FakePlatform())

    @Test fun keyWithAnUnavailableTapButAWorkingLongPressIsNotDisabled() {
        val ed = FakeEditor().apply { acceptedMimeTypes = setOf("text/plain") }
        val s = session(twoTriggerWorkspace(null, null), ed)
        val pic = s.activeGroup.keys.single { it.buttonId == "pic" }
        // Placement level: enabled. Binding level: only the long-press can run.
        assertFalse(s.status(pic).disabled)
        assertEquals(setOf(Trigger.LONG_PRESS), s.status(pic).availableTriggers)
        assertFalse(s.isAvailable(pic, Trigger.TAP)); assertTrue(s.isAvailable(pic, Trigger.LONG_PRESS))
        assertEquals("the accessible alternative says what it does", "Types “a”", s.describe(pic, Trigger.LONG_PRESS))
        assertFalse(s.trigger(pic, Trigger.TAP))
        assertTrue(s.trigger(pic, Trigger.LONG_PRESS))
        assertEquals("a", ed.visible)
    }

    @Test fun themesChooseHowStatusLooksButNeverWhatItIs() {
        fun statuses(ws: Workspace): List<Any> {
            val s = session(ws, FakeEditor().apply { acceptedMimeTypes = setOf("text/plain") })
            val out = mutableListOf<Any>()
            for (step in listOf("start", "shift")) {
                if (step == "shift") s.trigger(s.activeGroup.keys.single { it.buttonId == "shift" }, Trigger.TAP)
                out.addAll(s.activeGroup.keys.map { it.buttonId to s.status(it) })
            }
            return out
        }
        val plain = statuses(twoTriggerWorkspace(null, null))
        val styled = statuses(twoTriggerWorkspace(StyleProperties(background = "#FF00FF00", borderWidthDp = 9f), StyleProperties(foreground = "#FF000000")))
        assertEquals(plain, styled)
        assertTrue("shift becomes selected once its state is current", plain.any { it is Pair<*, *> && it.first == "shift" && (it.second as KeyboardSession.KeyStatus).selected })
    }
}
