package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Visual editor slice 5 (D35): generic states and sparse state variants. Definitions (values, lifetime), variants
 * (what differs) and runtime values are separate; nothing here is Shift- or Caps-specific.
 */
class StateVariantTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")
    private fun EditResult.refusal(): String = (this as? EditResult.Unavailable ?: error("expected a refusal, got $this")).message
    private val big = listOf(StateCondition("big", "yes"))

    @Test fun editingVariantWordsPreservesItsSymbolThroughHistoryRestartAndActivation() {
        val s = svc()
        val kb = s.bigPad()
        s.edit { w -> w.copy(buttons = w.buttons.map { b ->
            if (b.id != xId) b else b.copy(stateVariants = b.stateVariants.map { v ->
                v.copy(presentation = v.presentation!!.copy(symbol = "copy"))
            })
        }) }.ok()
        fun presentation(service: LocalConfigurationService) = service.draft().workspace!!.buttons
            .single { it.id == xId }.stateVariants.single().presentation!!
        assertEquals("copy", presentation(s).symbol)
        s.setVariantPresentation(xId, big, "Changed", null, null, "Authored description").ok()
        assertEquals("Editing words must keep an unrelated symbol", "copy", presentation(s).symbol)
        s.undo().ok()
        assertEquals("X", presentation(s).text)
        assertEquals("copy", presentation(s).symbol)
        s.redo().ok()
        assertEquals("Changed", presentation(s).text)
        assertEquals("copy", presentation(s).symbol)
        val restarted = svc()
        assertEquals(presentation(s), presentation(restarted))
        assertTrue(restarted.activate() is ActivateResult.Activated)
        val p = restarted.pad(kb)
        p.s.trigger(p.key("Big"), Trigger.TAP)
        assertEquals("copy", p.s.face(p.key(xId)).presentation.symbol)
        assertEquals("Authored description", p.s.face(p.key(xId)).presentation.spokenLabel)
        p.s.trigger(p.key(xId), Trigger.TAP)
        assertEquals("Editing the face leaves its action intact", "X", p.ed.visible)
        restarted.setVariantPresentation(xId, big, null, null, null, null).ok()
        assertEquals("Clearing words must keep a symbol-only override", "copy", presentation(restarted).symbol)
        assertNull(presentation(restarted).text)
    }

    /**
     * A keyboard built only with commands: a ONE_SHOT state "big", key x (base x; when big=yes shows and types X),
     * keys that set big=yes, show a pop-up, deliver a picture, and ⌫. Returns the keyboard id.
     */
    private var xId = ""
    private fun LocalConfigurationService.bigPad(lifetime: StateLifetime = StateLifetime.ONE_SHOT): String {
        createState("big", listOf("no", "yes"), "no", lifetime, if (lifetime == StateLifetime.ONE_SHOT) "no" else null).ok()
        val x = createButton("x").ok().createdId!!.also { xId = it }   // "key-x-2": the built-in letter owns "key-x"
        setInteractionBinding(x, Trigger.TAP, Effect.CommitText("", "x")).ok()
        setVariantPresentation(x, big, "X", null, null, null).ok()
        setVariantBinding(x, big, Trigger.TAP, Effect.CommitText("", "X")).ok()
        val on = createButton("Big").ok().createdId!!
        setInteractionBinding(on, Trigger.TAP, Effect.SetState("", "big", "yes")).ok()
        val off = createButton("Small").ok().createdId!!
        setInteractionBinding(off, Trigger.TAP, Effect.SetState("", "big", "no")).ok()
        val pic = createButton("Pic").ok().createdId!!
        setInteractionBinding(pic, Trigger.TAP, Effect.DeliverAsset("", "img-water")).ok()
        val pop = createButton("Pop").ok().createdId!!
        setInteractionBinding(pop, Trigger.TAP, Effect.ShowPopup("", "fr-e-popup")).ok()
        val layout = createLayout(1, 6).ok().createdId!!
        val group = createGroup("Big pad", layout, x).ok().createdId!!
        listOf(on, off, pic, pop, "delete").forEachIndexed { i, b -> addPlacement(group, b, 0, i + 1).ok() }
        // The pop-up shows French accents, whose keys use the case states: declaring them is an explicit choice.
        val kb = createKeyboard("Big pad", group, declareNeededStates = true).ok().createdId!!
        assertTrue(activate() is ActivateResult.Activated)
        return kb
    }

    private inner class Pad(val s: KeyboardSession, val ed: FakeEditor, val pf: FakePlatform) {
        fun key(label: String) = s.activeGroup.keys.first { s.face(it).presentation.text == label || it.buttonId == label }
        fun shows(id: String) = s.face(s.activeGroup.keys.first { it.buttonId == id }).presentation.text
        val big get() = s.state.values["big"]
    }
    private fun LocalConfigurationService.pad(kb: String, ed: FakeEditor = FakeEditor(), pf: FakePlatform = FakePlatform(imageOk = true)) =
        Pad(KeyboardSession(active().bundle, kb, ed, pf), ed, pf)

    /** The owner's completion chain: Shift-like ONE_SHOT state → the variant renders and types → a success resets it. */
    @Test fun oneShotVariantRendersTypesAndResetsAfterASuccessfulCommit() {
        val s = svc(); val p = s.pad(s.bigPad())
        assertEquals("x", p.shows(xId))
        p.s.trigger(p.key("Big"), Trigger.TAP)
        assertEquals("X", p.shows(xId))
        p.s.trigger(p.key("X"), Trigger.TAP)
        assertEquals("X", p.ed.visible)
        assertEquals("one-shot: reset by the successful commit", "no", p.big)
        assertEquals("x", p.shows(xId))
        p.s.trigger(p.key("x"), Trigger.TAP)
        assertEquals("Xx", p.ed.visible)
    }

    @Test fun stickyVariantStaysUntilChangedAgain() {
        val s = svc(); val p = s.pad(s.bigPad(StateLifetime.STICKY))
        p.s.trigger(p.key("Big"), Trigger.TAP)
        repeat(3) { p.s.trigger(p.key("X"), Trigger.TAP) }
        assertEquals("XXX", p.ed.visible)
        assertEquals("sticky: still on", "yes", p.big)
        p.s.trigger(p.key("Small"), Trigger.TAP)
        p.s.trigger(p.key("x"), Trigger.TAP)
        assertEquals("XXXx", p.ed.visible)
    }

    /** One-shot consumption follows semantic success: unavailable, failed and non-content actions keep the state. */
    @Test fun oneShotIsConsumedOnlyByASuccessfulContentAction() {
        val s = svc(); val kb = s.bigPad()
        // Unavailable: the field doesn't accept pictures, so the picture key can't run.
        val p = s.pad(kb, FakeEditor().apply { acceptedMimeTypes = setOf("text/plain") })
        p.s.trigger(p.key("Big"), Trigger.TAP)
        assertFalse(p.s.trigger(p.key("Pic"), Trigger.TAP))
        assertEquals("unavailable action keeps it", "yes", p.big)
        // Not content: opening a pop-up never consumes it.
        p.s.trigger(p.key("Pop"), Trigger.TAP); p.s.closePopup()
        assertEquals("a pop-up keeps it", "yes", p.big)
        // Failed: the host refuses the picture, so nothing was delivered.
        val failing = s.pad(kb, FakeEditor(), FakePlatform(imageOk = false))
        failing.s.trigger(failing.key("Big"), Trigger.TAP)
        failing.s.trigger(failing.key("Pic"), Trigger.TAP)
        assertEquals("a failed delivery keeps it", "yes", failing.big)
        // Success consumes it.
        failing.s.trigger(failing.key("X"), Trigger.TAP)
        assertEquals("no", failing.big)
    }

    /** A variant overrides only what it sets; everything else is inherited from the base. */
    @Test fun variantsAreSparse() {
        val s = svc()
        s.setVariantPresentation("key-q", listOf(StateCondition("case", "upper")), "Q", null, null, null).ok()
        val q = s.draft().bundle!!.keyboard("english").groups.getValue("latin").keys.first { it.buttonId == "key-q" }
        val upper = q.face(mapOf("case" to "upper"))
        assertEquals("Q", upper.presentation.text)
        assertEquals("a field the variant leaves out is inherited from the base", "q", upper.presentation.contentDescription)
        assertEquals("unset condition: the base", "q", q.face(mapOf("case" to "lower")).presentation.text)
        // Clearing every override removes the variant itself.
        s.setVariantPresentation("key-w", listOf(StateCondition("case", "upper")), null, null, null, null).ok()
        s.setVariantBinding("key-w", listOf(StateCondition("case", "upper")), Trigger.TAP, null).ok()
        assertTrue(s.draft().workspace!!.buttons.single { it.id == "key-w" }.stateVariants.none { it.condition == StateCondition("case", "upper") && it.andWhen.isEmpty() })
    }

    /** Variants that can apply together must agree; making them exclusive (andWhen) resolves it without ordering. */
    @Test fun conflictingCoActiveVariantsAreRefusedNotOrdered() {
        val s = svc(); val kb = s.bigPad()
        s.createState("lock", listOf("off", "on"), "off", StateLifetime.STICKY, null).ok()
        s.addStateToKeyboard(kb, "lock").ok()
        val x = xId
        // lock=on and big=yes can both hold; both changing the text differently is ambiguous and refused.
        val r = s.setVariantPresentation(x, listOf(StateCondition("lock", "on")), "L", null, null, null)
        assertTrue("$r", r is EditResult.Rejected && r.report.errors.any { it.rule == "VAL-025" && "text" in it.message })
        // Agreeing is fine, and so is a variant that can't apply together with big=yes.
        s.setVariantPresentation(x, listOf(StateCondition("lock", "on")), "X", null, null, null).ok()
        // A variant that can't apply together with big=yes may differ. (Remove the agreeing one first: it would
        // apply together with the new one.)
        s.removeStateVariant(x, listOf(StateCondition("lock", "on"))).ok()
        s.setVariantPresentation(x, listOf(StateCondition("lock", "on"), StateCondition("big", "no")), "L", null, null, null).ok()
        assertTrue(s.activate() is ActivateResult.Activated)
        val k = s.active().bundle.keyboard(kb).groups.values.flatMap { it.keys }.first { it.buttonId == x }
        assertEquals("L", k.face(mapOf("lock" to "on", "big" to "no")).presentation.text)
        assertEquals("X", k.face(mapOf("lock" to "on", "big" to "yes")).presentation.text)
        // The built-in Shift key relies on exactly this: its case=upper variant applies only while caps lock is off.
        val shift = Templates.workspace().buttons.single { it.id == "shift" }
        assertTrue(shift.stateVariants.any { v -> StateCondition("caps-lock", "off") in v.andWhen })
    }

    /** A shared key never declares states on other keyboards: the edit is refused, naming them. */
    @Test fun variantsOnSharedKeysNeverDeclareStatesSilently() {
        val s = svc()
        s.createState("big", listOf("no", "yes"), "no", StateLifetime.ONE_SHOT, "no").ok()
        val before = s.draftJson()
        val why = s.setVariantPresentation("key-q", big, "Q!", null, null, null).refusal()
        assertTrue(why, "English" in why && "doesn't declare" in why || "don't declare" in why)
        assertEquals(before, s.draftJson())
    }

    @Test fun stateDefinitionsAreChecked() {
        val s = svc()
        s.createState("big", listOf("no", "yes"), "no", StateLifetime.STICKY, null).ok()
        assertTrue(s.setStateLifetime("big", StateLifetime.ONE_SHOT, "maybe").refusal().contains("reset value"))
        assertTrue(s.setStateInitial("big", "maybe").refusal().contains("initial value"))
        assertTrue(s.createState("solo", listOf("only"), "only", StateLifetime.STICKY, null).refusal().contains("two values"))
        assertTrue(s.createState("big", listOf("a", "b"), "a", StateLifetime.STICKY, null).refusal().contains("already"))
        s.setStateLifetime("big", StateLifetime.ONE_SHOT, "no").ok()
        s.addStateValue("big", "huge").ok()
        assertEquals(StateDef("big", listOf("no", "yes", "huge"), "no", StateLifetime.ONE_SHOT, "no"), s.draft().workspace!!.states.single { it.id == "big" })
    }

    @Test fun setVariantSymbolAndStyleOnlyVariantRoundTripCleanly() {
        val s = svc()
        val isolated = s.isolateKeyForKeyboard("english", "latin", 0, 0).ok().createdId!!
        val cond = listOf(StateCondition("case", "upper"))
        s.setVariantStyleOverride(isolated, cond, StyleProperties(background = "#FF123456")).ok()
        s.setVariantSymbol(isolated, cond, "keyboard").ok()
        val v = s.draft().workspace!!.buttons.single { it.id == isolated }.stateVariants.single { it.conditions == cond }
        assertEquals("keyboard", v.presentation?.symbol)
        assertEquals("#FF123456", v.styleOverride?.background)

        s.setVariantSymbol(isolated, cond, null).ok()
        val cleared = s.draft().workspace!!.buttons.single { it.id == isolated }.stateVariants.single { it.conditions == cond }
        assertEquals("#FF123456", cleared.styleOverride?.background)
        assertNull(cleared.presentation?.symbol)
    }
}
