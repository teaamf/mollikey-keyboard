package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.FeedbackUser
import dev.mollikey.core.model.*
import dev.mollikey.core.resolve.FeedbackCue
import dev.mollikey.core.runtime.EditorPort
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Visual editor, Feedback slice (D38): a FeedbackProfile says how keys respond; Keyboard → Group → Button refer to
 * profiles and may add sparse overrides; shared edits reach every user; copies are independent. Feedback happens on the
 * press of an enabled key and never decides an Effect's result.
 */
class FeedbackEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun LocalConfigurationService.ws() = draft().workspace!!
    private fun LocalConfigurationService.fb(id: String, group: String = "latin", keyboard: String = "english") =
        draft().bundle!!.keyboard(keyboard).groups.getValue(group).keys.first { it.buttonId == id }.feedback
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")

    /** The owner's chain: profile → keyboard → group override → button override; shared edit; detach; reset. */
    @Test fun feedbackChainFromScratch() {
        val s = svc()
        val p = s.createFeedbackProfile("Firm").ok().createdId!!
        s.setFeedbackProfileSettings(p, FeedbackProfile(haptic = true, hapticStrength = HapticStrength.STRONG, sound = true, speak = false)).ok()
        s.setFeedbackProfileFor(FeedbackUser.OfKeyboard("english"), p).ok()
        assertEquals(HapticStrength.STRONG, s.fb("key-q").hapticStrength)
        assertTrue(s.fb("key-q").sound)

        s.setGroupFeedbackOverride("latin", FeedbackProfile(speak = true)).ok()
        assertTrue("the group override reaches its keys", s.fb("key-q").speak)
        assertTrue("and inherits everything it doesn't set", s.fb("key-q").sound)
        val other = s.draft().bundle!!.keyboard("english").groups.getValue("symbols").keys.first()
        assertFalse("another group is untouched", other.feedback.speak)

        s.setButtonFeedbackOverride("key-q", FeedbackProfile(sound = false)).ok()
        assertFalse(s.fb("key-q").sound)
        assertTrue("only that key", s.fb("key-w").sound)

        s.setFeedbackProfileSettings(p, FeedbackProfile(haptic = true, hapticStrength = HapticStrength.MEDIUM, sound = true)).ok()
        assertEquals("a shared edit reaches every dependent", HapticStrength.MEDIUM, s.fb("key-q").hapticStrength)
        assertEquals(HapticStrength.MEDIUM, s.fb("key-w").hapticStrength)

        val copy = s.detachFeedback(FeedbackUser.OfKeyboard("english")).ok().createdId!!
        s.setFeedbackProfileSettings(p, FeedbackProfile(haptic = false)).ok()
        assertTrue("the detached keyboard no longer follows the original", s.fb("key-w").haptic)
        assertEquals(copy, s.ws().keyboards.single { it.id == "english" }.feedbackProfileId)

        s.setGroupFeedbackOverride("latin", null).ok()
        assertFalse("reset to inherited restores the parent's value", s.fb("key-q").speak)
    }

    /** Negative control: a key's (or group's) override never edits a shared profile. */
    @Test fun overridesNeverMutateProfiles() {
        val s = svc()
        val before = s.ws().feedbackProfiles
        s.setButtonFeedbackOverride("key-q", FeedbackProfile(speak = true, haptic = false)).ok()
        s.setGroupFeedbackOverride("latin", FeedbackProfile(sound = true)).ok()
        assertEquals(before, s.ws().feedbackProfiles)
    }

    /**
     * Negative control: a group's override applies to that group only. A GroupVariant of it ("latin-fr" is latin with
     * a few keys replaced) is the same group and inherits it, as it inherits the group's style.
     */
    @Test fun aGroupOverrideDoesNotLeakIntoOtherGroups() {
        val s = svc()
        val sameGroup = setOf("latin") + s.ws().groupVariants.filter { it.baseGroupId == "latin" }.map { it.id }
        fun others() = s.draft().bundle!!.keyboards.associate { k -> k.id to k.groups.filterKeys { it !in sameGroup }.mapValues { (_, g) -> g.keys.map { it.feedback } } }
        val before = others()
        s.setGroupFeedbackOverride("latin", FeedbackProfile(speak = true, sound = true)).ok()
        assertEquals(before, others())
        assertTrue("its variant follows it", s.fb("key-q", group = "latin-fr", keyboard = "french").speak)
    }

    /** Negative control: an override stores only what it sets; inherited values stay inherited and keep following. */
    @Test fun anOverrideNeverCopiesInheritedValues() {
        val s = svc()
        s.setButtonFeedbackOverride("key-q", FeedbackProfile(speak = true)).ok()
        assertEquals(FeedbackProfile(speak = true), s.ws().buttons.single { it.id == "key-q" }.feedbackOverride)
        s.setGroupFeedbackOverride("latin", FeedbackProfile(speak = true)).ok()
        assertEquals(FeedbackProfile(speak = true), s.ws().groups.single { it.id == "latin" }.feedbackOverride)
        s.setFeedbackProfileSettings("standard", FeedbackProfile(haptic = true, hapticStrength = HapticStrength.STRONG, sound = false)).ok()
        assertEquals("an inherited value still follows the profile", HapticStrength.STRONG, s.fb("key-q").hapticStrength)
    }

    /** Negative control: a detached copy is independent in both directions. */
    @Test fun aDetachedFeedbackCopyIsIndependent() {
        val s = svc()
        s.setFeedbackProfileFor(FeedbackUser.OfButton("key-q"), "spoken").ok()
        val copy = s.detachFeedback(FeedbackUser.OfButton("key-q")).ok().createdId!!
        s.setFeedbackProfileSettings("spoken", FeedbackProfile(speak = false)).ok()
        assertTrue("original edits don't reach the copy", s.fb("key-q").speak)
        s.setFeedbackProfileSettings(copy, FeedbackProfile(speak = true, haptic = false)).ok()
        assertEquals("copy edits don't reach the original", FeedbackProfile("spoken", name = "Spoken", speak = false), s.ws().feedbackProfiles.single { it.id == "spoken" })
        assertTrue(s.detachFeedback(FeedbackUser.OfGroup("symbols")) is EditResult.Unavailable)   // nothing to detach yet
    }

    // --- Runtime: feedback never decides an Effect's result ------------------------------------------------------------

    /** A workspace whose letter key commits text and whose Shift is one-shot; feedback on everything. */
    private fun session(editor: EditorPort, platform: FakePlatform): KeyboardSession {
        val ws = Fixtures.minimal().let { it.copy(
            keyboards = it.keyboards.map { k -> k.copy(feedbackProfileId = "all") },
            layouts = listOf(Layout("l", rows = 1, columns = 5)),
            groups = it.groups.map { g -> g.copy(placements = g.placements + Placement("pick", 0, 3) + Placement("greet", 0, 4)) },
            buttons = it.buttons + Button("pick", presentation = Presentation("1st"), bindings = listOf(Binding(Trigger.TAP, "pick-0"))) +
                Button("greet", presentation = Presentation("Hi", contentDescription = "Greeting"), bindings = listOf(Binding(Trigger.TAP, "say-hello"))),
            effects = it.effects + Effect.SelectCandidate("pick-0", 0) + Effect.CommitText("say-hello", "hello there"),
            feedbackProfiles = listOf(FeedbackProfile("all", haptic = true, sound = true, speak = true, spokenSource = SpokenFeedbackSource.LABEL)),
        ) }
        val bundle = (Compiler.compile(ws) as CompileResult.Ok).bundle
        return KeyboardSession(bundle, "kb", editor, platform)
    }
    private fun KeyboardSession.press(label: String): FeedbackCue? {
        val key = activeGroup.keys.first { face(it).presentation.text == label || face(it).presentation.contentDescription == label }
        return pressFeedback(key).also { trigger(key, Trigger.TAP) }
    }
    private class ThrowingPlatform : FakePlatform() { override fun feedback(cue: FeedbackCue, soundAsset: Asset?) = throw IllegalStateException("audio device gone") }
    private class RefusingEditor(private val inner: FakeEditor = FakeEditor()) : EditorPort by inner { override fun commitText(text: String) = false }

    /** Negative control: feedback failing changes nothing about the Effect: the text is committed, the one-shot consumed. */
    @Test fun failingFeedbackNeverFailsTheEffect() {
        val editor = FakeEditor()
        val s = session(editor, ThrowingPlatform())
        s.press("⇧")
        assertEquals("upper", s.state.values["case"])
        assertNotNull("the cue is still decided", s.press("A"))
        assertEquals("A", editor.visible)
        assertEquals("the successful commit consumed the one-shot state", "lower", s.state.values["case"])
    }

    /** Negative control: a refused commit keeps the one-shot state, although its feedback played fine. */
    @Test fun aFailedEffectNeverConsumesTheOneShotBecauseFeedbackSucceeded() {
        val platform = FakePlatform()
        val s = session(RefusingEditor(), platform)
        s.press("⇧")
        s.press("A")
        assertTrue("feedback ran", platform.feedbacks.isNotEmpty())
        assertEquals("the failed commit did not consume Shift", "upper", s.state.values["case"])
    }

    /** The same for a token Effect (most letter keys): a refused commit is a failure, not a success. */
    @Test fun aRefusedTokenCommitDoesNotConsumeTheOneShot() {
        val s = KeyboardSession(Fixtures.bundle, "english", RefusingEditor(), FakePlatform())
        s.tap("⇧")
        assertEquals("upper", s.state.values["case"])
        s.tap("Q")
        assertEquals("upper", s.state.values["case"])
    }

    /**
     * Negative control: speech names the key from its configuration (label, description or custom text), never the
     * text its Effect types. The key shows "Hi", is described as "Greeting" and types "hello there".
     */
    @Test fun spokenFeedbackUsesTheConfiguredLabelNotTheTypedText() {
        val editor = FakeEditor(); val platform = FakePlatform()
        val s = session(editor, platform)
        assertEquals("LABEL speaks the label", "Hi", s.press("Hi")?.spokenText)
        assertEquals("hello there", editor.visible)
        val key = s.activeGroup.keys.first { s.face(it).presentation.text == "Hi" }
        val p = s.face(key).presentation
        assertEquals("Greeting", key.feedback.copy(spokenSource = SpokenFeedbackSource.DESCRIPTION).cue(p).spokenText)
        assertEquals("drink", key.feedback.copy(spokenSource = SpokenFeedbackSource.CUSTOM_TEXT, speakText = "drink").cue(p).spokenText)
        assertNull(key.feedback.copy(speak = false).cue(p).spokenText)
        assertTrue(platform.feedbacks.none { it.spokenText == "hello there" })
    }

    /** A key none of whose actions can run gives no feedback at all (FEATURES §34). */
    @Test fun aDisabledKeyGivesNoFeedback() {
        val platform = FakePlatform()
        val s = session(FakeEditor(), platform)
        val pick = s.activeGroup.keys.first { s.face(it).presentation.text == "1st" }
        assertTrue("precondition: no candidates, so choosing one can't run", s.status(pick).disabled)
        assertNull(s.pressFeedback(pick))
        assertTrue(platform.feedbacks.isEmpty())
    }

    /**
     * CLEAR versus INHERIT: a sparse layer can clear an inherited sound file with "system click" (absent would only
     * inherit it), and a more specific layer can choose a file again. Choosing both in one layer is refused (VAL-026).
     */
    @Test fun theSystemClickClearsAnInheritedSoundFile() {
        val s = svc()
        s.setFeedbackProfileSettings("standard", FeedbackProfile(haptic = true, hapticStrength = HapticStrength.LIGHT, sound = true, soundAssetId = "audio-chime")).ok()
        assertEquals("audio-chime", s.fb("key-w").soundAssetId)
        s.setButtonFeedbackOverride("key-q", FeedbackProfile(systemClick = true)).ok()
        assertNull("the key plays the system click", s.fb("key-q").soundAssetId)
        assertEquals("only that key", "audio-chime", s.fb("key-w").soundAssetId)
        s.setGroupFeedbackOverride("latin", FeedbackProfile(systemClick = true)).ok()
        s.setButtonFeedbackOverride("key-w", FeedbackProfile(soundAssetId = "audio-chime")).ok()
        assertNull(s.fb("key-e").soundAssetId)
        assertEquals("a more specific layer can choose a file again", "audio-chime", s.fb("key-w").soundAssetId)
        assertEquals("false is stored as absent: layers stay sparse", FeedbackProfile(soundAssetId = "audio-chime"),
            s.ws().buttons.single { it.id == "key-w" }.feedbackOverride.also { s.setButtonFeedbackOverride("key-e", FeedbackProfile(systemClick = false, speak = true)).ok() })
        assertEquals(FeedbackProfile(speak = true), s.ws().buttons.single { it.id == "key-e" }.feedbackOverride)
        val both = s.setButtonFeedbackOverride("key-r", FeedbackProfile(systemClick = true, soundAssetId = "audio-chime"))
        assertTrue(both is EditResult.Rejected && both.report.errors.any { it.rule == "VAL-026" })
    }

    @Test fun refusalsNameWhatIsMissing() {
        val s = svc()
        assertEquals(EditResult.Unavailable("There is no feedback profile 'nope'"), s.setFeedbackProfileFor(FeedbackUser.OfKeyboard("english"), "nope"))
        assertEquals(EditResult.Unavailable("There is no group 'nope'"), s.setGroupFeedbackOverride("nope", FeedbackProfile(speak = true)))
        assertEquals(EditResult.Unavailable("Feedback needs a name"), s.createFeedbackProfile(""))
    }
}
